package com.example.core

import androidx.compose.ui.graphics.Color

/**
 * Six distinct Andee character personas/forms, matching kuafuai/andee's multi-character design.
 */
enum class OrbCharacter(
    val displayName: String,
    val tagline: String,
    val primaryColor: Color,
    val secondaryColor: Color,
    val glowColor: Color,
    val eyeColor: Color
) {
    CLASSIC_CYAN(
        displayName = "A.S.U Classic",
        tagline = "Orb Sian Futuristik",
        primaryColor = Color(0xFF22D3EE),
        secondaryColor = Color(0xFF4F46E5),
        glowColor = Color(0xFF38BDF8),
        eyeColor = Color(0xFFE0F2FE)
    ),
    SOLAR_AMBER(
        displayName = "Solar Pulse",
        tagline = "Energi Emas Hangat",
        primaryColor = Color(0xFFFBBF24),
        secondaryColor = Color(0xFFEA580C),
        glowColor = Color(0xFFF59E0B),
        eyeColor = Color(0xFFFFFBEB)
    ),
    OBSIDIAN_VIOLET(
        displayName = "Obsidian Neon",
        tagline = "Misterius & Tajam",
        primaryColor = Color(0xFFA855F7),
        secondaryColor = Color(0xFF1E1B4B),
        glowColor = Color(0xFFC084FC),
        eyeColor = Color(0xFFF3E8FF)
    ),
    JADE_SPIRIT(
        displayName = "Jade Spirit",
        tagline = "Tenang & Alami",
        primaryColor = Color(0xFF34D399),
        secondaryColor = Color(0xFF0F766E),
        glowColor = Color(0xFF10B981),
        eyeColor = Color(0xFFECFDF5)
    ),
    ROSE_AURA(
        displayName = "Rose Aura",
        tagline = "Ramah & Ekspresif",
        primaryColor = Color(0xFFFB7185),
        secondaryColor = Color(0xFFBE185D),
        glowColor = Color(0xFFF43F5E),
        eyeColor = Color(0xFFFFF1F2)
    ),
    FROST_CORE(
        displayName = "Frost Core",
        tagline = "Minimalis Kristal",
        primaryColor = Color(0xFFE2E8F0),
        secondaryColor = Color(0xFF475569),
        glowColor = Color(0xFF93C5FD),
        eyeColor = Color(0xFFFFFFFF)
    )
}

/**
 * Nineteen distinct emotional expressions/moods mirroring kuafuai/andee.
 */
enum class OrbMood(val label: String) {
    IDLE("Santai"),
    BLINK("Berkedip"),
    LISTENING("Mendengarkan"),
    THINKING("Berpikir"),
    SPEAKING("Berbicara"),
    HAPPY("Senang"),
    EXCITED("Antusias"),
    FOCUSED("Fokus"),
    EXECUTING("Bekerja"),
    SURPRISED("Terkejut"),
    CONFUSED("Bingung"),
    SAD("Sedih"),
    WORRIED("Cemas"),
    SLEEPY("Mengantuk"),
    PROUD("Bangga"),
    SHY("Malu"),
    ALERT("Waspada"),
    SUCCESS("Berhasil"),
    ERROR("Gagal");

    companion object {
        fun fromString(raw: String?): OrbMood {
            return entries.firstOrNull {
                it.name.equals(raw?.trim(), ignoreCase = true)
            } ?: IDLE
        }
    }
}

enum class BrainMode(val label: String) {
    GEMINI_CLOUD("Gemini AI Logic (Bawaan)"),
    CUSTOM_OPENAI("Custom OpenAI-Compatible Endpoint")
}

enum class VoicePreset(
    val displayName: String,
    val description: String,
    val pitchMultiplier: Float,
    val rateMultiplier: Float,
    val voiceVariantHint: Int
) {
    STANDARD("Standar", "Netral & jelas", 1.0f, 1.0f, 0),
    BRIGHT_FEMALE("Ceria (Tinggi)", "Lebih cerah & ekspresif", 1.24f, 1.06f, 1),
    DEEP_CALM("Berwibawa (Rendah)", "Lebih dalam & tegas", 0.78f, 0.94f, 2),
    CYBER_BOT("Cyber A.S.U", "Cepat & futuristik", 1.35f, 1.15f, 1),
    WARM_NARRATOR("Narator Santai", "Lembut & tenang", 0.90f, 0.86f, 2),
    SYSTEM_CUSTOM("Suara Perangkat", "Pilih suara TTS terpasang", 1.0f, 1.0f, 0);

    companion object {
        fun fromString(raw: String?): VoicePreset {
            return entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: STANDARD
        }
    }
}

enum class ExecutionSafetyMode(
    val displayName: String,
    val shortLabel: String,
    val description: String
) {
    ASK_MODE(
        displayName = "Ask Mode (Aman)",
        shortLabel = "Ask Mode",
        description = "Berjalan mandiri, namun otomatis berhenti meminta persetujuan sebelum aksi bayar, transfer, hapus akun, atau langkah sensitif."
    ),
    AUTONOMOUS(
        displayName = "Autonomous Mode",
        shortLabel = "Autonomous",
        description = "Eksekusi penuh tanpa jeda konfirmasi sensitif (tetap menjaga keamanan Vault)."
    );

    companion object {
        fun fromString(raw: String?): ExecutionSafetyMode {
            return entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: ASK_MODE
        }
    }
}

enum class TurnTrigger {
    USER_TEXT,
    USER_VOICE,
    FLOATING_ORB,
    NOTIFICATION_EVENT,
    HEARTBEAT_TASK
}

data class AgentToolCall(
    val toolName: String,
    val arguments: Map<String, String> = emptyMap()
)

data class BrainDecision(
    val mood: OrbMood,
    val thought: String,
    val spokenReply: String,
    val toolCalls: List<AgentToolCall>,
    val isDone: Boolean
)

sealed interface ToolExecutionResult {
    data class Success(val output: String) : ToolExecutionResult
    data class Denied(val permissionName: String, val guidance: String) : ToolExecutionResult
    data class BlockedSecurity(val reason: String) : ToolExecutionResult
    data class Failure(val error: String) : ToolExecutionResult
}

data class ChatBubbleItem(
    val id: String,
    val isUser: Boolean,
    val text: String,
    val thought: String? = null,
    val toolLogs: List<String> = emptyList(),
    val mood: OrbMood? = null,
    val timestamp: Long = System.currentTimeMillis()
)

enum class PostTaskVoicePhase {
    NONE,
    READING_RESULT,
    LISTENING_FOLLOW_UP,
    MIC_WINDOW_EXPIRED
}

sealed interface ScreenControlOverlayState {
    data object Hidden : ScreenControlOverlayState

    data class Controlling(
        val agentName: String,
        val currentAction: String,
        val targetApp: String,
        val step: Int,
        val maxSteps: Int
    ) : ScreenControlOverlayState

    data class RequestingHelpOrConfirm(
        val requestId: String,
        val agentName: String,
        val title: String,
        val message: String,
        val targetApp: String,
        val confirmLabel: String = "Ya, Lanjutkan",
        val cancelLabel: String = "Batalkan",
        val isPostControlFollowUp: Boolean = false,
        val isContinuousListening: Boolean = false,
        val postTaskPhase: PostTaskVoicePhase = PostTaskVoicePhase.NONE,
        val remainingMicSeconds: Int = 0,
        val totalMicSeconds: Int = 0,
        val badgeUrl: String? = null
    ) : ScreenControlOverlayState
}

sealed interface OverlayDecision {
    data object Confirmed : OverlayDecision
    data class FollowUpInstruction(val instruction: String) : OverlayDecision
    data object Cancelled : OverlayDecision
}

enum class ScreenTouchActionType {
    IDLE,
    TAP,
    LONG_PRESS,
    SWIPE,
    DRAG,
    TYPE,
    GLOBAL_ACTION
}

data class ScreenTouchIndicator(
    val id: Long = 0L,
    val type: ScreenTouchActionType = ScreenTouchActionType.IDLE,
    val startX: Float = 0f,
    val startY: Float = 0f,
    val endX: Float = startX,
    val endY: Float = startY,
    val label: String = "",
    val durationMs: Long = 450L,
    val timestampMs: Long = System.currentTimeMillis()
) {
    companion object {
        fun formatDirectionLabel(direction: String): String = when (direction.trim().lowercase()) {
            "down", "bawah" -> "Geser bawah"
            "up", "atas" -> "Geser atas"
            "left", "kiri" -> "Geser kiri"
            "right", "kanan" -> "Geser kanan"
            else -> "Geser layar"
        }

        fun inferSwipeLabel(startX: Float, startY: Float, endX: Float, endY: Float): String {
            val dx = endX - startX
            val dy = endY - startY
            return if (kotlin.math.abs(dy) >= kotlin.math.abs(dx)) {
                if (dy < 0f) "Geser bawah" else "Geser atas"
            } else {
                if (dx < 0f) "Geser kanan" else "Geser kiri"
            }
        }
    }
}

enum class ButtonPressType(
    val displayName: String,
    val shortHint: String
) {
    SHORT_PRESS("1x Tekan Singkat", "Tekan cepat 1 kali"),
    MULTI_PRESS("Tekan Berkali-kali", "Ketuk beberapa kali berturut-turut"),
    LONG_PRESS("Tekan & Tahan", "Tahan tombol >= 0.5 detik");

    companion object {
        fun fromString(raw: String?): ButtonPressType {
            return entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: SHORT_PRESS
        }
    }
}

data class RemappedButtonConfig(
    val enabled: Boolean = false,
    val keyCode: Int = 0,
    val keyLabel: String = "",
    val pressType: ButtonPressType = ButtonPressType.SHORT_PRESS,
    val tapCount: Int = 1,
    val longPressThresholdMs: Long = 550L
) {
    fun formatSummary(): String {
        if (!enabled || keyCode == 0) {
            return "Default (Vol Naik 3x atau Vol Naik+Turun)"
        }
        val name = keyLabel.ifBlank { "Tombol #$keyCode" }
        val pattern = when (pressType) {
            ButtonPressType.SHORT_PRESS -> "1x Tekan Singkat"
            ButtonPressType.MULTI_PRESS -> "${tapCount.coerceAtLeast(2)}x Tekan Berturut-turut"
            ButtonPressType.LONG_PRESS -> "Tekan & Tahan"
        }
        return "$name • $pattern"
    }
}

data class RecordedButtonCandidate(
    val keyCode: Int,
    val keyLabel: String,
    val pressType: ButtonPressType,
    val tapCount: Int,
    val holdDurationMs: Long = 0L
) {
    fun formatSummary(): String {
        val pattern = when (pressType) {
            ButtonPressType.SHORT_PRESS -> "1x Tekan Singkat"
            ButtonPressType.MULTI_PRESS -> "${tapCount.coerceAtLeast(2)}x Tekan Berturut-turut"
            ButtonPressType.LONG_PRESS -> "Tekan & Tahan (${holdDurationMs.coerceAtLeast(550L)} ms)"
        }
        return "$keyLabel • $pattern"
    }
}

sealed interface ButtonRecordingState {
    data object Idle : ButtonRecordingState
    data class Listening(
        val liveHint: String,
        val tapCountSoFar: Int = 0,
        val activeKeyLabel: String? = null,
        val candidate: RecordedButtonCandidate? = null
    ) : ButtonRecordingState
    data class Captured(val candidate: RecordedButtonCandidate) : ButtonRecordingState
}

data class HeadsetModeStatus(
    val isHeadsetConnected: Boolean = false,
    val headsetName: String? = null,
    val supportsMic: Boolean = false,
    val isBleAudio: Boolean = false,
    val isHeadsetModeActive: Boolean = false,
    val isActiveSensingEnabled: Boolean = true,
    val isActiveSensingRunning: Boolean = false,
    val isMediaSessionActive: Boolean = false
)

enum class SystemRingerProfile(val displayName: String) {
    NORMAL("Normal"),
    VIBRATE("Getar"),
    SILENT("Senyap")
}

data class AudioAndSleepEffectiveState(
    val isSleepMode: Boolean = false,
    val isManualSilent: Boolean = false,
    val followSystemSilentProfile: Boolean = false,
    val systemRingerProfile: SystemRingerProfile = SystemRingerProfile.NORMAL,
    val isSilentBySystemProfile: Boolean = false,
    val isEffectiveSilent: Boolean = false
)

enum class FloatingOrbMenuLayout(
    val displayName: String,
    val description: String
) {
    RADIAL("Melingkar", "Tombol melingkari orb dengan efek orbit"),
    VERTICAL("Vertikal", "Daftar vertikal ringkas di atas/bawah orb");

    companion object {
        fun fromString(raw: String?): FloatingOrbMenuLayout {
            return entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: RADIAL
        }
    }
}
