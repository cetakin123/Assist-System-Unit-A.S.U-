package com.example.device

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import com.example.core.ButtonPressType
import com.example.core.ButtonRecordingState
import com.example.core.HeadsetModeStatus
import com.example.core.RecordedButtonCandidate
import com.example.core.RemappedButtonConfig
import com.example.data.AndeeSettings
import com.example.data.SettingsRepository
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class KeyInputSource {
    ACCESSIBILITY,
    ACTIVITY,
    MEDIA_SESSION
}

data class TriggerEvaluation(
    val triggered: Boolean = false,
    val shouldConsumeEvent: Boolean = false,
    val triggerDescription: String = ""
)

/**
 * Pure, testable button gesture processor supporting both:
 * 1) Interactive Remap Recording (detects keyCode + SHORT_PRESS, MULTI_PRESS 2x/3x/..., or LONG_PRESS)
 * 2) Trigger Matching (replaces default Volume Up 3x / Up+Down shortcut when custom remap is active)
 *
 * Tuned for Bluetooth AVRCP/HFP headsets:
 * - Unifies Play / Pause / Play-Pause keycodes into one equivalence family so alternating
 *   Bluetooth Play & Pause events never drop multi-tap counts or miss triggers.
 * - Tolerates Bluetooth AVRCP hold jitter & slower inter-tap timing (1350ms window, 480ms hold).
 */
class ButtonGestureProcessor(
    private val multiTapWindowMs: Long = 1350L,
    private val defaultLongPressMs: Long = 480L
) {
    private var recDownKeyCode: Int = 0
    private var recDownAtMs: Long = 0L
    private var recLastTapKeyCode: Int = 0
    private var recLastTapAtMs: Long = 0L
    private var recTapCount: Int = 0
    private var recLongPressTriggered: Boolean = false

    private var activeRemapDownKey: Int = 0
    private var activeRemapDownAtMs: Long = 0L
    private var activeRemapLongFired: Boolean = false
    private val activeRemapTapTimes = ArrayDeque<Long>()

    private val defaultVolumeUpTimestamps = ArrayDeque<Long>()
    private var isDefaultVolUpDown: Boolean = false
    private var isDefaultVolDownDown: Boolean = false
    private var lastDefaultVolUpAt: Long = 0L
    private var lastDefaultVolDownAt: Long = 0L
    private var lastTriggerFiredAtMs: Long = 0L

    fun resetRecording() {
        recDownKeyCode = 0
        recDownAtMs = 0L
        recLastTapKeyCode = 0
        recLastTapAtMs = 0L
        recTapCount = 0
        recLongPressTriggered = false
    }

    fun resetTriggerState() {
        activeRemapDownKey = 0
        activeRemapDownAtMs = 0L
        activeRemapLongFired = false
        activeRemapTapTimes.clear()
        defaultVolumeUpTimestamps.clear()
        isDefaultVolUpDown = false
        isDefaultVolDownDown = false
    }

    fun onRecordKeyDown(
        keyCode: Int,
        nowMs: Long,
        repeatCount: Int = 0,
        isLongPressFlag: Boolean = false
    ): RecordedButtonCandidate? {
        if (!isRecordableKeyCode(keyCode)) return null
        val canonicalKey = canonicalRecordingKeyCode(keyCode)
        if (repeatCount == 0 || recDownKeyCode != canonicalKey) {
            recDownKeyCode = canonicalKey
            recDownAtMs = nowMs
            recLongPressTriggered = false
        }
        val heldMs = (nowMs - recDownAtMs).coerceAtLeast(0L)
        if (!recLongPressTriggered && (isLongPressFlag || repeatCount >= 4 || heldMs >= defaultLongPressMs)) {
            recLongPressTriggered = true
            recTapCount = 0
            recLastTapKeyCode = canonicalKey
            recLastTapAtMs = nowMs
            return RecordedButtonCandidate(
                keyCode = canonicalKey,
                keyLabel = keyLabelFor(canonicalKey),
                pressType = ButtonPressType.LONG_PRESS,
                tapCount = 1,
                holdDurationMs = heldMs.coerceAtLeast(defaultLongPressMs)
            )
        }
        return null
    }

    fun checkRecordingHoldTimeout(nowMs: Long): RecordedButtonCandidate? {
        if (recDownKeyCode == 0 || recLongPressTriggered) return null
        val heldMs = nowMs - recDownAtMs
        if (heldMs >= defaultLongPressMs) {
            recLongPressTriggered = true
            recTapCount = 0
            val code = recDownKeyCode
            return RecordedButtonCandidate(
                keyCode = code,
                keyLabel = keyLabelFor(code),
                pressType = ButtonPressType.LONG_PRESS,
                tapCount = 1,
                holdDurationMs = heldMs
            )
        }
        return null
    }

    fun onRecordKeyUp(keyCode: Int, nowMs: Long): RecordedButtonCandidate? {
        if (!isRecordableKeyCode(keyCode)) return null
        val canonicalKey = canonicalRecordingKeyCode(keyCode)
        val holdMs = if (recDownKeyCode == canonicalKey && recDownAtMs > 0L) {
            (nowMs - recDownAtMs).coerceAtLeast(0L)
        } else {
            0L
        }
        val wasLong = recLongPressTriggered || holdMs >= defaultLongPressMs
        recDownKeyCode = 0
        recDownAtMs = 0L
        recLongPressTriggered = false

        if (wasLong) {
            recLastTapKeyCode = 0
            recTapCount = 0
            return RecordedButtonCandidate(
                keyCode = canonicalKey,
                keyLabel = keyLabelFor(canonicalKey),
                pressType = ButtonPressType.LONG_PRESS,
                tapCount = 1,
                holdDurationMs = holdMs.coerceAtLeast(defaultLongPressMs)
            )
        }

        if (recLastTapKeyCode == canonicalKey && (nowMs - recLastTapAtMs) <= multiTapWindowMs) {
            recTapCount = (recTapCount + 1).coerceAtMost(6)
        } else {
            recLastTapKeyCode = canonicalKey
            recTapCount = 1
        }
        recLastTapAtMs = nowMs
        val pressType = if (recTapCount >= 2) ButtonPressType.MULTI_PRESS else ButtonPressType.SHORT_PRESS
        return RecordedButtonCandidate(
            keyCode = canonicalKey,
            keyLabel = keyLabelFor(canonicalKey),
            pressType = pressType,
            tapCount = recTapCount,
            holdDurationMs = holdMs
        )
    }

    fun onRecordMultipleTap(keyCode: Int, count: Int, nowMs: Long): RecordedButtonCandidate? {
        if (!isRecordableKeyCode(keyCode)) return null
        val taps = count.coerceIn(1, 6)
        var latest: RecordedButtonCandidate? = null
        repeat(taps) { idx ->
            latest = onRecordKeyUp(keyCode, nowMs + idx)
        }
        return latest
    }

    fun evaluateKeyEvent(
        keyCode: Int,
        action: Int,
        repeatCount: Int,
        isLongPressFlag: Boolean,
        nowMs: Long,
        settings: AndeeSettings
    ): TriggerEvaluation {
        val custom = settings.remappedButton
        if (custom.enabled && custom.keyCode != 0) {
            return evaluateCustomRemap(
                keyCode = keyCode,
                action = action,
                repeatCount = repeatCount,
                isLongPressFlag = isLongPressFlag,
                nowMs = nowMs,
                config = custom
            )
        }
        if (!settings.volumeShortcutEnabled) {
            return TriggerEvaluation()
        }
        return evaluateDefaultVolumeShortcut(
            keyCode = keyCode,
            action = action,
            repeatCount = repeatCount,
            nowMs = nowMs
        )
    }

    fun checkActiveLongPressHold(nowMs: Long, config: RemappedButtonConfig): TriggerEvaluation {
        if (!config.enabled || config.pressType != ButtonPressType.LONG_PRESS) return TriggerEvaluation()
        if (!matchesTargetKey(activeRemapDownKey, config.keyCode) || activeRemapDownAtMs <= 0L || activeRemapLongFired) {
            return TriggerEvaluation()
        }
        val threshold = config.longPressThresholdMs.coerceIn(350L, 1800L)
        if (nowMs - activeRemapDownAtMs >= threshold) {
            activeRemapLongFired = true
            if (canFireTrigger(nowMs)) {
                lastTriggerFiredAtMs = nowMs
                return TriggerEvaluation(
                    triggered = true,
                    shouldConsumeEvent = isMediaButtonKeyCode(config.keyCode),
                    triggerDescription = config.formatSummary()
                )
            }
        }
        return TriggerEvaluation()
    }

    private fun evaluateCustomRemap(
        keyCode: Int,
        action: Int,
        repeatCount: Int,
        isLongPressFlag: Boolean,
        nowMs: Long,
        config: RemappedButtonConfig
    ): TriggerEvaluation {
        if (!matchesTargetKey(keyCode, config.keyCode)) return TriggerEvaluation()
        val consumeMedia = isMediaButtonKeyCode(keyCode) || isMediaButtonKeyCode(config.keyCode)
        val canonical = canonicalRecordingKeyCode(keyCode)

        if (action == KeyEvent.ACTION_DOWN) {
            if (repeatCount == 0 || !matchesTargetKey(activeRemapDownKey, canonical)) {
                activeRemapDownKey = canonical
                activeRemapDownAtMs = nowMs
                activeRemapLongFired = false
            }
            if (config.pressType == ButtonPressType.LONG_PRESS &&
                !activeRemapLongFired &&
                (isLongPressFlag || repeatCount >= 4 || nowMs - activeRemapDownAtMs >= config.longPressThresholdMs)
            ) {
                activeRemapLongFired = true
                if (canFireTrigger(nowMs)) {
                    lastTriggerFiredAtMs = nowMs
                    return TriggerEvaluation(
                        triggered = true,
                        shouldConsumeEvent = consumeMedia,
                        triggerDescription = config.formatSummary()
                    )
                }
            }
            return TriggerEvaluation(triggered = false, shouldConsumeEvent = consumeMedia)
        }

        if (action == KeyEvent.ACTION_MULTIPLE) {
            val steps = repeatCount.coerceIn(1, 6)
            activeRemapDownKey = 0
            activeRemapDownAtMs = 0L
            activeRemapLongFired = false
            if (config.pressType == ButtonPressType.SHORT_PRESS) {
                if (canFireTrigger(nowMs)) {
                    lastTriggerFiredAtMs = nowMs
                    return TriggerEvaluation(
                        triggered = true,
                        shouldConsumeEvent = consumeMedia,
                        triggerDescription = config.formatSummary()
                    )
                }
                return TriggerEvaluation(triggered = false, shouldConsumeEvent = consumeMedia)
            }
            if (config.pressType == ButtonPressType.MULTI_PRESS) {
                val targetTaps = config.tapCount.coerceIn(2, 6)
                val window = (multiTapWindowMs + (targetTaps - 2) * 350L).coerceAtMost(2800L)
                while (activeRemapTapTimes.isNotEmpty() && nowMs - activeRemapTapTimes.first() > window) {
                    activeRemapTapTimes.removeFirst()
                }
                repeat(steps) { idx -> activeRemapTapTimes.addLast(nowMs + idx) }
                if (activeRemapTapTimes.size >= targetTaps && canFireTrigger(nowMs)) {
                    activeRemapTapTimes.clear()
                    lastTriggerFiredAtMs = nowMs
                    return TriggerEvaluation(
                        triggered = true,
                        shouldConsumeEvent = consumeMedia,
                        triggerDescription = config.formatSummary()
                    )
                }
            }
            return TriggerEvaluation(triggered = false, shouldConsumeEvent = consumeMedia)
        }

        if (action == KeyEvent.ACTION_UP) {
            val holdMs = if (matchesTargetKey(activeRemapDownKey, canonical) && activeRemapDownAtMs > 0L) {
                (nowMs - activeRemapDownAtMs).coerceAtLeast(0L)
            } else {
                0L
            }
            val alreadyLongFired = activeRemapLongFired
            activeRemapDownKey = 0
            activeRemapDownAtMs = 0L
            activeRemapLongFired = false

            when (config.pressType) {
                ButtonPressType.LONG_PRESS -> {
                    if (!alreadyLongFired && holdMs >= config.longPressThresholdMs && canFireTrigger(nowMs)) {
                        lastTriggerFiredAtMs = nowMs
                        return TriggerEvaluation(
                            triggered = true,
                            shouldConsumeEvent = consumeMedia,
                            triggerDescription = config.formatSummary()
                        )
                    }
                    return TriggerEvaluation(triggered = false, shouldConsumeEvent = consumeMedia)
                }
                ButtonPressType.SHORT_PRESS -> {
                    // Bluetooth packets can arrive slightly delayed between DOWN and UP
                    val shortCeiling = maxOf(config.longPressThresholdMs, 800L)
                    if (holdMs < shortCeiling && canFireTrigger(nowMs)) {
                        lastTriggerFiredAtMs = nowMs
                        return TriggerEvaluation(
                            triggered = true,
                            shouldConsumeEvent = consumeMedia,
                            triggerDescription = config.formatSummary()
                        )
                    }
                    return TriggerEvaluation(triggered = false, shouldConsumeEvent = consumeMedia)
                }
                ButtonPressType.MULTI_PRESS -> {
                    val tapCeiling = maxOf(config.longPressThresholdMs, 750L)
                    if (holdMs >= tapCeiling) {
                        activeRemapTapTimes.clear()
                        return TriggerEvaluation(triggered = false, shouldConsumeEvent = consumeMedia)
                    }
                    val targetTaps = config.tapCount.coerceIn(2, 6)
                    val window = (multiTapWindowMs + (targetTaps - 2) * 350L).coerceAtMost(2800L)
                    while (activeRemapTapTimes.isNotEmpty() && nowMs - activeRemapTapTimes.first() > window) {
                        activeRemapTapTimes.removeFirst()
                    }
                    activeRemapTapTimes.addLast(nowMs)
                    if (activeRemapTapTimes.size >= targetTaps && canFireTrigger(nowMs)) {
                        activeRemapTapTimes.clear()
                        lastTriggerFiredAtMs = nowMs
                        return TriggerEvaluation(
                            triggered = true,
                            shouldConsumeEvent = consumeMedia,
                            triggerDescription = config.formatSummary()
                        )
                    }
                    return TriggerEvaluation(triggered = false, shouldConsumeEvent = consumeMedia)
                }
            }
        }

        return TriggerEvaluation(triggered = false, shouldConsumeEvent = consumeMedia)
    }

    private fun evaluateDefaultVolumeShortcut(
        keyCode: Int,
        action: Int,
        repeatCount: Int,
        nowMs: Long
    ): TriggerEvaluation {
        if (keyCode != KeyEvent.KEYCODE_VOLUME_UP && keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) {
            return TriggerEvaluation()
        }
        if (action == KeyEvent.ACTION_UP) {
            if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) isDefaultVolUpDown = false
            if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) isDefaultVolDownDown = false
            return TriggerEvaluation()
        }
        if (action == KeyEvent.ACTION_DOWN && repeatCount == 0) {
            if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
                isDefaultVolUpDown = true
                lastDefaultVolUpAt = nowMs
                val simultaneous = isDefaultVolDownDown || (nowMs - lastDefaultVolDownAt in 0L..240L)
                if (simultaneous && canFireTrigger(nowMs)) {
                    defaultVolumeUpTimestamps.clear()
                    lastTriggerFiredAtMs = nowMs
                    return TriggerEvaluation(triggered = true, triggerDescription = "Volume Naik + Turun")
                }
                while (defaultVolumeUpTimestamps.isNotEmpty() && nowMs - defaultVolumeUpTimestamps.first() > 1400L) {
                    defaultVolumeUpTimestamps.removeFirst()
                }
                defaultVolumeUpTimestamps.addLast(nowMs)
                if (defaultVolumeUpTimestamps.size >= 3 && canFireTrigger(nowMs)) {
                    defaultVolumeUpTimestamps.clear()
                    lastTriggerFiredAtMs = nowMs
                    return TriggerEvaluation(triggered = true, triggerDescription = "Volume Naik 3x")
                }
            } else {
                isDefaultVolDownDown = true
                lastDefaultVolDownAt = nowMs
                val simultaneous = isDefaultVolUpDown || (nowMs - lastDefaultVolUpAt in 0L..240L)
                if (simultaneous && canFireTrigger(nowMs)) {
                    defaultVolumeUpTimestamps.clear()
                    lastTriggerFiredAtMs = nowMs
                    return TriggerEvaluation(triggered = true, triggerDescription = "Volume Naik + Turun")
                }
                defaultVolumeUpTimestamps.clear()
            }
        }
        return TriggerEvaluation()
    }

    private fun canFireTrigger(nowMs: Long): Boolean = (nowMs - lastTriggerFiredAtMs) > 2000L

    companion object {
        fun isPlayPauseFamily(keyCode: Int): Boolean {
            return when (keyCode) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                KeyEvent.KEYCODE_MEDIA_PLAY,
                KeyEvent.KEYCODE_MEDIA_PAUSE -> true
                else -> false
            }
        }

        fun canonicalRecordingKeyCode(keyCode: Int): Int {
            return if (isPlayPauseFamily(keyCode)) KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE else keyCode
        }

        fun matchesTargetKey(eventKeyCode: Int, targetKeyCode: Int): Boolean {
            if (eventKeyCode == 0 || targetKeyCode == 0) return false
            if (eventKeyCode == targetKeyCode) return true
            return isPlayPauseFamily(eventKeyCode) && isPlayPauseFamily(targetKeyCode)
        }

        fun isRecordableKeyCode(keyCode: Int): Boolean {
            return when (keyCode) {
                KeyEvent.KEYCODE_UNKNOWN,
                KeyEvent.KEYCODE_BACK,
                KeyEvent.KEYCODE_HOME,
                KeyEvent.KEYCODE_POWER,
                KeyEvent.KEYCODE_APP_SWITCH,
                KeyEvent.KEYCODE_MENU,
                KeyEvent.KEYCODE_SLEEP,
                KeyEvent.KEYCODE_WAKEUP -> false
                else -> keyCode > 0
            }
        }

        fun isMediaButtonKeyCode(keyCode: Int): Boolean {
            return when (keyCode) {
                KeyEvent.KEYCODE_HEADSETHOOK,
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                KeyEvent.KEYCODE_MEDIA_PLAY,
                KeyEvent.KEYCODE_MEDIA_PAUSE,
                KeyEvent.KEYCODE_MEDIA_NEXT,
                KeyEvent.KEYCODE_MEDIA_PREVIOUS,
                KeyEvent.KEYCODE_MEDIA_STOP,
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
                KeyEvent.KEYCODE_MEDIA_REWIND,
                KeyEvent.KEYCODE_MEDIA_RECORD,
                KeyEvent.KEYCODE_VOICE_ASSIST,
                KeyEvent.KEYCODE_ASSIST -> true
                else -> false
            }
        }

        fun keyLabelFor(keyCode: Int): String {
            return when (keyCode) {
                KeyEvent.KEYCODE_HEADSETHOOK -> "Tombol Utama Headset (Hook)"
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                KeyEvent.KEYCODE_MEDIA_PLAY,
                KeyEvent.KEYCODE_MEDIA_PAUSE -> "Headset Play / Pause"
                KeyEvent.KEYCODE_MEDIA_NEXT -> "Headset Next (Berikutnya)"
                KeyEvent.KEYCODE_MEDIA_PREVIOUS -> "Headset Previous (Sebelumnya)"
                KeyEvent.KEYCODE_MEDIA_STOP -> "Headset Stop"
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> "Headset Fast Forward"
                KeyEvent.KEYCODE_MEDIA_REWIND -> "Headset Rewind"
                KeyEvent.KEYCODE_VOICE_ASSIST -> "Headset Voice Assist"
                KeyEvent.KEYCODE_ASSIST -> "Tombol Asisten"
                KeyEvent.KEYCODE_CALL -> "Tombol Panggil Headset"
                KeyEvent.KEYCODE_ENDCALL -> "Tombol Tutup Panggilan"
                KeyEvent.KEYCODE_VOLUME_UP -> "Volume Naik"
                KeyEvent.KEYCODE_VOLUME_DOWN -> "Volume Turun"
                KeyEvent.KEYCODE_CAMERA -> "Tombol Kamera"
                else -> "Tombol ${KeyEvent.keyCodeToString(keyCode).removePrefix("KEYCODE_")}"
            }
        }

        val commonHeadsetKeyPresets: List<Pair<Int, String>> = listOf(
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE to "Headset Play / Pause",
            KeyEvent.KEYCODE_HEADSETHOOK to "Tombol Utama Headset (Hook)",
            KeyEvent.KEYCODE_MEDIA_NEXT to "Headset Next (Berikutnya)",
            KeyEvent.KEYCODE_MEDIA_PREVIOUS to "Headset Previous (Sebelumnya)",
            KeyEvent.KEYCODE_VOICE_ASSIST to "Headset Voice Assist"
        )
    }
}

/**
 * Coordinates Mode Headset + Active Sensing, Android MediaSession headset button interception,
 * and Custom Button Remap recording & triggering.
 */
class HeadsetAndButtonManager(
    context: Context,
    private val settingsRepository: SettingsRepository,
    private val settingsState: StateFlow<AndeeSettings>,
    private val voiceEngine: VoiceEngine,
    private val permissions: PermissionsController,
    private val onSummonTriggered: (sourceLabel: String, inlineCommand: String?) -> Unit,
    private val onHeadsetAnnouncement: (String) -> Unit
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, t ->
            android.util.Log.e("HeadsetAndButtonManager", "Uncaught headset coroutine error", t)
        }
    )
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    val processor = ButtonGestureProcessor()

    private val _headsetStatus = MutableStateFlow(HeadsetModeStatus())
    val headsetStatus: StateFlow<HeadsetModeStatus> = _headsetStatus.asStateFlow()

    private val _recordingState = MutableStateFlow<ButtonRecordingState>(ButtonRecordingState.Idle)
    val recordingState: StateFlow<ButtonRecordingState> = _recordingState.asStateFlow()

    private var mediaSession: MediaSession? = null
    private var focusRequest: AudioFocusRequest? = null
    private var hasTransientRecordingFocus: Boolean = false
    private var lastAutoActivatedByConnection = false

    private var lastDedupSignature = ""
    private var lastDedupAtMs = 0L
    private var lastDedupSource: KeyInputSource? = null
    private var lastDedupKeyCode: Int = 0
    private var lastDedupAction: Int = -1

    private var lastMediaButtonEventAtMs = 0L
    private var lastMediaButtonEventKeyCode = 0

    private var holdCheckRunnable: Runnable? = null
    private var recordingAutoFinishRunnable: Runnable? = null
    private var isAgentBusyProvider: () -> Boolean = { false }

    init {
        voiceEngine.bluetoothRouter.setOnStatusChangedListener { prev, cur ->
            runCatching { handleBluetoothConnectivityChanged(prev, cur) }
        }
        scope.launch {
            settingsState.collect { settings ->
                runCatching { syncRuntimeWithSettings(settings, announceTransition = false) }
            }
        }
        runCatching { refreshAndSync() }
    }

    fun bindBusyStateProvider(provider: () -> Boolean) {
        isAgentBusyProvider = provider
    }

    fun refreshAndSync() {
        runCatching {
            val bt = voiceEngine.bluetoothRouter.refreshStatus()
            val settings = settingsState.value
            if (settings.headsetActiveSensingEnabled && bt.isHeadsetConnected && !settings.headsetModeEnabled) {
                lastAutoActivatedByConnection = true
                scope.launch {
                    settingsRepository.setHeadsetModeEnabled(true)
                }
            }
            syncRuntimeWithSettings(settings, announceTransition = false)
        }
    }

    private fun handleBluetoothConnectivityChanged(prev: BluetoothMicStatus, cur: BluetoothMicStatus) {
        val settings = settingsState.value
        if (!prev.isHeadsetConnected && cur.isHeadsetConnected) {
            if (settings.headsetActiveSensingEnabled && !settings.headsetModeEnabled) {
                lastAutoActivatedByConnection = true
                scope.launch {
                    settingsRepository.setHeadsetModeEnabled(true)
                    val devName = cur.deviceName ?: "Headset Bluetooth"
                    val ringerProfile = voiceEngine.refreshSystemRingerProfile()
                    if (!settings.sleepModeEnabled && SettingsRepository.shouldSpeakReplies(settings, ringerProfile)) {
                        onHeadsetAnnouncement("Mode headset aktif, terhubung ke $devName.")
                    }
                }
            } else {
                syncRuntimeWithSettings(settings, announceTransition = false, forceReclaimSession = true)
            }
        } else if (prev.isHeadsetConnected && !cur.isHeadsetConnected) {
            if (settings.headsetActiveSensingEnabled && lastAutoActivatedByConnection && settings.headsetModeEnabled) {
                lastAutoActivatedByConnection = false
                scope.launch {
                    settingsRepository.setHeadsetModeEnabled(false)
                }
            } else {
                syncRuntimeWithSettings(settings, announceTransition = false)
            }
        } else {
            syncRuntimeWithSettings(settings, announceTransition = false)
        }
    }

    fun setHeadsetModeManual(enable: Boolean, enableActiveSensingToo: Boolean? = null, speakFeedback: Boolean = false) {
        lastAutoActivatedByConnection = false
        scope.launch {
            if (enableActiveSensingToo != null) {
                settingsRepository.setHeadsetActiveSensingEnabled(enableActiveSensingToo)
            }
            settingsRepository.setHeadsetModeEnabled(enable)
            if (speakFeedback) {
                val bt = voiceEngine.bluetoothRouter.refreshStatus()
                val msg = if (enable) {
                    if (bt.isHeadsetConnected) {
                        "Mode headset dan active sensing aktif di ${bt.deviceName ?: "headset Bluetooth"}."
                    } else {
                        "Mode headset dan active sensing diaktifkan, siap mendeteksi headset Bluetooth."
                    }
                } else {
                    "Mode headset dimatikan."
                }
                onHeadsetAnnouncement(msg)
            }
        }
    }

    fun setActiveSensingEnabled(enabled: Boolean) {
        scope.launch {
            settingsRepository.setHeadsetActiveSensingEnabled(enabled)
            if (enabled) {
                val bt = voiceEngine.bluetoothRouter.refreshStatus()
                if (bt.isHeadsetConnected && !settingsState.value.headsetModeEnabled) {
                    lastAutoActivatedByConnection = true
                    settingsRepository.setHeadsetModeEnabled(true)
                }
            }
        }
    }

    fun startButtonRecording() {
        mainHandler.post {
            processor.resetRecording()
            cancelHoldAndFinishTimers()
            _recordingState.value = ButtonRecordingState.Listening(
                liveHint = "Tekan tombol headset Bluetooth (1x, berkali-kali, atau tahan) atau tombol Volume..."
            )
            // Claim active MediaSession + transient audio focus so AVRCP events route directly here
            ensureMediaSessionState(
                shouldBeActive = true,
                nudgeAudioOwnership = true,
                useTransientPriorityFocus = true,
                forceReactivateSession = true
            )
        }
    }

    fun stopButtonRecording() {
        mainHandler.post {
            cancelHoldAndFinishTimers()
            processor.resetRecording()
            _recordingState.value = ButtonRecordingState.Idle
            if (hasTransientRecordingFocus) {
                abandonAudioFocus()
            }
            syncRuntimeWithSettings(settingsState.value, announceTransition = false)
        }
    }

    fun saveCandidateAsRemap(candidate: RecordedButtonCandidate) {
        val canonicalKey = ButtonGestureProcessor.canonicalRecordingKeyCode(candidate.keyCode)
        val config = RemappedButtonConfig(
            enabled = true,
            keyCode = canonicalKey,
            keyLabel = ButtonGestureProcessor.keyLabelFor(canonicalKey),
            pressType = candidate.pressType,
            tapCount = candidate.tapCount.coerceIn(1, 6),
            longPressThresholdMs = 480L
        )
        processor.resetRecording()
        processor.resetTriggerState()
        _recordingState.value = ButtonRecordingState.Idle
        if (hasTransientRecordingFocus) {
            abandonAudioFocus()
        }
        scope.launch {
            settingsRepository.setRemappedButtonConfig(config)
        }
    }

    fun saveManualPresetRemap(keyCode: Int, keyLabel: String, pressType: ButtonPressType, tapCount: Int) {
        val canonicalKey = ButtonGestureProcessor.canonicalRecordingKeyCode(keyCode)
        val config = RemappedButtonConfig(
            enabled = true,
            keyCode = canonicalKey,
            keyLabel = keyLabel.ifBlank { ButtonGestureProcessor.keyLabelFor(canonicalKey) },
            pressType = pressType,
            tapCount = if (pressType == ButtonPressType.MULTI_PRESS) tapCount.coerceIn(2, 5) else 1,
            longPressThresholdMs = 480L
        )
        processor.resetTriggerState()
        _recordingState.value = ButtonRecordingState.Idle
        if (hasTransientRecordingFocus) {
            abandonAudioFocus()
        }
        scope.launch {
            settingsRepository.setRemappedButtonConfig(config)
        }
    }

    fun resetRemapToDefault() {
        processor.resetRecording()
        processor.resetTriggerState()
        _recordingState.value = ButtonRecordingState.Idle
        if (hasTransientRecordingFocus) {
            abandonAudioFocus()
        }
        scope.launch {
            settingsRepository.clearRemappedButtonConfig()
        }
    }

    fun handleKeyEvent(event: KeyEvent?, source: KeyInputSource): Boolean {
        if (event == null) return false
        val now = System.currentTimeMillis()

        // Cross-source deduplication (e.g. Accessibility + MediaSession receiving the same press)
        val sig = "${event.keyCode}_${event.action}_${event.eventTime}_${event.repeatCount}"
        val samePhysicalKeyCrossSource = lastDedupSource != null &&
            source != lastDedupSource &&
            (now - lastDedupAtMs) <= 65L &&
            event.action == lastDedupAction &&
            ButtonGestureProcessor.matchesTargetKey(event.keyCode, lastDedupKeyCode)
        val identicalSigBurst = sig == lastDedupSignature && (now - lastDedupAtMs) <= 40L

        if (samePhysicalKeyCrossSource || identicalSigBurst) {
            val isRecording = _recordingState.value !is ButtonRecordingState.Idle
            val isRemappedMedia = settingsState.value.remappedButton.let {
                it.enabled &&
                    ButtonGestureProcessor.matchesTargetKey(event.keyCode, it.keyCode) &&
                    (ButtonGestureProcessor.isMediaButtonKeyCode(event.keyCode) ||
                        ButtonGestureProcessor.isMediaButtonKeyCode(it.keyCode))
            }
            return isRecording || isRemappedMedia
        }

        lastDedupSignature = sig
        lastDedupAtMs = now
        lastDedupSource = source
        lastDedupKeyCode = event.keyCode
        lastDedupAction = event.action

        val curRecordState = _recordingState.value
        if (curRecordState is ButtonRecordingState.Listening) {
            return handleRecordingKeyEvent(event, now)
        }

        val settings = settingsState.value
        if (settings.sleepModeEnabled) {
            return false
        }
        val evaluation = processor.evaluateKeyEvent(
            keyCode = event.keyCode,
            action = event.action,
            repeatCount = event.repeatCount,
            isLongPressFlag = event.isLongPress,
            nowMs = now,
            settings = settings
        )

        if (event.action == KeyEvent.ACTION_DOWN &&
            event.repeatCount == 0 &&
            settings.remappedButton.enabled &&
            settings.remappedButton.pressType == ButtonPressType.LONG_PRESS &&
            ButtonGestureProcessor.matchesTargetKey(event.keyCode, settings.remappedButton.keyCode)
        ) {
            scheduleActiveLongPressCheck(settings.remappedButton)
        } else if (event.action == KeyEvent.ACTION_UP) {
            cancelHoldTimer()
        }

        if (evaluation.triggered) {
            mainHandler.post {
                onSummonTriggered(evaluation.triggerDescription, null)
            }
        }
        return evaluation.shouldConsumeEvent
    }

    private fun handleRecordingKeyEvent(event: KeyEvent, now: Long): Boolean {
        val keyCode = event.keyCode
        if (!ButtonGestureProcessor.isRecordableKeyCode(keyCode)) return false
        val canonicalLabel = ButtonGestureProcessor.keyLabelFor(
            ButtonGestureProcessor.canonicalRecordingKeyCode(keyCode)
        )

        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                recordingAutoFinishRunnable?.let { mainHandler.removeCallbacks(it) }
                val candidate = processor.onRecordKeyDown(
                    keyCode = keyCode,
                    nowMs = now,
                    repeatCount = event.repeatCount,
                    isLongPressFlag = event.isLongPress
                )
                if (candidate != null) {
                    _recordingState.value = ButtonRecordingState.Captured(candidate)
                } else {
                    _recordingState.value = ButtonRecordingState.Listening(
                        liveHint = "Terdeteksi menekan $canonicalLabel — lepas untuk ketukan atau tahan untuk Long Press...",
                        activeKeyLabel = canonicalLabel
                    )
                    scheduleRecordingHoldCheck()
                }
            }

            KeyEvent.ACTION_UP -> {
                cancelHoldTimer()
                val candidate = processor.onRecordKeyUp(keyCode, now)
                if (candidate != null) {
                    publishRecordedUpCandidate(candidate)
                }
            }

            KeyEvent.ACTION_MULTIPLE -> {
                cancelHoldTimer()
                val candidate = processor.onRecordMultipleTap(
                    keyCode = keyCode,
                    count = event.repeatCount.coerceAtLeast(1),
                    nowMs = now
                )
                if (candidate != null) {
                    publishRecordedUpCandidate(candidate)
                }
            }
        }
        return true
    }

    private fun publishRecordedUpCandidate(candidate: RecordedButtonCandidate) {
        if (candidate.pressType == ButtonPressType.LONG_PRESS) {
            _recordingState.value = ButtonRecordingState.Captured(candidate)
        } else {
            _recordingState.value = ButtonRecordingState.Listening(
                liveHint = "Terdeteksi: ${candidate.formatSummary()} (ketuk lagi jika ingin multi-tekan)",
                tapCountSoFar = candidate.tapCount,
                activeKeyLabel = candidate.keyLabel,
                candidate = candidate
            )
            scheduleRecordingAutoCapture(candidate)
        }
    }

    private fun scheduleRecordingHoldCheck() {
        cancelHoldTimer()
        val runnable = Runnable {
            val candidate = processor.checkRecordingHoldTimeout(System.currentTimeMillis())
            if (candidate != null && _recordingState.value is ButtonRecordingState.Listening) {
                _recordingState.value = ButtonRecordingState.Captured(candidate)
            }
        }
        holdCheckRunnable = runnable
        mainHandler.postDelayed(runnable, 500L)
    }

    private fun scheduleRecordingAutoCapture(latestCandidate: RecordedButtonCandidate) {
        recordingAutoFinishRunnable?.let { mainHandler.removeCallbacks(it) }
        val runnable = Runnable {
            val cur = _recordingState.value
            if (cur is ButtonRecordingState.Listening && cur.candidate != null) {
                _recordingState.value = ButtonRecordingState.Captured(cur.candidate)
            } else if (cur is ButtonRecordingState.Listening) {
                _recordingState.value = ButtonRecordingState.Captured(latestCandidate)
            }
        }
        recordingAutoFinishRunnable = runnable
        mainHandler.postDelayed(runnable, 1350L)
    }

    private fun scheduleActiveLongPressCheck(config: RemappedButtonConfig) {
        cancelHoldTimer()
        val runnable = Runnable {
            val eval = processor.checkActiveLongPressHold(System.currentTimeMillis(), config)
            if (eval.triggered) {
                onSummonTriggered(eval.triggerDescription, null)
            }
        }
        holdCheckRunnable = runnable
        mainHandler.postDelayed(runnable, config.longPressThresholdMs.coerceIn(350L, 1800L) + 25L)
    }

    private fun cancelHoldTimer() {
        holdCheckRunnable?.let { mainHandler.removeCallbacks(it) }
        holdCheckRunnable = null
    }

    private fun cancelHoldAndFinishTimers() {
        cancelHoldTimer()
        recordingAutoFinishRunnable?.let { mainHandler.removeCallbacks(it) }
        recordingAutoFinishRunnable = null
    }

    private fun syncRuntimeWithSettings(
        settings: AndeeSettings,
        announceTransition: Boolean,
        forceReclaimSession: Boolean = false
    ) {
        val bt = voiceEngine.bluetoothRouter.status.value
        val isHeadsetModeActive = settings.headsetModeEnabled ||
            (settings.headsetActiveSensingEnabled && bt.isHeadsetConnected)

        val isRecording = _recordingState.value !is ButtonRecordingState.Idle
        val needsMediaSession = isRecording ||
            (!settings.sleepModeEnabled && (
                isHeadsetModeActive ||
                    (settings.remappedButton.enabled &&
                        ButtonGestureProcessor.isMediaButtonKeyCode(settings.remappedButton.keyCode))
                ))

        val mediaSessionWasActive = mediaSession?.isActive == true
        ensureMediaSessionState(
            shouldBeActive = needsMediaSession,
            nudgeAudioOwnership = (needsMediaSession && !mediaSessionWasActive) || forceReclaimSession,
            useTransientPriorityFocus = isRecording,
            forceReactivateSession = forceReclaimSession
        )

        _headsetStatus.value = HeadsetModeStatus(
            isHeadsetConnected = bt.isHeadsetConnected,
            headsetName = bt.deviceName,
            supportsMic = bt.supportsMic,
            isBleAudio = bt.isBleAudio,
            isHeadsetModeActive = isHeadsetModeActive,
            isActiveSensingEnabled = settings.headsetActiveSensingEnabled,
            isActiveSensingRunning = !settings.sleepModeEnabled && settings.headsetActiveSensingEnabled && (isHeadsetModeActive || bt.isHeadsetConnected),
            isMediaSessionActive = mediaSession?.isActive == true
        )
        if (announceTransition && !settings.sleepModeEnabled && isHeadsetModeActive && bt.isHeadsetConnected) {
            val ringerProfile = voiceEngine.refreshSystemRingerProfile()
            if (SettingsRepository.shouldSpeakReplies(settings, ringerProfile)) {
                onHeadsetAnnouncement("Mode headset aktif di ${bt.deviceName ?: "Headset Bluetooth"}.")
            }
        }
    }

    private fun ensureMediaSessionState(
        shouldBeActive: Boolean,
        nudgeAudioOwnership: Boolean,
        useTransientPriorityFocus: Boolean = false,
        forceReactivateSession: Boolean = false
    ) {
        runCatching {
            if (!shouldBeActive) {
                mediaSession?.let { session ->
                    if (session.isActive) {
                        session.isActive = false
                    }
                }
                abandonAudioFocus()
                return
            }

            val session = mediaSession ?: createMediaSession().also { mediaSession = it }
            val state = PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or
                        PlaybackState.ACTION_PAUSE or
                        PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_SKIP_TO_NEXT or
                        PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                        PlaybackState.ACTION_FAST_FORWARD or
                        PlaybackState.ACTION_REWIND or
                        PlaybackState.ACTION_STOP
                )
                .setState(PlaybackState.STATE_PAUSED, 0L, 1.0f)
                .build()
            session.setPlaybackState(state)
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                session.setFlags(
                    MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or
                        MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS
                )
            }
            session.setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, "A.S.U Assistant Standby")
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, "Headset Trigger Ready")
                    .build()
            )
            if (forceReactivateSession && session.isActive) {
                session.isActive = false
            }
            if (!session.isActive) {
                session.isActive = true
            }
            if (nudgeAudioOwnership) {
                claimMediaButtonFocusBriefly(useTransientPriorityFocus)
            }
        }
    }

    private fun createMediaSession(): MediaSession {
        return MediaSession(appContext, "ASUHeadsetSession").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                    val keyEvent: KeyEvent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
                    }
                    if (keyEvent != null) {
                        lastMediaButtonEventAtMs = System.currentTimeMillis()
                        lastMediaButtonEventKeyCode = keyEvent.keyCode
                        val handled = handleKeyEvent(keyEvent, KeyInputSource.MEDIA_SESSION)
                        if (handled) return true
                    }
                    return super.onMediaButtonEvent(mediaButtonIntent)
                }

                override fun onPlay() {
                    dispatchSyntheticMediaTap(KeyEvent.KEYCODE_MEDIA_PLAY)
                }

                override fun onPause() {
                    dispatchSyntheticMediaTap(KeyEvent.KEYCODE_MEDIA_PAUSE)
                }

                override fun onSkipToNext() {
                    dispatchSyntheticMediaTap(KeyEvent.KEYCODE_MEDIA_NEXT)
                }

                override fun onSkipToPrevious() {
                    dispatchSyntheticMediaTap(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                }

                override fun onFastForward() {
                    dispatchSyntheticMediaTap(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
                }

                override fun onRewind() {
                    dispatchSyntheticMediaTap(KeyEvent.KEYCODE_MEDIA_REWIND)
                }

                override fun onStop() {
                    dispatchSyntheticMediaTap(KeyEvent.KEYCODE_MEDIA_STOP)
                }
            }, mainHandler)
        }
    }

    private fun dispatchSyntheticMediaTap(keyCode: Int) {
        val now = System.currentTimeMillis()
        // Only skip if onMediaButtonEvent JUST dispatched the matching KeyEvent family right before callback fallback
        val recentRawMediaEvent = (now - lastMediaButtonEventAtMs) <= 160L &&
            (ButtonGestureProcessor.matchesTargetKey(keyCode, lastMediaButtonEventKeyCode) ||
                (lastMediaButtonEventKeyCode == KeyEvent.KEYCODE_HEADSETHOOK &&
                    ButtonGestureProcessor.isPlayPauseFamily(keyCode)))
        if (recentRawMediaEvent) return
        handleKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode), KeyInputSource.MEDIA_SESSION)
        handleKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode), KeyInputSource.MEDIA_SESSION)
    }

    private fun claimMediaButtonFocusBriefly(useTransientPriority: Boolean) {
        val am = audioManager ?: return
        scope.launch(Dispatchers.Default) {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    focusRequest?.let { prev -> runCatching { am.abandonAudioFocusRequest(prev) } }
                    val focusGain = if (useTransientPriority) {
                        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
                    } else {
                        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                    }
                    val req = AudioFocusRequest.Builder(focusGain)
                        .setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build()
                        )
                        .setAcceptsDelayedFocusGain(false)
                        .setOnAudioFocusChangeListener {}
                        .build()
                    focusRequest = req
                    hasTransientRecordingFocus = useTransientPriority
                    am.requestAudioFocus(req)
                }
                Unit
            }
        }
    }

    private fun abandonAudioFocus() {
        val am = audioManager ?: return
        hasTransientRecordingFocus = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { req ->
                runCatching { am.abandonAudioFocusRequest(req) }
                focusRequest = null
            }
        }
    }

    fun release() {
        cancelHoldAndFinishTimers()
        abandonAudioFocus()
        runCatching {
            mediaSession?.isActive = false
            mediaSession?.release()
            mediaSession = null
        }
    }
}
