package com.aipal.transcriber.engine

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import com.aipal.transcriber.data.BatteryMode
import com.aipal.transcriber.data.LanguageMode
import com.k2fsa.sherpa.onnx.FastClusteringConfig
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarization
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarizationConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationPyannoteModelConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.sqrt

data class DiarizedTurn(
    val samples: FloatArray,
    val clusterId: Int,
    val durationMs: Long
)

class LocalSpeechEngine(private val context: Context) {

    @Volatile
    private var recognizer: OfflineRecognizer? = null

    @Volatile
    private var speakerExtractor: SpeakerEmbeddingExtractor? = null

    @Volatile
    private var diarizer: OfflineSpeakerDiarization? = null

    private val initLock = Any()

    fun ensureInitialized(threads: Int = 2) {
        if (recognizer != null && speakerExtractor != null) return
        synchronized(initLock) {
            val safeThreads = threads.coerceIn(1, 4)

            if (recognizer == null) {
                Log.i(TAG, "Initializing IndicConformer Nepali-English Codemix RNN-T (int8)...")
                val transducerConfig = OfflineTransducerModelConfig(
                    encoder = "models/transducer/encoder.int8.onnx",
                    decoder = "models/transducer/decoder.int8.onnx",
                    joiner = "models/transducer/joiner.int8.onnx"
                )
                val modelConfig = OfflineModelConfig(
                    transducer = transducerConfig,
                    tokens = "models/transducer/tokens.txt",
                    modelType = "nemo_transducer",
                    numThreads = safeThreads,
                    debug = false,
                    provider = "cpu"
                )
                val recognizerConfig = OfflineRecognizerConfig(
                    featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                    modelConfig = modelConfig,
                    decodingMethod = "greedy_search"
                )
                recognizer = OfflineRecognizer(
                    assetManager = context.assets,
                    config = recognizerConfig
                )
                Log.i(TAG, "IndicConformer Nepali-English RNN-T recognizer ready.")
            }

            if (speakerExtractor == null) {
                Log.i(TAG, "Initializing local CAM++ speaker embedding extractor...")
                val spkConfig = SpeakerEmbeddingExtractorConfig(
                    model = "models/speaker_campplus.onnx",
                    numThreads = 1,
                    debug = false,
                    provider = "cpu"
                )
                speakerExtractor = SpeakerEmbeddingExtractor(
                    assetManager = context.assets,
                    config = spkConfig
                )
                Log.i(TAG, "Speaker extractor ready (dim=${speakerExtractor?.dim()}).")
            }
        }
    }

    private fun ensureDiarizerInitialized(): OfflineSpeakerDiarization? {
        diarizer?.let { return it }
        return synchronized(initLock) {
            diarizer?.let { return@synchronized it }
            Log.i(TAG, "Lazy-initializing Pyannote 3.0 + CAM++ speaker diarizer (max 2 speakers)...")
            val segConfig = OfflineSpeakerSegmentationModelConfig(
                pyannote = OfflineSpeakerSegmentationPyannoteModelConfig(
                    model = "models/pyannote_seg.onnx"
                ),
                numThreads = 1,
                debug = false,
                provider = "cpu"
            )
            val embConfig = SpeakerEmbeddingExtractorConfig(
                model = "models/speaker_campplus.onnx",
                numThreads = 1,
                debug = false,
                provider = "cpu"
            )
            val clusterConfig = FastClusteringConfig(
                numClusters = -1,
                threshold = 0.55f
            )
            val diarConfig = OfflineSpeakerDiarizationConfig(
                segmentation = segConfig,
                embedding = embConfig,
                clustering = clusterConfig,
                minDurationOn = 0.30f,
                minDurationOff = 0.45f
            )
            OfflineSpeakerDiarization(
                assetManager = context.assets,
                config = diarConfig
            ).also {
                diarizer = it
                Log.i(TAG, "Speaker diarizer ready.")
            }
        }
    }

    /**
     * Tuned Silero Neural VAD:
     * - Ignores random non-speech noises (knocks, coughs, claps, fan hum)
     * - Catches soft speech starts and short replies (minSpeechDuration = 0.25s)
     * - Waits for natural sentence completion / pause (minSilenceDuration = 0.85s)
     * - Never cuts prematurely on a fixed 6s timer (maxSpeechDuration = 28.0s)
     */
    fun createVad(): Vad {
        val vadConfig = VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(
                model = "models/silero_vad.onnx",
                threshold = 0.40f,
                minSilenceDuration = 0.85f,
                minSpeechDuration = 0.25f,
                windowSize = 512,
                maxSpeechDuration = 28.0f
            ),
            sampleRate = SAMPLE_RATE,
            numThreads = 1,
            provider = "cpu",
            debug = false
        )
        return Vad(assetManager = context.assets, config = vadConfig)
    }

    @Synchronized
    fun transcribeLivePreview(
        samples: FloatArray,
        languageMode: LanguageMode,
        batteryMode: BatteryMode
    ): String {
        return decodeInternal(samples, languageMode)
    }

    @Synchronized
    fun transcribe(
        samples: FloatArray,
        languageMode: LanguageMode,
        batteryMode: BatteryMode
    ): String {
        return decodeInternal(samples, languageMode)
    }

    private fun decodeInternal(samples: FloatArray, languageMode: LanguageMode): String {
        val rec = recognizer ?: return ""
        val stream = rec.createStream()
        val raw = try {
            stream.acceptWaveform(samples, SAMPLE_RATE)
            rec.decode(stream)
            rec.getResult(stream).text.trim()
        } finally {
            stream.release()
        }

        if (raw.isBlank()) return ""
        return when (languageMode) {
            LanguageMode.ENGLISH_ONLY -> cleanEnglishOnly(raw)
            LanguageMode.NEPALI_PRIMARY,
            LanguageMode.NEPALI_ENGLISH_AUTO -> cleanNepaliAndEnglish(raw)
        }
    }

    /**
     * Separates mixed speech into up to 2 speaker turns using Pyannote 3.0 + CAM++.
     */
    @Synchronized
    fun diarizeUpToTwoSpeakers(samples: FloatArray): List<DiarizedTurn> {
        val totalDurationMs = (samples.size * 1000L) / SAMPLE_RATE
        val d = ensureDiarizerInitialized() ?: return listOf(DiarizedTurn(samples, 0, totalDurationMs))

        val rawSegments = runCatching { d.process(samples) }.getOrNull()
        if (rawSegments.isNullOrEmpty()) {
            return listOf(DiarizedTurn(samples, 0, totalDurationMs))
        }

        val durationBySpeaker = mutableMapOf<Int, Float>()
        for (seg in rawSegments) {
            val dur = (seg.end - seg.start).coerceAtLeast(0f)
            durationBySpeaker[seg.speaker] = (durationBySpeaker[seg.speaker] ?: 0f) + dur
        }
        val topTwoSpeakers = durationBySpeaker.entries
            .sortedByDescending { it.value }
            .take(2)
            .map { it.key }
            .toSet()

        val filtered = rawSegments
            .filter { it.speaker in topTwoSpeakers }
            .sortedBy { it.start }

        if (filtered.isEmpty()) {
            return listOf(DiarizedTurn(samples, 0, totalDurationMs))
        }

        if (filtered.map { it.speaker }.distinct().size == 1) {
            return listOf(DiarizedTurn(samples, filtered.first().speaker, totalDurationMs))
        }

        data class Span(var start: Float, var end: Float, val speaker: Int)
        val merged = mutableListOf<Span>()
        for (seg in filtered) {
            val last = merged.lastOrNull()
            if (last != null && last.speaker == seg.speaker && (seg.start - last.end) <= 0.65f) {
                last.end = maxOf(last.end, seg.end)
            } else {
                merged.add(Span(seg.start, seg.end, seg.speaker))
            }
        }

        val turns = mutableListOf<DiarizedTurn>()
        for (span in merged) {
            val startIdx = ((span.start - 0.12f) * SAMPLE_RATE).toInt().coerceIn(0, samples.size)
            val endIdx = ((span.end + 0.12f) * SAMPLE_RATE).toInt().coerceIn(startIdx, samples.size)
            val len = endIdx - startIdx
            if (len < MIN_TURN_SAMPLES) continue
            turns.add(
                DiarizedTurn(
                    samples = samples.copyOfRange(startIdx, endIdx),
                    clusterId = span.speaker,
                    durationMs = (len * 1000L) / SAMPLE_RATE
                )
            )
        }

        return if (turns.isEmpty()) {
            listOf(DiarizedTurn(samples, 0, totalDurationMs))
        } else {
            turns
        }
    }

    @Synchronized
    fun extractSpeakerEmbedding(samples: FloatArray): FloatArray? {
        val ext = speakerExtractor ?: return null
        val stream = ext.createStream()
        return try {
            stream.acceptWaveform(samples, SAMPLE_RATE)
            stream.inputFinished()
            if (ext.isReady(stream)) {
                ext.compute(stream)
            } else {
                null
            }
        } finally {
            stream.release()
        }
    }

    @SuppressLint("MissingPermission")
    suspend fun recordEnrollmentEmbedding(
        durationSeconds: Int = 5,
        onProgress: (Float) -> Unit,
        onLevel: (Float) -> Unit
    ): Result<FloatArray> = withContext(Dispatchers.IO) {
        runCatching {
            ensureInitialized()

            val totalSamples = SAMPLE_RATE * durationSeconds
            val collected = FloatArray(totalSamples)
            val chunkSize = 512
            val shortBuf = ShortArray(chunkSize)

            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(chunkSize * 4)

            val recorder = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2
            )

            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                recorder.release()
                error("Could not open microphone for enrollment.")
            }

            var offset = 0
            var activeFrames = 0
            try {
                recorder.startRecording()
                while (offset < totalSamples) {
                    val toRead = minOf(chunkSize, totalSamples - offset)
                    val read = recorder.read(shortBuf, 0, toRead)
                    if (read <= 0) continue

                    var sumSq = 0.0
                    for (i in 0 until read) {
                        val f = shortBuf[i] / 32768.0f
                        collected[offset + i] = f
                        sumSq += (f * f).toDouble()
                    }
                    offset += read

                    val rms = sqrt(sumSq / read).toFloat()
                    if (rms > 0.01f) activeFrames++
                    onLevel((rms * 8f).coerceIn(0f, 1f))
                    onProgress(offset.toFloat() / totalSamples.toFloat())
                }
            } finally {
                runCatching { recorder.stop() }
                runCatching { recorder.release() }
            }

            if (activeFrames < 5) {
                error("Voice was too quiet. Please speak clearly near the phone.")
            }

            extractSpeakerEmbedding(collected)
                ?: error("Could not extract voiceprint from recording. Please try again.")
        }
    }

    private fun cleanNepaliAndEnglish(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            val code = ch.code
            val isDevanagari = code in 0x0900..0x097F
            val isEnglish = (ch in 'A'..'Z') || (ch in 'a'..'z')
            val isPunctOrDigit = (ch in '0'..'9') || ch.isWhitespace() || ch in ".,?!'\"-:;()/%+&।"
            if (isDevanagari || isEnglish || isPunctOrDigit) {
                sb.append(ch)
            }
        }
        val cleaned = sb.toString().replace(Regex("\\s+"), " ").trim()
        // Ignore single stray ASCII consonant noise bursts like "p" or "t"
        if (cleaned.length == 1 && cleaned[0] in 'a'..'z' && cleaned[0] != 'i' && cleaned[0] != 'a') {
            return ""
        }
        return cleaned
    }

    private fun cleanEnglishOnly(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            val isEnglish = (ch in 'A'..'Z') || (ch in 'a'..'z')
            val isPunctOrDigit = (ch in '0'..'9') || ch.isWhitespace() || ch in ".,?!'\"-:;()/%+&"
            if (isEnglish || isPunctOrDigit) sb.append(ch)
        }
        val cleaned = sb.toString().replace(Regex("\\s+"), " ").trim()
        if (cleaned.length == 1 && cleaned[0] != 'i' && cleaned[0] != 'a' && cleaned[0] != 'I') {
            return ""
        }
        return cleaned
    }

    companion object {
        private const val TAG = "LocalSpeechEngine"
        const val SAMPLE_RATE = 16000
        private const val MIN_TURN_SAMPLES = 4800
    }
}
