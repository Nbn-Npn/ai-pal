package com.aipal.transcriber.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.aipal.transcriber.AiPalApplication

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val app = context.applicationContext as? AiPalApplication ?: return
        val store = app.voiceProfileStore
        if (store.state.value.autoStartOnBoot && store.isServiceDesiredRunning()) {
            // Note: On Android 15+, starting a microphone FGS from BOOT_COMPLETED may be
            // restricted unless battery optimization is exempted; catch gracefully.
            runCatching {
                TranscriptionService.start(context)
            }
        }
    }
}
