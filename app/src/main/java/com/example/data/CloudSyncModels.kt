package com.example.data

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

@Keep
@IgnoreExtraProperties
data class CloudUserPreferences(
    @DocumentId val id: String = "",
    val uid: String = "",
    val characterName: String = "CLASSIC_CYAN",
    val agentCallName: String = "A.S.U",
    val userCallName: String = "Bos",
    val languageStyle: String = "Santai & Ramah",
    val behaviorPersonality: String = "Cekatan, proaktif, loyal, dan selalu memastikan kenyamananmu.",
    val geminiLiveVoiceName: String = "Aoede",
    val geminiModelName: String = "gemini-3.8-flash",
    val brainModeName: String = "GEMINI_CLOUD",
    val speechRate: Double = 1.05,
    val speechPitch: Double = 1.0,
    val voicePresetName: String = "STANDARD",
    val voiceLocaleTag: String = "id-ID",
    val orbScale: Double = 1.0,
    val floatingOrbMenuLayoutName: String = "RADIAL",
    val autoShowOrbWhenAppHidden: Boolean = true,
    val autoSpeakReplies: Boolean = true,
    val autoSummarizeNotifications: Boolean = true,
    val autoSpeakNotificationSummaries: Boolean = true,
    val heartbeatEnabled: Boolean = false,
    val autoLearnToNotebook: Boolean = true,
    val autoLearnSkills: Boolean = true,
    val visionPerceptionEnabled: Boolean = true,
    val executionSafetyModeName: String = "ASK_MODE",
    val volumeShortcutEnabled: Boolean = true,
    val screenControlOverlayEnabled: Boolean = true,
    val preferBluetoothMic: Boolean = true,
    val continuousFollowUpConfirmEnabled: Boolean = true,
    val followUpMicTimeoutSeconds: Long = 12L,
    val headsetModeEnabled: Boolean = false,
    val headsetActiveSensingEnabled: Boolean = true,
    val bankingSafeModeEnabled: Boolean = true,
    val gpsAutoLocationEnabled: Boolean = true,
    val customSensitivePackages: String = "",
    val firstSetupCompleted: Boolean = false,
    val referenceLocationSummary: String = "",
    val referenceCountryCode: String = "ID",
    val referenceTimeZoneId: String = "",
    val referenceLocationSource: String = "",
    val referenceLocationUpdatedAtMs: Long = 0L,
    val updatedAtMs: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CloudMemoryDoc(
    @DocumentId val id: String = "",
    val uid: String = "",
    val title: String = "",
    val content: String = "",
    val category: String = "Preferensi",
    val pinned: Boolean = false,
    val usageCount: Long = 1L,
    val updatedAtMs: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CloudSkillDoc(
    @DocumentId val id: String = "",
    val uid: String = "",
    val name: String = "",
    val triggerPhrase: String = "",
    val targetPackage: String = "",
    val stepsSummary: String = "",
    val toolSequenceJson: String = "[]",
    val usageCount: Long = 0L,
    val successCount: Long = 0L,
    val enabled: Boolean = true,
    val autoLearned: Boolean = false,
    val updatedAtMs: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CloudScheduledTaskDoc(
    @DocumentId val id: String = "",
    val uid: String = "",
    val title: String = "",
    val instruction: String = "",
    val intervalMinutes: Long = 30L,
    val enabled: Boolean = true,
    val lastRunAtMs: Long = 0L,
    val updatedAtMs: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)
