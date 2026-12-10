package com.aipal.transcriber.ui.main

import android.app.Application
import android.content.Intent
import android.media.MediaPlayer
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.aipal.transcriber.AiPalApplication
import com.aipal.transcriber.data.BatteryMode
import com.aipal.transcriber.data.LanguageMode
import com.aipal.transcriber.data.SpeakerFilter
import com.aipal.transcriber.data.TranscriptEntry
import com.aipal.transcriber.data.VoiceProfileState
import com.aipal.transcriber.service.LivePreviewState
import com.aipal.transcriber.service.NotepadState
import com.aipal.transcriber.service.ServiceStatus
import com.aipal.transcriber.service.TranscriptionService
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

data class EnrollmentUiState(
    val isRecording: Boolean = false,
    val progress: Float = 0f,
    val audioLevel: Float = 0f,
    val message: String? = null,
    val isError: Boolean = false
)

class MainScreenViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as AiPalApplication
    private val repository = app.transcriptRepository
    private val profileStore = app.voiceProfileStore
    private val speechEngine = app.speechEngine

    val serviceStatus: StateFlow<ServiceStatus> = TranscriptionService.status
    val livePreview: StateFlow<LivePreviewState> = TranscriptionService.livePreview
    val notepadState: StateFlow<NotepadState> = TranscriptionService.notepadState
    val voiceProfile: StateFlow<VoiceProfileState> = profileStore.state
    val allEntries: StateFlow<List<TranscriptEntry>> = repository.entries

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _speakerFilter = MutableStateFlow(SpeakerFilter.ALL)
    val speakerFilter: StateFlow<SpeakerFilter> = _speakerFilter.asStateFlow()

    private val _enrollmentState = MutableStateFlow(EnrollmentUiState())
    val enrollmentState: StateFlow<EnrollmentUiState> = _enrollmentState.asStateFlow()

    private val _playingEntryId = MutableStateFlow<Long?>(null)
    val playingEntryId: StateFlow<Long?> = _playingEntryId.asStateFlow()

    private var mediaPlayer: MediaPlayer? = null

    val filteredEntries: StateFlow<List<TranscriptEntry>> = combine(
        repository.entries,
        _searchQuery,
        _speakerFilter
    ) { entries, query, filter ->
        val q = query.trim().lowercase()
        entries.filter { entry ->
            val matchesSpeaker = when (filter) {
                SpeakerFilter.ALL -> true
                SpeakerFilter.ME -> entry.isMe
                SpeakerFilter.OTHER -> !entry.isMe
            }
            val matchesQuery = q.isEmpty() ||
                entry.text.lowercase().contains(q) ||
                entry.speakerLabel.lowercase().contains(q) ||
                entry.dateKey.contains(q)
            matchesSpeaker && matchesQuery
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun setSpeakerFilter(filter: SpeakerFilter) {
        _speakerFilter.value = filter
    }

    fun startListening() {
        TranscriptionService.start(app)
    }

    fun stopListening() {
        TranscriptionService.stop(app)
    }

    fun togglePause() {
        TranscriptionService.togglePause(app)
    }

    fun togglePlayClip(entry: TranscriptEntry) {
        if (_playingEntryId.value == entry.id) {
            stopPlayback()
            return
        }
        playFile(entry.id, entry.audioPath)
    }

    private fun playFile(id: Long, path: String?) {
        stopPlayback()
        if (path == null) return
        val file = File(path)
        if (!file.exists()) return

        runCatching {
            val mp = MediaPlayer().apply {
                setDataSource(path)
                setOnCompletionListener {
                    stopPlayback()
                }
                setOnErrorListener { _, _, _ ->
                    stopPlayback()
                    true
                }
                prepare()
                start()
            }
            mediaPlayer = mp
            _playingEntryId.value = id
        }.onFailure {
            stopPlayback()
        }
    }

    fun clearNotepad() {
        TranscriptionService.clearNotepad(app)
    }

    fun stopPlayback() {
        mediaPlayer?.let { mp ->
            runCatching {
                if (mp.isPlaying) mp.stop()
            }
            runCatching { mp.release() }
        }
        mediaPlayer = null
        _playingEntryId.value = null
    }

    fun deleteEntry(id: Long) {
        if (_playingEntryId.value == id) stopPlayback()
        viewModelScope.launch {
            repository.deleteEntry(id)
        }
    }

    fun toggleSpeaker(entry: TranscriptEntry) {
        viewModelScope.launch {
            repository.toggleSpeaker(entry)
        }
    }

    fun clearAllTranscripts() {
        stopPlayback()
        viewModelScope.launch {
            repository.clearAll()
        }
    }

    fun setSpeakerThreshold(threshold: Float) {
        profileStore.setThreshold(threshold)
    }

    fun setAutoStartOnBoot(enabled: Boolean) {
        profileStore.setAutoStartOnBoot(enabled)
    }

    fun setLanguageMode(mode: LanguageMode) {
        profileStore.setLanguageMode(mode)
    }

    fun setBatteryMode(mode: BatteryMode) {
        profileStore.setBatteryMode(mode)
    }

    fun setSeparateTwoSpeakers(enabled: Boolean) {
        profileStore.setSeparateTwoSpeakers(enabled)
    }

    fun setContinuousTestMode(enabled: Boolean) {
        profileStore.setContinuousTestMode(enabled)
    }

    fun clearVoiceProfile() {
        profileStore.clearVoiceProfile()
        _enrollmentState.value = EnrollmentUiState(message = "Voice profile cleared.")
    }

    fun startVoiceEnrollment() {
        if (_enrollmentState.value.isRecording) return
        viewModelScope.launch {
            val wasRunning = serviceStatus.value.isRunning && !serviceStatus.value.isPaused
            if (wasRunning) {
                TranscriptionService.pauseForEnrollment(app)
                delay(250)
            }

            _enrollmentState.value = EnrollmentUiState(
                isRecording = true,
                progress = 0f,
                audioLevel = 0f,
                message = "Speak naturally in Nepali/English for 5 seconds..."
            )

            val result = speechEngine.recordEnrollmentEmbedding(
                durationSeconds = 5,
                onProgress = { p ->
                    _enrollmentState.value = _enrollmentState.value.copy(progress = p)
                },
                onLevel = { lvl ->
                    _enrollmentState.value = _enrollmentState.value.copy(audioLevel = lvl)
                }
            )

            result.fold(
                onSuccess = { embedding ->
                    profileStore.addMyVoiceEmbedding(embedding)
                    val count = profileStore.state.value.sampleCount
                    _enrollmentState.value = EnrollmentUiState(
                        isRecording = false,
                        progress = 1f,
                        message = "Voice sample #$count saved! Me vs. Others separation is active.",
                        isError = false
                    )
                },
                onFailure = { err ->
                    _enrollmentState.value = EnrollmentUiState(
                        isRecording = false,
                        progress = 0f,
                        message = err.message ?: "Enrollment failed.",
                        isError = true
                    )
                }
            )

            if (wasRunning) {
                delay(150)
                TranscriptionService.resumeAfterEnrollment(app)
            }
        }
    }

    fun buildExportShareIntent(): Intent? {
        val list = filteredEntries.value
        if (list.isEmpty()) return null
        val file = repository.exportToTextFile(list)
        val uri = FileProvider.getUriForFile(
            app,
            "${app.packageName}.fileprovider",
            file
        )
        return Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "AI Pal Transcripts")
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    override fun onCleared() {
        stopPlayback()
        super.onCleared()
    }

    companion object {
        const val NOTEPAD_CLIP_ID = -999L
    }
}
