package com.aipal.transcriber.data

enum class SpeakerFilter {
    ALL,
    ME,
    OTHER
}

data class TranscriptEntry(
    val id: Long = 0L,
    val timestampMs: Long,
    val dateKey: String,
    val speakerLabel: String,
    val isMe: Boolean,
    val similarity: Float,
    val text: String,
    val durationMs: Long,
    val audioPath: String? = null
)
