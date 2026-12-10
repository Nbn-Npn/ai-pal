package com.aipal.transcriber.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.aipal.transcriber.AiPalApplication
import com.aipal.transcriber.MainActivity
import com.aipal.transcriber.engine.DiarizedTurn
import com.aipal.transcriber.engine.LocalSpeechEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.sqrt

data class ServiceStatus(
    val isRunning: Boolean = false,
    val isPaused: Boolean = false,
    val isLowBatteryPaused: Boolean = false,
    val isEcoIdle: Boolean = false,
    val isLoadingModels: Boolean = false,
    val isSpeechDetected: Boolean = false,
    val audioLevel: Float = 0f,
    val lastSnippet: String = "",
    val errorMessage: String? = null
)

data class LivePreviewState(
    val isSpeaking: Boolean = false,
    val liveText: String = "",
    val speakerLabel: String = "Listening...",
    val isMe: Boolean = false
)

data class NotepadState(
    val committedText: String = "",
    val livePartialText: String = ""
)

class TranscriptionService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var captureJob: Job? = null
    private var workerJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    // Completed natural speech utterances detected by Silero VAD (pauses / sentence stops)
    private val utteranceChannel = Channel<FloatArray>(capacity = 32)
    // Conflated latest snapshot of currently-ongoing speech for real-time display in BOTH modes
    private val latestLiveAudio = AtomicReference<FloatArray?>(null)
    private val workWakeup = Channel<Unit>(capacity = Channel.CONFLATED)

    @Volatile
    private var paused = false

    private val app: AiPalApplication
        get() = application as AiPalApplication

    private val powerManager: PowerManager by lazy {
        getSystemService(Context.POWER_SERVICE) as PowerManager
    }

    private val notepadFile: File by lazy {
        File(filesDir, "continuous_notepad.txt")
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        if (_notepadState.value.committedText.isEmpty() && notepadFile.exists()) {
            runCatching {
                _notepadState.value = _notepadState.value.copy(committedText = notepadFile.readText())
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                app.voiceProfileStore.setServiceDesiredRunning(false)
                stopEverything()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_PAUSE -> {
                paused = !paused
                _status.value = _status.value.copy(
                    isPaused = paused,
                    isSpeechDetected = false,
                    audioLevel = 0f
                )
                if (paused) {
                    _livePreview.value = LivePreviewState()
                    _notepadState.value = _notepadState.value.copy(livePartialText = "")
                }
                updateNotification(
                    if (paused) "Paused — tap Resume to listen"
                    else _status.value.lastSnippet.ifBlank { "Listening offline (Nepali + English)..." }
                )
                return START_STICKY
            }
            ACTION_PAUSE -> {
                paused = true
                _status.value = _status.value.copy(isPaused = true, isSpeechDetected = false, audioLevel = 0f)
                _livePreview.value = LivePreviewState()
                updateNotification("Paused for voice enrollment...")
                return START_STICKY
            }
            ACTION_RESUME -> {
                paused = false
                _status.value = _status.value.copy(isPaused = false)
                updateNotification(_status.value.lastSnippet.ifBlank { "Listening offline (Nepali + English)..." })
                return START_STICKY
            }
            ACTION_CLEAR_NOTEPAD -> {
                latestLiveAudio.set(null)
                _notepadState.value = NotepadState()
                runCatching { notepadFile.delete() }
                return START_STICKY
            }
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            _status.value = _status.value.copy(
                isRunning = false,
                errorMessage = "Microphone permission is required."
            )
            stopSelf()
            return START_NOT_STICKY
        }

        startForegroundCompat("Loading offline Nepali + English AI...")
        app.voiceProfileStore.setServiceDesiredRunning(true)

        if (captureJob?.isActive != true) {
            paused = false
            startPipeline()
        }

        return START_STICKY
    }

    private fun startPipeline() {
        acquireWakeLock()
        _status.value = ServiceStatus(
            isRunning = true,
            isPaused = false,
            isLoadingModels = true,
            errorMessage = null
        )

        // Single unified worker:
        // 1) Processes completed VAD sentences first (feeds BOTH Speaker Timeline AND Continuous Notepad!)
        // 2) When no completed sentence is waiting and screen is interactive, runs live real-time preview for BOTH modes!
        workerJob?.cancel()
        workerJob = serviceScope.launch(Dispatchers.Default) {
            for (signal in workWakeup) {
                while (isActive) {
                    val completedSamples = utteranceChannel.tryReceive().getOrNull()
                    if (completedSamples != null) {
                        // Clear stale live snapshot since this utterance just completed
                        latestLiveAudio.set(null)
                        try {
                            processCompletedUtterance(completedSamples)
                        } catch (e: Exception) {
                            Log.e(TAG, "Error processing completed utterance", e)
                        }
                        continue
                    }

                    val liveSamples = latestLiveAudio.getAndSet(null)
                    if (liveSamples != null && powerManager.isInteractive) {
                        try {
                            processLivePreview(liveSamples)
                        } catch (e: Exception) {
                            Log.w(TAG, "Live preview decode skipped", e)
                        }
                        continue
                    }

                    break
                }
            }
        }

        captureJob?.cancel()
        captureJob = serviceScope.launch(Dispatchers.IO) {
            val initialBatteryMode = app.voiceProfileStore.state.value.batteryMode
            try {
                app.speechEngine.ensureInitialized(threads = initialBatteryMode.inferenceThreads)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to initialize local speech models", e)
                _status.value = _status.value.copy(
                    isRunning = false,
                    isLoadingModels = false,
                    errorMessage = "Model init failed: ${e.message}"
                )
                stopSelf()
                return@launch
            }

            _status.value = _status.value.copy(isLoadingModels = false)
            updateNotification("Listening offline (Nepali + English)...")

            // Always-on Neural Silero VAD: ignores random noises/knocks/coughs while catching
            // soft speech starts, natural pauses, and sentence completions without fixed timers.
            val vad = app.speechEngine.createVad()
            val minBuf = AudioRecord.getMinBufferSize(
                LocalSpeechEngine.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(WINDOW_SIZE * 8)

            val recorder = createAudioRecord(minBuf * 2)
            if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
                vad.release()
                _status.value = _status.value.copy(
                    isRunning = false,
                    errorMessage = "Could not initialize phone microphone."
                )
                stopSelf()
                return@launch
            }

            val shortBuffer = ShortArray(WINDOW_SIZE)
            val floatBuffer = FloatArray(WINDOW_SIZE)

            // Live mirror buffer for real-time word display while someone is actively speaking
            val liveBuffer = FloatArray(LIVE_PREVIEW_MAX_SAMPLES)
            var liveLen = 0
            var samplesSinceLiveEmit = 0

            // Pre-roll buffer (0.35s) so live preview also has the very start of the utterance
            val preRoll = FloatArray(PRE_ROLL_SAMPLES)
            var preRollLen = 0

            var wasPausedOrLowBat = false
            var lastUiUpdateMs = 0L
            var lastBatteryCheckMs = 0L
            var lowBatteryPaused = false

            try {
                recorder.startRecording()
                while (isActive) {
                    val now = System.currentTimeMillis()
                    val batteryMode = app.voiceProfileStore.state.value.batteryMode

                    if (now - lastBatteryCheckMs >= 30_000L) {
                        lastBatteryCheckMs = now
                        val (pct, charging) = readBatteryStatus()
                        val shouldPauseForBattery = !charging &&
                            batteryMode.lowBatteryPausePct > 0 &&
                            pct in 1..batteryMode.lowBatteryPausePct
                        if (shouldPauseForBattery != lowBatteryPaused) {
                            lowBatteryPaused = shouldPauseForBattery
                            _status.value = _status.value.copy(
                                isLowBatteryPaused = lowBatteryPaused,
                                isSpeechDetected = false,
                                audioLevel = 0f
                            )
                            updateNotification(
                                if (lowBatteryPaused) "Paused to save battery ($pct%). Plug in to resume."
                                else _status.value.lastSnippet.ifBlank { "Listening offline (Nepali + English)..." }
                            )
                        }
                    }

                    if (paused || lowBatteryPaused) {
                        if (!wasPausedOrLowBat) {
                            vad.flush()
                            drainCompletedVadSegments(vad)
                            vad.reset()
                            liveLen = 0
                            preRollLen = 0
                            samplesSinceLiveEmit = 0
                            latestLiveAudio.set(null)
                            _livePreview.value = LivePreviewState()
                            _notepadState.value = _notepadState.value.copy(livePartialText = "")
                            runCatching { recorder.stop() }
                            wasPausedOrLowBat = true
                        }
                        Thread.sleep(250)
                        continue
                    } else if (wasPausedOrLowBat) {
                        runCatching { recorder.startRecording() }
                        wasPausedOrLowBat = false
                    }

                    val read = recorder.read(shortBuffer, 0, WINDOW_SIZE)
                    if (read <= 0) continue

                    var sumSq = 0.0
                    for (i in 0 until read) {
                        val f = shortBuffer[i] / 32768.0f
                        floatBuffer[i] = f
                        sumSq += (f * f).toDouble()
                    }
                    val rms = sqrt(sumSq / read).toFloat()

                    // Feed every frame to Silero Neural VAD (filters out random noise, detects true speech & pauses)
                    val chunk = if (read == WINDOW_SIZE) floatBuffer else floatBuffer.copyOf(read)
                    vad.acceptWaveform(chunk)
                    val speechDetected = vad.isSpeechDetected()

                    if (speechDetected) {
                        // Seed live buffer with pre-roll when speech begins
                        if (liveLen == 0 && preRollLen > 0) {
                            val seed = preRollLen.coerceAtMost(LIVE_PREVIEW_MAX_SAMPLES)
                            System.arraycopy(preRoll, preRollLen - seed, liveBuffer, 0, seed)
                            liveLen = seed
                            preRollLen = 0
                        }

                        // Append current speech samples to live preview window (sliding if > 10s)
                        if (liveLen + read > LIVE_PREVIEW_MAX_SAMPLES) {
                            val drop = (liveLen + read) - LIVE_PREVIEW_MAX_SAMPLES
                            val keep = (liveLen - drop).coerceAtLeast(0)
                            if (keep > 0) System.arraycopy(liveBuffer, drop, liveBuffer, 0, keep)
                            liveLen = keep
                        }
                        System.arraycopy(floatBuffer, 0, liveBuffer, liveLen, read)
                        liveLen += read
                        samplesSinceLiveEmit += read

                        if (powerManager.isInteractive &&
                            samplesSinceLiveEmit >= LIVE_EMIT_STEP_SAMPLES &&
                            liveLen >= MIN_LIVE_SAMPLES
                        ) {
                            samplesSinceLiveEmit = 0
                            latestLiveAudio.set(liveBuffer.copyOf(liveLen))
                            workWakeup.trySend(Unit)
                        }
                    } else {
                        // Maintain rolling 0.35s pre-roll while silent
                        if (preRollLen + read > PRE_ROLL_SAMPLES) {
                            val drop = (preRollLen + read) - PRE_ROLL_SAMPLES
                            val keep = (preRollLen - drop).coerceAtLeast(0)
                            if (keep > 0) System.arraycopy(preRoll, drop, preRoll, 0, keep)
                            preRollLen = keep
                        }
                        System.arraycopy(floatBuffer, 0, preRoll, preRollLen, read)
                        preRollLen += read
                    }

                    // Drain completed sentences/utterances when natural pause or sentence stop occurs
                    var emittedFinal = false
                    while (!vad.empty()) {
                        val seg = vad.front()
                        vad.pop()
                        val samples = seg.samples
                        if (samples.size >= MIN_UTTERANCE_SAMPLES) {
                            utteranceChannel.trySend(samples)
                            emittedFinal = true
                        }
                    }
                    if (emittedFinal) {
                        liveLen = 0
                        samplesSinceLiveEmit = 0
                        latestLiveAudio.set(null)
                        workWakeup.trySend(Unit)
                    } else if (!speechDetected && liveLen > 0) {
                        liveLen = 0
                        samplesSinceLiveEmit = 0
                    }

                    if (powerManager.isInteractive && now - lastUiUpdateMs >= 100L) {
                        lastUiUpdateMs = now
                        _status.value = _status.value.copy(
                            isEcoIdle = !speechDetected,
                            isSpeechDetected = speechDetected,
                            audioLevel = (rms * 8f).coerceIn(0f, 1f)
                        )
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Audio capture loop error", e)
                _status.value = _status.value.copy(errorMessage = "Mic error: ${e.message}")
            } finally {
                runCatching { recorder.stop() }
                runCatching { recorder.release() }
                runCatching { vad.release() }
            }
        }
    }

    private fun drainCompletedVadSegments(vad: com.k2fsa.sherpa.onnx.Vad) {
        var any = false
        while (!vad.empty()) {
            val seg = vad.front()
            vad.pop()
            if (seg.samples.size >= MIN_UTTERANCE_SAMPLES) {
                utteranceChannel.trySend(seg.samples)
                any = true
            }
        }
        if (any) workWakeup.trySend(Unit)
    }

    /**
     * Real-time live preview while speaking: updates BOTH Speaker Mode live banner AND Continuous Notepad!
     */
    private fun processLivePreview(samples: FloatArray) {
        val settings = app.voiceProfileStore.state.value
        val partialText = app.speechEngine.transcribeLivePreview(
            samples = samples,
            languageMode = settings.languageMode,
            batteryMode = settings.batteryMode
        )
        if (partialText.isBlank()) return

        val (isMe, _) = if (settings.isEnrolled && samples.size >= LocalSpeechEngine.SAMPLE_RATE) {
            val emb = app.speechEngine.extractSpeakerEmbedding(samples)
            if (emb != null) app.voiceProfileStore.identifySpeaker(emb) else Pair(false, 0f)
        } else {
            Pair(false, 0f)
        }
        val speaker = if (settings.isEnrolled) (if (isMe) "Me" else "Other") else "Speaking"

        _livePreview.value = LivePreviewState(
            isSpeaking = true,
            liveText = partialText,
            speakerLabel = speaker,
            isMe = isMe
        )
        _notepadState.value = _notepadState.value.copy(livePartialText = partialText)
    }

    /**
     * Finalizes a completed sentence/utterance (after natural pause/stop) and updates
     * BOTH the Speaker Timeline (with speaker separation + audio clip) AND the Continuous Notepad!
     */
    private fun processCompletedUtterance(samples: FloatArray) {
        val settings = app.voiceProfileStore.state.value
        val durationSec = samples.size.toFloat() / LocalSpeechEngine.SAMPLE_RATE.toFloat()

        val turns = if (settings.separateTwoSpeakers && durationSec >= settings.batteryMode.minDiarizationSec) {
            app.speechEngine.diarizeUpToTwoSpeakers(samples)
        } else {
            listOf(
                DiarizedTurn(
                    samples = samples,
                    clusterId = 0,
                    durationMs = (samples.size * 1000L) / LocalSpeechEngine.SAMPLE_RATE
                )
            )
        }

        val distinctClusters = turns.map { it.clusterId }.distinct()
        val hasTwoSpeakers = distinctClusters.size >= 2

        val clusterIdentity = mutableMapOf<Int, Pair<Boolean, Float>>()
        if (settings.isEnrolled) {
            for (clusterId in distinctClusters) {
                val bestTurn = turns.filter { it.clusterId == clusterId }.maxByOrNull { it.samples.size }
                val emb = bestTurn?.let { app.speechEngine.extractSpeakerEmbedding(it.samples) }
                clusterIdentity[clusterId] = if (emb != null) {
                    app.voiceProfileStore.identifySpeaker(emb)
                } else {
                    Pair(false, 0f)
                }
            }
            if (hasTwoSpeakers) {
                val meClusters = clusterIdentity.filter { it.value.first }
                if (meClusters.size > 1) {
                    val bestMe = meClusters.maxByOrNull { it.value.second }?.key
                    for (cid in meClusters.keys) {
                        if (cid != bestMe) {
                            clusterIdentity[cid] = Pair(false, clusterIdentity[cid]!!.second)
                        }
                    }
                }
            }
        }

        val nonMeClusters = distinctClusters.filter { clusterIdentity[it]?.first != true }
        val nonMeLabels = mutableMapOf<Int, String>()
        if (nonMeClusters.size >= 2) {
            nonMeClusters.forEachIndexed { idx, cid -> nonMeLabels[cid] = "Other ${idx + 1}" }
        } else {
            nonMeClusters.forEach { cid -> nonMeLabels[cid] = "Other" }
        }

        val baseTimeMs = System.currentTimeMillis()
        var lastSnippet = ""
        val notepadAdditions = mutableListOf<String>()

        turns.forEachIndexed { index, turn ->
            val text = app.speechEngine.transcribe(
                samples = turn.samples,
                languageMode = settings.languageMode,
                batteryMode = settings.batteryMode
            )
            if (text.isBlank()) return@forEachIndexed

            val ts = baseTimeMs + index
            val wavPath = app.transcriptRepository.saveAudioClip(
                samples = turn.samples,
                sampleRate = LocalSpeechEngine.SAMPLE_RATE,
                timestampMs = ts
            )

            val (isMe, similarity) = clusterIdentity[turn.clusterId] ?: Pair(false, 0f)
            val speakerLabel = if (isMe) "Me" else (nonMeLabels[turn.clusterId] ?: "Other")

            app.transcriptRepository.addTranscript(
                text = text,
                isMe = isMe,
                speakerLabel = speakerLabel,
                similarity = similarity,
                durationMs = turn.durationMs,
                timestampMs = ts,
                audioPath = wavPath
            )
            notepadAdditions.add(text)
            lastSnippet = "[$speakerLabel] $text"
        }

        // Clear live in-progress preview now that the utterance is finalized
        _livePreview.value = LivePreviewState()

        if (notepadAdditions.isNotEmpty()) {
            val joined = notepadAdditions.joinToString(" ")
            val current = _notepadState.value.committedText
            val updated = if (current.isBlank()) joined else "$current $joined"
            _notepadState.value = NotepadState(
                committedText = updated,
                livePartialText = ""
            )
            runCatching { notepadFile.writeText(updated) }
        } else {
            _notepadState.value = _notepadState.value.copy(livePartialText = "")
        }

        if (lastSnippet.isNotBlank()) {
            _status.value = _status.value.copy(lastSnippet = lastSnippet)
            if (!paused) {
                updateNotification(lastSnippet)
            }
        }
    }

    private fun readBatteryStatus(): Pair<Int, Boolean> {
        val intent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return Pair(100, true)
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val pct = if (level >= 0) (level * 100) / scale else 100
        return Pair(pct, isCharging)
    }

    private fun createAudioRecord(bufferSize: Int): AudioRecord? {
        val sources = listOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC
        )
        for (source in sources) {
            try {
                val rec = AudioRecord(
                    source,
                    LocalSpeechEngine.SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize
                )
                if (rec.state == AudioRecord.STATE_INITIALIZED) return rec
                rec.release()
            } catch (e: SecurityException) {
                Log.e(TAG, "Missing RECORD_AUDIO permission", e)
                return null
            } catch (e: Exception) {
                Log.w(TAG, "AudioRecord source $source failed", e)
            }
        }
        return null
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AIPal::BackgroundListener").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let {
            if (it.isHeld) runCatching { it.release() }
        }
        wakeLock = null
    }

    private fun stopEverything() {
        captureJob?.cancel()
        workerJob?.cancel()
        releaseWakeLock()
        _livePreview.value = LivePreviewState()
        _notepadState.value = _notepadState.value.copy(livePartialText = "")
        _status.value = ServiceStatus(isRunning = false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        captureJob?.cancel()
        workerJob?.cancel()
        utteranceChannel.close()
        workWakeup.close()
        serviceScope.cancel()
        releaseWakeLock()
        _livePreview.value = LivePreviewState()
        _status.value = ServiceStatus(isRunning = false)
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "AI Pal Background Listener",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps offline speech transcription running in the background"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun startForegroundCompat(contentText: String) {
        val notification = buildNotification(contentText)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(contentText: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification(contentText))
    }

    private fun buildNotification(contentText: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this, 0, openIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val pauseIntent = Intent(this, TranscriptionService::class.java).apply {
            action = ACTION_TOGGLE_PAUSE
        }
        val pausePending = PendingIntent.getService(
            this, 1, pauseIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = Intent(this, TranscriptionService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this, 2, stopIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val pauseLabel = if (paused) "Resume" else "Pause"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(if (paused) "AI Pal (Paused)" else "AI Pal • Offline Nepali/EN")
            .setContentText(contentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(contentText))
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openPending)
            .addAction(0, pauseLabel, pausePending)
            .addAction(0, "Stop", stopPending)
            .build()
    }

    companion object {
        private const val TAG = "TranscriptionService"
        private const val CHANNEL_ID = "aipal_listening_channel"
        private const val NOTIFICATION_ID = 1001
        private const val WINDOW_SIZE = 512
        private const val PRE_ROLL_SAMPLES = (LocalSpeechEngine.SAMPLE_RATE * 0.35f).toInt()
        private const val MIN_UTTERANCE_SAMPLES = (LocalSpeechEngine.SAMPLE_RATE * 0.25f).toInt()
        private const val MIN_LIVE_SAMPLES = (LocalSpeechEngine.SAMPLE_RATE * 0.45f).toInt()
        private const val LIVE_EMIT_STEP_SAMPLES = (LocalSpeechEngine.SAMPLE_RATE * 0.55f).toInt()
        private const val LIVE_PREVIEW_MAX_SAMPLES = LocalSpeechEngine.SAMPLE_RATE * 10

        private const val ACTION_START = "com.aipal.transcriber.action.START"
        private const val ACTION_STOP = "com.aipal.transcriber.action.STOP"
        private const val ACTION_TOGGLE_PAUSE = "com.aipal.transcriber.action.TOGGLE_PAUSE"
        private const val ACTION_PAUSE = "com.aipal.transcriber.action.PAUSE"
        private const val ACTION_RESUME = "com.aipal.transcriber.action.RESUME"
        private const val ACTION_CLEAR_NOTEPAD = "com.aipal.transcriber.action.CLEAR_NOTEPAD"

        private val _status = MutableStateFlow(ServiceStatus())
        val status: StateFlow<ServiceStatus> = _status.asStateFlow()

        private val _livePreview = MutableStateFlow(LivePreviewState())
        val livePreview: StateFlow<LivePreviewState> = _livePreview.asStateFlow()

        private val _notepadState = MutableStateFlow(NotepadState())
        val notepadState: StateFlow<NotepadState> = _notepadState.asStateFlow()

        fun start(context: Context) {
            val intent = Intent(context, TranscriptionService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, TranscriptionService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }

        fun togglePause(context: Context) {
            val intent = Intent(context, TranscriptionService::class.java).apply {
                action = ACTION_TOGGLE_PAUSE
            }
            context.startService(intent)
        }

        fun clearNotepad(context: Context) {
            _notepadState.value = NotepadState()
            runCatching { File(context.filesDir, "continuous_notepad.txt").delete() }
            if (_status.value.isRunning) {
                val intent = Intent(context, TranscriptionService::class.java).apply {
                    action = ACTION_CLEAR_NOTEPAD
                }
                context.startService(intent)
            }
        }

        fun pauseForEnrollment(context: Context) {
            if (!_status.value.isRunning) return
            val intent = Intent(context, TranscriptionService::class.java).apply {
                action = ACTION_PAUSE
            }
            context.startService(intent)
        }

        fun resumeAfterEnrollment(context: Context) {
            if (!_status.value.isRunning) return
            val intent = Intent(context, TranscriptionService::class.java).apply {
                action = ACTION_RESUME
            }
            context.startService(intent)
        }
    }
}
