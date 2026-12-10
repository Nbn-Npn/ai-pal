package com.aipal.transcriber.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.sqrt

enum class LanguageMode(val label: String, val subtitle: String) {
    NEPALI_PRIMARY(
        label = "Nepali + English",
        subtitle = "Best for Nepali speech with mixed English words & Nepali accent"
    ),
    NEPALI_ENGLISH_AUTO(
        label = "Auto (Nepali / English)",
        subtitle = "Auto-switches between Nepali & English sentences (blocks other languages)"
    ),
    ENGLISH_ONLY(
        label = "English Only",
        subtitle = "Forces English transcription"
    )
}

enum class BatteryMode(
    val label: String,
    val subtitle: String,
    val energyGateRms: Float,
    val inferenceThreads: Int,
    val minDiarizationSec: Float,
    val lowBatteryPausePct: Int
) {
    BALANCED(
        label = "Balanced (Recommended)",
        subtitle = "Energy-gated VAD, 2 CPU threads, pauses below 15% battery",
        energyGateRms = 0.008f,
        inferenceThreads = 2,
        minDiarizationSec = 1.8f,
        lowBatteryPausePct = 15
    ),
    ULTRA_SAVER(
        label = "Ultra Battery Saver",
        subtitle = "Strict silence sleep, 1 CPU thread, pauses below 20% battery",
        energyGateRms = 0.015f,
        inferenceThreads = 1,
        minDiarizationSec = 2.6f,
        lowBatteryPausePct = 20
    ),
    HIGH_ACCURACY(
        label = "Max Sensitivity",
        subtitle = "Captures quiet speech, 2 CPU threads, never auto-pauses",
        energyGateRms = 0.003f,
        inferenceThreads = 2,
        minDiarizationSec = 1.4f,
        lowBatteryPausePct = 0
    )
}

data class VoiceProfileState(
    val sampleCount: Int = 0,
    val threshold: Float = 0.48f,
    val autoStartOnBoot: Boolean = true,
    val languageMode: LanguageMode = LanguageMode.NEPALI_PRIMARY,
    val batteryMode: BatteryMode = BatteryMode.BALANCED,
    val separateTwoSpeakers: Boolean = true,
    val continuousTestMode: Boolean = false
) {
    val isEnrolled: Boolean get() = sampleCount > 0
}

class VoiceProfileStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private var embeddings: MutableList<FloatArray> = loadEmbeddings().toMutableList()

    private val _state = MutableStateFlow(
        VoiceProfileState(
            sampleCount = embeddings.size,
            threshold = prefs.getFloat(KEY_THRESHOLD, DEFAULT_THRESHOLD),
            autoStartOnBoot = prefs.getBoolean(KEY_AUTO_BOOT, true),
            languageMode = runCatching {
                LanguageMode.valueOf(prefs.getString(KEY_LANGUAGE_MODE, LanguageMode.NEPALI_PRIMARY.name)!!)
            }.getOrDefault(LanguageMode.NEPALI_PRIMARY),
            batteryMode = runCatching {
                BatteryMode.valueOf(prefs.getString(KEY_BATTERY_MODE, BatteryMode.BALANCED.name)!!)
            }.getOrDefault(BatteryMode.BALANCED),
            separateTwoSpeakers = prefs.getBoolean(KEY_SEPARATE_TWO_SPEAKERS, true),
            continuousTestMode = prefs.getBoolean(KEY_CONTINUOUS_TEST_MODE, false)
        )
    )
    val state: StateFlow<VoiceProfileState> = _state.asStateFlow()

    @Synchronized
    fun addMyVoiceEmbedding(embedding: FloatArray) {
        val normalized = l2Normalize(embedding)
        embeddings.add(normalized)
        // Keep up to 6 most recent voice samples for robust matching across accents/volumes
        if (embeddings.size > 6) {
            embeddings = embeddings.takeLast(6).toMutableList()
        }
        saveEmbeddings()
        _state.value = _state.value.copy(sampleCount = embeddings.size)
    }

    @Synchronized
    fun clearVoiceProfile() {
        embeddings.clear()
        prefs.edit().remove(KEY_EMBEDDINGS).apply()
        _state.value = _state.value.copy(sampleCount = 0)
    }

    fun setThreshold(value: Float) {
        val clamped = value.coerceIn(0.25f, 0.80f)
        prefs.edit().putFloat(KEY_THRESHOLD, clamped).apply()
        _state.value = _state.value.copy(threshold = clamped)
    }

    fun setAutoStartOnBoot(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_BOOT, enabled).apply()
        _state.value = _state.value.copy(autoStartOnBoot = enabled)
    }

    fun setLanguageMode(mode: LanguageMode) {
        prefs.edit().putString(KEY_LANGUAGE_MODE, mode.name).apply()
        _state.value = _state.value.copy(languageMode = mode)
    }

    fun setBatteryMode(mode: BatteryMode) {
        prefs.edit().putString(KEY_BATTERY_MODE, mode.name).apply()
        _state.value = _state.value.copy(batteryMode = mode)
    }

    fun setSeparateTwoSpeakers(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SEPARATE_TWO_SPEAKERS, enabled).apply()
        _state.value = _state.value.copy(separateTwoSpeakers = enabled)
    }

    fun setContinuousTestMode(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_CONTINUOUS_TEST_MODE, enabled).apply()
        _state.value = _state.value.copy(continuousTestMode = enabled)
    }

    fun isServiceDesiredRunning(): Boolean = prefs.getBoolean(KEY_SERVICE_DESIRED, false)

    fun setServiceDesiredRunning(running: Boolean) {
        prefs.edit().putBoolean(KEY_SERVICE_DESIRED, running).apply()
    }

    /**
     * Computes the best cosine similarity between [candidate] and the user's enrolled voice samples.
     * Returns Pair(isMe, similarityScore). If not enrolled, returns Pair(false, 0f).
     */
    @Synchronized
    fun identifySpeaker(candidate: FloatArray): Pair<Boolean, Float> {
        if (embeddings.isEmpty()) return Pair(false, 0f)
        val normCandidate = l2Normalize(candidate)

        var maxSim = -1f
        val dim = normCandidate.size
        val centroid = FloatArray(dim)
        var validCount = 0

        for (emb in embeddings) {
            if (emb.size != dim) continue
            validCount++
            var dot = 0f
            for (i in 0 until dim) {
                dot += emb[i] * normCandidate[i]
                centroid[i] += emb[i]
            }
            if (dot > maxSim) maxSim = dot
        }

        if (validCount == 0) return Pair(false, 0f)

        val normCentroid = l2Normalize(centroid)
        var centroidSim = 0f
        for (i in 0 until dim) {
            centroidSim += normCentroid[i] * normCandidate[i]
        }

        val score = maxOf(centroidSim, maxSim * 0.95f).coerceIn(0f, 1f)
        val threshold = _state.value.threshold
        return Pair(score >= threshold, score)
    }

    private fun l2Normalize(vec: FloatArray): FloatArray {
        var sumSq = 0.0
        for (v in vec) sumSq += (v * v).toDouble()
        val norm = sqrt(sumSq).toFloat()
        if (norm < 1e-8f) return vec.copyOf()
        return FloatArray(vec.size) { vec[it] / norm }
    }

    private fun saveEmbeddings() {
        val serialized = embeddings.joinToString(";") { vec ->
            vec.joinToString(",") { it.toString() }
        }
        prefs.edit().putString(KEY_EMBEDDINGS, serialized).apply()
    }

    private fun loadEmbeddings(): List<FloatArray> {
        val raw = prefs.getString(KEY_EMBEDDINGS, null) ?: return emptyList()
        if (raw.isBlank()) return emptyList()
        return raw.split(";").mapNotNull { row ->
            val parts = row.split(",").mapNotNull { it.toFloatOrNull() }
            if (parts.isNotEmpty()) parts.toFloatArray() else null
        }
    }

    companion object {
        private const val PREFS_NAME = "aipal_voice_profile"
        private const val KEY_EMBEDDINGS = "my_voice_embeddings_v1"
        private const val KEY_THRESHOLD = "speaker_threshold"
        private const val KEY_AUTO_BOOT = "auto_start_on_boot"
        private const val KEY_SERVICE_DESIRED = "service_desired_running"
        private const val KEY_LANGUAGE_MODE = "language_mode"
        private const val KEY_BATTERY_MODE = "battery_mode"
        private const val KEY_SEPARATE_TWO_SPEAKERS = "separate_two_speakers"
        private const val KEY_CONTINUOUS_TEST_MODE = "continuous_test_mode"
        private const val DEFAULT_THRESHOLD = 0.48f
    }
}
