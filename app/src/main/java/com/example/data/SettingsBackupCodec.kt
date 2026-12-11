package com.example.data

import com.example.core.BrainMode
import com.example.core.ButtonPressType
import com.example.core.ExecutionSafetyMode
import com.example.core.FloatingOrbMenuLayout
import com.example.core.OrbCharacter
import com.example.core.RemappedButtonConfig
import com.example.core.VoicePreset
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi

@JsonClass(generateAdapter = true)
data class RemappedButtonBackup(
    val enabled: Boolean? = null,
    val keyCode: Int? = null,
    val keyLabel: String? = null,
    val pressType: String? = null,
    val tapCount: Int? = null,
    val longPressThresholdMs: Long? = null
)

@JsonClass(generateAdapter = true)
data class AndeeSettingsBackupData(
    val character: String? = null,
    val autoSpeakReplies: Boolean? = null,
    val voiceLocaleTag: String? = null,
    val speechRate: Float? = null,
    val speechPitch: Float? = null,
    val voicePreset: String? = null,
    val customTtsVoiceName: String? = null,
    val geminiLiveVoiceName: String? = null,
    val brainMode: String? = null,
    val geminiModelName: String? = null,
    val customEndpointUrl: String? = null,
    val customModelName: String? = null,
    val customApiKey: String? = null,
    val heartbeatEnabled: Boolean? = null,
    val stripPrivateToolsForCustomEndpoint: Boolean? = null,
    val orbScale: Float? = null,
    val autoSummarizeNotifications: Boolean? = null,
    val autoSpeakNotificationSummaries: Boolean? = null,
    val agentCallName: String? = null,
    val userCallName: String? = null,
    val languageStyle: String? = null,
    val behaviorPersonality: String? = null,
    val volumeShortcutEnabled: Boolean? = null,
    val screenControlOverlayEnabled: Boolean? = null,
    val preferBluetoothMic: Boolean? = null,
    val continuousFollowUpConfirmEnabled: Boolean? = null,
    val followUpMicTimeoutSeconds: Int? = null,
    val githubRepoOrUser: String? = null,
    val githubAccessToken: String? = null,
    val headsetModeEnabled: Boolean? = null,
    val headsetActiveSensingEnabled: Boolean? = null,
    val autoLearnToNotebook: Boolean? = null,
    val sleepModeEnabled: Boolean? = null,
    val silentModeEnabled: Boolean? = null,
    val followSystemSilentProfile: Boolean? = null,
    val executionSafetyMode: String? = null,
    val visionPerceptionEnabled: Boolean? = null,
    val autoLearnSkills: Boolean? = null,
    val floatingOrbMenuLayout: String? = null,
    val autoShowOrbWhenAppHidden: Boolean? = null,
    val remappedButton: RemappedButtonBackup? = null,
    val referencePostalCode: String? = null,
    val referenceCountryCode: String? = null,
    val referenceLocationSummary: String? = null,
    val referenceTimeZoneId: String? = null,
    val referenceLatitude: Double? = null,
    val referenceLongitude: Double? = null,
    val referenceLocationSource: String? = null,
    val referenceLocationUpdatedAtMs: Long? = null,
    val firstSetupCompleted: Boolean? = null,
    val bankingSafeModeEnabled: Boolean? = null,
    val gpsAutoLocationEnabled: Boolean? = null,
    val customSensitivePackages: String? = null
)

@JsonClass(generateAdapter = true)
data class SettingsBackupPayload(
    val format: String? = null,
    val schemaVersion: Int? = null,
    val exportedAtMs: Long? = null,
    val appVersion: String? = null,
    val includesSensitiveTokens: Boolean? = null,
    val settings: AndeeSettingsBackupData? = null
)

data class DecodedSettingsBackup(
    val settings: AndeeSettings,
    val schemaVersion: Int,
    val exportedAtMs: Long,
    val appVersion: String,
    val includesSensitiveTokens: Boolean
)

object SettingsBackupCodec {
    const val FORMAT_ID = "asu_settings_backup"
    const val CURRENT_SCHEMA_VERSION = 1
    const val MAX_BACKUP_BYTES = 512 * 1024

    private val moshi: Moshi = Moshi.Builder().build()
    private val payloadAdapter = moshi.adapter(SettingsBackupPayload::class.java).indent("  ")

    fun encodeToJson(
        settings: AndeeSettings,
        includeSensitiveTokens: Boolean = false,
        appVersion: String = "",
        exportedAtMs: Long = System.currentTimeMillis()
    ): String {
        val payload = SettingsBackupPayload(
            format = FORMAT_ID,
            schemaVersion = CURRENT_SCHEMA_VERSION,
            exportedAtMs = exportedAtMs,
            appVersion = appVersion,
            includesSensitiveTokens = includeSensitiveTokens,
            settings = AndeeSettingsBackupData(
                character = settings.character.name,
                autoSpeakReplies = settings.autoSpeakReplies,
                voiceLocaleTag = settings.voiceLocaleTag,
                speechRate = settings.speechRate,
                speechPitch = settings.speechPitch,
                voicePreset = settings.voicePreset.name,
                customTtsVoiceName = settings.customTtsVoiceName,
                geminiLiveVoiceName = settings.geminiLiveVoiceName,
                brainMode = settings.brainMode.name,
                geminiModelName = settings.geminiModelName,
                customEndpointUrl = settings.customEndpointUrl,
                customModelName = settings.customModelName,
                customApiKey = if (includeSensitiveTokens) settings.customApiKey else "",
                heartbeatEnabled = settings.heartbeatEnabled,
                stripPrivateToolsForCustomEndpoint = settings.stripPrivateToolsForCustomEndpoint,
                orbScale = settings.orbScale,
                autoSummarizeNotifications = settings.autoSummarizeNotifications,
                autoSpeakNotificationSummaries = settings.autoSpeakNotificationSummaries,
                agentCallName = settings.agentCallName,
                userCallName = settings.userCallName,
                languageStyle = settings.languageStyle,
                behaviorPersonality = settings.behaviorPersonality,
                volumeShortcutEnabled = settings.volumeShortcutEnabled,
                screenControlOverlayEnabled = settings.screenControlOverlayEnabled,
                preferBluetoothMic = settings.preferBluetoothMic,
                continuousFollowUpConfirmEnabled = settings.continuousFollowUpConfirmEnabled,
                followUpMicTimeoutSeconds = settings.followUpMicTimeoutSeconds,
                githubRepoOrUser = settings.githubRepoOrUser,
                githubAccessToken = if (includeSensitiveTokens) settings.githubAccessToken else "",
                headsetModeEnabled = settings.headsetModeEnabled,
                headsetActiveSensingEnabled = settings.headsetActiveSensingEnabled,
                autoLearnToNotebook = settings.autoLearnToNotebook,
                sleepModeEnabled = settings.sleepModeEnabled,
                silentModeEnabled = settings.silentModeEnabled,
                followSystemSilentProfile = settings.followSystemSilentProfile,
                executionSafetyMode = settings.executionSafetyMode.name,
                visionPerceptionEnabled = settings.visionPerceptionEnabled,
                autoLearnSkills = settings.autoLearnSkills,
                floatingOrbMenuLayout = settings.floatingOrbMenuLayout.name,
                autoShowOrbWhenAppHidden = settings.autoShowOrbWhenAppHidden,
                remappedButton = RemappedButtonBackup(
                    enabled = settings.remappedButton.enabled,
                    keyCode = settings.remappedButton.keyCode,
                    keyLabel = settings.remappedButton.keyLabel,
                    pressType = settings.remappedButton.pressType.name,
                    tapCount = settings.remappedButton.tapCount,
                    longPressThresholdMs = settings.remappedButton.longPressThresholdMs
                ),
                referencePostalCode = settings.referencePostalCode,
                referenceCountryCode = settings.referenceCountryCode,
                referenceLocationSummary = settings.referenceLocationSummary,
                referenceTimeZoneId = settings.referenceTimeZoneId,
                referenceLatitude = settings.referenceLatitude,
                referenceLongitude = settings.referenceLongitude,
                referenceLocationSource = settings.referenceLocationSource,
                referenceLocationUpdatedAtMs = settings.referenceLocationUpdatedAtMs,
                firstSetupCompleted = settings.firstSetupCompleted,
                bankingSafeModeEnabled = settings.bankingSafeModeEnabled,
                gpsAutoLocationEnabled = settings.gpsAutoLocationEnabled,
                customSensitivePackages = settings.customSensitivePackages
            )
        )
        return payloadAdapter.toJson(payload)
    }

    fun decodeFromJson(rawJson: String): Result<DecodedSettingsBackup> {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("File backup kosong."))
        }
        if (trimmed.toByteArray(Charsets.UTF_8).size > MAX_BACKUP_BYTES) {
            return Result.failure(IllegalArgumentException("Ukuran file melebihi batas 512 KB."))
        }

        val payload = runCatching { payloadAdapter.fromJson(trimmed) }
            .getOrElse { err ->
                return Result.failure(
                    IllegalArgumentException(
                        "Format JSON tidak valid: ${err.localizedMessage ?: "gagal membaca file"}"
                    )
                )
            } ?: return Result.failure(IllegalArgumentException("Data JSON tidak dapat diparsing."))

        if (!payload.format.isNullOrBlank() && payload.format != FORMAT_ID) {
            return Result.failure(
                IllegalArgumentException("Format file '${payload.format}' bukan backup pengaturan A.S.U.")
            )
        }

        val s = payload.settings
            ?: return Result.failure(
                IllegalArgumentException("Bagian 'settings' tidak ditemukan di dalam file JSON.")
            )

        val defaults = AndeeSettings()
        val resolvedCharacter = s.character?.let { name ->
            OrbCharacter.entries.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }
        } ?: defaults.character

        val resolvedBrainMode = s.brainMode?.let { name ->
            BrainMode.entries.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }
        } ?: defaults.brainMode

        val resolvedVoicePreset = s.voicePreset?.let { VoicePreset.fromString(it) } ?: defaults.voicePreset

        val resolvedEndpointUrl = s.customEndpointUrl
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { SettingsRepository.normalizeEndpointUrl(it) }
            ?: defaults.customEndpointUrl

        val remapInput = s.remappedButton
        val resolvedRemap = if (remapInput != null) {
            val keyCode = remapInput.keyCode ?: 0
            RemappedButtonConfig(
                enabled = (remapInput.enabled ?: false) && keyCode != 0,
                keyCode = keyCode,
                keyLabel = remapInput.keyLabel?.trim().orEmpty(),
                pressType = ButtonPressType.fromString(remapInput.pressType),
                tapCount = (remapInput.tapCount ?: 1).coerceIn(1, 6),
                longPressThresholdMs = (remapInput.longPressThresholdMs ?: 550L).coerceIn(350L, 1800L)
            )
        } else {
            defaults.remappedButton
        }

        val includesSensitive = payload.includesSensitiveTokens
            ?: (!s.customApiKey.isNullOrBlank() || !s.githubAccessToken.isNullOrBlank())

        val restored = AndeeSettings(
            character = resolvedCharacter,
            autoSpeakReplies = s.autoSpeakReplies ?: defaults.autoSpeakReplies,
            voiceLocaleTag = s.voiceLocaleTag?.trim()?.takeIf { it.isNotEmpty() } ?: defaults.voiceLocaleTag,
            speechRate = (s.speechRate ?: defaults.speechRate).coerceIn(0.6f, 1.8f),
            speechPitch = (s.speechPitch ?: defaults.speechPitch).coerceIn(0.6f, 1.6f),
            voicePreset = resolvedVoicePreset,
            customTtsVoiceName = s.customTtsVoiceName?.trim() ?: defaults.customTtsVoiceName,
            geminiLiveVoiceName = SettingsRepository.normalizeGeminiLiveVoiceName(s.geminiLiveVoiceName),
            brainMode = resolvedBrainMode,
            geminiModelName = s.geminiModelName?.trim()?.takeIf { it.isNotEmpty() } ?: defaults.geminiModelName,
            customEndpointUrl = resolvedEndpointUrl,
            customModelName = s.customModelName?.trim()?.takeIf { it.isNotEmpty() } ?: defaults.customModelName,
            customApiKey = if (includesSensitive) s.customApiKey?.trim().orEmpty() else "",
            heartbeatEnabled = s.heartbeatEnabled ?: defaults.heartbeatEnabled,
            stripPrivateToolsForCustomEndpoint =
                s.stripPrivateToolsForCustomEndpoint ?: defaults.stripPrivateToolsForCustomEndpoint,
            orbScale = (s.orbScale ?: defaults.orbScale).coerceIn(0.75f, 1.4f),
            autoSummarizeNotifications =
                s.autoSummarizeNotifications ?: defaults.autoSummarizeNotifications,
            autoSpeakNotificationSummaries =
                s.autoSpeakNotificationSummaries ?: defaults.autoSpeakNotificationSummaries,
            agentCallName = s.agentCallName?.trim()?.takeIf { it.isNotEmpty() } ?: defaults.agentCallName,
            userCallName = s.userCallName?.trim()?.takeIf { it.isNotEmpty() } ?: defaults.userCallName,
            languageStyle = s.languageStyle?.trim()?.takeIf { it.isNotEmpty() } ?: defaults.languageStyle,
            behaviorPersonality =
                s.behaviorPersonality?.trim()?.takeIf { it.isNotEmpty() } ?: defaults.behaviorPersonality,
            volumeShortcutEnabled = s.volumeShortcutEnabled ?: defaults.volumeShortcutEnabled,
            screenControlOverlayEnabled =
                s.screenControlOverlayEnabled ?: defaults.screenControlOverlayEnabled,
            preferBluetoothMic = s.preferBluetoothMic ?: defaults.preferBluetoothMic,
            continuousFollowUpConfirmEnabled =
                s.continuousFollowUpConfirmEnabled ?: defaults.continuousFollowUpConfirmEnabled,
            followUpMicTimeoutSeconds =
                (s.followUpMicTimeoutSeconds ?: defaults.followUpMicTimeoutSeconds).coerceIn(5, 45),
            githubRepoOrUser = s.githubRepoOrUser?.trim() ?: defaults.githubRepoOrUser,
            githubAccessToken = if (includesSensitive) s.githubAccessToken?.trim().orEmpty() else "",
            headsetModeEnabled = s.headsetModeEnabled ?: defaults.headsetModeEnabled,
            headsetActiveSensingEnabled =
                s.headsetActiveSensingEnabled ?: defaults.headsetActiveSensingEnabled,
            autoLearnToNotebook = s.autoLearnToNotebook ?: defaults.autoLearnToNotebook,
            sleepModeEnabled = s.sleepModeEnabled ?: defaults.sleepModeEnabled,
            silentModeEnabled = s.silentModeEnabled ?: defaults.silentModeEnabled,
            followSystemSilentProfile = s.followSystemSilentProfile ?: defaults.followSystemSilentProfile,
            executionSafetyMode = ExecutionSafetyMode.fromString(s.executionSafetyMode),
            visionPerceptionEnabled = s.visionPerceptionEnabled ?: defaults.visionPerceptionEnabled,
            autoLearnSkills = s.autoLearnSkills ?: defaults.autoLearnSkills,
            floatingOrbMenuLayout = FloatingOrbMenuLayout.fromString(s.floatingOrbMenuLayout),
            autoShowOrbWhenAppHidden = s.autoShowOrbWhenAppHidden ?: defaults.autoShowOrbWhenAppHidden,
            remappedButton = resolvedRemap,
            referencePostalCode = s.referencePostalCode?.trim() ?: defaults.referencePostalCode,
            referenceCountryCode = s.referenceCountryCode?.trim()?.takeIf { it.isNotEmpty() } ?: defaults.referenceCountryCode,
            referenceLocationSummary = s.referenceLocationSummary?.trim() ?: defaults.referenceLocationSummary,
            referenceTimeZoneId = s.referenceTimeZoneId?.trim() ?: defaults.referenceTimeZoneId,
            referenceLatitude = s.referenceLatitude ?: defaults.referenceLatitude,
            referenceLongitude = s.referenceLongitude ?: defaults.referenceLongitude,
            referenceLocationSource = s.referenceLocationSource?.trim() ?: defaults.referenceLocationSource,
            referenceLocationUpdatedAtMs = s.referenceLocationUpdatedAtMs ?: defaults.referenceLocationUpdatedAtMs,
            firstSetupCompleted = s.firstSetupCompleted ?: defaults.firstSetupCompleted,
            bankingSafeModeEnabled = s.bankingSafeModeEnabled ?: defaults.bankingSafeModeEnabled,
            gpsAutoLocationEnabled = s.gpsAutoLocationEnabled ?: defaults.gpsAutoLocationEnabled,
            customSensitivePackages = s.customSensitivePackages?.trim()?.take(1500) ?: defaults.customSensitivePackages
        )

        return Result.success(
            DecodedSettingsBackup(
                settings = restored,
                schemaVersion = (payload.schemaVersion ?: CURRENT_SCHEMA_VERSION).coerceAtLeast(1),
                exportedAtMs = payload.exportedAtMs ?: 0L,
                appVersion = payload.appVersion?.trim().orEmpty(),
                includesSensitiveTokens = includesSensitive
            )
        )
    }
}
