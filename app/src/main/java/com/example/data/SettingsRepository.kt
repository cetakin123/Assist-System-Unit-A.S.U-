package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.core.AudioAndSleepEffectiveState
import com.example.core.BrainMode
import com.example.core.ButtonPressType
import com.example.core.ExecutionSafetyMode
import com.example.core.FloatingOrbMenuLayout
import com.example.core.OrbCharacter
import com.example.core.RemappedButtonConfig
import com.example.core.SystemRingerProfile
import com.example.core.VoicePreset
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

private val Context.andeeDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "andee_prefs",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
)

data class AndeeSettings(
    val character: OrbCharacter = OrbCharacter.CLASSIC_CYAN,
    val autoSpeakReplies: Boolean = true,
    val voiceLocaleTag: String = "id-ID",
    val speechRate: Float = 1.05f,
    val speechPitch: Float = 1.0f,
    val voicePreset: VoicePreset = VoicePreset.STANDARD,
    val customTtsVoiceName: String = "",
    val geminiLiveVoiceName: String = "Aoede",
    val brainMode: BrainMode = BrainMode.GEMINI_CLOUD,
    val geminiModelName: String = "gemini-3.8-flash",
    val customEndpointUrl: String = "https://api.openai.com/v1/chat/completions",
    val customModelName: String = "gpt-4o-mini",
    val customApiKey: String = "",
    val heartbeatEnabled: Boolean = false,
    val stripPrivateToolsForCustomEndpoint: Boolean = true,
    val orbScale: Float = 1.0f,
    val autoSummarizeNotifications: Boolean = true,
    val autoSpeakNotificationSummaries: Boolean = true,
    val agentCallName: String = "A.S.U",
    val userCallName: String = "Bos",
    val languageStyle: String = "Santai & Ramah",
    val behaviorPersonality: String = "Cekatan, proaktif, loyal, dan selalu memastikan kenyamananmu.",
    val volumeShortcutEnabled: Boolean = true,
    val screenControlOverlayEnabled: Boolean = true,
    val preferBluetoothMic: Boolean = true,
    val continuousFollowUpConfirmEnabled: Boolean = true,
    val followUpMicTimeoutSeconds: Int = 12,
    val githubRepoOrUser: String = "",
    val githubAccessToken: String = "",
    val headsetModeEnabled: Boolean = false,
    val headsetActiveSensingEnabled: Boolean = true,
    val autoLearnToNotebook: Boolean = true,
    val sleepModeEnabled: Boolean = false,
    val silentModeEnabled: Boolean = false,
    val followSystemSilentProfile: Boolean = false,
    val executionSafetyMode: ExecutionSafetyMode = ExecutionSafetyMode.ASK_MODE,
    val visionPerceptionEnabled: Boolean = true,
    val autoLearnSkills: Boolean = true,
    val floatingOrbMenuLayout: FloatingOrbMenuLayout = FloatingOrbMenuLayout.RADIAL,
    val autoShowOrbWhenAppHidden: Boolean = true,
    val remappedButton: RemappedButtonConfig = RemappedButtonConfig(),
    val referencePostalCode: String = "",
    val referenceCountryCode: String = "ID",
    val referenceLocationSummary: String = "",
    val referenceTimeZoneId: String = "",
    val referenceLatitude: Double? = null,
    val referenceLongitude: Double? = null,
    val referenceLocationSource: String = "",
    val referenceLocationUpdatedAtMs: Long = 0L,
    val firstSetupCompleted: Boolean = false,
    val bankingSafeModeEnabled: Boolean = true,
    val gpsAutoLocationEnabled: Boolean = true,
    val customSensitivePackages: String = ""
)

class SettingsRepository(private val context: Context) {
    private object Keys {
        val CHARACTER = stringPreferencesKey("orb_character")
        val AUTO_SPEAK = booleanPreferencesKey("auto_speak_replies")
        val VOICE_LOCALE = stringPreferencesKey("voice_locale_tag")
        val SPEECH_RATE = floatPreferencesKey("speech_rate")
        val SPEECH_PITCH = floatPreferencesKey("speech_pitch")
        val VOICE_PRESET = stringPreferencesKey("voice_preset")
        val CUSTOM_TTS_VOICE = stringPreferencesKey("custom_tts_voice_name")
        val GEMINI_LIVE_VOICE = stringPreferencesKey("gemini_live_voice_name")
        val BRAIN_MODE = stringPreferencesKey("brain_mode")
        val GEMINI_MODEL = stringPreferencesKey("gemini_model_name")
        val CUSTOM_URL = stringPreferencesKey("custom_endpoint_url")
        val CUSTOM_MODEL = stringPreferencesKey("custom_model_name")
        val CUSTOM_KEY = stringPreferencesKey("custom_api_key")
        val HEARTBEAT = booleanPreferencesKey("heartbeat_enabled")
        val STRIP_PRIVATE_FOR_HUB = booleanPreferencesKey("strip_private_for_hub")
        val ORB_SCALE = floatPreferencesKey("orb_scale")
        val AUTO_SUMMARIZE_NOTIFS = booleanPreferencesKey("auto_summarize_notifications")
        val AUTO_SPEAK_NOTIFS = booleanPreferencesKey("auto_speak_notification_summaries")
        val AGENT_CALL_NAME = stringPreferencesKey("agent_call_name")
        val USER_CALL_NAME = stringPreferencesKey("user_call_name")
        val LANGUAGE_STYLE = stringPreferencesKey("language_style")
        val BEHAVIOR_PERSONALITY = stringPreferencesKey("behavior_personality")
        val VOLUME_SHORTCUT_ENABLED = booleanPreferencesKey("volume_shortcut_enabled")
        val SCREEN_OVERLAY_ENABLED = booleanPreferencesKey("screen_control_overlay_enabled")
        val PREFER_BLUETOOTH_MIC = booleanPreferencesKey("prefer_bluetooth_mic")
        val CONTINUOUS_FOLLOWUP_CONFIRM = booleanPreferencesKey("continuous_followup_confirm")
        val FOLLOWUP_MIC_TIMEOUT_SECONDS = intPreferencesKey("followup_mic_timeout_seconds")
        val GITHUB_REPO_OR_USER = stringPreferencesKey("github_repo_or_user")
        val GITHUB_ACCESS_TOKEN = stringPreferencesKey("github_access_token")
        val HEADSET_MODE_ENABLED = booleanPreferencesKey("headset_mode_enabled")
        val HEADSET_ACTIVE_SENSING = booleanPreferencesKey("headset_active_sensing_enabled")
        val AUTO_LEARN_TO_NOTEBOOK = booleanPreferencesKey("auto_learn_to_notebook")
        val SLEEP_MODE_ENABLED = booleanPreferencesKey("sleep_mode_enabled")
        val SILENT_MODE_ENABLED = booleanPreferencesKey("silent_mode_enabled")
        val FOLLOW_SYSTEM_SILENT_PROFILE = booleanPreferencesKey("follow_system_silent_profile")
        val EXECUTION_SAFETY_MODE = stringPreferencesKey("execution_safety_mode")
        val VISION_PERCEPTION_ENABLED = booleanPreferencesKey("vision_perception_enabled")
        val AUTO_LEARN_SKILLS = booleanPreferencesKey("auto_learn_skills")
        val FLOATING_ORB_MENU_LAYOUT = stringPreferencesKey("floating_orb_menu_layout")
        val AUTO_SHOW_ORB_WHEN_APP_HIDDEN = booleanPreferencesKey("auto_show_orb_when_app_hidden")
        val REMAP_ENABLED = booleanPreferencesKey("remap_button_enabled")
        val REMAP_KEY_CODE = intPreferencesKey("remap_button_key_code")
        val REMAP_KEY_LABEL = stringPreferencesKey("remap_button_key_label")
        val REMAP_PRESS_TYPE = stringPreferencesKey("remap_button_press_type")
        val REMAP_TAP_COUNT = intPreferencesKey("remap_button_tap_count")
        val REMAP_LONG_PRESS_MS = longPreferencesKey("remap_button_long_press_ms")
        val REF_POSTAL_CODE = stringPreferencesKey("reference_postal_code")
        val REF_COUNTRY_CODE = stringPreferencesKey("reference_country_code")
        val REF_LOCATION_SUMMARY = stringPreferencesKey("reference_location_summary")
        val REF_TIMEZONE_ID = stringPreferencesKey("reference_timezone_id")
        val REF_LATITUDE = stringPreferencesKey("reference_latitude")
        val REF_LONGITUDE = stringPreferencesKey("reference_longitude")
        val REF_LOCATION_SOURCE = stringPreferencesKey("reference_location_source")
        val REF_LOCATION_UPDATED_AT = longPreferencesKey("reference_location_updated_at")
        val FIRST_SETUP_COMPLETED = booleanPreferencesKey("first_setup_completed")
        val BANKING_SAFE_MODE_ENABLED = booleanPreferencesKey("banking_safe_mode_enabled")
        val GPS_AUTO_LOCATION_ENABLED = booleanPreferencesKey("gps_auto_location_enabled")
        val CUSTOM_SENSITIVE_PACKAGES = stringPreferencesKey("custom_sensitive_packages")
    }

    val settingsFlow: Flow<AndeeSettings> = context.andeeDataStore.data
        .catch { err ->
            if (err is IOException) {
                emit(emptyPreferences())
            } else {
                emit(emptyPreferences())
            }
        }
        .map { prefs ->
        val character = prefs[Keys.CHARACTER]?.let { name ->
            OrbCharacter.entries.firstOrNull { it.name == name }
        } ?: OrbCharacter.CLASSIC_CYAN
        val brainMode = prefs[Keys.BRAIN_MODE]?.let { name ->
            BrainMode.entries.firstOrNull { it.name == name }
        } ?: BrainMode.GEMINI_CLOUD
        val voicePreset = VoicePreset.fromString(prefs[Keys.VOICE_PRESET])

        AndeeSettings(
            character = character,
            autoSpeakReplies = prefs[Keys.AUTO_SPEAK] ?: true,
            voiceLocaleTag = prefs[Keys.VOICE_LOCALE] ?: "id-ID",
            speechRate = prefs[Keys.SPEECH_RATE] ?: 1.05f,
            speechPitch = prefs[Keys.SPEECH_PITCH] ?: 1.0f,
            voicePreset = voicePreset,
            customTtsVoiceName = prefs[Keys.CUSTOM_TTS_VOICE] ?: "",
            geminiLiveVoiceName = normalizeGeminiLiveVoiceName(prefs[Keys.GEMINI_LIVE_VOICE]),
            brainMode = brainMode,
            geminiModelName = normalizeGeminiModelName(prefs[Keys.GEMINI_MODEL]),
            customEndpointUrl = prefs[Keys.CUSTOM_URL] ?: "https://api.openai.com/v1/chat/completions",
            customModelName = prefs[Keys.CUSTOM_MODEL] ?: "gpt-4o-mini",
            customApiKey = prefs[Keys.CUSTOM_KEY] ?: "",
            heartbeatEnabled = prefs[Keys.HEARTBEAT] ?: false,
            stripPrivateToolsForCustomEndpoint = prefs[Keys.STRIP_PRIVATE_FOR_HUB] ?: true,
            orbScale = prefs[Keys.ORB_SCALE] ?: 1.0f,
            autoSummarizeNotifications = prefs[Keys.AUTO_SUMMARIZE_NOTIFS] ?: true,
            autoSpeakNotificationSummaries = prefs[Keys.AUTO_SPEAK_NOTIFS] ?: true,
            agentCallName = prefs[Keys.AGENT_CALL_NAME]?.takeIf { it.isNotBlank() } ?: "A.S.U",
            userCallName = prefs[Keys.USER_CALL_NAME]?.takeIf { it.isNotBlank() } ?: "Bos",
            languageStyle = prefs[Keys.LANGUAGE_STYLE]?.takeIf { it.isNotBlank() } ?: "Santai & Ramah",
            behaviorPersonality = prefs[Keys.BEHAVIOR_PERSONALITY]?.takeIf { it.isNotBlank() }
                ?: "Cekatan, proaktif, loyal, dan selalu memastikan kenyamananmu.",
            volumeShortcutEnabled = prefs[Keys.VOLUME_SHORTCUT_ENABLED] ?: true,
            screenControlOverlayEnabled = prefs[Keys.SCREEN_OVERLAY_ENABLED] ?: true,
            preferBluetoothMic = prefs[Keys.PREFER_BLUETOOTH_MIC] ?: true,
            continuousFollowUpConfirmEnabled = prefs[Keys.CONTINUOUS_FOLLOWUP_CONFIRM] ?: true,
            followUpMicTimeoutSeconds = (prefs[Keys.FOLLOWUP_MIC_TIMEOUT_SECONDS] ?: 12).coerceIn(5, 45),
            githubRepoOrUser = prefs[Keys.GITHUB_REPO_OR_USER] ?: "",
            githubAccessToken = prefs[Keys.GITHUB_ACCESS_TOKEN] ?: "",
            headsetModeEnabled = prefs[Keys.HEADSET_MODE_ENABLED] ?: false,
            headsetActiveSensingEnabled = prefs[Keys.HEADSET_ACTIVE_SENSING] ?: true,
            autoLearnToNotebook = prefs[Keys.AUTO_LEARN_TO_NOTEBOOK] ?: true,
            sleepModeEnabled = prefs[Keys.SLEEP_MODE_ENABLED] ?: false,
            silentModeEnabled = prefs[Keys.SILENT_MODE_ENABLED] ?: false,
            followSystemSilentProfile = prefs[Keys.FOLLOW_SYSTEM_SILENT_PROFILE] ?: false,
            executionSafetyMode = ExecutionSafetyMode.fromString(prefs[Keys.EXECUTION_SAFETY_MODE]),
            visionPerceptionEnabled = prefs[Keys.VISION_PERCEPTION_ENABLED] ?: true,
            autoLearnSkills = prefs[Keys.AUTO_LEARN_SKILLS] ?: true,
            floatingOrbMenuLayout = FloatingOrbMenuLayout.fromString(prefs[Keys.FLOATING_ORB_MENU_LAYOUT]),
            autoShowOrbWhenAppHidden = prefs[Keys.AUTO_SHOW_ORB_WHEN_APP_HIDDEN] ?: true,
            remappedButton = RemappedButtonConfig(
                enabled = prefs[Keys.REMAP_ENABLED] ?: false,
                keyCode = prefs[Keys.REMAP_KEY_CODE] ?: 0,
                keyLabel = prefs[Keys.REMAP_KEY_LABEL] ?: "",
                pressType = ButtonPressType.fromString(prefs[Keys.REMAP_PRESS_TYPE]),
                tapCount = (prefs[Keys.REMAP_TAP_COUNT] ?: 1).coerceIn(1, 6),
                longPressThresholdMs = (prefs[Keys.REMAP_LONG_PRESS_MS] ?: 550L).coerceIn(350L, 1800L)
            ),
            referencePostalCode = prefs[Keys.REF_POSTAL_CODE] ?: "",
            referenceCountryCode = prefs[Keys.REF_COUNTRY_CODE]?.takeIf { it.isNotBlank() } ?: "ID",
            referenceLocationSummary = prefs[Keys.REF_LOCATION_SUMMARY] ?: "",
            referenceTimeZoneId = prefs[Keys.REF_TIMEZONE_ID] ?: "",
            referenceLatitude = prefs[Keys.REF_LATITUDE]?.toDoubleOrNull(),
            referenceLongitude = prefs[Keys.REF_LONGITUDE]?.toDoubleOrNull(),
            referenceLocationSource = prefs[Keys.REF_LOCATION_SOURCE] ?: "",
            referenceLocationUpdatedAtMs = prefs[Keys.REF_LOCATION_UPDATED_AT] ?: 0L,
            firstSetupCompleted = prefs[Keys.FIRST_SETUP_COMPLETED] ?: false,
            bankingSafeModeEnabled = prefs[Keys.BANKING_SAFE_MODE_ENABLED] ?: true,
            gpsAutoLocationEnabled = prefs[Keys.GPS_AUTO_LOCATION_ENABLED] ?: true,
            customSensitivePackages = prefs[Keys.CUSTOM_SENSITIVE_PACKAGES] ?: ""
        )
    }

    suspend fun setCharacter(character: OrbCharacter) {
        context.andeeDataStore.edit { it[Keys.CHARACTER] = character.name }
    }

    suspend fun setAutoSpeak(enabled: Boolean) {
        context.andeeDataStore.edit { it[Keys.AUTO_SPEAK] = enabled }
    }

    suspend fun setVoiceLocale(tag: String) {
        context.andeeDataStore.edit { it[Keys.VOICE_LOCALE] = tag }
    }

    suspend fun setSpeechRate(rate: Float) {
        context.andeeDataStore.edit { it[Keys.SPEECH_RATE] = rate.coerceIn(0.6f, 1.8f) }
    }

    suspend fun setSpeechPitch(pitch: Float) {
        context.andeeDataStore.edit { it[Keys.SPEECH_PITCH] = pitch.coerceIn(0.6f, 1.6f) }
    }

    suspend fun setBrainMode(mode: BrainMode) {
        context.andeeDataStore.edit { it[Keys.BRAIN_MODE] = mode.name }
    }

    suspend fun setGeminiModelName(model: String) {
        val clean = normalizeGeminiModelName(model)
        context.andeeDataStore.edit { it[Keys.GEMINI_MODEL] = clean }
    }

    suspend fun setCustomEndpointConfig(
        url: String,
        model: String,
        apiKey: String,
        activateCustomMode: Boolean = false
    ): String {
        val normalizedUrl = normalizeEndpointUrl(url)
        context.andeeDataStore.edit {
            it[Keys.CUSTOM_URL] = normalizedUrl
            it[Keys.CUSTOM_MODEL] = model.trim().ifBlank { "gpt-4o-mini" }
            it[Keys.CUSTOM_KEY] = apiKey.trim()
            if (activateCustomMode) {
                it[Keys.BRAIN_MODE] = BrainMode.CUSTOM_OPENAI.name
            }
        }
        return normalizedUrl
    }

    suspend fun setGeminiLiveVoiceName(voiceName: String) {
        val clean = normalizeGeminiLiveVoiceName(voiceName)
        context.andeeDataStore.edit { it[Keys.GEMINI_LIVE_VOICE] = clean }
    }

    companion object {
        val supportedGeminiLiveVoices: List<Pair<String, String>> = listOf(
            "Aoede" to "Aoede (Alami & Hangat)",
            "Puck" to "Puck (Ceria & Energik)",
            "Kore" to "Kore (Tegas & Jernih)",
            "Fenrir" to "Fenrir (Berwibawa)",
            "Zephyr" to "Zephyr (Cerah & Ringan)",
            "Charon" to "Charon (Tenang & Dalam)",
            "Sulafat" to "Sulafat (Lembut)"
        )

        fun normalizeGeminiLiveVoiceName(raw: String?): String {
            val clean = raw?.trim().orEmpty()
            return supportedGeminiLiveVoices.firstOrNull {
                it.first.equals(clean, ignoreCase = true)
            }?.first ?: "Aoede"
        }

        val supportedGeminiModels: List<Pair<String, String>> = listOf(
            "gemini-3.8-flash" to "Gemini 3.8 Flash (Default)",
            "gemini-3.5-flash-lite" to "Gemini 3.5 Flash-Lite (Cepat)",
            "gemini-4-argon" to "Gemini 4 Argon (Kompleks)"
        )

        fun normalizeGeminiModelName(raw: String?): String {
            val clean = raw?.trim()?.removePrefix("models/")?.trim().orEmpty()
            if (clean.isBlank()) return "gemini-3.8-flash"
            val lower = clean.lowercase()
            return when {
                lower.startsWith("gemini-1.") ||
                    lower.startsWith("gemini-2.") ||
                    lower == "gemini-pro" ||
                    lower == "gemini-pro-vision" -> "gemini-3.8-flash"
                else -> clean
            }
        }

        fun normalizeEndpointUrl(rawUrl: String): String {
            val trimmed = rawUrl.trim()
            if (trimmed.isEmpty()) return ""
            val withScheme = when {
                trimmed.startsWith("http://", ignoreCase = true) ||
                    trimmed.startsWith("https://", ignoreCase = true) ||
                    trimmed.startsWith("ws://", ignoreCase = true) ||
                    trimmed.startsWith("wss://", ignoreCase = true) -> trimmed
                trimmed.startsWith("localhost", ignoreCase = true) ||
                    trimmed.startsWith("127.0.0.1") ||
                    trimmed.startsWith("10.") ||
                    trimmed.startsWith("192.168.") ||
                    Regex("^172\\.(1[6-9]|2\\d|3[0-1])\\..*").matches(trimmed) -> "http://$trimmed"
                else -> "https://$trimmed"
            }

            // Separate query/fragment so normalization only examines the path
            val queryIdx = withScheme.indexOf('?')
            val fragIdx = withScheme.indexOf('#')
            val splitIdx = listOf(queryIdx, fragIdx).filter { it >= 0 }.minOrNull()
            val basePart = (if (splitIdx != null) withScheme.substring(0, splitIdx) else withScheme).trimEnd('/')
            val suffixPart = if (splitIdx != null) withScheme.substring(splitIdx) else ""
            val lowerPath = basePart.lowercase()

            val isExplicitWsScheme = lowerPath.startsWith("ws://") || lowerPath.startsWith("wss://")
            val isRealtimePath = lowerPath.endsWith("/realtime") ||
                lowerPath.endsWith("/ws") ||
                lowerPath.endsWith("/live") ||
                lowerPath.contains("bidigeneratecontent")

            val normalizedPath = when {
                isExplicitWsScheme || isRealtimePath -> basePart
                lowerPath.endsWith("/chat/completions") ||
                    lowerPath.endsWith("/completions") ||
                    lowerPath.endsWith("/responses") ||
                    lowerPath.endsWith("/api/chat") ||
                    lowerPath.endsWith("/messages") ||
                    lowerPath.endsWith("/generate") -> basePart
                Regex(".*/v\\d+([a-z0-9_-]*)?$").matches(lowerPath) ||
                    lowerPath.endsWith("/openai") ||
                    lowerPath.endsWith("/openai/v1") -> "$basePart/chat/completions"
                else -> "$basePart/v1/chat/completions"
            }
            return normalizedPath + suffixPart
        }

        fun isWebSocketLiveEndpoint(rawUrl: String): Boolean {
            val normalized = normalizeEndpointUrl(rawUrl)
            if (normalized.isBlank()) return false
            val lower = normalized.substringBefore('?').substringBefore('#').lowercase().trimEnd('/')
            return lower.startsWith("ws://") ||
                lower.startsWith("wss://") ||
                lower.endsWith("/realtime") ||
                lower.endsWith("/ws") ||
                lower.endsWith("/live") ||
                lower.contains("bidigeneratecontent")
        }

        fun toWebSocketUrl(rawUrl: String): String {
            val normalized = normalizeEndpointUrl(rawUrl)
            if (normalized.isBlank()) return ""
            return when {
                normalized.startsWith("https://", ignoreCase = true) ->
                    "wss://" + normalized.substring(8)
                normalized.startsWith("http://", ignoreCase = true) ->
                    "ws://" + normalized.substring(7)
                else -> normalized
            }
        }

        fun toHttpEquivUrl(rawUrl: String): String {
            val normalized = normalizeEndpointUrl(rawUrl)
            if (normalized.isBlank()) return ""
            return when {
                normalized.startsWith("wss://", ignoreCase = true) ->
                    "https://" + normalized.substring(6)
                normalized.startsWith("ws://", ignoreCase = true) ->
                    "http://" + normalized.substring(5)
                else -> normalized
            }
        }

        fun deriveModelsUrl(rawEndpointUrl: String): String {
            val normalized = toHttpEquivUrl(rawEndpointUrl)
            if (normalized.isBlank()) return ""
            val queryIdx = normalized.indexOf('?')
            val basePart = (if (queryIdx >= 0) normalized.substring(0, queryIdx) else normalized).trimEnd('/')
            val queryPart = if (queryIdx >= 0) normalized.substring(queryIdx) else ""
            val lower = basePart.lowercase()

            val isRealtimePath = lower.endsWith("/realtime") ||
                lower.endsWith("/ws") ||
                lower.endsWith("/live") ||
                lower.contains("bidigeneratecontent")

            val modelsPath = when {
                lower.endsWith("/chat/completions") ->
                    basePart.dropLast("/chat/completions".length) + "/models"
                lower.endsWith("/completions") ->
                    basePart.dropLast("/completions".length) + "/models"
                lower.endsWith("/responses") ->
                    basePart.dropLast("/responses".length) + "/models"
                lower.endsWith("/realtime") ->
                    basePart.dropLast("/realtime".length) + "/models"
                lower.endsWith("/ws") ->
                    basePart.dropLast("/ws".length) + "/models"
                lower.endsWith("/live") ->
                    basePart.dropLast("/live".length) + "/models"
                lower.endsWith("/api/chat") ->
                    basePart.dropLast("/api/chat".length) + "/api/tags"
                lower.endsWith("/messages") ->
                    basePart.dropLast("/messages".length) + "/models"
                else -> "$basePart/models"
            }
            val effectiveQuery = if (isRealtimePath && !queryPart.contains("api-version=", ignoreCase = true)) {
                ""
            } else {
                queryPart
            }
            return modelsPath + effectiveQuery
        }

        fun isLikelyChatModel(modelId: String): Boolean {
            val lower = modelId.trim().lowercase()
            if (lower.isBlank()) return false
            val nonChatKeywords = listOf(
                "embedding", "embed-", "text-embedding",
                "whisper", "tts", "transcribe", "audio",
                "dall-e", "imagen", "image-", "-image", "sora",
                "moderation", "omni-moderation",
                "babbage", "davinci", "realtime", "codex-mini-latest"
            )
            return nonChatKeywords.none { lower.contains(it) }
        }

        fun suggestModelsForUrl(rawUrl: String): List<String> {
            val lower = rawUrl.lowercase()
            return when {
                lower.contains("realtime") || lower.startsWith("ws://") || lower.startsWith("wss://") -> listOf(
                    "gpt-4o-realtime-preview",
                    "gpt-4o-mini-realtime-preview",
                    "gpt-realtime",
                    "gpt-4o-mini"
                )
                lower.contains("deepseek") -> listOf("deepseek-chat", "deepseek-reasoner")
                lower.contains("openrouter.ai") -> listOf(
                    "openai/gpt-4o-mini",
                    "google/gemini-2.5-flash",
                    "anthropic/claude-3.5-sonnet",
                    "meta-llama/llama-3.3-70b-instruct"
                )
                lower.contains("groq.com") -> listOf(
                    "llama-3.3-70b-versatile",
                    "llama-3.1-8b-instant",
                    "qwen-qwq-32b"
                )
                lower.contains("generativelanguage.googleapis.com") -> listOf(
                    "gemini-2.5-flash",
                    "gemini-2.5-pro"
                )
                lower.contains("11434") || lower.contains("ollama") -> listOf(
                    "llama3.2",
                    "qwen2.5:7b",
                    "gemma3",
                    "mistral"
                )
                lower.contains("1234") || lower.contains("lmstudio") -> listOf("local-model")
                lower.contains("mistral.ai") -> listOf("mistral-small-latest", "mistral-large-latest")
                lower.contains("api.x.ai") -> listOf("grok-2-latest", "grok-3-mini")
                lower.contains("together") -> listOf(
                    "meta-llama/Llama-3.3-70B-Instruct-Turbo",
                    "Qwen/Qwen2.5-72B-Instruct-Turbo"
                )
                else -> listOf("gpt-4o-mini", "gpt-4o", "gpt-4.1-mini", "o4-mini")
            }
        }
        val suggestedUserCallNames: List<String> = listOf(
            "Bos", "Kak", "Tuan", "Bro", "Kamu", "Komandan"
        )

        val suggestedLanguageStyles: List<String> = listOf(
            "Santai & Ramah",
            "Sopan & Formal",
            "Gaul & Humoris",
            "Tegas & Ringkas",
            "Ekspresif & Hangat"
        )

        val suggestedBehaviorPersonalities: List<String> = listOf(
            "Cekatan, proaktif, loyal, dan selalu memastikan kenyamananmu.",
            "Tenang, analitis, hati-hati, dan selalu konfirmasi sebelum langkah berisiko.",
            "Ceria, antusias, suka menyemangati, dan responsif.",
            "Tsundere tapi sangat peduli, jenaka, dan tetap patuh membantu."
        )

        val followUpMicTimeoutOptionsSeconds: List<Int> = listOf(5, 10, 12, 15, 20, 30)

        fun evaluateEffectiveSilentState(
            settings: AndeeSettings,
            systemProfile: SystemRingerProfile
        ): AudioAndSleepEffectiveState {
            val bySystem = settings.followSystemSilentProfile &&
                (systemProfile == SystemRingerProfile.SILENT || systemProfile == SystemRingerProfile.VIBRATE)
            val effectiveSilent = settings.silentModeEnabled || bySystem
            return AudioAndSleepEffectiveState(
                isSleepMode = settings.sleepModeEnabled,
                isManualSilent = settings.silentModeEnabled,
                followSystemSilentProfile = settings.followSystemSilentProfile,
                systemRingerProfile = systemProfile,
                isSilentBySystemProfile = bySystem,
                isEffectiveSilent = effectiveSilent
            )
        }

        fun shouldSpeakReplies(
            settings: AndeeSettings,
            systemProfile: SystemRingerProfile
        ): Boolean {
            if (settings.sleepModeEnabled || !settings.autoSpeakReplies) return false
            return !evaluateEffectiveSilentState(settings, systemProfile).isEffectiveSilent
        }

        fun shouldSpeakNotificationSummary(
            settings: AndeeSettings,
            systemProfile: SystemRingerProfile
        ): Boolean {
            if (settings.sleepModeEnabled || !settings.autoSpeakNotificationSummaries) return false
            return !evaluateEffectiveSilentState(settings, systemProfile).isEffectiveSilent
        }
    }

    suspend fun setHeartbeatEnabled(enabled: Boolean) {
        context.andeeDataStore.edit { it[Keys.HEARTBEAT] = enabled }
    }

    suspend fun setStripPrivateToolsForCustomEndpoint(strip: Boolean) {
        context.andeeDataStore.edit { it[Keys.STRIP_PRIVATE_FOR_HUB] = strip }
    }

    suspend fun setOrbScale(scale: Float) {
        context.andeeDataStore.edit { it[Keys.ORB_SCALE] = scale.coerceIn(0.75f, 1.4f) }
    }

    suspend fun setAutoSummarizeNotifications(enabled: Boolean) {
        context.andeeDataStore.edit { it[Keys.AUTO_SUMMARIZE_NOTIFS] = enabled }
    }

    suspend fun setAutoSpeakNotificationSummaries(enabled: Boolean) {
        context.andeeDataStore.edit { it[Keys.AUTO_SPEAK_NOTIFS] = enabled }
    }

    suspend fun setVoicePreset(preset: VoicePreset) {
        context.andeeDataStore.edit { it[Keys.VOICE_PRESET] = preset.name }
    }

    suspend fun setCustomTtsVoiceName(voiceName: String) {
        context.andeeDataStore.edit {
            it[Keys.CUSTOM_TTS_VOICE] = voiceName.trim()
            if (voiceName.isNotBlank()) {
                it[Keys.VOICE_PRESET] = VoicePreset.SYSTEM_CUSTOM.name
            }
        }
    }

    suspend fun setPersonalization(
        agentCallName: String,
        userCallName: String,
        languageStyle: String,
        behaviorPersonality: String
    ) {
        context.andeeDataStore.edit {
            it[Keys.AGENT_CALL_NAME] = agentCallName.trim().ifBlank { "A.S.U" }
            it[Keys.USER_CALL_NAME] = userCallName.trim().ifBlank { "Bos" }
            it[Keys.LANGUAGE_STYLE] = languageStyle.trim().ifBlank { "Santai & Ramah" }
            it[Keys.BEHAVIOR_PERSONALITY] = behaviorPersonality.trim().ifBlank {
                "Cekatan, proaktif, loyal, dan selalu memastikan kenyamananmu."
            }
        }
    }

    suspend fun setVolumeShortcutEnabled(enabled: Boolean) {
        context.andeeDataStore.edit { it[Keys.VOLUME_SHORTCUT_ENABLED] = enabled }
    }

    suspend fun setScreenControlOverlayEnabled(enabled: Boolean) {
        context.andeeDataStore.edit { it[Keys.SCREEN_OVERLAY_ENABLED] = enabled }
    }

    suspend fun setPreferBluetoothMic(enabled: Boolean) {
        context.andeeDataStore.edit { it[Keys.PREFER_BLUETOOTH_MIC] = enabled }
    }

    suspend fun setContinuousFollowUpConfirmEnabled(enabled: Boolean) {
        context.andeeDataStore.edit { it[Keys.CONTINUOUS_FOLLOWUP_CONFIRM] = enabled }
    }

    suspend fun setFollowUpMicTimeoutSeconds(seconds: Int) {
        context.andeeDataStore.edit { it[Keys.FOLLOWUP_MIC_TIMEOUT_SECONDS] = seconds.coerceIn(5, 45) }
    }

    suspend fun setGitHubConfig(repoOrUser: String, token: String) {
        context.andeeDataStore.edit {
            it[Keys.GITHUB_REPO_OR_USER] = repoOrUser.trim()
            it[Keys.GITHUB_ACCESS_TOKEN] = token.trim()
        }
    }

    suspend fun setHeadsetModeEnabled(enabled: Boolean) {
        context.andeeDataStore.edit { it[Keys.HEADSET_MODE_ENABLED] = enabled }
    }

    suspend fun setHeadsetActiveSensingEnabled(enabled: Boolean) {
        context.andeeDataStore.edit { it[Keys.HEADSET_ACTIVE_SENSING] = enabled }
    }

    suspend fun setAutoLearnToNotebook(enabled: Boolean) {
        context.andeeDataStore.edit { it[Keys.AUTO_LEARN_TO_NOTEBOOK] = enabled }
    }

    suspend fun setSleepModeEnabled(enabled: Boolean) {
        context.andeeDataStore.edit { it[Keys.SLEEP_MODE_ENABLED] = enabled }
    }

    suspend fun setSilentModeEnabled(enabled: Boolean) {
        context.andeeDataStore.edit { it[Keys.SILENT_MODE_ENABLED] = enabled }
    }

    suspend fun setFollowSystemSilentProfile(enabled: Boolean) {
        context.andeeDataStore.edit { it[Keys.FOLLOW_SYSTEM_SILENT_PROFILE] = enabled }
    }

    suspend fun setExecutionSafetyMode(mode: ExecutionSafetyMode) {
        context.andeeDataStore.edit { it[Keys.EXECUTION_SAFETY_MODE] = mode.name }
    }

    suspend fun setVisionPerceptionEnabled(enabled: Boolean) {
        context.andeeDataStore.edit { it[Keys.VISION_PERCEPTION_ENABLED] = enabled }
    }

    suspend fun setAutoLearnSkills(enabled: Boolean) {
        context.andeeDataStore.edit { it[Keys.AUTO_LEARN_SKILLS] = enabled }
    }

    suspend fun setFloatingOrbMenuLayout(layout: FloatingOrbMenuLayout) {
        context.andeeDataStore.edit {
            it[Keys.FLOATING_ORB_MENU_LAYOUT] = layout.name
        }
    }

    suspend fun setAutoShowOrbWhenAppHidden(enabled: Boolean) {
        context.andeeDataStore.edit {
            it[Keys.AUTO_SHOW_ORB_WHEN_APP_HIDDEN] = enabled
        }
    }

    suspend fun setRemappedButtonConfig(config: RemappedButtonConfig) {
        context.andeeDataStore.edit {
            it[Keys.REMAP_ENABLED] = config.enabled && config.keyCode != 0
            it[Keys.REMAP_KEY_CODE] = config.keyCode
            it[Keys.REMAP_KEY_LABEL] = config.keyLabel.trim()
            it[Keys.REMAP_PRESS_TYPE] = config.pressType.name
            it[Keys.REMAP_TAP_COUNT] = config.tapCount.coerceIn(1, 6)
            it[Keys.REMAP_LONG_PRESS_MS] = config.longPressThresholdMs.coerceIn(350L, 1800L)
        }
    }

    suspend fun clearRemappedButtonConfig() {
        context.andeeDataStore.edit {
            it[Keys.REMAP_ENABLED] = false
        }
    }

    suspend fun setPostalLocationReference(
        postalCode: String,
        countryCode: String,
        locationSummary: String,
        timeZoneId: String,
        latitude: Double?,
        longitude: Double?,
        source: String,
        updatedAtMs: Long = System.currentTimeMillis()
    ) {
        context.andeeDataStore.edit {
            it[Keys.REF_POSTAL_CODE] = postalCode.trim()
            it[Keys.REF_COUNTRY_CODE] = countryCode.trim().uppercase().ifBlank { "ID" }
            it[Keys.REF_LOCATION_SUMMARY] = locationSummary.trim()
            it[Keys.REF_TIMEZONE_ID] = timeZoneId.trim()
            it[Keys.REF_LATITUDE] = latitude?.toString().orEmpty()
            it[Keys.REF_LONGITUDE] = longitude?.toString().orEmpty()
            it[Keys.REF_LOCATION_SOURCE] = source.trim()
            it[Keys.REF_LOCATION_UPDATED_AT] = updatedAtMs
        }
    }

    suspend fun clearPostalLocationReference() {
        context.andeeDataStore.edit {
            it[Keys.REF_POSTAL_CODE] = ""
            it[Keys.REF_COUNTRY_CODE] = "ID"
            it[Keys.REF_LOCATION_SUMMARY] = ""
            it[Keys.REF_TIMEZONE_ID] = ""
            it[Keys.REF_LATITUDE] = ""
            it[Keys.REF_LONGITUDE] = ""
            it[Keys.REF_LOCATION_SOURCE] = ""
            it[Keys.REF_LOCATION_UPDATED_AT] = 0L
        }
    }

    suspend fun setFirstSetupCompleted(completed: Boolean) {
        context.andeeDataStore.edit { it[Keys.FIRST_SETUP_COMPLETED] = completed }
    }

    suspend fun setBankingSafeModeEnabled(enabled: Boolean) {
        context.andeeDataStore.edit { it[Keys.BANKING_SAFE_MODE_ENABLED] = enabled }
    }

    suspend fun setGpsAutoLocationEnabled(enabled: Boolean) {
        context.andeeDataStore.edit { it[Keys.GPS_AUTO_LOCATION_ENABLED] = enabled }
    }

    suspend fun setCustomSensitivePackages(rawPackages: String) {
        context.andeeDataStore.edit { it[Keys.CUSTOM_SENSITIVE_PACKAGES] = rawPackages.trim().take(1500) }
    }

    suspend fun importSettings(
        imported: AndeeSettings,
        importedIncludesSensitiveTokens: Boolean
    ) {
        context.andeeDataStore.edit { prefs ->
            prefs[Keys.CHARACTER] = imported.character.name
            prefs[Keys.AUTO_SPEAK] = imported.autoSpeakReplies
            prefs[Keys.VOICE_LOCALE] = imported.voiceLocaleTag.trim().ifBlank { "id-ID" }
            prefs[Keys.SPEECH_RATE] = imported.speechRate.coerceIn(0.6f, 1.8f)
            prefs[Keys.SPEECH_PITCH] = imported.speechPitch.coerceIn(0.6f, 1.6f)
            prefs[Keys.VOICE_PRESET] = imported.voicePreset.name
            prefs[Keys.CUSTOM_TTS_VOICE] = imported.customTtsVoiceName.trim()
            prefs[Keys.GEMINI_LIVE_VOICE] = normalizeGeminiLiveVoiceName(imported.geminiLiveVoiceName)
            prefs[Keys.BRAIN_MODE] = imported.brainMode.name
            prefs[Keys.GEMINI_MODEL] = normalizeGeminiModelName(imported.geminiModelName)
            prefs[Keys.CUSTOM_URL] = normalizeEndpointUrl(imported.customEndpointUrl)
                .ifBlank { "https://api.openai.com/v1/chat/completions" }
            prefs[Keys.CUSTOM_MODEL] = imported.customModelName.trim().ifBlank { "gpt-4o-mini" }
            if (importedIncludesSensitiveTokens) {
                prefs[Keys.CUSTOM_KEY] = imported.customApiKey.trim()
            }
            prefs[Keys.HEARTBEAT] = imported.heartbeatEnabled
            prefs[Keys.STRIP_PRIVATE_FOR_HUB] = imported.stripPrivateToolsForCustomEndpoint
            prefs[Keys.ORB_SCALE] = imported.orbScale.coerceIn(0.75f, 1.4f)
            prefs[Keys.AUTO_SUMMARIZE_NOTIFS] = imported.autoSummarizeNotifications
            prefs[Keys.AUTO_SPEAK_NOTIFS] = imported.autoSpeakNotificationSummaries
            prefs[Keys.AGENT_CALL_NAME] = imported.agentCallName.trim().ifBlank { "A.S.U" }
            prefs[Keys.USER_CALL_NAME] = imported.userCallName.trim().ifBlank { "Bos" }
            prefs[Keys.LANGUAGE_STYLE] = imported.languageStyle.trim().ifBlank { "Santai & Ramah" }
            prefs[Keys.BEHAVIOR_PERSONALITY] = imported.behaviorPersonality.trim().ifBlank {
                "Cekatan, proaktif, loyal, dan selalu memastikan kenyamananmu."
            }
            prefs[Keys.VOLUME_SHORTCUT_ENABLED] = imported.volumeShortcutEnabled
            prefs[Keys.SCREEN_OVERLAY_ENABLED] = imported.screenControlOverlayEnabled
            prefs[Keys.PREFER_BLUETOOTH_MIC] = imported.preferBluetoothMic
            prefs[Keys.CONTINUOUS_FOLLOWUP_CONFIRM] = imported.continuousFollowUpConfirmEnabled
            prefs[Keys.FOLLOWUP_MIC_TIMEOUT_SECONDS] = imported.followUpMicTimeoutSeconds.coerceIn(5, 45)
            prefs[Keys.GITHUB_REPO_OR_USER] = imported.githubRepoOrUser.trim()
            if (importedIncludesSensitiveTokens) {
                prefs[Keys.GITHUB_ACCESS_TOKEN] = imported.githubAccessToken.trim()
            }
            prefs[Keys.HEADSET_MODE_ENABLED] = imported.headsetModeEnabled
            prefs[Keys.HEADSET_ACTIVE_SENSING] = imported.headsetActiveSensingEnabled
            prefs[Keys.AUTO_LEARN_TO_NOTEBOOK] = imported.autoLearnToNotebook
            prefs[Keys.SLEEP_MODE_ENABLED] = imported.sleepModeEnabled
            prefs[Keys.SILENT_MODE_ENABLED] = imported.silentModeEnabled
            prefs[Keys.FOLLOW_SYSTEM_SILENT_PROFILE] = imported.followSystemSilentProfile
            prefs[Keys.EXECUTION_SAFETY_MODE] = imported.executionSafetyMode.name
            prefs[Keys.VISION_PERCEPTION_ENABLED] = imported.visionPerceptionEnabled
            prefs[Keys.AUTO_LEARN_SKILLS] = imported.autoLearnSkills
            prefs[Keys.FLOATING_ORB_MENU_LAYOUT] = imported.floatingOrbMenuLayout.name
            prefs[Keys.AUTO_SHOW_ORB_WHEN_APP_HIDDEN] = imported.autoShowOrbWhenAppHidden
            prefs[Keys.REMAP_ENABLED] = imported.remappedButton.enabled && imported.remappedButton.keyCode != 0
            prefs[Keys.REMAP_KEY_CODE] = imported.remappedButton.keyCode
            prefs[Keys.REMAP_KEY_LABEL] = imported.remappedButton.keyLabel.trim()
            prefs[Keys.REMAP_PRESS_TYPE] = imported.remappedButton.pressType.name
            prefs[Keys.REMAP_TAP_COUNT] = imported.remappedButton.tapCount.coerceIn(1, 6)
            prefs[Keys.REMAP_LONG_PRESS_MS] = imported.remappedButton.longPressThresholdMs.coerceIn(350L, 1800L)
            prefs[Keys.REF_POSTAL_CODE] = imported.referencePostalCode.trim()
            prefs[Keys.REF_COUNTRY_CODE] = imported.referenceCountryCode.trim().uppercase().ifBlank { "ID" }
            prefs[Keys.REF_LOCATION_SUMMARY] = imported.referenceLocationSummary.trim()
            prefs[Keys.REF_TIMEZONE_ID] = imported.referenceTimeZoneId.trim()
            prefs[Keys.REF_LATITUDE] = imported.referenceLatitude?.toString().orEmpty()
            prefs[Keys.REF_LONGITUDE] = imported.referenceLongitude?.toString().orEmpty()
            prefs[Keys.REF_LOCATION_SOURCE] = imported.referenceLocationSource.trim()
            prefs[Keys.REF_LOCATION_UPDATED_AT] = imported.referenceLocationUpdatedAtMs
            prefs[Keys.FIRST_SETUP_COMPLETED] = imported.firstSetupCompleted
            prefs[Keys.BANKING_SAFE_MODE_ENABLED] = imported.bankingSafeModeEnabled
            prefs[Keys.GPS_AUTO_LOCATION_ENABLED] = imported.gpsAutoLocationEnabled
            prefs[Keys.CUSTOM_SENSITIVE_PACKAGES] = imported.customSensitivePackages.trim().take(1500)
        }
    }
}
