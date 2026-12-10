package com.aipal.transcriber

import android.app.Application
import com.aipal.transcriber.data.TranscriptRepository
import com.aipal.transcriber.data.VoiceProfileStore
import com.aipal.transcriber.engine.LocalSpeechEngine

class AiPalApplication : Application() {
    lateinit var transcriptRepository: TranscriptRepository
        private set
    lateinit var voiceProfileStore: VoiceProfileStore
        private set
    lateinit var speechEngine: LocalSpeechEngine
        private set

    override fun onCreate() {
        super.onCreate()
        transcriptRepository = TranscriptRepository(this)
        voiceProfileStore = VoiceProfileStore(this)
        speechEngine = LocalSpeechEngine(this)
    }
}
