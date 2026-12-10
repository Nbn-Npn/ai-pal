package com.aipal.transcriber.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class TranscriptRepository(private val context: Context) {
    private val db = TranscriptDatabase(context)
    private val transcriptsDir = File(context.filesDir, "transcripts").apply { mkdirs() }
    private val clipsDir = File(context.filesDir, "clips").apply { mkdirs() }
    private val exportsDir = File(context.cacheDir, "exports").apply { mkdirs() }

    private val _entries = MutableStateFlow<List<TranscriptEntry>>(emptyList())
    val entries: StateFlow<List<TranscriptEntry>> = _entries.asStateFlow()

    private val dateFormatter = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    private val timeFormatter = SimpleDateFormat("HH:mm:ss", Locale.US)

    init {
        _entries.value = db.getAll()
    }

    /**
     * Saves 16 kHz mono float PCM samples as a playable 16-bit WAV file for testing/review.
     */
    fun saveAudioClip(samples: FloatArray, sampleRate: Int = 16000, timestampMs: Long = System.currentTimeMillis()): String? {
        if (samples.isEmpty()) return null
        return runCatching {
            val wavFile = File(clipsDir, "clip_${timestampMs}_${System.nanoTime() % 10000}.wav")
            val numSamples = samples.size
            val dataSize = numSamples * 2
            val totalSize = 36 + dataSize

            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray(Charsets.US_ASCII))
                putInt(totalSize)
                put("WAVE".toByteArray(Charsets.US_ASCII))
                put("fmt ".toByteArray(Charsets.US_ASCII))
                putInt(16) // PCM chunk size
                putShort(1) // PCM format
                putShort(1) // Mono
                putInt(sampleRate)
                putInt(sampleRate * 2) // Byte rate
                putShort(2) // Block align
                putShort(16) // Bits per sample
                put("data".toByteArray(Charsets.US_ASCII))
                putInt(dataSize)
            }.array()

            val pcmBytes = ByteArray(dataSize)
            var outIdx = 0
            for (i in 0 until numSamples) {
                val clamped = (samples[i] * 32767.0f).toInt().coerceIn(-32768, 32767)
                pcmBytes[outIdx++] = (clamped and 0xFF).toByte()
                pcmBytes[outIdx++] = ((clamped shr 8) and 0xFF).toByte()
            }

            FileOutputStream(wavFile).use { fos ->
                fos.write(header)
                fos.write(pcmBytes)
            }
            wavFile.absolutePath
        }.getOrNull()
    }

    @Synchronized
    fun addTranscript(
        text: String,
        isMe: Boolean,
        speakerLabel: String,
        similarity: Float,
        durationMs: Long,
        timestampMs: Long = System.currentTimeMillis(),
        audioPath: String? = null
    ): TranscriptEntry {
        val date = Date(timestampMs)
        val dateKey = synchronized(dateFormatter) { dateFormatter.format(date) }
        val timeStr = synchronized(timeFormatter) { timeFormatter.format(date) }

        val saved = db.insert(
            TranscriptEntry(
                timestampMs = timestampMs,
                dateKey = dateKey,
                speakerLabel = speakerLabel,
                isMe = isMe,
                similarity = similarity,
                text = text.trim(),
                durationMs = durationMs,
                audioPath = audioPath
            )
        )

        val logFile = File(transcriptsDir, "$dateKey.txt")
        logFile.appendText("[$timeStr] [$speakerLabel] ${saved.text}\n")

        _entries.value = listOf(saved) + _entries.value
        return saved
    }

    suspend fun deleteEntry(id: Long) = withContext(Dispatchers.IO) {
        val existing = _entries.value.firstOrNull { it.id == id }
        existing?.audioPath?.let { path -> runCatching { File(path).delete() } }
        db.deleteById(id)
        _entries.value = _entries.value.filterNot { it.id == id }
    }

    suspend fun toggleSpeaker(entry: TranscriptEntry) = withContext(Dispatchers.IO) {
        val newIsMe = !entry.isMe
        val newLabel = if (newIsMe) "Me" else "Other"
        db.updateSpeaker(entry.id, newIsMe, newLabel)
        _entries.value = _entries.value.map {
            if (it.id == entry.id) it.copy(isMe = newIsMe, speakerLabel = newLabel) else it
        }
    }

    suspend fun clearAll() = withContext(Dispatchers.IO) {
        db.deleteAll()
        transcriptsDir.listFiles()?.forEach { it.delete() }
        clipsDir.listFiles()?.forEach { it.delete() }
        _entries.value = emptyList()
    }

    fun exportToTextFile(entriesToExport: List<TranscriptEntry>, fileNamePrefix: String = "aipal-transcript"): File {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val outFile = File(exportsDir, "${fileNamePrefix}-$stamp.txt")
        val sb = StringBuilder()
        sb.appendLine("# AI Pal — Offline Transcript Log")
        sb.appendLine("# Exported: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())}")
        sb.appendLine("# Total entries: ${entriesToExport.size}")
        sb.appendLine()

        var currentDate = ""
        entriesToExport.sortedBy { it.timestampMs }.forEach { entry ->
            if (entry.dateKey != currentDate) {
                if (currentDate.isNotEmpty()) sb.appendLine()
                sb.appendLine("=== ${entry.dateKey} ===")
                currentDate = entry.dateKey
            }
            val t = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(entry.timestampMs))
            sb.appendLine("[$t] [${entry.speakerLabel}] ${entry.text}")
        }
        outFile.writeText(sb.toString())
        return outFile
    }
}
