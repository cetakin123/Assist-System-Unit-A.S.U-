package com.example.core

import android.graphics.Bitmap
import com.example.data.AgentSkillEntity
import com.example.data.AndeeRepository
import com.example.data.AndeeSettings
import com.example.data.SettingsRepository
import com.example.device.AndeeAccessibilityService
import com.example.device.AppLauncherHelper
import com.example.device.DetectedNotification
import com.example.device.DeviceCommsController
import com.example.device.NotificationActionHub
import com.example.device.PermissionsController
import com.example.device.TimeLocationReferenceHelper
import com.example.device.VoiceEngine
import com.example.device.WebBrowserTool
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Multi-step autonomous Agent Loop orchestrator mirroring kuafuai/andee.
 * Handles screen observation, Brain inference, DeviceCommsController tool execution,
 * instant interruption via Floating Orb tap, and background Heartbeat routines.
 */
class AgentOrchestrator(
    private val brain: AgentBrain,
    private val comms: DeviceCommsController,
    private val repository: AndeeRepository,
    private val permissions: PermissionsController,
    private val voiceEngine: VoiceEngine,
    private val settingsFlow: StateFlow<AndeeSettings>,
    val skillLearningRecorder: SkillLearningRecorder = SkillLearningRecorder()
) {
    private val coroutineErrorHandler = CoroutineExceptionHandler { _, t ->
        android.util.Log.e("AgentOrchestrator", "Uncaught orchestrator coroutine error", t)
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + coroutineErrorHandler)
    private val notificationScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + coroutineErrorHandler)
    val learningState: StateFlow<SkillLearningState> = skillLearningRecorder.state

    private val _currentMood = MutableStateFlow(OrbMood.IDLE)
    val currentMood: StateFlow<OrbMood> = _currentMood.asStateFlow()

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _statusBanner = MutableStateFlow("Siap membantu")
    val statusBanner: StateFlow<String> = _statusBanner.asStateFlow()

    private val _screenOverlayState = MutableStateFlow<ScreenControlOverlayState>(ScreenControlOverlayState.Hidden)
    val screenOverlayState: StateFlow<ScreenControlOverlayState> = _screenOverlayState.asStateFlow()

    private val _messages = MutableStateFlow(
        listOf(
            ChatBubbleItem(
                id = "welcome",
                isUser = false,
                text = "Halo! Aku A.S.U. Mau ngobrol santai, tanya sesuatu, atau minta aku bantu kendalikan HP dan urus notifikasimu? Tinggal ketik atau panggil aku kapan aja ya!",
                mood = OrbMood.HAPPY
            )
        )
    )
    val messages: StateFlow<List<ChatBubbleItem>> = _messages.asStateFlow()

    private var activeRunJob: Job? = null
    private var heartbeatJob: Job? = null
    private var notificationJob: Job? = null
    private var overlayAutoDismissJob: Job? = null
    private var followUpListenJob: Job? = null
    private var micCountdownJob: Job? = null
    private var pendingConfirmationDeferred: CompletableDeferred<OverlayDecision>? = null
    private var activeStepForOverlay: Int = 1
    private var activeMaxStepsForOverlay: Int = 14
    private var followUpDeadlineMs: Long = 0L
    private var postTaskSessionToken: Long = 0L

    companion object {
        private val finishExactPhrases = setOf(
            "selesai", "sudah", "udah", "cukup", "berhenti", "stop", "tidak",
            "nggak", "gak", "ga", "enggak", "ga ada", "tidak ada", "nggak ada",
            "tidak ada lagi", "nggak ada lagi", "gak ada lagi", "ga ada lagi", "enggak ada lagi",
            "sudah selesai", "udah selesai", "sudah cukup", "udah cukup", "sudah cukup ya", "cukup selesai",
            "cukup itu aja", "itu saja", "itu aja", "nggak usah", "tidak usah",
            "oke selesai", "ok selesai", "done", "finish", "finished", "cancel", "batal", "tutup",
            "no thanks", "nothing else", "thats all", "that s all", "all good"
        )

        fun isFinishCommand(spokenText: String): Boolean {
            val normalized = spokenText.lowercase()
                .replace(Regex("[^a-z0-9\\s]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
            if (normalized.isEmpty()) return false
            if (normalized in finishExactPhrases) return true
            val words = normalized.split(' ')
            if (words.size <= 5 && words.any { it in setOf("selesai", "cukup", "berhenti", "stop", "done", "finished") }) {
                return true
            }
            return false
        }

        data class HeadsetVoiceCommandIntent(
            val action: String,
            val activeSensing: Boolean? = null
        )

        fun parseHeadsetVoiceCommand(rawText: String): HeadsetVoiceCommandIntent? {
            val normalized = rawText.lowercase()
                .replace(".", "")
                .replace(Regex("[^a-z0-9\\s]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
            if (normalized.isEmpty()) return null
            val words = normalized.split(' ')
            if (words.size > 9) return null

            val hasCompositeTaskVerb = words.any {
                it in setOf("putar", "buka", "cari", "download", "unduh", "kirim", "tulis", "balas", "install", "pasang")
            }
            if (hasCompositeTaskVerb) return null

            val mentionsHeadsetMode = normalized.contains("mode headset") ||
                normalized.contains("headset mode") ||
                normalized.contains("active sensing") ||
                normalized.contains("sensing headset")
            if (!mentionsHeadsetMode) return null

            val hasDisable = words.any { it in setOf("matikan", "nonaktifkan", "tutup", "off", "disable", "berhenti", "stop") }
            val hasEnable = words.any { it in setOf("aktifkan", "nyalakan", "hidupkan", "on", "enable", "pakai", "gunakan") }
            val hasStatus = words.any { it in setOf("status", "cek", "apakah", "kondisi") }
            val mentionsActiveSensing = normalized.contains("active sensing") || normalized.contains("sensing")

            return when {
                hasStatus && !hasEnable && !hasDisable -> HeadsetVoiceCommandIntent(action = "status")
                hasDisable -> HeadsetVoiceCommandIntent(
                    action = if (normalized.contains("mode headset") || !mentionsActiveSensing) "disable" else "status",
                    activeSensing = if (mentionsActiveSensing) false else null
                )
                hasEnable -> HeadsetVoiceCommandIntent(
                    action = "enable",
                    activeSensing = if (mentionsActiveSensing) true else null
                )
                else -> HeadsetVoiceCommandIntent(action = "toggle")
            }
        }

        fun buildPostTaskSpeechScript(
            spokenSummary: String,
            userName: String,
            micTimeoutSeconds: Int,
            localeTag: String
        ): String {
            val safeSeconds = micTimeoutSeconds.coerceIn(5, 45)
            val cleanUser = userName.trim().ifBlank { "Bos" }
            val trimmed = spokenSummary.trim()
            val bounded = if (trimmed.length > 650) {
                val slice = trimmed.take(650)
                val lastBreak = maxOf(slice.lastIndexOf('.'), slice.lastIndexOf('!'), slice.lastIndexOf('?'))
                if (lastBreak > 240) slice.substring(0, lastBreak + 1) else slice.substringBeforeLast(' ', slice) + "."
            } else {
                trimmed
            }

            val withPunctuation = when {
                bounded.isBlank() -> ""
                bounded.last() in setOf('.', '!', '?') -> bounded
                else -> "$bounded."
            }

            val invite = if (localeTag.startsWith("en", ignoreCase = true)) {
                "Is there anything else I can help you with, $cleanUser? I'll wait $safeSeconds seconds for your next command, or say finish."
            } else {
                "Masih ada lagi yang bisa saya bantu, $cleanUser? Aku tunggu dalam $safeSeconds detik ke depan ya, atau katakan selesai kalau sudah cukup."
            }
            return if (withPunctuation.isNotBlank()) "$withPunctuation $invite" else invite
        }

        fun buildNaturalPostTaskSpeechScript(
            spokenSummary: String,
            settings: AndeeSettings
        ): String {
            val cleanUser = settings.userCallName.trim().ifBlank { "Bos" }
            val styleLower = settings.languageStyle.lowercase()
            val traitLower = settings.behaviorPersonality.lowercase()
            val isEnglish = settings.voiceLocaleTag.startsWith("en", ignoreCase = true)

            val trimmed = spokenSummary.trim()
            val bounded = if (trimmed.length > 650) {
                val slice = trimmed.take(650)
                val lastBreak = maxOf(slice.lastIndexOf('.'), slice.lastIndexOf('!'), slice.lastIndexOf('?'))
                if (lastBreak > 240) slice.substring(0, lastBreak + 1) else slice.substringBeforeLast(' ', slice) + "."
            } else {
                trimmed
            }

            // If the selected AI brain already ended naturally with a question, avoid tacking on boilerplate
            if (bounded.endsWith("?")) {
                return bounded
            }

            val withPunctuation = when {
                bounded.isBlank() -> ""
                bounded.last() in setOf('.', '!', '?') -> bounded
                else -> "$bounded."
            }

            val invite = when {
                isEnglish -> when {
                    styleLower.contains("formal") || styleLower.contains("sopan") ->
                        "Is there anything else you need, $cleanUser?"
                    styleLower.contains("tegas") || styleLower.contains("ringkas") ->
                        "Anything else?"
                    else ->
                        "Anything else you want to do, $cleanUser?"
                }
                traitLower.contains("tsundere") ->
                    "Ada lagi yang mau kamu minta nggak nih, $cleanUser?"
                styleLower.contains("gaul") || styleLower.contains("humor") ->
                    "Ada lagi nggak nih, $cleanUser?"
                styleLower.contains("sopan") || styleLower.contains("formal") ->
                    "Apakah ada lagi yang perlu saya bantu, $cleanUser?"
                styleLower.contains("tegas") || styleLower.contains("ringkas") ->
                    "Ada perintah lagi?"
                styleLower.contains("ekspresif") || styleLower.contains("hangat") ->
                    "Mau lanjut ngapain lagi nih, $cleanUser?"
                else ->
                    "Ada lagi yang mau dibantu, $cleanUser?"
            }
            return if (withPunctuation.isNotBlank()) "$withPunctuation $invite" else invite
        }

        fun looksLikeInterimReply(text: String): Boolean {
            val lower = text.trim().lowercase()
            if (lower.isBlank()) return true
            return lower.startsWith("sebentar") ||
                lower.startsWith("tunggu") ||
                lower.contains("aku buka dulu") ||
                lower.contains("saya buka dulu") ||
                lower.contains("sedang membuka") ||
                lower.contains("coba kubuka")
        }
    }

    private var lastSleepModeState: Boolean = false

    init {
        startHeartbeatMonitor()
        scope.launch {
            combine(settingsFlow, voiceEngine.systemRingerProfile) { s, ringer ->
                s to ringer
            }.collect { (s, ringer) ->
                val silentState = SettingsRepository.evaluateEffectiveSilentState(s, ringer)
                if (silentState.isEffectiveSilent && voiceEngine.isSpeaking.value) {
                    voiceEngine.stopSpeaking()
                }
                if (s.sleepModeEnabled && !lastSleepModeState) {
                    lastSleepModeState = true
                    enterSleepModeRuntime()
                } else if (!s.sleepModeEnabled && lastSleepModeState) {
                    lastSleepModeState = false
                    if (!_isRunning.value && !voiceEngine.isListening.value && !voiceEngine.isSpeaking.value) {
                        _currentMood.value = OrbMood.IDLE
                        _statusBanner.value = "Siap membantu"
                    }
                }
            }
        }
    }

    private fun shouldSpeakRepliesNow(settings: AndeeSettings): Boolean =
        SettingsRepository.shouldSpeakReplies(settings, voiceEngine.refreshSystemRingerProfile())

    private fun shouldSpeakNotificationNow(settings: AndeeSettings): Boolean =
        SettingsRepository.shouldSpeakNotificationSummary(settings, voiceEngine.refreshSystemRingerProfile())

    private fun enterSleepModeRuntime() {
        postTaskSessionToken++
        overlayAutoDismissJob?.cancel()
        followUpListenJob?.cancel()
        micCountdownJob?.cancel()
        notificationJob?.cancel()
        pendingConfirmationDeferred?.let { prev ->
            if (!prev.isCompleted) prev.complete(OverlayDecision.Cancelled)
        }
        pendingConfirmationDeferred = null
        activeRunJob?.cancel()
        activeRunJob = null
        AndeeAccessibilityService.instance?.stopVoiceCommandCapture()
        voiceEngine.stopListening()
        voiceEngine.stopSpeaking()
        _isRunning.value = false
        _screenOverlayState.value = ScreenControlOverlayState.Hidden
        _currentMood.value = OrbMood.SLEEPY
        _statusBanner.value = "Mode Tidur aktif • A.S.U sedang nonaktif"
    }

    fun setMood(mood: OrbMood) {
        _currentMood.value = mood
    }

    fun dismissScreenOverlay() {
        postTaskSessionToken++
        overlayAutoDismissJob?.cancel()
        followUpListenJob?.cancel()
        micCountdownJob?.cancel()
        pendingConfirmationDeferred?.let { deferred ->
            if (!deferred.isCompleted) deferred.complete(OverlayDecision.Cancelled)
        }
        pendingConfirmationDeferred = null
        _screenOverlayState.value = ScreenControlOverlayState.Hidden
    }

    fun finishTaskConfirmation(announce: Boolean = false) {
        postTaskSessionToken++
        overlayAutoDismissJob?.cancel()
        followUpListenJob?.cancel()
        micCountdownJob?.cancel()
        val deferred = pendingConfirmationDeferred
        if (deferred != null && !deferred.isCompleted) {
            pendingConfirmationDeferred = null
            deferred.complete(OverlayDecision.Cancelled)
        }
        AndeeAccessibilityService.instance?.stopVoiceCommandCapture()
        voiceEngine.stopListening()
        _screenOverlayState.value = ScreenControlOverlayState.Hidden
        _currentMood.value = OrbMood.SUCCESS
        _statusBanner.value = "Tugas selesai"
        val settings = settingsFlow.value
        if (announce && shouldSpeakRepliesNow(settings)) {
            val closing = if (settings.voiceLocaleTag.startsWith("en", ignoreCase = true)) {
                "Alright ${settings.userCallName}, task finished."
            } else {
                "Siap ${settings.userCallName}, selesai ya."
            }
            voiceEngine.speak(
                text = closing,
                localeTag = settings.voiceLocaleTag,
                rate = settings.speechRate,
                pitch = settings.speechPitch,
                voicePreset = settings.voicePreset,
                customVoiceName = settings.customTtsVoiceName
            )
        }
        scope.launch {
            delay(1600L)
            if (!_isRunning.value && !voiceEngine.isListening.value && !voiceEngine.isSpeaking.value) {
                if (settingsFlow.value.sleepModeEnabled) {
                    _currentMood.value = OrbMood.SLEEPY
                    _statusBanner.value = "Mode Tidur aktif • A.S.U sedang nonaktif"
                } else {
                    _currentMood.value = OrbMood.IDLE
                    _statusBanner.value = "Siap membantu"
                }
            }
        }
    }

    fun resolveOverlayConfirmation(decision: OverlayDecision) {
        postTaskSessionToken++
        overlayAutoDismissJob?.cancel()
        followUpListenJob?.cancel()
        micCountdownJob?.cancel()
        val deferred = pendingConfirmationDeferred
        if (deferred != null && !deferred.isCompleted) {
            pendingConfirmationDeferred = null
            deferred.complete(decision)
            return
        }
        val currentState = _screenOverlayState.value
        if (decision is OverlayDecision.Cancelled) {
            finishTaskConfirmation(announce = false)
            return
        }
        _screenOverlayState.value = ScreenControlOverlayState.Hidden
        if (currentState is ScreenControlOverlayState.RequestingHelpOrConfirm &&
            currentState.isPostControlFollowUp &&
            decision is OverlayDecision.FollowUpInstruction &&
            decision.instruction.isNotBlank()
        ) {
            if (isFinishCommand(decision.instruction)) {
                finishTaskConfirmation(announce = true)
            } else {
                submitTurn(decision.instruction, TurnTrigger.FLOATING_ORB)
            }
        }
    }

    fun triggerOverlayVoiceFollowUp() {
        overlayAutoDismissJob?.cancel()
        followUpListenJob?.cancel()
        micCountdownJob?.cancel()
        val deferred = pendingConfirmationDeferred
        val settings = settingsFlow.value
        if (deferred != null && !deferred.isCompleted) {
            _currentMood.value = OrbMood.LISTENING
            _statusBanner.value = "Mendengarkan bantuan lanjutan..."
            val onVoiceResult: (String) -> Unit = { spoken ->
                pendingConfirmationDeferred = null
                if (isFinishCommand(spoken)) {
                    deferred.complete(OverlayDecision.Cancelled)
                } else {
                    deferred.complete(OverlayDecision.FollowUpInstruction(spoken))
                }
            }
            val onVoiceErr: (String) -> Unit = {
                _statusBanner.value = "Silakan pilih konfirmasi atau ucapkan ulang"
            }
            val accessibilityService = AndeeAccessibilityService.instance
            if (accessibilityService != null) {
                accessibilityService.startVoiceCommandCapture(
                    localeTag = settings.voiceLocaleTag,
                    onCommandCaptured = onVoiceResult,
                    onError = onVoiceErr
                )
            } else {
                voiceEngine.startListening(
                    localeTag = settings.voiceLocaleTag,
                    preferBluetoothMic = settings.preferBluetoothMic,
                    onFinalResult = onVoiceResult,
                    onErrorMessage = onVoiceErr
                )
            }
            return
        }

        val current = _screenOverlayState.value
        if (current is ScreenControlOverlayState.RequestingHelpOrConfirm && current.isPostControlFollowUp) {
            voiceEngine.stopSpeaking()
            val token = ++postTaskSessionToken
            val timeoutSeconds = settings.followUpMicTimeoutSeconds.coerceIn(5, 45)
            openTimedFollowUpMicWindow(timeoutSeconds = timeoutSeconds, sessionToken = token)
            return
        }

        _screenOverlayState.value = ScreenControlOverlayState.Hidden
        startVoiceTurn(onPermissionMissing = {
            _statusBanner.value = "Izin mikrofon diperlukan untuk perintah suara lanjutan."
        })
    }

    suspend fun requestOverlayConfirmation(
        title: String,
        message: String,
        confirmLabel: String = "Ya, Lanjutkan"
    ): OverlayDecision {
        overlayAutoDismissJob?.cancel()
        val settings = settingsFlow.value
        val activePkg = AndeeAccessibilityService.lastActivePackage.value
            .substringAfterLast('.')
            .ifBlank { "Layar Aktif" }
        val deferred = CompletableDeferred<OverlayDecision>()
        pendingConfirmationDeferred?.let { prev ->
            if (!prev.isCompleted) prev.complete(OverlayDecision.Cancelled)
        }
        pendingConfirmationDeferred = deferred
        _currentMood.value = OrbMood.ALERT
        _statusBanner.value = "Menunggu konfirmasi di overlay layar..."
        _screenOverlayState.value = ScreenControlOverlayState.RequestingHelpOrConfirm(
            requestId = UUID.randomUUID().toString().take(8),
            agentName = settings.agentCallName.ifBlank { "A.S.U" },
            title = title,
            message = message,
            targetApp = activePkg,
            confirmLabel = confirmLabel.ifBlank { "Ya, Lanjutkan" },
            cancelLabel = "Batalkan",
            isPostControlFollowUp = false
        )

        if (shouldSpeakRepliesNow(settings)) {
            voiceEngine.speak(
                text = message,
                localeTag = settings.voiceLocaleTag,
                rate = settings.speechRate,
                pitch = settings.speechPitch,
                voicePreset = settings.voicePreset,
                customVoiceName = settings.customTtsVoiceName
            )
        }

        return try {
            deferred.await()
        } finally {
            pendingConfirmationDeferred = null
            if (_isRunning.value && settings.screenControlOverlayEnabled) {
                _screenOverlayState.value = ScreenControlOverlayState.Controlling(
                    agentName = settings.agentCallName.ifBlank { "A.S.U" },
                    currentAction = "Melanjutkan kendali layar...",
                    targetApp = activePkg,
                    step = activeStepForOverlay,
                    maxSteps = activeMaxStepsForOverlay
                )
            } else {
                _screenOverlayState.value = ScreenControlOverlayState.Hidden
            }
        }
    }

    /**
     * Triggered by pressing the configured trigger button (Remapped Headset/Physical button or default Volume shortcut).
     * Speaks "Aku mendengarkanmu sekarang" and immediately opens voice command capture.
     */
    fun triggerVolumeShortcutVoiceCapture(
        sourceLabel: String = "Shortcut Tombol",
        inlineCommand: String? = null
    ) {
        if (settingsFlow.value.sleepModeEnabled) {
            _currentMood.value = OrbMood.SLEEPY
            _statusBanner.value = "Mode Tidur aktif • Bangunkan A.S.U terlebih dahulu"
            return
        }
        if (!inlineCommand.isNullOrBlank()) {
            submitTurn(inlineCommand, TurnTrigger.USER_VOICE)
            return
        }

        val perms = permissions.readCurrentStatus()
        if (!perms.microphoneGranted) {
            _currentMood.value = OrbMood.WORRIED
            _statusBanner.value = "$sourceLabel: butuh izin mikrofon!"
            return
        }

        postTaskSessionToken++
        overlayAutoDismissJob?.cancel()
        followUpListenJob?.cancel()
        micCountdownJob?.cancel()
        pendingConfirmationDeferred?.let { prev ->
            if (!prev.isCompleted) prev.complete(OverlayDecision.Cancelled)
        }
        pendingConfirmationDeferred = null
        activeRunJob?.cancel()
        activeRunJob = null
        _isRunning.value = false
        AndeeAccessibilityService.instance?.stopVoiceCommandCapture()
        voiceEngine.stopListening()
        voiceEngine.stopSpeaking()

        val settings = settingsFlow.value
        val promptText = if (settings.voiceLocaleTag.startsWith("en", ignoreCase = true)) {
            "I am listening to you now"
        } else {
            "Aku mendengarkanmu sekarang"
        }

        _currentMood.value = OrbMood.LISTENING
        _statusBanner.value = "$sourceLabel: $promptText"

        if (settings.screenControlOverlayEnabled) {
            _screenOverlayState.value = ScreenControlOverlayState.Controlling(
                agentName = settings.agentCallName.ifBlank { "A.S.U" },
                currentAction = "$promptText — silakan ucapkan perintah...",
                targetApp = AndeeAccessibilityService.lastActivePackage.value
                    .substringAfterLast('.')
                    .ifBlank { sourceLabel.take(24) },
                step = 1,
                maxSteps = 1
            )
        }

        if (shouldSpeakRepliesNow(settings)) {
            voiceEngine.speakAndThen(
                text = promptText,
                localeTag = settings.voiceLocaleTag,
                rate = settings.speechRate,
                pitch = settings.speechPitch,
                voicePreset = settings.voicePreset,
                customVoiceName = settings.customTtsVoiceName,
                timeoutFallbackMs = 3600L
            ) {
                if (_screenOverlayState.value is ScreenControlOverlayState.Controlling) {
                    _screenOverlayState.value = ScreenControlOverlayState.Hidden
                }
                startVoiceTurn(onPermissionMissing = {
                    _statusBanner.value = "Izin mikrofon diperlukan untuk perintah suara."
                })
            }
        } else {
            if (_screenOverlayState.value is ScreenControlOverlayState.Controlling) {
                _screenOverlayState.value = ScreenControlOverlayState.Hidden
            }
            startVoiceTurn(onPermissionMissing = {
                _statusBanner.value = "Izin mikrofon diperlukan untuk perintah suara."
            })
        }
    }

    fun stopCurrentExecution() {
        postTaskSessionToken++
        overlayAutoDismissJob?.cancel()
        followUpListenJob?.cancel()
        micCountdownJob?.cancel()
        pendingConfirmationDeferred?.let { prev ->
            if (!prev.isCompleted) prev.complete(OverlayDecision.Cancelled)
        }
        pendingConfirmationDeferred = null
        activeRunJob?.cancel()
        activeRunJob = null
        AndeeAccessibilityService.instance?.stopVoiceCommandCapture()
        voiceEngine.stopListening()
        voiceEngine.stopSpeaking()
        _isRunning.value = false
        _screenOverlayState.value = ScreenControlOverlayState.Hidden
        _currentMood.value = OrbMood.ALERT
        _statusBanner.value = "Eksekusi dihentikan oleh pengguna"
        scope.launch {
            repository.logTimeline(
                source = "Orb",
                summary = "Dihentikan",
                detail = "Pengguna menghentikan aksi aktif melalui kontrol Orb/Overlay.",
                status = "STOPPED"
            )
            delay(1500)
            if (!_isRunning.value) {
                _currentMood.value = OrbMood.IDLE
                _statusBanner.value = "Siap membantu"
            }
        }
    }

    fun startVoiceTurn(onPermissionMissing: () -> Unit) {
        if (settingsFlow.value.sleepModeEnabled) {
            _currentMood.value = OrbMood.SLEEPY
            _statusBanner.value = "Mode Tidur aktif • Bangunkan A.S.U untuk bicara"
            return
        }
        val perms = permissions.readCurrentStatus()
        if (!perms.microphoneGranted) {
            _currentMood.value = OrbMood.WORRIED
            _statusBanner.value = "Butuh izin mikrofon untuk mendengar suaramu"
            onPermissionMissing()
            return
        }

        _currentMood.value = OrbMood.LISTENING
        _statusBanner.value = "Mendengarkan suaramu..."
        val settings = settingsFlow.value
        val onFinal: (String) -> Unit = { spokenText ->
            submitTurn(spokenText, TurnTrigger.USER_VOICE)
        }
        val onErr: (String) -> Unit = { err ->
            _currentMood.value = OrbMood.CONFUSED
            _statusBanner.value = err
            scope.launch {
                delay(2000)
                if (!_isRunning.value) {
                    _currentMood.value = OrbMood.IDLE
                    _statusBanner.value = "Siap membantu"
                }
            }
        }

        val accessibilityService = AndeeAccessibilityService.instance
        if (accessibilityService != null) {
            accessibilityService.startVoiceCommandCapture(
                localeTag = settings.voiceLocaleTag,
                onCommandCaptured = onFinal,
                onError = onErr
            )
        } else {
            voiceEngine.startListening(
                localeTag = settings.voiceLocaleTag,
                preferBluetoothMic = settings.preferBluetoothMic,
                onFinalResult = onFinal,
                onErrorMessage = onErr
            )
        }
    }

    /**
     * Captures a spoken reply specifically for a detected notification and submits a reply turn.
     */
    fun startVoiceNotificationReply(
        notification: DetectedNotification,
        onPermissionMissing: () -> Unit
    ) {
        if (settingsFlow.value.sleepModeEnabled) {
            _currentMood.value = OrbMood.SLEEPY
            _statusBanner.value = "Mode Tidur aktif • Bangunkan A.S.U untuk membalas notifikasi"
            return
        }
        val perms = permissions.readCurrentStatus()
        if (!perms.microphoneGranted) {
            _currentMood.value = OrbMood.WORRIED
            _statusBanner.value = "Butuh izin mikrofon untuk mendikte balasan"
            onPermissionMissing()
            return
        }

        _currentMood.value = OrbMood.LISTENING
        _statusBanner.value = "Sebutkan balasan untuk ${notification.title}..."
        val settings = settingsFlow.value
        val onFinal: (String) -> Unit = { spokenReply ->
            submitTurn(
                userPrompt = "Balas notifikasi id ${notification.id} dari ${notification.title} (${notification.appName}) dengan pesan: $spokenReply",
                trigger = TurnTrigger.USER_VOICE
            )
        }
        val onErr: (String) -> Unit = { err ->
            _currentMood.value = OrbMood.CONFUSED
            _statusBanner.value = err
        }

        val accessibilityService = AndeeAccessibilityService.instance
        if (accessibilityService != null) {
            accessibilityService.startVoiceCommandCapture(
                localeTag = settings.voiceLocaleTag,
                onCommandCaptured = onFinal,
                onError = onErr
            )
        } else {
            voiceEngine.startListening(
                localeTag = settings.voiceLocaleTag,
                preferBluetoothMic = settings.preferBluetoothMic,
                onFinalResult = onFinal,
                onErrorMessage = onErr
            )
        }
    }

    /**
     * Triggered automatically by AndeeAccessibilityService when TYPE_NOTIFICATION_STATE_CHANGED
     * detects a new meaningful notification. Summarizes it with Gemini AI and optionally speaks it.
     */
    fun onNotificationDetected(notification: DetectedNotification) {
        if (settingsFlow.value.sleepModeEnabled) return
        notificationJob?.cancel()
        notificationJob = notificationScope.launch {
            try {
                val settings = settingsFlow.value
                if (settings.sleepModeEnabled) return@launch
                if (!settings.autoSummarizeNotifications) {
                    repository.logTimeline(
                        source = "ACCESSIBILITY_NOTIF",
                        summary = "${notification.appName}: ${notification.title}",
                        detail = notification.text.ifBlank { notification.subText },
                        status = "OK"
                    )
                    return@launch
                }

                if (!_isRunning.value && !voiceEngine.isListening.value) {
                    _currentMood.value = OrbMood.ALERT
                    _statusBanner.value = "Meringkas notifikasi ${notification.appName} dengan Gemini..."
                }

                val result = brain.summarizeNotification(notification, settings)
                NotificationActionHub.updateSummary(
                    notificationId = notification.id,
                    summary = result.summary,
                    urgency = result.urgency
                )

                val quickHint = if (notification.actions.isNotEmpty()) {
                    notification.actions.joinToString(", ") { it.label }
                } else {
                    "Balas, Arsipkan, Buka"
                }

                appendMessage(
                    ChatBubbleItem(
                        id = "notif_${notification.id}",
                        isUser = false,
                        text = "${result.summary}\n\nAksi cepat suara: ucapkan \"Balas ...\" atau \"Arsipkan\" ($quickHint).",
                        thought = "Deteksi notifikasi Accessibility (${notification.appName}, urgensi ${result.urgency})",
                        mood = OrbMood.ALERT
                    )
                )

                repository.logTimeline(
                    source = "ACCESSIBILITY_NOTIF",
                    summary = "${notification.appName} (${result.urgency})",
                    detail = result.summary,
                    status = "OK"
                )

                if (shouldSpeakNotificationNow(settings) &&
                    !_isRunning.value &&
                    !voiceEngine.isListening.value
                ) {
                    _currentMood.value = OrbMood.SPEAKING
                    _statusBanner.value = "Membacakan ringkasan notifikasi..."
                    voiceEngine.speak(
                        text = result.summary,
                        localeTag = settings.voiceLocaleTag,
                        rate = settings.speechRate,
                        pitch = settings.speechPitch,
                        voicePreset = settings.voicePreset,
                        customVoiceName = settings.customTtsVoiceName
                    )
                }

                delay(2400L)
                if (!_isRunning.value && !voiceEngine.isListening.value && !voiceEngine.isSpeaking.value) {
                    if (settingsFlow.value.sleepModeEnabled) {
                        _currentMood.value = OrbMood.SLEEPY
                        _statusBanner.value = "Mode Tidur aktif • A.S.U sedang nonaktif"
                    } else {
                        _currentMood.value = OrbMood.IDLE
                        _statusBanner.value = "Siap membantu"
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                repository.logTimeline(
                    source = "ACCESSIBILITY_NOTIF",
                    summary = "Ringkas notifikasi gagal",
                    detail = e.localizedMessage ?: e.javaClass.simpleName,
                    status = "WARN"
                )
            }
        }
    }

    fun scanCurrentScreen(onPermissionMissing: (() -> Unit)? = null) {
        if (settingsFlow.value.sleepModeEnabled) {
            _currentMood.value = OrbMood.SLEEPY
            _statusBanner.value = "Mode Tidur aktif • Bangunkan A.S.U untuk memindai layar"
            return
        }
        val service = AndeeAccessibilityService.instance
        if (service == null || !permissions.isAccessibilityEnabled()) {
            _currentMood.value = OrbMood.WORRIED
            _statusBanner.value = "Aktifkan Accessibility Service untuk scan layar"
            appendMessage(
                ChatBubbleItem(
                    id = "scan_perm_${System.currentTimeMillis()}",
                    isUser = false,
                    text = "Untuk memindai layar dan merangkum halaman browser, aktifkan Accessibility Service di tab Karakter & Izin terlebih dahulu ya.",
                    mood = OrbMood.WORRIED
                )
            )
            onPermissionMissing?.invoke()
            return
        }

        postTaskSessionToken++
        followUpListenJob?.cancel()
        micCountdownJob?.cancel()
        overlayAutoDismissJob?.cancel()
        activeRunJob?.cancel()
        service.stopVoiceCommandCapture()
        voiceEngine.stopListening()
        voiceEngine.stopSpeaking()

        activeRunJob = scope.launch {
            _isRunning.value = true
            _currentMood.value = OrbMood.FOCUSED
            _statusBanner.value = "Memindai layar aktif..."
            var capturedBitmap: android.graphics.Bitmap? = null

            try {
                val settings = settingsFlow.value
                val agentName = settings.agentCallName.ifBlank { "A.S.U" }
                val userName = settings.userCallName.ifBlank { "Bos" }

                // Capture Accessibility snapshot, browser URL bar, and visual screenshot BEFORE showing scan overlay
                val activePkg = service.readCurrentActivePackage()
                val shortAppName = activePkg.substringAfterLast('.').ifBlank { "Layar Aktif" }
                val urlHint = service.readBrowserUrlHint()
                val screenSnapshot = service.readScreenSnapshot(maxNodes = 140, maxTextChars = 280)
                capturedBitmap = service.captureResizedScreenBitmap(maxDimensionPx = 1080)

                val isBrowser = ScreenScanAnalyzer.isBrowserPackage(activePkg) || urlHint != null
                val detectedUrl = urlHint ?: ScreenScanAnalyzer.extractUrlFromScreenSnapshot(screenSnapshot, isBrowser)

                if (settings.screenControlOverlayEnabled) {
                    _screenOverlayState.value = ScreenControlOverlayState.Controlling(
                        agentName = agentName,
                        currentAction = if (detectedUrl != null) {
                            "Membaca artikel dari link..."
                        } else {
                            "Menganalisa layar $shortAppName..."
                        },
                        targetApp = shortAppName,
                        step = 1,
                        maxSteps = 2
                    )
                }

                val fetchedArticle = if (!detectedUrl.isNullOrBlank()) {
                    _statusBanner.value = "Mengambil isi artikel dari link..."
                    WebBrowserTool.fetchArticleForSummary(detectedUrl)
                } else null

                _currentMood.value = OrbMood.THINKING
                _statusBanner.value = if (fetchedArticle?.isSuccess == true) {
                    "Merangkum halaman dengan AI..."
                } else {
                    "Menganalisa layar dengan AI..."
                }
                if (settings.screenControlOverlayEnabled) {
                    _screenOverlayState.value = ScreenControlOverlayState.Controlling(
                        agentName = agentName,
                        currentAction = if (fetchedArticle?.isSuccess == true) {
                            "Merangkum artikel dengan AI..."
                        } else {
                            "Menganalisa konten layar dengan AI..."
                        },
                        targetApp = shortAppName,
                        step = 2,
                        maxSteps = 2
                    )
                }

                val scanContext = ScannedScreenContext(
                    activePackage = activePkg,
                    isBrowserApp = isBrowser,
                    detectedUrl = detectedUrl,
                    screenSnapshot = screenSnapshot
                )

                val result = brain.analyzeScannedScreen(
                    scanContext = scanContext,
                    fetchedArticle = fetchedArticle,
                    screenBitmap = capturedBitmap,
                    settings = settings
                )

                val userLogText = if (!result.detectedUrl.isNullOrBlank()) {
                    "Scan layar & rangkum link: ${result.detectedUrl}"
                } else {
                    "Scan & analisa layar ($shortAppName)"
                }
                appendMessage(
                    ChatBubbleItem(
                        id = "u_scan_${System.currentTimeMillis()}",
                        isUser = true,
                        text = userLogText
                    )
                )

                val bubbleText = buildString {
                    appendLine(result.headline)
                    if (!result.detectedUrl.isNullOrBlank()) {
                        appendLine("Link: ${result.detectedUrl}")
                    }
                    appendLine()
                    append(result.summary)
                }.trim()

                appendMessage(
                    ChatBubbleItem(
                        id = "a_scan_${System.currentTimeMillis()}",
                        isUser = false,
                        text = bubbleText,
                        mood = result.mood
                    )
                )

                repository.logTimeline(
                    source = "SCREEN_SCAN",
                    summary = result.headline.take(48),
                    detail = result.detectedUrl ?: shortAppName,
                    status = "OK"
                )

                _currentMood.value = result.mood
                _statusBanner.value = result.headline.take(48)

                val overlayTitle = if (result.isBrowserArticle) {
                    "Ringkasan Artikel — ${result.headline}"
                } else {
                    "Analisa Layar — ${result.headline}"
                }

                _isRunning.value = false
                if (settings.continuousFollowUpConfirmEnabled && pendingConfirmationDeferred == null) {
                    startPostTaskConfirmationAndListen(
                        agentName = agentName,
                        userName = userName,
                        targetApp = shortAppName,
                        spokenSummary = result.summary,
                        settings = settings,
                        customTitle = overlayTitle,
                        spokenSummaryForTts = result.spokenScript,
                        badgeUrl = result.detectedUrl
                    )
                } else {
                    _screenOverlayState.value = ScreenControlOverlayState.RequestingHelpOrConfirm(
                        requestId = "scan_${System.currentTimeMillis()}",
                        agentName = agentName,
                        title = overlayTitle,
                        message = result.summary,
                        targetApp = shortAppName,
                        confirmLabel = "Dengarkan",
                        cancelLabel = "Selesai",
                        isPostControlFollowUp = true,
                        isContinuousListening = false,
                        postTaskPhase = PostTaskVoicePhase.MIC_WINDOW_EXPIRED,
                        badgeUrl = result.detectedUrl
                    )
                    if (shouldSpeakRepliesNow(settings)) {
                        _currentMood.value = OrbMood.SPEAKING
                        voiceEngine.speak(
                            text = result.spokenScript,
                            localeTag = settings.voiceLocaleTag,
                            rate = settings.speechRate,
                            pitch = settings.speechPitch,
                            voicePreset = settings.voicePreset,
                            customVoiceName = settings.customTtsVoiceName
                        )
                    }
                }
            } catch (e: CancellationException) {
                _screenOverlayState.value = ScreenControlOverlayState.Hidden
                throw e
            } catch (e: Exception) {
                _screenOverlayState.value = ScreenControlOverlayState.Hidden
                val msg = "Maaf, gagal memindai layar: ${e.localizedMessage ?: "Kesalahan tidak diketahui"}"
                _currentMood.value = OrbMood.ERROR
                _statusBanner.value = "Scan layar gagal"
                appendMessage(
                    ChatBubbleItem(
                        id = "e_scan_${System.currentTimeMillis()}",
                        isUser = false,
                        text = msg,
                        mood = OrbMood.ERROR
                    )
                )
            } finally {
                runCatching { capturedBitmap?.recycle() }
                _isRunning.value = false
            }
        }
    }

    fun toggleFloatingLearningMode(onPermissionMissing: (() -> Unit)? = null) {
        val currentState = skillLearningRecorder.state.value
        if (currentState.isSaving) return

        if (currentState.isRecording) {
            val captured = skillLearningRecorder.stopAndTakeSteps()
            if (captured.isEmpty()) {
                skillLearningRecorder.finishSaving(null)
                _currentMood.value = OrbMood.CONFUSED
                _statusBanner.value = "Belum ada langkah yang terekam"
                val settings = settingsFlow.value
                if (shouldSpeakRepliesNow(settings)) {
                    voiceEngine.speak(
                        text = "Belum ada tombol atau geseran layar yang terekam.",
                        localeTag = settings.voiceLocaleTag,
                        rate = settings.speechRate,
                        pitch = settings.speechPitch,
                        voicePreset = settings.voicePreset,
                        customVoiceName = settings.customTtsVoiceName
                    )
                }
                return
            }

            _currentMood.value = OrbMood.THINKING
            _statusBanner.value = "Menyusun ${captured.size} langkah menjadi Skill..."
            scope.launch {
                val settings = settingsFlow.value
                val savedName = try {
                    val candidate = withContext(Dispatchers.IO) {
                        AgentBrain.synthesizeSkillFromRecordedSteps(
                            steps = captured,
                            settings = settings,
                            brain = brain
                        )
                    }
                    withContext(Dispatchers.IO) {
                        repository.upsertSkill(
                            name = candidate.name,
                            triggerPhrase = candidate.triggerPhrase,
                            targetPackage = candidate.targetPackage,
                            stepsSummary = candidate.stepsSummary,
                            toolSequenceJson = candidate.toolSequenceJson,
                            isAutoLearned = false
                        )
                        repository.logTimeline(
                            source = "SKILL_LEARN",
                            summary = "Skill dipelajari: ${candidate.name}",
                            detail = candidate.stepsSummary,
                            status = "OK"
                        )
                    }
                    appendMessage(
                        ChatBubbleItem(
                            id = "skill_learn_${System.currentTimeMillis()}",
                            isUser = false,
                            text = "Skill baru '${candidate.name}' (${captured.size} langkah) berhasil direkam dari layarmu dan disimpan di tab Skills:\n${candidate.stepsSummary}",
                            mood = OrbMood.PROUD
                        )
                    )
                    _currentMood.value = OrbMood.PROUD
                    _statusBanner.value = "Skill '${candidate.name}' tersimpan!"
                    if (shouldSpeakRepliesNow(settings)) {
                        voiceEngine.speak(
                            text = "Skill ${candidate.name} dengan ${captured.size} langkah sudah kuingat dan disimpan.",
                            localeTag = settings.voiceLocaleTag,
                            rate = settings.speechRate,
                            pitch = settings.speechPitch,
                            voicePreset = settings.voicePreset,
                            customVoiceName = settings.customTtsVoiceName
                        )
                    }
                    candidate.name
                } catch (e: Exception) {
                    _currentMood.value = OrbMood.ERROR
                    _statusBanner.value = "Gagal menyimpan skill: ${e.localizedMessage}"
                    null
                } finally {
                    delay(1400L)
                    if (!_isRunning.value && !voiceEngine.isListening.value && !voiceEngine.isSpeaking.value) {
                        _currentMood.value = if (settingsFlow.value.sleepModeEnabled) OrbMood.SLEEPY else OrbMood.IDLE
                    }
                }
                skillLearningRecorder.finishSaving(savedName)
            }
            return
        }

        if (settingsFlow.value.sleepModeEnabled) {
            _currentMood.value = OrbMood.SLEEPY
            _statusBanner.value = "Mode Tidur aktif • Bangunkan A.S.U untuk belajar"
            return
        }

        val service = AndeeAccessibilityService.instance
        if (service == null || !permissions.isAccessibilityEnabled()) {
            _currentMood.value = OrbMood.WORRIED
            _statusBanner.value = "Aktifkan Accessibility Service untuk Mode Belajar"
            appendMessage(
                ChatBubbleItem(
                    id = "learn_perm_${System.currentTimeMillis()}",
                    isUser = false,
                    text = "Untuk merekam tombol, geseran, dan langkah di layar sebagai Skill, aktifkan Accessibility Service di tab Karakter & Izin dulu ya.",
                    mood = OrbMood.WORRIED
                )
            )
            onPermissionMissing?.invoke()
            return
        }

        val activePkg = service.readCurrentActivePackage()
        val appLabel = service.resolveAppLabelForLearning(activePkg)
        val screenHint = service.readCompactScreenTitleForLearning()
        skillLearningRecorder.startRecording(
            initialPackage = activePkg,
            initialAppLabel = appLabel,
            screenContextHint = screenHint
        )
        _currentMood.value = OrbMood.FOCUSED
        _statusBanner.value = "Mode Belajar aktif • Tekan tombol atau geser layar, lalu ketuk Orb saat selesai"
        val settings = settingsFlow.value
        if (shouldSpeakRepliesNow(settings)) {
            voiceEngine.speak(
                text = "Mode belajar aktif. Silakan lakukan langkah di layar, nanti kusimpan sebagai skill.",
                localeTag = settings.voiceLocaleTag,
                rate = settings.speechRate,
                pitch = settings.speechPitch,
                voicePreset = settings.voicePreset,
                customVoiceName = settings.customTtsVoiceName
            )
        }
    }

    fun cancelFloatingLearningMode() {
        skillLearningRecorder.cancelRecording()
        if (!_isRunning.value) {
            _currentMood.value = if (settingsFlow.value.sleepModeEnabled) OrbMood.SLEEPY else OrbMood.IDLE
            _statusBanner.value = "Mode Belajar dibatalkan"
        }
    }

    fun runSkill(skill: AgentSkillEntity) {
        val svc = AndeeAccessibilityService.instance
        val friendlyTarget = if (skill.targetPackage.isNotBlank() && svc != null) {
            AppLauncherHelper.resolveAppLabel(svc, skill.targetPackage)
        } else null
        val cleanPrompt = buildString {
            append("Jalankan skill '${skill.name}': ${skill.triggerPhrase}.")
            if (skill.stepsSummary.isNotBlank()) {
                append(" Alur langkah: ${skill.stepsSummary}.")
            }
            if (skill.targetPackage.isNotBlank()) {
                val appDesc = friendlyTarget?.let { "$it (${skill.targetPackage})" } ?: skill.targetPackage
                append(" Aplikasi target: $appDesc.")
            }
            if (skill.toolSequenceJson.isNotBlank() && skill.toolSequenceJson.trim() != "[]") {
                append(" Referensi urutan tool terekam: ${skill.toolSequenceJson.take(1600)}.")
            }
        }
        submitTurn(
            userPrompt = cleanPrompt,
            trigger = TurnTrigger.USER_TEXT,
            manualSkillId = skill.id,
            skillTargetPackage = skill.targetPackage.trim().takeIf { it.isNotBlank() }
        )
    }

    fun submitTurn(
        userPrompt: String,
        trigger: TurnTrigger = TurnTrigger.USER_TEXT,
        manualSkillId: Long? = null,
        skillTargetPackage: String? = null
    ) {
        val cleanPrompt = userPrompt.trim()
        if (cleanPrompt.isEmpty()) return

        val currentSettings = settingsFlow.value
        if (currentSettings.sleepModeEnabled) {
            _currentMood.value = OrbMood.SLEEPY
            _statusBanner.value = "Mode Tidur aktif • A.S.U sedang nonaktif"
            if (trigger == TurnTrigger.USER_TEXT) {
                appendMessage(
                    ChatBubbleItem(
                        id = "u_${System.currentTimeMillis()}",
                        isUser = true,
                        text = cleanPrompt
                    )
                )
                appendMessage(
                    ChatBubbleItem(
                        id = "a_sleep_${System.currentTimeMillis()}",
                        isUser = false,
                        text = "Zzz... ${currentSettings.agentCallName} sedang dalam Mode Tidur / Nonaktif. Ketuk tombol 'Bangunkan' untuk mengaktifkan kembali.",
                        mood = OrbMood.SLEEPY
                    )
                )
            }
            return
        }

        postTaskSessionToken++
        followUpListenJob?.cancel()
        micCountdownJob?.cancel()
        overlayAutoDismissJob?.cancel()
        activeRunJob?.cancel()
        AndeeAccessibilityService.instance?.stopVoiceCommandCapture()
        voiceEngine.stopListening()
        voiceEngine.stopSpeaking()
        activeRunJob = scope.launch {
            executeTurnInternal(
                cleanPrompt = cleanPrompt,
                trigger = trigger,
                manualSkillId = manualSkillId,
                skillTargetPackage = skillTargetPackage,
                suppressVoiceAndFollowUp = false
            )
        }
    }

    suspend fun submitTurnAndAwait(
        userPrompt: String,
        trigger: TurnTrigger = TurnTrigger.USER_VOICE
    ): Result<String> {
        val cleanPrompt = userPrompt.trim()
        if (cleanPrompt.isEmpty()) {
            return Result.failure(IllegalArgumentException("Instruksi untuk mode Orb kosong."))
        }
        val currentSettings = settingsFlow.value
        if (currentSettings.sleepModeEnabled) {
            return Result.failure(IllegalStateException("${currentSettings.agentCallName} sedang dalam Mode Tidur / Nonaktif."))
        }

        val deferred = CompletableDeferred<Result<String>>()
        postTaskSessionToken++
        followUpListenJob?.cancel()
        micCountdownJob?.cancel()
        overlayAutoDismissJob?.cancel()
        activeRunJob?.cancel()
        AndeeAccessibilityService.instance?.stopVoiceCommandCapture()
        voiceEngine.stopListening()
        voiceEngine.stopSpeaking()

        val job = scope.launch {
            try {
                val res = executeTurnInternal(
                    cleanPrompt = cleanPrompt,
                    trigger = trigger,
                    manualSkillId = null,
                    skillTargetPackage = null,
                    suppressVoiceAndFollowUp = true
                )
                deferred.complete(res)
            } catch (c: CancellationException) {
                deferred.complete(Result.failure(c))
                throw c
            } catch (t: Throwable) {
                deferred.complete(Result.failure(t))
            }
        }
        activeRunJob = job
        job.invokeOnCompletion { err ->
            if (!deferred.isCompleted) {
                deferred.complete(Result.failure(err ?: IllegalStateException("Tugas mode Orb dibatalkan.")))
            }
        }
        return deferred.await()
    }

    private suspend fun executeTurnInternal(
        cleanPrompt: String,
        trigger: TurnTrigger,
        manualSkillId: Long? = null,
        skillTargetPackage: String? = null,
        suppressVoiceAndFollowUp: Boolean = false
    ): Result<String> {
        _isRunning.value = true
        _currentMood.value = OrbMood.THINKING
        _statusBanner.value = "Memahami pesanmu..."

        if (trigger == TurnTrigger.USER_TEXT ||
            trigger == TurnTrigger.USER_VOICE ||
            trigger == TurnTrigger.FLOATING_ORB
        ) {
            appendMessage(
                ChatBubbleItem(
                    id = "u_${System.currentTimeMillis()}",
                    isUser = true,
                    text = cleanPrompt
                )
            )
        }

        val stepHistory = mutableListOf<String>()
        val allToolLogs = mutableListOf<String>()
        val executedSuccessCalls = mutableListOf<AgentToolCall>()
        var finalReply = ""
        var lastThought = ""
        var finalMood = OrbMood.HAPPY
        var usedScreenControlTool = false
        var resultOutcome: Result<String> = Result.success("Tugas selesai diproses.")
        val screenControlTools = setOf(
            "open_app", "play_youtube", "playstore_install", "browser_search", "open_url",
            "tap_node", "tap_xy", "long_press", "drag_drop", "drag_node", "swipe",
            "type_text", "fill_secret", "scroll", "scroll_and_tap", "tap_first_result",
            "wait_and_read", "global_action", "system_control", "ask_user_confirmation"
        )

        try {
            val settings = settingsFlow.value
            val agentName = settings.agentCallName.ifBlank { "A.S.U" }
            val userName = settings.userCallName.ifBlank { "Bos" }

            val fastHeadsetIntent = parseHeadsetVoiceCommand(cleanPrompt)
            if (fastHeadsetIntent != null) {
                val args = buildMap {
                    put("action", fastHeadsetIntent.action)
                    fastHeadsetIntent.activeSensing?.let { put("active_sensing", it.toString()) }
                }
                val call = AgentToolCall(toolName = "headset_mode", arguments = args)
                val res = comms.executeTool(call, trigger)
                val rawResultText = when (res) {
                    is ToolExecutionResult.Success -> res.output
                    is ToolExecutionResult.Failure -> res.error
                    is ToolExecutionResult.Denied -> res.guidance
                    is ToolExecutionResult.BlockedSecurity -> res.reason
                }
                val replyText = if (res is ToolExecutionResult.Success) {
                    brain.rephraseActionOutcomeNaturally(
                        userGoal = cleanPrompt,
                        actionOutcome = rawResultText,
                        currentPackage = "",
                        settings = settings
                    )
                } else {
                    rawResultText
                }
                allToolLogs.add("headset_mode: $rawResultText")
                finalReply = replyText
                finalMood = OrbMood.HAPPY
                appendMessage(
                    ChatBubbleItem(
                        id = "a_${System.currentTimeMillis()}",
                        isUser = false,
                        text = replyText,
                        thought = "Perintah langsung Mode Headset & Active Sensing",
                        toolLogs = allToolLogs,
                        mood = finalMood
                    )
                )
                _currentMood.value = finalMood
                _statusBanner.value = replyText.take(48)
                repository.logTimeline(
                    source = trigger.name,
                    summary = "Mode Headset",
                    detail = replyText,
                    status = "OK"
                )
                val shouldFollowUpHeadset = !suppressVoiceAndFollowUp &&
                    trigger != TurnTrigger.HEARTBEAT_TASK &&
                    trigger != TurnTrigger.NOTIFICATION_EVENT &&
                    settings.continuousFollowUpConfirmEnabled &&
                    pendingConfirmationDeferred == null
                if (shouldFollowUpHeadset) {
                    _isRunning.value = false
                    startPostTaskConfirmationAndListen(
                        agentName = agentName,
                        userName = userName,
                        targetApp = "Mode Headset",
                        spokenSummary = replyText,
                        settings = settings
                    )
                } else if (!suppressVoiceAndFollowUp && shouldSpeakRepliesNow(settings)) {
                    _currentMood.value = OrbMood.SPEAKING
                    voiceEngine.speak(
                        text = replyText,
                        localeTag = settings.voiceLocaleTag,
                        rate = settings.speechRate,
                        pitch = settings.speechPitch,
                        voicePreset = settings.voicePreset,
                        customVoiceName = settings.customTtsVoiceName
                    )
                }
                return Result.success(replyText)
            }

            val maxSteps = 14
            activeMaxStepsForOverlay = maxSteps
            val keywordMatchedMemoryIds = linkedSetOf<Long>()
            var lastStepHadFailure = false
            var prevScreenFingerprint: String? = null
            val executedStepRecords = mutableListOf<ExecutedStepRecord>()
            var consecutiveStagnantSteps = 0
            var consecutiveDuplicateBlocked = 0
            var consecutiveAdBlockedSteps = 0
            var lastSuccessfulOutput = ""

            val recentHistory = if (trigger == TurnTrigger.USER_TEXT ||
                trigger == TurnTrigger.USER_VOICE ||
                trigger == TurnTrigger.FLOATING_ORB
            ) {
                _messages.value.dropLast(1).takeLast(10)
            } else {
                _messages.value.takeLast(6)
            }

            val lastAssistantMessageText = recentHistory.lastOrNull { !it.isUser && it.id != "welcome" }?.text
            if (trigger == TurnTrigger.USER_TEXT ||
                trigger == TurnTrigger.USER_VOICE ||
                trigger == TurnTrigger.FLOATING_ORB
            ) {
                val detectedPostal = TimeLocationReferenceHelper.extractPostalCodeFromText(
                    userText = cleanPrompt,
                    lastAssistantMessage = lastAssistantMessageText
                )
                if (detectedPostal != null &&
                    (!detectedPostal.equals(settings.referencePostalCode, ignoreCase = true) ||
                        settings.referenceLocationSummary.isBlank())
                ) {
                    AndeeRuntime.resolveAndSavePostalLocationReference(
                        postalCode = detectedPostal,
                        countryCode = settings.referenceCountryCode
                    ).onSuccess { loc ->
                        allToolLogs.add("set_location_postal_code: Kode pos ${loc.postalCode} (${loc.displaySummary}) tersimpan ke Referensi & Notebook.")
                    }
                }
            }

            val isExternalRestricted =
                settings.brainMode == BrainMode.CUSTOM_OPENAI && settings.stripPrivateToolsForCustomEndpoint

            if (!skillTargetPackage.isNullOrBlank() && permissions.isAccessibilityEnabled()) {
                val svc = AndeeAccessibilityService.instance
                if (svc != null && !AndeeAccessibilityService.lastActivePackage.value.equals(skillTargetPackage, ignoreCase = true)) {
                    val launchRes = AppLauncherHelper.launchApp(svc, skillTargetPackage)
                    if (launchRes.launched) {
                        usedScreenControlTool = true
                        allToolLogs.add("open_app: ${launchRes.detail}")
                        stepHistory.add("[SKILL TARGET DIBUKA: ${launchRes.detail}]")
                        delay(750L)
                    }
                }
            }

            for (step in 1..maxSteps) {
                activeStepForOverlay = step
                _currentMood.value = if (step == 1) OrbMood.THINKING else OrbMood.FOCUSED
                val stepMsg = if (step == 1 && !usedScreenControlTool) {
                    "$agentName sedang berpikir..."
                } else {
                    "Langkah $step: membaca konteks layar..."
                }
                _statusBanner.value = stepMsg

                if (usedScreenControlTool && settings.screenControlOverlayEnabled) {
                    val activePkg = AndeeAccessibilityService.lastActivePackage.value
                        .substringAfterLast('.')
                        .ifBlank { "Layar Aktif" }
                    _screenOverlayState.value = ScreenControlOverlayState.Controlling(
                        agentName = agentName,
                        currentAction = "Menganalisa langkah $step...",
                        targetApp = activePkg,
                        step = step,
                        maxSteps = maxSteps
                    )
                }

                var rawScreenSnapshot = if (permissions.isAccessibilityEnabled()) {
                    AndeeAccessibilityService.instance?.readScreenSnapshot(publishIndex = true)
                        ?: "Layanan Aksesibilitas belum tersambung."
                } else {
                    "Izin Accessibility Service belum aktif. Arahkan pengguna jika perintah membutuhkan kontrol layar."
                }

                var preAdReport = ScreenAdDetector.analyzeSnapshot(rawScreenSnapshot)
                if (usedScreenControlTool &&
                    preAdReport.hasFullScreenOrBlockingAd &&
                    preAdReport.skipOrCloseCandidates.any { it.priority >= 80 } &&
                    trigger != TurnTrigger.HEARTBEAT_TASK &&
                    trigger != TurnTrigger.NOTIFICATION_EVENT
                ) {
                    val dismissedLabel = AndeeAccessibilityService.instance?.dismissVisibleAdIfPossible()
                    if (dismissedLabel != null) {
                        val adSkipNote = "Iklan terdeteksi dan otomatis dilewati ('$dismissedLabel')."
                        allToolLogs.add(adSkipNote)
                        stepHistory.add(adSkipNote)
                        delay(500L)
                        rawScreenSnapshot = AndeeAccessibilityService.instance?.readScreenSnapshot(publishIndex = true)
                            ?: rawScreenSnapshot
                        preAdReport = ScreenAdDetector.analyzeSnapshot(rawScreenSnapshot)
                    }
                }

                val currentFingerprint = ScreenAwarenessTracker.computeScreenFingerprint(rawScreenSnapshot)
                val currentPackage = ScreenAwarenessTracker.extractActivePackage(rawScreenSnapshot)

                if (step > 1 && prevScreenFingerprint != null) {
                    if (currentFingerprint == prevScreenFingerprint && usedScreenControlTool) {
                        consecutiveStagnantSteps++
                        if (preAdReport.hasAnyAdSignals) {
                            consecutiveAdBlockedSteps++
                        }
                        stepHistory.add(
                            "[PERINGATAN STAGNASI x$consecutiveStagnantSteps: Layar belum berubah (${currentPackage.ifBlank { "aktif" }}). JANGAN ulangi aksi yang sama; ubah jalur, scroll/back, lewati iklan, atau minta bantuan pengguna.]"
                        )
                    } else {
                        consecutiveStagnantSteps = 0
                        if (!preAdReport.hasFullScreenOrBlockingAd) {
                            consecutiveAdBlockedSteps = 0
                        }
                        stepHistory.add("[STATUS LAYAR: Layar berubah ke package=${currentPackage.ifBlank { "unknown" }}]")
                    }
                } else if (preAdReport.hasFullScreenOrBlockingAd) {
                    consecutiveAdBlockedSteps++
                }
                prevScreenFingerprint = currentFingerprint

                val screenSnapshot = if (preAdReport.hasAnyAdSignals && preAdReport.promptSummary.isNotBlank()) {
                    "$rawScreenSnapshot\n\n${preAdReport.promptSummary}"
                } else {
                    rawScreenSnapshot
                }

                val memorySelection = if (isExternalRestricted) {
                    com.example.data.RelevantMemorySelection(emptyList(), emptyList())
                } else {
                    repository.getRelevantMemoriesForBrain(
                        userGoal = cleanPrompt,
                        activePackage = currentPackage,
                        limit = 20
                    )
                }
                if (!isExternalRestricted) {
                    keywordMatchedMemoryIds.addAll(memorySelection.keywordMatchedIds)
                }
                val memories = memorySelection.memories
                val vaultLabels = if (isExternalRestricted) emptyList() else repository.getVaultLabelsForBrain()
                val skills = if (isExternalRestricted) {
                    emptyList()
                } else {
                    repository.getRelevantSkillsForBrain(
                        userGoal = cleanPrompt,
                        activePackage = currentPackage,
                        limit = 6
                    )
                }

                val useVision = trigger != TurnTrigger.HEARTBEAT_TASK &&
                    ScreenPerceptionHelper.shouldUseVisionFallback(
                        screenSnapshot = rawScreenSnapshot,
                        step = step,
                        lastStepFailed = lastStepHadFailure,
                        visionEnabled = settings.visionPerceptionEnabled
                    )
                val visionBitmap: Bitmap? = if (useVision && permissions.isAccessibilityEnabled()) {
                    AndeeAccessibilityService.instance?.captureResizedScreenBitmap(maxDimensionPx = 960)
                } else null

                val activeTurnSettings = settingsFlow.value
                val decision = try {
                    brain.think(
                        userGoal = cleanPrompt,
                        screenTreeSnapshot = screenSnapshot + AppKnowledge.blockFor(
                            AndeeAccessibilityService.instance?.assets,
                            ScreenAwarenessTracker.extractActivePackage(screenSnapshot)
                        ),
                        stepHistory = stepHistory,
                        memories = memories,
                        vaultLabels = vaultLabels,
                        trigger = trigger,
                        settings = activeTurnSettings,
                        conversationHistory = recentHistory,
                        skills = skills,
                        screenBitmap = visionBitmap
                    )
                } finally {
                    runCatching { visionBitmap?.recycle() }
                }

                _currentMood.value = decision.mood
                finalMood = decision.mood
                if (decision.thought.isNotBlank()) lastThought = decision.thought
                if (decision.spokenReply.isNotBlank()) finalReply = decision.spokenReply

                if (decision.toolCalls.isEmpty()) {
                    break
                }

                var hadPermissionDenial = false
                var stepHadFailure = false
                var needsReplanFromUserInput = false
                var executedAnyToolInStep = false
                var allBlockedByRedundancy = true
                var previousCallChangesScreen = false
                // Aksi yang efeknya dicek (layar berubah atau tidak) bila tidak membawa syarat sendiri.
                val effectCheckedTools = setOf(
                    "tap_node", "tap_xy", "long_press", "tap_first_result",
                    "scroll", "swipe", "drag_drop", "drag_node", "global_action"
                )
                // Aksi yang memang wajar membuat aplikasi aktif berganti.
                val appSwitchingTools = setOf(
                    "open_app", "open_url", "browser_search", "play_youtube", "playstore_install",
                    "global_action", "tap_first_result"
                )
                val screenChangingTools = setOf(
                    "tap_node", "tap_xy", "long_press", "tap_first_result", "scroll_and_tap",
                    "scroll", "swipe", "drag_drop", "drag_node", "global_action",
                    "open_app", "open_url", "browser_search", "play_youtube", "playstore_install"
                )

                for ((callIndex, rawCall) in decision.toolCalls.withIndex()) {
                    // Syarat tunggu per aksi (konsep do_steps Mika): expect / expect_gone / expect_app / wait_stable.
                    val stepCondition = StepConditions.parse(rawCall.arguments)
                    val call = StepConditions.strip(rawCall)
                    val hasMoreCalls = callIndex < decision.toolCalls.lastIndex
                    // Beberapa aksi dalam satu langkah: setelah aksi yang mengubah layar,
                    // tunggu layar diam dulu sebelum aksi berikutnya.
                    if (previousCallChangesScreen && call.toolName in screenControlTools) {
                        AndeeAccessibilityService.instance?.awaitUiIdle(
                            minWaitMs = 150L,
                            quietMs = 250L,
                            maxWaitMs = 1500L
                        )
                    }
                    val redundancyCheck = ScreenAwarenessTracker.shouldBlockRedundantCall(
                        call = call,
                        currentFingerprint = currentFingerprint,
                        recentRecords = executedStepRecords
                    )
                    if (redundancyCheck.shouldBlock) {
                        consecutiveDuplicateBlocked++
                        val skipLog = "[DILEWATI OTOMATIS: ${redundancyCheck.reason}]"
                        allToolLogs.add(skipLog)
                        stepHistory.add(skipLog)
                        continue
                    }
                    allBlockedByRedundancy = false
                    consecutiveDuplicateBlocked = 0

                    _currentMood.value = OrbMood.EXECUTING
                    _statusBanner.value = "Menjalankan ${call.toolName}..."

                    if (call.toolName in screenControlTools) {
                        usedScreenControlTool = true
                        if (settings.screenControlOverlayEnabled && call.toolName != "ask_user_confirmation") {
                            val activePkg = AndeeAccessibilityService.lastActivePackage.value
                                .substringAfterLast('.')
                                .ifBlank { "Layar Aktif" }
                            _screenOverlayState.value = ScreenControlOverlayState.Controlling(
                                agentName = agentName,
                                currentAction = formatToolActionLabel(call),
                                targetApp = activePkg,
                                step = step,
                                maxSteps = maxSteps
                            )
                        }
                    }

                    // Ask Mode / Mika Safety Guardrail check before executing sensitive device actions
                    val guardAssessment = SensitiveActionGuard.inspectToolCall(
                        call = call,
                        screenSnapshot = screenSnapshot,
                        safetyMode = settings.executionSafetyMode,
                        trigger = trigger
                    )
                    if (guardAssessment.requiresConfirmation) {
                        val confirmDecision = requestOverlayConfirmation(
                            title = guardAssessment.title,
                            message = guardAssessment.message,
                            confirmLabel = guardAssessment.confirmLabel
                        )
                        when (confirmDecision) {
                            is OverlayDecision.Cancelled -> {
                                val cancelMsg = "${call.toolName} DIBATALKAN PENGGUNA (${guardAssessment.category}): ${guardAssessment.title}"
                                allToolLogs.add(cancelMsg)
                                stepHistory.add(cancelMsg)
                                repository.logTimeline(
                                    source = trigger.name,
                                    summary = "${call.toolName} Dibatalkan",
                                    detail = guardAssessment.message,
                                    status = "CANCELLED"
                                )
                                finalReply = "Baik, aksi '${call.toolName}' dibatalkan demi keamananmu."
                                finalMood = OrbMood.ALERT
                                hadPermissionDenial = true
                                break
                            }
                            is OverlayDecision.FollowUpInstruction -> {
                                val note = "Pengguna memberi instruksi tambahan sebelum '${call.toolName}': ${confirmDecision.instruction}"
                                allToolLogs.add(note)
                                stepHistory.add(note)
                                needsReplanFromUserInput = true
                                break
                            }
                            OverlayDecision.Confirmed -> Unit
                        }
                    }

                    val effectSvc = AndeeAccessibilityService.instance
                    val actionMarker = effectSvc?.uiChangeMarker()
                    val pkgBefore = effectSvc?.currentActivePackage().orEmpty()

                    val result = comms.executeTool(call, trigger)

                    executedAnyToolInStep = true
                    previousCallChangesScreen = call.toolName in screenChangingTools
                    executedStepRecords.add(
                        ExecutedStepRecord(
                            step = step,
                            toolName = call.toolName,
                            signature = ScreenAwarenessTracker.normalizeCallSignature(call),
                            screenFingerprint = currentFingerprint,
                            succeeded = result is ToolExecutionResult.Success
                        )
                    )

                    val logText = when (result) {
                        is ToolExecutionResult.Success -> {
                            // Simpan versi "portabel": nomor elemen (#12) diganti teks/ID elemennya,
                            // karena nomor hanya berlaku untuk satu snapshot (penting untuk Skill & deteksi selesai).
                            executedSuccessCalls.add(toPortableCall(call))
                            lastSuccessfulOutput = result.output
                            "${call.toolName}: ${result.output}"
                        }
                        is ToolExecutionResult.Denied -> {
                            hadPermissionDenial = true
                            stepHadFailure = true
                            "${call.toolName} DITOLAK (${result.permissionName}): ${result.guidance}"
                        }
                        is ToolExecutionResult.BlockedSecurity -> {
                            stepHadFailure = true
                            "${call.toolName} DIBLOKIR KEAMANAN: ${result.reason}"
                        }
                        is ToolExecutionResult.Failure -> {
                            stepHadFailure = true
                            "${call.toolName} GAGAL: ${result.error}"
                        }
                    }
                    // --- Efek aksi & syarat tunggu (konsep ActionEffect + do_steps dari Mika) ---
                    var stopBatchReason: String? = null
                    val effectNote = StringBuilder()
                    if (result is ToolExecutionResult.Success && effectSvc != null && actionMarker != null) {
                        if (stepCondition != null) {
                            val outcome = StepConditions.await(stepCondition, effectSvc.screenProbe)
                            previousCallChangesScreen = false
                            if (outcome.met) {
                                effectNote.append(" ↳ ${outcome.detail} dalam ${outcome.waitedMs} ms.")
                            } else {
                                stepHadFailure = true
                                effectNote.append(" ↳ SYARAT TIDAK TERPENUHI setelah ${outcome.waitedMs} ms: ${outcome.detail}.")
                                stopBatchReason = "syarat aksi '${call.toolName}' tidak terpenuhi"
                            }
                        } else if (call.toolName in effectCheckedTools) {
                            effectSvc.awaitUiIdle(
                                minWaitMs = 200L,
                                quietMs = 250L,
                                maxWaitMs = 1500L,
                                expectChangeWithinMs = 700L
                            )
                            previousCallChangesScreen = false
                            if (effectSvc.uiChangedSince(actionMarker)) {
                                effectNote.append(" ↳ efek: layar berubah.")
                            } else {
                                effectNote.append(
                                    " ↳ efek: TIDAK TERDETEKSI PERUBAHAN LAYAR. Belum tentu gagal, tapi jangan ulangi aksi " +
                                        "yang sama persis; periksa layar dan pilih elemen/cara lain."
                                )
                                stopBatchReason = "aksi '${call.toolName}' tidak menimbulkan perubahan layar"
                            }
                        }
                        // Aplikasi berganti tanpa diduga di tengah rangkaian aksi → hentikan sisanya.
                        if (stopBatchReason == null && hasMoreCalls &&
                            call.toolName !in appSwitchingTools && stepCondition?.expectApp == null
                        ) {
                            val pkgAfter = effectSvc.currentActivePackage()
                            if (pkgBefore.isNotBlank() && pkgAfter.isNotBlank() && pkgAfter != pkgBefore &&
                                pkgAfter != "com.android.systemui"
                            ) {
                                effectNote.append(" ↳ aplikasi berganti dari $pkgBefore ke $pkgAfter.")
                                stopBatchReason = "aplikasi berganti tanpa diduga ke $pkgAfter"
                            }
                        }
                    } else if (result !is ToolExecutionResult.Success) {
                        stopBatchReason = "aksi '${call.toolName}' gagal"
                    }

                    val fullLog = logText + effectNote
                    allToolLogs.add(fullLog)
                    stepHistory.add(fullLog)

                    repository.logTimeline(
                        source = trigger.name,
                        summary = call.toolName,
                        detail = fullLog,
                        status = if (result is ToolExecutionResult.Success && stopBatchReason == null) "OK" else "WARN"
                    )

                    if (stopBatchReason != null && hasMoreCalls) {
                        val skipped = decision.toolCalls.size - callIndex - 1
                        val stopLog = "[SISA $skipped AKSI DI LANGKAH INI DIHENTIKAN: $stopBatchReason. " +
                            "Baca kondisi layar terbaru lalu rencanakan ulang.]"
                        allToolLogs.add(stopLog)
                        stepHistory.add(stopLog)
                        break
                    }
                }

                lastStepHadFailure = stepHadFailure

                if (hadPermissionDenial) {
                    break
                }
                if (needsReplanFromUserInput) {
                    continue
                }

                val navTools = setOf(
                    "open_app", "play_youtube", "playstore_install",
                    "browser_search", "open_url", "tap_node",
                    "tap_first_result", "scroll_and_tap"
                )
                val isNavStep = decision.toolCalls.any { it.toolName in navTools }
                val waitMs = if (isNavStep) 1000L else 550L

                val postRawSnapshot = if (executedAnyToolInStep && permissions.isAccessibilityEnabled() && usedScreenControlTool) {
                    val svc = AndeeAccessibilityService.instance
                    if (svc != null) {
                        // Tunggu layar diam (berbasis event Accessibility), bukan jeda tetap.
                        svc.awaitUiIdle(
                            minWaitMs = if (isNavStep) 250L else 200L,
                            quietMs = 300L,
                            maxWaitMs = if (isNavStep) 3000L else 1800L,
                            expectChangeWithinMs = if (isNavStep) 1200L else 0L
                        )
                    } else {
                        delay(waitMs)
                    }
                    svc?.readScreenSnapshot() ?: rawScreenSnapshot
                } else {
                    rawScreenSnapshot
                }
                val postPkg = ScreenAwarenessTracker.extractActivePackage(postRawSnapshot)
                val postAdReport = ScreenAdDetector.analyzeSnapshot(postRawSnapshot)

                if (postAdReport.hasFullScreenOrBlockingAd) {
                    consecutiveAdBlockedSteps++
                } else if (!postAdReport.hasAnyAdSignals) {
                    consecutiveAdBlockedSteps = 0
                }

                val autoCompletedReply = ScreenAwarenessTracker.detectCompletedGoalReply(
                    userGoal = cleanPrompt,
                    executedSuccessCalls = executedSuccessCalls,
                    lastSuccessfulOutput = lastSuccessfulOutput,
                    currentPackage = postPkg,
                    adReport = postAdReport
                )
                if (autoCompletedReply != null &&
                    (decision.isDone || (executedSuccessCalls.isNotEmpty() &&
                        ScreenAwarenessTracker.isTerminalHighLevelTool(executedSuccessCalls.last().toolName)))
                ) {
                    val needsNaturalRephrase = !decision.isDone ||
                        finalReply.isBlank() ||
                        looksLikeInterimReply(finalReply)
                    finalReply = if (needsNaturalRephrase) {
                        brain.rephraseActionOutcomeNaturally(
                            userGoal = cleanPrompt,
                            actionOutcome = autoCompletedReply,
                            currentPackage = postPkg,
                            settings = settings
                        )
                    } else {
                        finalReply
                    }
                    finalMood = OrbMood.SUCCESS
                    break
                }

                if ((allBlockedByRedundancy && executedSuccessCalls.isNotEmpty() && !postAdReport.hasFullScreenOrBlockingAd) ||
                    (consecutiveDuplicateBlocked >= 2 && executedSuccessCalls.isNotEmpty())
                ) {
                    if (finalReply.isBlank() || looksLikeInterimReply(finalReply)) {
                        finalReply = if (lastSuccessfulOutput.isNotBlank()) {
                            brain.rephraseActionOutcomeNaturally(
                                userGoal = cleanPrompt,
                                actionOutcome = lastSuccessfulOutput,
                                currentPackage = postPkg,
                                settings = settings
                            )
                        } else {
                            AgentBrain.humanizeToolOutcomeFallback("Selesai!", settings)
                        }
                    }
                    finalMood = OrbMood.SUCCESS
                    break
                }

                val isInteractiveTurn = trigger != TurnTrigger.HEARTBEAT_TASK && trigger != TurnTrigger.NOTIFICATION_EVENT
                val stuckOnAd = consecutiveAdBlockedSteps >= 2 && postAdReport.hasFullScreenOrBlockingAd
                val stuckOnScreen = consecutiveStagnantSteps >= 2 && (stepHadFailure || allBlockedByRedundancy)
                if (isInteractiveTurn && (stuckOnAd || stuckOnScreen) && step < maxSteps) {
                    val helpTitle = if (stuckOnAd) "Bantuan Lewati Iklan" else "Butuh Arahan Lanjutan"
                    val helpMsg = if (stuckOnAd) {
                        "Ada iklan yang menghalangi layar dan belum bisa dilewati otomatis. Tolong bantu tutup iklannya atau beri tahu jalur alternatif yang kamu mau."
                    } else {
                        "Layar tampak tidak berubah setelah beberapa percobaan. Mau aku coba lagi, atau kamu bisa beri tahu langkah penggantinya."
                    }
                    val helpDecision = requestOverlayConfirmation(
                        title = helpTitle,
                        message = helpMsg,
                        confirmLabel = "Coba Lagi"
                    )
                    when (helpDecision) {
                        is OverlayDecision.Cancelled -> {
                            finalReply = "Baik, tugas dihentikan sementara. Panggil aku kapan saja kalau ingin dilanjutkan."
                            finalMood = OrbMood.ALERT
                            break
                        }
                        is OverlayDecision.FollowUpInstruction -> {
                            val hint = "Bantuan pengguna saat macet/iklan: ${helpDecision.instruction}"
                            allToolLogs.add(hint)
                            stepHistory.add(hint)
                            consecutiveStagnantSteps = 0
                            consecutiveAdBlockedSteps = 0
                            consecutiveDuplicateBlocked = 0
                            continue
                        }
                        OverlayDecision.Confirmed -> {
                            stepHistory.add("Pengguna membantu di layar dan memilih Coba Lagi. Baca layar terbaru lalu lanjutkan.")
                            consecutiveStagnantSteps = 0
                            consecutiveAdBlockedSteps = 0
                            consecutiveDuplicateBlocked = 0
                            continue
                        }
                    }
                }

                if (decision.isDone) {
                    break
                }
                if (!executedAnyToolInStep || !usedScreenControlTool) {
                    delay(waitMs)
                }
            }

            val displayReply = if (finalReply.isNotBlank()) {
                finalReply
            } else if (lastSuccessfulOutput.isNotBlank()) {
                brain.rephraseActionOutcomeNaturally(
                    userGoal = cleanPrompt,
                    actionOutcome = lastSuccessfulOutput,
                    currentPackage = AndeeAccessibilityService.lastActivePackage.value,
                    settings = settings
                )
            } else {
                AgentBrain.humanizeToolOutcomeFallback("Selesai!", settings)
            }
            resultOutcome = Result.success(displayReply)

            appendMessage(
                ChatBubbleItem(
                    id = "a_${System.currentTimeMillis()}",
                    isUser = false,
                    text = displayReply,
                    thought = lastThought.takeIf { it.isNotBlank() && allToolLogs.isNotEmpty() },
                    toolLogs = allToolLogs,
                    mood = finalMood
                )
            )

            _currentMood.value = finalMood
            _statusBanner.value = if (allToolLogs.isEmpty()) "Siap membantu" else "Tugas selesai"

            repository.logTimeline(
                source = trigger.name,
                summary = cleanPrompt.take(48),
                detail = displayReply,
                status = "OK"
            )

            val shouldRunAutoLearn = (trigger == TurnTrigger.USER_TEXT ||
                trigger == TurnTrigger.USER_VOICE ||
                trigger == TurnTrigger.FLOATING_ORB) &&
                settings.autoLearnToNotebook &&
                !(settings.brainMode == BrainMode.CUSTOM_OPENAI && settings.stripPrivateToolsForCustomEndpoint)
            val snapshotLogs = allToolLogs.toList()
            val snapshotMatchedIds = keywordMatchedMemoryIds.toList()
            val snapshotSuccessCalls = executedSuccessCalls.toList()
            val shouldDistillSkill = settings.autoLearnSkills &&
                manualSkillId == null &&
                snapshotSuccessCalls.size >= 2 &&
                (trigger == TurnTrigger.USER_TEXT || trigger == TurnTrigger.USER_VOICE || trigger == TurnTrigger.FLOATING_ORB) &&
                !(settings.brainMode == BrainMode.CUSTOM_OPENAI && settings.stripPrivateToolsForCustomEndpoint)
            val latestPkgForSkill = AndeeAccessibilityService.lastActivePackage.value
            val turnSkillSucceeded = manualSkillId != null &&
                finalMood != OrbMood.ERROR &&
                snapshotLogs.none { it.contains("GAGAL") || it.contains("DITOLAK") }

            val shouldCheckAutoLearning = shouldRunAutoLearn &&
                AgentBrain.shouldAttemptAutoLearning(cleanPrompt, snapshotLogs, lastAssistantMessageText)

            if (snapshotMatchedIds.isNotEmpty() ||
                manualSkillId != null ||
                shouldCheckAutoLearning ||
                shouldDistillSkill
            ) {
                scope.launch(Dispatchers.IO) {
                    runCatching {
                        if (manualSkillId != null) {
                            repository.recordSkillExecution(manualSkillId, succeeded = turnSkillSucceeded)
                        }
                        if (snapshotMatchedIds.isNotEmpty()) {
                            repository.recordMemoryUsage(snapshotMatchedIds)
                        }
                        if (shouldCheckAutoLearning) {
                            val existingNotes = repository.getRelevantMemoriesForBrain(
                                userGoal = cleanPrompt,
                                activePackage = latestPkgForSkill,
                                limit = 16
                            ).memories
                            val learned = brain.extractLearningsFromTurn(
                                userGoal = cleanPrompt,
                                assistantReply = displayReply,
                                toolLogs = snapshotLogs,
                                existingMemories = existingNotes,
                                settings = settingsFlow.value,
                                lastAssistantMessage = lastAssistantMessageText
                            )
                            for (item in learned) {
                                repository.upsertLearnedMemory(
                                    title = item.title,
                                    content = item.content,
                                    category = item.category,
                                    isPinned = item.isPinned
                                )
                            }
                        }
                        if (shouldDistillSkill) {
                            val skillCandidate = AgentBrain.synthesizeSkillFromTurn(
                                userGoal = cleanPrompt,
                                executedCalls = snapshotSuccessCalls,
                                targetPackage = latestPkgForSkill,
                                settings = settings,
                                brain = brain
                            )
                            if (skillCandidate != null) {
                                repository.upsertSkill(
                                    name = skillCandidate.name,
                                    triggerPhrase = skillCandidate.triggerPhrase,
                                    targetPackage = skillCandidate.targetPackage,
                                    stepsSummary = skillCandidate.stepsSummary,
                                    toolSequenceJson = skillCandidate.toolSequenceJson
                                )
                            }
                        }
                    }
                }
            }

            val shouldConfirmFollowUp = !suppressVoiceAndFollowUp &&
                trigger != TurnTrigger.HEARTBEAT_TASK &&
                trigger != TurnTrigger.NOTIFICATION_EVENT &&
                settings.continuousFollowUpConfirmEnabled &&
                pendingConfirmationDeferred == null

            if (shouldConfirmFollowUp) {
                val activePkg = if (usedScreenControlTool) {
                    AndeeAccessibilityService.lastActivePackage.value
                        .substringAfterLast('.')
                        .ifBlank { "Layar Terkontrol" }
                } else {
                    agentName
                }
                _isRunning.value = false
                startPostTaskConfirmationAndListen(
                    agentName = agentName,
                    userName = userName,
                    targetApp = activePkg,
                    spokenSummary = displayReply,
                    settings = settings
                )
            } else {
                _screenOverlayState.value = ScreenControlOverlayState.Hidden
                if (!suppressVoiceAndFollowUp &&
                    shouldSpeakRepliesNow(settings) &&
                    trigger != TurnTrigger.HEARTBEAT_TASK
                ) {
                    _currentMood.value = OrbMood.SPEAKING
                    voiceEngine.speak(
                        text = displayReply,
                        localeTag = settings.voiceLocaleTag,
                        rate = settings.speechRate,
                        pitch = settings.speechPitch,
                        voicePreset = settings.voicePreset,
                        customVoiceName = settings.customTtsVoiceName
                    )
                }
            }
        } catch (e: CancellationException) {
            _screenOverlayState.value = ScreenControlOverlayState.Hidden
            resultOutcome = Result.failure(e)
            throw e
        } catch (e: Exception) {
            _screenOverlayState.value = ScreenControlOverlayState.Hidden
            val msg = "Maaf, terjadi kendala pada Otak AI: ${e.localizedMessage ?: "Kesalahan tidak diketahui"}"
            resultOutcome = Result.failure(e)
            _currentMood.value = OrbMood.ERROR
            _statusBanner.value = "Terjadi kesalahan"
            appendMessage(
                ChatBubbleItem(
                    id = "e_${System.currentTimeMillis()}",
                    isUser = false,
                    text = msg,
                    toolLogs = allToolLogs,
                    mood = OrbMood.ERROR
                )
            )
            repository.logTimeline(
                source = trigger.name,
                summary = "Error Otak AI",
                detail = e.localizedMessage ?: e.javaClass.simpleName,
                status = "ERROR"
            )
        } finally {
            _isRunning.value = false
            delay(2400L)
            val curOverlay = _screenOverlayState.value
            if (!_isRunning.value &&
                !voiceEngine.isListening.value &&
                !voiceEngine.isSpeaking.value &&
                curOverlay !is ScreenControlOverlayState.RequestingHelpOrConfirm
            ) {
                _currentMood.value = OrbMood.IDLE
                _statusBanner.value = "Siap membantu"
            }
        }
        return resultOutcome
    }

    private fun startPostTaskConfirmationAndListen(
        agentName: String,
        userName: String,
        targetApp: String,
        spokenSummary: String,
        settings: AndeeSettings,
        customTitle: String? = null,
        spokenSummaryForTts: String? = null,
        badgeUrl: String? = null
    ) {
        overlayAutoDismissJob?.cancel()
        followUpListenJob?.cancel()
        micCountdownJob?.cancel()
        AndeeAccessibilityService.instance?.stopVoiceCommandCapture()
        voiceEngine.stopListening()

        val sessionToken = ++postTaskSessionToken
        val micGranted = permissions.readCurrentStatus().microphoneGranted
        val timeoutSeconds = settings.followUpMicTimeoutSeconds.coerceIn(5, 45)
        val shouldReadResultFirst = shouldSpeakRepliesNow(settings)

        _currentMood.value = if (shouldReadResultFirst) OrbMood.SPEAKING else OrbMood.HAPPY
        _statusBanner.value = if (shouldReadResultFirst) {
            "Membacakan hasil & menanyakan bantuan lanjutan..."
        } else if (micGranted) {
            "Ada yang bisa saya bantu lagi? ($timeoutSeconds dtk)"
        } else {
            "Ada lagi yang bisa saya bantu? Ketuk Selesai bila cukup"
        }

        _screenOverlayState.value = ScreenControlOverlayState.RequestingHelpOrConfirm(
            requestId = "post_${System.currentTimeMillis()}",
            agentName = agentName,
            title = customTitle ?: "$agentName — Ada lagi yang bisa saya bantu?",
            message = spokenSummary.trim().ifBlank {
                "$userName, ada lagi yang bisa saya bantu?"
            },
            targetApp = targetApp,
            confirmLabel = "Dengarkan",
            cancelLabel = "Selesai",
            isPostControlFollowUp = true,
            isContinuousListening = false,
            postTaskPhase = if (shouldReadResultFirst) {
                PostTaskVoicePhase.READING_RESULT
            } else {
                PostTaskVoicePhase.LISTENING_FOLLOW_UP
            },
            remainingMicSeconds = timeoutSeconds,
            totalMicSeconds = timeoutSeconds,
            badgeUrl = badgeUrl
        )

        if (shouldReadResultFirst) {
            val speechScript = buildNaturalPostTaskSpeechScript(
                spokenSummary = spokenSummaryForTts ?: spokenSummary,
                settings = settings
            )
            voiceEngine.speakAndThen(
                text = speechScript,
                localeTag = settings.voiceLocaleTag,
                rate = settings.speechRate,
                pitch = settings.speechPitch,
                voicePreset = settings.voicePreset,
                customVoiceName = settings.customTtsVoiceName,
                timeoutFallbackMs = null,
                postSpeakSettleMs = 350L
            ) {
                if (sessionToken != postTaskSessionToken || _isRunning.value) return@speakAndThen
                val cur = _screenOverlayState.value
                if (cur !is ScreenControlOverlayState.RequestingHelpOrConfirm || !cur.isPostControlFollowUp) {
                    return@speakAndThen
                }
                if (micGranted) {
                    openTimedFollowUpMicWindow(timeoutSeconds = timeoutSeconds, sessionToken = sessionToken)
                } else {
                    _screenOverlayState.value = cur.copy(
                        isContinuousListening = false,
                        postTaskPhase = PostTaskVoicePhase.MIC_WINDOW_EXPIRED,
                        remainingMicSeconds = 0
                    )
                    _currentMood.value = OrbMood.HAPPY
                    _statusBanner.value = "Izin mikrofon dibutuhkan untuk lanjut bicara"
                }
            }
        } else if (micGranted) {
            followUpListenJob = scope.launch {
                delay(280L)
                if (sessionToken == postTaskSessionToken && !_isRunning.value) {
                    openTimedFollowUpMicWindow(timeoutSeconds = timeoutSeconds, sessionToken = sessionToken)
                }
            }
        }
    }

    private fun openTimedFollowUpMicWindow(
        timeoutSeconds: Int,
        sessionToken: Long
    ) {
        if (sessionToken != postTaskSessionToken || _isRunning.value) return
        val cur = _screenOverlayState.value
        if (cur !is ScreenControlOverlayState.RequestingHelpOrConfirm || !cur.isPostControlFollowUp) return

        overlayAutoDismissJob?.cancel()
        followUpListenJob?.cancel()
        micCountdownJob?.cancel()

        val safeTimeout = timeoutSeconds.coerceIn(5, 45)
        if (!permissions.readCurrentStatus().microphoneGranted) {
            _screenOverlayState.value = cur.copy(
                isContinuousListening = false,
                postTaskPhase = PostTaskVoicePhase.MIC_WINDOW_EXPIRED,
                remainingMicSeconds = 0
            )
            _currentMood.value = OrbMood.WORRIED
            _statusBanner.value = "Izin mikrofon belum aktif."
            return
        }

        followUpDeadlineMs = System.currentTimeMillis() + safeTimeout * 1000L
        _currentMood.value = OrbMood.LISTENING
        _statusBanner.value = "Ada yang bisa saya bantu lagi? ($safeTimeout dtk) • Bicara atau katakan 'Selesai'"
        _screenOverlayState.value = cur.copy(
            isContinuousListening = true,
            postTaskPhase = PostTaskVoicePhase.LISTENING_FOLLOW_UP,
            remainingMicSeconds = safeTimeout,
            totalMicSeconds = safeTimeout
        )

        micCountdownJob = scope.launch {
            var graceTicksAfterZero = 0
            while (sessionToken == postTaskSessionToken && !_isRunning.value) {
                delay(500L)
                if (sessionToken != postTaskSessionToken || _isRunning.value) break
                val latest = _screenOverlayState.value
                if (latest !is ScreenControlOverlayState.RequestingHelpOrConfirm ||
                    !latest.isPostControlFollowUp ||
                    latest.postTaskPhase != PostTaskVoicePhase.LISTENING_FOLLOW_UP
                ) {
                    break
                }

                val remainingMs = followUpDeadlineMs - System.currentTimeMillis()
                if (remainingMs <= 0L) {
                    val userCurrentlySpeaking = voiceEngine.isListening.value &&
                        voiceEngine.partialTranscript.value.isNotBlank()
                    if (userCurrentlySpeaking && graceTicksAfterZero < 10) {
                        graceTicksAfterZero++
                        _statusBanner.value = "Menyelesaikan ucapanmu..."
                        continue
                    }

                    // Timed window ended: close mic cleanly
                    followUpListenJob?.cancel()
                    AndeeAccessibilityService.instance?.stopVoiceCommandCapture()
                    voiceEngine.stopListening()
                    _screenOverlayState.value = latest.copy(
                        isContinuousListening = false,
                        postTaskPhase = PostTaskVoicePhase.MIC_WINDOW_EXPIRED,
                        remainingMicSeconds = 0
                    )
                    _currentMood.value = OrbMood.HAPPY
                    _statusBanner.value = "Sesi mic aktif ($safeTimeout dtk) selesai"

                    overlayAutoDismissJob?.cancel()
                    overlayAutoDismissJob = scope.launch {
                        delay(4500L)
                        val stillExpired = _screenOverlayState.value as? ScreenControlOverlayState.RequestingHelpOrConfirm
                        if (sessionToken == postTaskSessionToken &&
                            stillExpired != null &&
                            stillExpired.postTaskPhase == PostTaskVoicePhase.MIC_WINDOW_EXPIRED &&
                            !_isRunning.value
                        ) {
                            _screenOverlayState.value = ScreenControlOverlayState.Hidden
                            _currentMood.value = OrbMood.IDLE
                            _statusBanner.value = "Siap membantu"
                        }
                    }
                    break
                } else {
                    val remainingSecs = ((remainingMs + 999L) / 1000L).toInt().coerceIn(1, safeTimeout)
                    if (latest.remainingMicSeconds != remainingSecs) {
                        _screenOverlayState.value = latest.copy(remainingMicSeconds = remainingSecs)
                        _statusBanner.value = "Ada yang bisa saya bantu lagi? ($remainingSecs dtk) • Bicara atau katakan 'Selesai'"
                    }
                }
            }
        }

        listenForTaskFollowUpLoop(attempt = 0, sessionToken = sessionToken)
    }

    private fun listenForTaskFollowUpLoop(attempt: Int, sessionToken: Long) {
        if (sessionToken != postTaskSessionToken || _isRunning.value) return
        val cur = _screenOverlayState.value
        if (cur !is ScreenControlOverlayState.RequestingHelpOrConfirm ||
            !cur.isPostControlFollowUp ||
            cur.postTaskPhase != PostTaskVoicePhase.LISTENING_FOLLOW_UP
        ) {
            return
        }
        if (System.currentTimeMillis() >= followUpDeadlineMs - 650L) return
        if (!permissions.readCurrentStatus().microphoneGranted) return

        val settings = settingsFlow.value
        _currentMood.value = OrbMood.LISTENING

        val onCaptured: (String) -> Unit = { spoken ->
            if (sessionToken == postTaskSessionToken) {
                val latest = _screenOverlayState.value
                if (latest is ScreenControlOverlayState.RequestingHelpOrConfirm && latest.isPostControlFollowUp) {
                    micCountdownJob?.cancel()
                    followUpListenJob?.cancel()
                    if (isFinishCommand(spoken)) {
                        finishTaskConfirmation(announce = true)
                    } else {
                        postTaskSessionToken++
                        _screenOverlayState.value = ScreenControlOverlayState.Hidden
                        submitTurn(spoken, TurnTrigger.FLOATING_ORB)
                    }
                }
            }
        }

        val onErr: (String) -> Unit = {
            if (sessionToken == postTaskSessionToken && !_isRunning.value) {
                val latest = _screenOverlayState.value
                val remainingMs = followUpDeadlineMs - System.currentTimeMillis()
                if (latest is ScreenControlOverlayState.RequestingHelpOrConfirm &&
                    latest.isPostControlFollowUp &&
                    latest.postTaskPhase == PostTaskVoicePhase.LISTENING_FOLLOW_UP &&
                    remainingMs > 1100L &&
                    attempt < 10
                ) {
                    followUpListenJob?.cancel()
                    followUpListenJob = scope.launch {
                        delay(350L)
                        listenForTaskFollowUpLoop(attempt + 1, sessionToken)
                    }
                }
            }
        }

        val accessibilityService = AndeeAccessibilityService.instance
        if (accessibilityService != null) {
            accessibilityService.startVoiceCommandCapture(
                localeTag = settings.voiceLocaleTag,
                onCommandCaptured = onCaptured,
                onError = onErr
            )
        } else {
            voiceEngine.startListening(
                localeTag = settings.voiceLocaleTag,
                preferBluetoothMic = settings.preferBluetoothMic,
                onFinalResult = onCaptured,
                onErrorMessage = onErr
            )
        }
    }

    private fun startHeartbeatMonitor() {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            while (true) {
                delay(60_000L)
                try {
                    val settings = settingsFlow.value
                    if (!settings.heartbeatEnabled || settings.sleepModeEnabled || _isRunning.value) continue

                    val tasks = repository.getEnabledScheduledTasks()
                    val now = System.currentTimeMillis()
                    val dueTask = tasks.firstOrNull { task ->
                        val last = task.lastRunAt ?: 0L
                        now - last >= task.intervalMinutes * 60_000L
                    }
                    if (dueTask != null) {
                        repository.markTaskExecuted(dueTask.id)
                        submitTurn(
                            userPrompt = "[HEARTBEAT PROAKTIF] ${dueTask.title}: ${dueTask.instruction}",
                            trigger = TurnTrigger.HEARTBEAT_TASK
                        )
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    android.util.Log.w("AgentOrchestrator", "Heartbeat check skipped due to error", t)
                }
            }
        }
    }

    private fun toPortableCall(call: AgentToolCall): AgentToolCall {
        val svc = AndeeAccessibilityService.instance ?: return call
        val refArgKeys = setOf("query", "target", "from_query", "to_query")
        var changed = false
        val mapped = call.arguments.mapValues { (key, value) ->
            if (key in refArgKeys) {
                val portable = svc.portableQueryForRef(value) ?: value
                if (portable != value) changed = true
                portable
            } else value
        }.filterKeys { it !in setOf("index", "element", "element_index", "target_index", "from_index", "to_index") }
        val indexArg = call.arguments["index"] ?: call.arguments["element"] ?: call.arguments["element_index"]
        val withIndexResolved = if (indexArg != null && mapped["query"].isNullOrBlank()) {
            val portable = svc.portableQueryForRef("#${indexArg.trim().removePrefix("#")}")
            if (portable != null && !portable.startsWith("#")) {
                changed = true
                mapped + ("query" to portable)
            } else mapped
        } else mapped
        return if (changed || withIndexResolved.size != call.arguments.size) call.copy(arguments = withIndexResolved) else call
    }

    private fun formatToolActionLabel(call: AgentToolCall): String {
        val target = (AndeeAccessibilityService.instance?.describeElementRef(
            call.arguments["query"] ?: call.arguments["index"]?.let { "#${it.trim().removePrefix("#")}" }
        ) ?: call.arguments.values.firstOrNull())?.take(28).orEmpty()
        return when (call.toolName) {
            "play_youtube" -> "Memutar YouTube: $target"
            "playstore_install" -> "Mengunduh di Play Store: $target"
            "browser_search" -> "Membuka browser: $target"
            "open_app" -> "Membuka aplikasi: $target"
            "tap_node", "tap_first_result" -> "Mengetuk: ${target.ifBlank { "hasil teratas" }}"
            "tap_xy" -> "Mengetuk koordinat layar"
            "type_text" -> "Mengetik teks otomatis..."
            "drag_drop", "drag_node" -> "Menyeret elemen layar..."
            "scroll", "scroll_and_tap" -> "Menggulir layar..."
            "system_control" -> "Mengatur sistem: $target"
            else -> "Menjalankan ${call.toolName}..."
        }
    }

    private fun appendMessage(item: ChatBubbleItem) {
        _messages.value = _messages.value + item
    }
}
