package com.example.device

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.app.Notification
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.example.core.ScreenProbe
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.example.core.AndeeRuntime
import com.example.core.OverlayDecision
import com.example.core.ScreenAdDetector
import com.example.core.ScreenControlOverlayState
import com.example.core.ScreenScanAnalyzer
import com.example.core.ScreenTouchActionType
import com.example.core.ScreenTouchIndicator
import com.example.core.TurnTrigger
import com.example.ui.components.ScreenControlBorderView
import com.example.ui.components.ScreenControlCursorOverlayView
import com.example.ui.components.ScreenControlOverlayCard
import com.example.ui.theme.AndeeTheme
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Modern Android AccessibilityService acting as A.S.U's screen-reading, UI-gesture,
 * key-shortcut (3x volume press), screen-control overlay host, and SpeechRecognizer Body.
 */
class AndeeAccessibilityService : AccessibilityService(),
    LifecycleOwner,
    ViewModelStoreOwner,
    SavedStateRegistryOwner {

    companion object {
        @Volatile
        var instance: AndeeAccessibilityService? = null
            private set

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        private val ELEMENT_REF_REGEX = Regex("""^(?:#\s*(\d{1,4})|\[(\d{1,4})\])$""")

        private val _lastActivePackage = MutableStateFlow("")
        val lastActivePackage: StateFlow<String> = _lastActivePackage.asStateFlow()

        private val _isVoiceListening = MutableStateFlow(false)
        val isVoiceListening: StateFlow<Boolean> = _isVoiceListening.asStateFlow()

        private val _partialVoiceTranscript = MutableStateFlow("")
        val partialVoiceTranscript: StateFlow<String> = _partialVoiceTranscript.asStateFlow()

        private val _voiceRmsLevel = MutableStateFlow(0f)
        val voiceRmsLevel: StateFlow<Float> = _voiceRmsLevel.asStateFlow()

        fun pauseAndDisableForBankingSafeMode(): Boolean {
            SensitiveAppGuard.setManualSafePaused(true)
            FloatingOrbService.setTemporarilyHiddenForSensitiveApp(true)
            val svc = instance ?: return false
            svc.detachScreenControlOverlays()
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                runCatching {
                    svc.disableSelf()
                    true
                }.getOrDefault(false)
            } else {
                false
            }
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val store = ViewModelStore()
    private val savedStateController = SavedStateRegistryController.create(this)
    private val serviceScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, t ->
            android.util.Log.e("AndeeAccessibilitySvc", "Uncaught accessibility service error", t)
        }
    )

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val viewModelStore: ViewModelStore get() = store
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    private var windowManager: WindowManager? = null
    private var borderOverlayView: ScreenControlBorderView? = null
    private var cursorOverlayView: ScreenControlCursorOverlayView? = null
    private var hudOverlayView: ComposeView? = null
    private var hudLayoutParams: WindowManager.LayoutParams? = null
    private var overlayObserverJob: Job? = null
    private var touchIndicatorObserverJob: Job? = null

    private val volumeUpPressTimestamps = ArrayDeque<Long>()
    private var isVolumeUpPressed = false
    private var isVolumeDownPressed = false
    private var lastVolumeUpDownAt = 0L
    private var lastVolumeDownDownAt = 0L
    private var lastShortcutTriggerAt = 0L
    private var lastOrbWatchdogCheckAt = 0L
    private var lastLearningSessionStartedAt = 0L
    private val lastScrollMetrics = HashMap<String, Triple<Int, Int, Int>>() // key -> (scrollX, scrollY, fromIndex)

    /**
     * Elemen bernomor dari snapshot terakhir yang DILIHAT AI (publishIndex = true).
     * AI mengetuk dengan query "#12" sehingga target pasti, bukan tebakan teks.
     */
    private data class IndexedElement(
        val node: AccessibilityNodeInfo,
        val bounds: Rect,
        val signature: String,
        val label: String,
        val portableQuery: String
    )

    @Volatile
    private var indexedElements: Map<Int, IndexedElement> = emptyMap()

    /** Waktu (uptime) event perubahan UI terakhir dari aplikasi lain, untuk deteksi layar diam. */
    @Volatile
    private var lastUiChangeEventAt: Long = 0L

    override fun onCreate() {
        super.onCreate()
        runCatching { savedStateController.performRestore(null) }
        if (lifecycleRegistry.currentState == Lifecycle.State.INITIALIZED) {
            runCatching { lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE) }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _isConnected.value = true
        SensitiveAppGuard.setManualSafePaused(false)
        runCatching { AndeeRuntime.ensureInitialized(applicationContext) }
        runCatching { AndeeRuntime.permissionsController.refresh() }
        updateServiceFlagsForSafety(
            safeModePaused = SensitiveAppGuard.isProtectionCurrentlyActive(AndeeRuntime.settingsState.value),
            shortcutEnabled = AndeeRuntime.settingsState.value.volumeShortcutEnabled
        )
        if (lifecycleRegistry.currentState == Lifecycle.State.CREATED) {
            runCatching {
                lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
                lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            }
        }
        windowManager = runCatching { getSystemService(WINDOW_SERVICE) as? WindowManager }.getOrNull()
        initSpeechRecognizerOnMain()
        startOverlayObserver()
        runCatching {
            if (FloatingOrbService.canScheduleBackgroundFgsRestart() ||
                FloatingOrbService.isAppProcessInForeground(applicationContext)
            ) {
                FloatingOrbService.ensureRunningIfPreferred(applicationContext)
            }
        }
    }

    private fun updateServiceFlagsForSafety(safeModePaused: Boolean, shortcutEnabled: Boolean) {
        runCatching {
            val info = serviceInfo ?: return
            var nextFlags = info.flags
            val wantKeyFilter = !safeModePaused && shortcutEnabled
            nextFlags = if (wantKeyFilter) {
                nextFlags or AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
            } else {
                nextFlags and AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS.inv()
            }
            nextFlags = if (safeModePaused) {
                nextFlags and AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS.inv()
            } else {
                nextFlags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            }
            if (nextFlags != info.flags) {
                info.flags = nextFlags
                serviceInfo = info
            }
        }
    }

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        if (event == null) return false
        return runCatching {
            AndeeRuntime.ensureInitialized(applicationContext)
            if (SensitiveAppGuard.isProtectionCurrentlyActive(AndeeRuntime.settingsState.value)) {
                return false
            }
            AndeeRuntime.headsetAndButtonManager.handleKeyEvent(event, KeyInputSource.ACCESSIBILITY)
        }.getOrDefault(false)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        val pkg = event.packageName?.toString().orEmpty()
        if (pkg.isNotBlank() && pkg != packageName) {
            _lastActivePackage.value = pkg
            runCatching {
                AndeeRuntime.ensureInitialized(applicationContext)
                val settings = AndeeRuntime.settingsState.value
                val wasProtected = SensitiveAppGuard.isProtectionCurrentlyActive(settings)
                val enteredProtected = SensitiveAppGuard.updateForegroundPackage(pkg, settings)
                val nowProtected = SensitiveAppGuard.isProtectionCurrentlyActive(settings)
                if (wasProtected != nowProtected || enteredProtected) {
                    FloatingOrbService.setTemporarilyHiddenForSensitiveApp(nowProtected)
                    LiveMiniVisorService.setTemporarilyHiddenForSensitiveApp(nowProtected)
                    updateServiceFlagsForSafety(nowProtected, settings.volumeShortcutEnabled)
                    if (nowProtected) {
                        detachScreenControlOverlays()
                    }
                }
            }
        }

        val currentSettings = runCatching { AndeeRuntime.settingsState.value }.getOrNull()
        if (currentSettings != null && SensitiveAppGuard.isProtectionCurrentlyActive(currentSettings)) {
            return
        }

        // Catat perubahan UI dari aplikasi lain (overlay/orb milik A.S.U diabaikan agar animasinya
        // tidak membuat layar dianggap "belum diam").
        if (pkg != packageName) {
            when (event.eventType) {
                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
                AccessibilityEvent.TYPE_VIEW_SCROLLED -> lastUiChangeEventAt = SystemClock.uptimeMillis()
            }
        }

        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val now = System.currentTimeMillis()
            if (now - lastOrbWatchdogCheckAt > 2_500L) {
                lastOrbWatchdogCheckAt = now
                runCatching {
                    AndeeRuntime.ensureInitialized(applicationContext)
                    if (!AndeeRuntime.isFloatingOrbRunning.value && !AndeeRuntime.isLiveModeActive()) {
                        val isOutsideOwnApp = pkg.isNotBlank() &&
                            pkg != packageName &&
                            !AndeeRuntime.isMainUiForeground.value
                        when {
                            FloatingOrbService.isOrbPreferredAlive(applicationContext) -> {
                                FloatingOrbService.ensureRunningIfPreferred(applicationContext)
                            }
                            isOutsideOwnApp -> {
                                FloatingOrbService.ensureAutoShownWhenAppHidden(applicationContext)
                            }
                        }
                    }
                }
            }
        }

        // Capture genuine user gestures/taps/scrolls/inputs while Mode Belajar is active
        if (AndeeRuntime.skillLearningRecorder.state.value.isRecording && pkg.isNotBlank() && pkg != packageName) {
            handleLearningAccessibilityEvent(event, pkg)
        }

        if (event.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) {
            val parcelable = event.parcelableData
            val detected = when {
                parcelable is Notification && pkg.isNotBlank() -> {
                    NotificationActionHub.recordNotification(
                        context = applicationContext,
                        packageName = pkg,
                        notification = parcelable
                    )
                }
                event.text.isNotEmpty() && pkg.isNotBlank() -> {
                    NotificationActionHub.recordFallbackTextNotification(
                        context = applicationContext,
                        packageName = pkg,
                        lines = event.text
                    )
                }
                else -> null
            }
            if (detected != null) {
                AndeeRuntime.ensureInitialized(applicationContext)
                AndeeRuntime.onAccessibilityNotificationDetected(detected)
            }
        }
    }

    private fun handleLearningAccessibilityEvent(event: AccessibilityEvent, pkg: String) {
        if (com.example.core.SkillLearningRecorder.isIgnoredSystemPackage(pkg)) return
        val recorder = AndeeRuntime.skillLearningRecorder
        val sessionStartedAt = recorder.state.value.startedAtMs
        if (sessionStartedAt != lastLearningSessionStartedAt) {
            lastScrollMetrics.clear()
            lastLearningSessionStartedAt = sessionStartedAt
        }

        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                val clsName = event.className?.toString().orEmpty()
                if (clsName.contains("PopupWindow", ignoreCase = true) ||
                    clsName.contains("Toast", ignoreCase = true) ||
                    clsName.contains("InputMethod", ignoreCase = true) ||
                    clsName.contains("Tooltip", ignoreCase = true) ||
                    clsName.contains("DropDown", ignoreCase = true)
                ) {
                    return
                }
                val eventTitle = event.text.mapNotNull { it?.toString()?.trim() }
                    .firstOrNull { it.isNotBlank() }
                    .orEmpty()
                val screenHint = eventTitle.ifBlank { readCompactScreenTitleForLearning() }
                recorder.recordAppSwitch(
                    packageName = pkg,
                    appLabel = resolveAppLabelForLearning(pkg),
                    screenContextHint = screenHint
                )
            }

            AccessibilityEvent.TYPE_VIEW_CLICKED,
            AccessibilityEvent.TYPE_VIEW_LONG_CLICKED -> {
                val source = event.source
                val cls = event.className?.toString().orEmpty()
                val isEditableTarget = source?.isEditable == true ||
                    cls.contains("EditText", ignoreCase = true) ||
                    cls.contains("AutoComplete", ignoreCase = true)
                val isLong = event.eventType == AccessibilityEvent.TYPE_VIEW_LONG_CLICKED
                val rect = Rect()
                source?.getBoundsInScreen(rect)
                val viewId = source?.viewIdResourceName?.substringAfterLast('/')?.trim().orEmpty()
                val rawLabel = extractBestNodeLabel(source, event)
                if (rawLabel.isBlank() && viewId.isBlank() && rect.centerX() <= 0 && rect.centerY() <= 0) {
                    return
                }
                if (rawLabel.isBlank() && viewId.isBlank() && source?.isClickable != true && !isEditableTarget) {
                    return
                }
                recorder.recordTap(
                    packageName = pkg,
                    label = rawLabel,
                    viewId = viewId,
                    x = rect.centerX(),
                    y = rect.centerY(),
                    isLongPress = isLong,
                    screenContextHint = readCompactScreenTitleForLearning(),
                    isEditableTarget = isEditableTarget
                )
            }

            AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                val source = event.source
                val cls = event.className?.toString().orEmpty()
                val isEditableScroll = source?.isEditable == true ||
                    cls.contains("EditText", ignoreCase = true) ||
                    cls.contains("AutoComplete", ignoreCase = true)
                if (isEditableScroll) return

                val viewId = source?.viewIdResourceName?.substringAfterLast('/').orEmpty()
                val key = "$pkg:$viewId:$cls"
                val prev = lastScrollMetrics[key]
                val curX = event.scrollX
                val curY = event.scrollY
                val curFrom = event.fromIndex
                lastScrollMetrics[key] = Triple(curX, curY, curFrom)

                val eventDeltaY = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) event.scrollDeltaY else 0
                val rawDeltaY = when {
                    eventDeltaY != 0 -> eventDeltaY
                    prev != null && curY >= 0 && prev.second >= 0 && curY != prev.second -> curY - prev.second
                    else -> 0
                }

                val eventDeltaX = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) event.scrollDeltaX else 0
                val rawDeltaX = when {
                    eventDeltaX != 0 -> eventDeltaX
                    prev != null && curX >= 0 && prev.first >= 0 && curX != prev.first -> curX - prev.first
                    else -> 0
                }

                val itemDelta = if (prev != null && curFrom >= 0 && prev.third >= 0 && curFrom != prev.third) {
                    curFrom - prev.third
                } else {
                    0
                }

                if (rawDeltaX == 0 && rawDeltaY == 0 && itemDelta == 0) return

                val density = resources.displayMetrics.density.coerceAtLeast(1f)
                val minScrollDeltaPx = (36f * density).toInt()
                val (direction, primaryDeltaPx) = when {
                    rawDeltaX == 0 && rawDeltaY == 0 -> {
                        val dir = if (itemDelta > 0) "down" else "up"
                        dir to (itemDelta * (64f * density).toInt())
                    }
                    kotlin.math.abs(rawDeltaX) > kotlin.math.abs(rawDeltaY) -> {
                        val dir = if (rawDeltaX > 0) "right" else "left"
                        dir to rawDeltaX
                    }
                    else -> {
                        val dir = if (rawDeltaY > 0) "down" else "up"
                        dir to rawDeltaY
                    }
                }

                val isImeVisible = runCatching {
                    windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
                }.getOrDefault(false)

                recorder.recordScroll(
                    packageName = pkg,
                    direction = direction,
                    screenContextHint = readCompactScreenTitleForLearning(),
                    deltaPx = primaryDeltaPx,
                    itemDelta = itemDelta,
                    minScrollDeltaPx = minScrollDeltaPx,
                    isEditableSource = false,
                    isImeVisible = isImeVisible
                )
            }

            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> {
                val source = event.source
                val cls = event.className?.toString().orEmpty()
                val isEditableSource = source?.isEditable == true ||
                    cls.contains("Edit", ignoreCase = true) ||
                    cls.contains("AutoComplete", ignoreCase = true)
                if (!isEditableSource) return
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && source?.isShowingHintText == true) {
                    return
                }

                val entered = event.text.joinToString("").ifBlank {
                    source?.text?.toString().orEmpty()
                }
                if (event.addedCount == 0 && event.removedCount == 0 && event.beforeText?.toString() == entered) {
                    return
                }

                val viewId = source?.viewIdResourceName?.substringAfterLast('/')?.trim().orEmpty()
                val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    source?.hintText?.toString()?.trim().orEmpty()
                } else ""
                val desc = source?.contentDescription?.toString()?.trim().orEmpty()
                val label = hint.ifBlank { desc.ifBlank { viewId } }
                val isSensitive = source?.isPassword == true ||
                    event.isPassword ||
                    label.contains("password", ignoreCase = true) ||
                    label.contains("sandi", ignoreCase = true) ||
                    label.contains("pin", ignoreCase = true) ||
                    label.contains("otp", ignoreCase = true)

                recorder.recordTextInput(
                    packageName = pkg,
                    targetLabel = label,
                    viewId = viewId,
                    enteredText = entered,
                    isSensitiveField = isSensitive,
                    screenContextHint = readCompactScreenTitleForLearning()
                )
            }
        }
    }

    private fun extractBestNodeLabel(node: AccessibilityNodeInfo?, event: AccessibilityEvent): String {
        val directText = node?.text?.toString()?.trim().orEmpty()
        if (directText.isNotBlank()) return directText
        val directDesc = node?.contentDescription?.toString()?.trim().orEmpty()
        if (directDesc.isNotBlank()) return directDesc
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val hint = node?.hintText?.toString()?.trim().orEmpty()
            if (hint.isNotBlank()) return hint
        }
        val eventText = event.text.mapNotNull { it?.toString()?.trim() }
            .firstOrNull { it.isNotBlank() }
            .orEmpty()
        if (eventText.isNotBlank()) return eventText
        val eventDesc = event.contentDescription?.toString()?.trim().orEmpty()
        if (eventDesc.isNotBlank()) return eventDesc
        // Fallback: inspect up to depth 3 inside clicked container (e.g. LinearLayout/CardView holding TextView)
        return collectSubtreeText(node, depth = 0).trim()
    }

    fun resolveAppLabelForLearning(pkg: String): String {
        val clean = pkg.trim()
        if (clean.isBlank()) return "Aplikasi"
        return runCatching {
            val info = packageManager.getApplicationInfo(clean, 0)
            packageManager.getApplicationLabel(info).toString().trim()
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: clean.substringAfterLast('.')
    }

    fun readCompactScreenTitleForLearning(): String {
        val root = activeOrFallbackRoot() ?: return ""
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        val snippets = mutableListOf<String>()
        var visited = 0
        while (queue.isNotEmpty() && visited < 30 && snippets.size < 3) {
            val n = queue.removeFirst()
            visited++
            if (n.isVisibleToUser) {
                val txt = n.text?.toString()?.trim().orEmpty()
                if (txt.length in 2..40 && !snippets.contains(txt)) {
                    snippets.add(txt)
                }
            }
            for (i in 0 until n.childCount) {
                n.getChild(i)?.let { queue.add(it) }
            }
        }
        return snippets.joinToString(" • ").take(80)
    }

    override fun onInterrupt() {
        stopVoiceCommandCapture()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        overlayObserverJob?.cancel()
        touchIndicatorObserverJob?.cancel()
        detachScreenControlOverlays()
        destroySpeechRecognizerOnMain()
        instance = null
        _isConnected.value = false
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        overlayObserverJob?.cancel()
        touchIndicatorObserverJob?.cancel()
        detachScreenControlOverlays()
        serviceScope.cancel()
        if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            runCatching { lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE) }
        }
        if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            runCatching { lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP) }
        }
        if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.CREATED)) {
            runCatching { lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY) }
        }
        store.clear()
        destroySpeechRecognizerOnMain()
        instance = null
        _isConnected.value = false
        super.onDestroy()
    }

    private fun startOverlayObserver() {
        overlayObserverJob?.cancel()
        overlayObserverJob = serviceScope.launch {
            combine(
                AndeeRuntime.orchestrator.screenOverlayState,
                AndeeRuntime.settingsState,
                SensitiveAppGuard.activeProtectedPackage,
                SensitiveAppGuard.manualSafePaused
            ) { overlayState, settings, _, _ ->
                overlayState to settings
            }.collect { (overlayState, settings) ->
                val isSafePaused = SensitiveAppGuard.isProtectionCurrentlyActive(settings)
                FloatingOrbService.setTemporarilyHiddenForSensitiveApp(isSafePaused)
                LiveMiniVisorService.setTemporarilyHiddenForSensitiveApp(isSafePaused)
                updateServiceFlagsForSafety(isSafePaused, settings.volumeShortcutEnabled)
                if (isSafePaused || !settings.screenControlOverlayEnabled || overlayState is ScreenControlOverlayState.Hidden) {
                    detachScreenControlOverlays()
                    if (isSafePaused || overlayState is ScreenControlOverlayState.Hidden) {
                        AndeeRuntime.clearScreenTouchIndicator()
                    }
                } else {
                    attachOrUpdateScreenControlOverlays(
                        showBorder = overlayState is ScreenControlOverlayState.Controlling,
                        accentColor = settings.character.primaryColor
                    )
                }
            }
        }
        touchIndicatorObserverJob?.cancel()
        touchIndicatorObserverJob = serviceScope.launch {
            AndeeRuntime.screenTouchIndicator.collect { indicator ->
                if (indicator != null) {
                    cursorOverlayView?.showTouchEvent(indicator)
                }
            }
        }
    }

    private fun attachOrUpdateScreenControlOverlays(
        showBorder: Boolean,
        accentColor: androidx.compose.ui.graphics.Color
    ) {
        if (!_isConnected.value) return
        val wm = windowManager ?: return
        val overlayWindowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_SYSTEM_OVERLAY
        }

        if (showBorder) {
            if (borderOverlayView == null) {
                val border = ScreenControlBorderView(this).apply {
                    setAccentColor(accentColor)
                }
                val borderParams = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    overlayWindowType,
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT
                )
                runCatching {
                    wm.addView(border, borderParams)
                    borderOverlayView = border
                }
            } else {
                borderOverlayView?.setAccentColor(accentColor)
            }

            if (cursorOverlayView == null) {
                val cursorView = ScreenControlCursorOverlayView(this).apply {
                    setAccentColor(accentColor)
                }
                val cursorParams = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    overlayWindowType,
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT
                )
                runCatching {
                    wm.addView(cursorView, cursorParams)
                    cursorOverlayView = cursorView
                }
                AndeeRuntime.screenTouchIndicator.value?.let { pending ->
                    cursorOverlayView?.showTouchEvent(pending)
                }
            } else {
                cursorOverlayView?.setAccentColor(accentColor)
            }
        } else {
            borderOverlayView?.let {
                runCatching { wm.removeView(it) }
                borderOverlayView = null
            }
            cursorOverlayView?.let {
                runCatching { wm.removeView(it) }
                cursorOverlayView = null
            }
        }

        if (hudOverlayView == null) {
            val hudParams = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayWindowType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = 76
            }
            hudLayoutParams = hudParams

            val composeHud = ComposeView(this).apply {
                setViewTreeLifecycleOwner(this@AndeeAccessibilityService)
                setViewTreeViewModelStoreOwner(this@AndeeAccessibilityService)
                setViewTreeSavedStateRegistryOwner(this@AndeeAccessibilityService)
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
                setContent {
                    val overlayState by AndeeRuntime.orchestrator.screenOverlayState.collectAsStateWithLifecycle()
                    val isLiveMiniVisorRunning by AndeeRuntime.isLiveMiniVisorRunning.collectAsStateWithLifecycle()
                    val settings by AndeeRuntime.settingsState.collectAsStateWithLifecycle()
                    val mood by AndeeRuntime.orchestrator.currentMood.collectAsStateWithLifecycle()
                    val isListening by AndeeRuntime.voiceEngine.isListening.collectAsStateWithLifecycle()
                    val isSpeaking by AndeeRuntime.voiceEngine.isSpeaking.collectAsStateWithLifecycle()
                    val voiceRms by AndeeRuntime.voiceEngine.voiceRmsNormalized.collectAsStateWithLifecycle()
                    val partialTranscript by AndeeRuntime.voiceEngine.partialTranscript.collectAsStateWithLifecycle()
                    val bluetoothMic by AndeeRuntime.voiceEngine.bluetoothMicStatus.collectAsStateWithLifecycle()

                    // When the shrunk Live Mini Visor is already guiding/stopping on screen,
                    // avoid duplicating a second Controlling visor card on top.
                    val shouldHideDuplicateControllingCard = isLiveMiniVisorRunning &&
                        overlayState is ScreenControlOverlayState.Controlling

                    if (!shouldHideDuplicateControllingCard) {
                        AndeeTheme(darkTheme = true) {
                            ScreenControlOverlayCard(
                                overlayState = overlayState,
                                character = settings.character,
                                mood = mood,
                                isListening = isListening,
                                isSpeaking = isSpeaking,
                                voiceRms = voiceRms,
                                partialTranscript = partialTranscript,
                                bluetoothMicStatus = bluetoothMic,
                                onStopControl = { AndeeRuntime.orchestrator.stopCurrentExecution() },
                                onConfirm = { AndeeRuntime.orchestrator.resolveOverlayConfirmation(OverlayDecision.Confirmed) },
                                onCancel = { AndeeRuntime.orchestrator.finishTaskConfirmation(announce = false) },
                                onVoiceFollowUp = { AndeeRuntime.orchestrator.triggerOverlayVoiceFollowUp() },
                                onSubmitFollowUpText = { text ->
                                    AndeeRuntime.orchestrator.resolveOverlayConfirmation(
                                        OverlayDecision.FollowUpInstruction(text)
                                    )
                                },
                                onRequestFocusForInput = { needsKeyboard ->
                                    setHudOverlayFocusable(needsKeyboard)
                                }
                            )
                        }
                    }
                }
            }
            runCatching {
                wm.addView(composeHud, hudParams)
                hudOverlayView = composeHud
            }
        }
    }

    private fun setHudOverlayFocusable(focusable: Boolean) {
        val wm = windowManager ?: return
        val hud = hudOverlayView ?: return
        val params = hudLayoutParams ?: return
        params.flags = if (focusable) {
            (params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv())
        } else {
            (params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        }
        runCatching { wm.updateViewLayout(hud, params) }
    }

    private fun detachScreenControlOverlays() {
        val wm = windowManager ?: return
        borderOverlayView?.let {
            runCatching { wm.removeView(it) }
            borderOverlayView = null
        }
        cursorOverlayView?.let {
            runCatching { wm.removeView(it) }
            cursorOverlayView = null
        }
        hudOverlayView?.let {
            runCatching { wm.removeView(it) }
            hudOverlayView = null
        }
        hudLayoutParams = null
    }

    private fun initSpeechRecognizerOnMain() {
        mainHandler.post {
            runCatching {
                if (speechRecognizer == null && SpeechRecognizer.isRecognitionAvailable(this)) {
                    speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
                }
            }
        }
    }

    private fun destroySpeechRecognizerOnMain() {
        mainHandler.post {
            _isVoiceListening.value = false
            _partialVoiceTranscript.value = ""
            _voiceRmsLevel.value = 0f
            runCatching { speechRecognizer?.destroy() }
            speechRecognizer = null
            runCatching { AndeeRuntime.voiceEngine.bluetoothRouter.releaseBluetoothMicRoute() }
        }
    }

    /**
     * Captures spoken user commands via Android SpeechRecognizer directly within AccessibilityService
     * and dispatches recognized utterances to the Gemini AI AgentOrchestrator.
     */
    fun startVoiceCommandCapture(
        localeTag: String = AndeeRuntime.settingsState.value.voiceLocaleTag,
        onCommandCaptured: ((String) -> Unit)? = null,
        onError: ((String) -> Unit)? = null
    ) {
        mainHandler.post {
            AndeeRuntime.ensureInitialized(applicationContext)

            val hasMicPermission = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasMicPermission) {
                val msg = "Izin mikrofon belum diberikan untuk pengenalan suara."
                AndeeRuntime.voiceEngine.updateExternalListeningState(listening = false, error = msg)
                onError?.invoke(msg)
                return@post
            }

            if (!SpeechRecognizer.isRecognitionAvailable(this)) {
                val msg = "Layanan SpeechRecognizer tidak tersedia di perangkat ini."
                AndeeRuntime.voiceEngine.updateExternalListeningState(listening = false, error = msg)
                onError?.invoke(msg)
                return@post
            }

            AndeeRuntime.voiceEngine.stopSpeaking()
            val preferBt = AndeeRuntime.settingsState.value.preferBluetoothMic
            val btRouted = AndeeRuntime.voiceEngine.bluetoothRouter.activateBluetoothMicIfAvailable(preferBt)

            runCatching { speechRecognizer?.destroy() }
            val createdRecognizer = runCatching {
                SpeechRecognizer.createSpeechRecognizer(this).apply {
                    setRecognitionListener(object : RecognitionListener {
                        override fun onReadyForSpeech(params: Bundle?) {
                            _isVoiceListening.value = true
                            _partialVoiceTranscript.value = ""
                            AndeeRuntime.voiceEngine.updateExternalListeningState(
                                listening = true,
                                partial = "",
                                rms = 0f
                            )
                        }

                        override fun onBeginningOfSpeech() {
                            _isVoiceListening.value = true
                            AndeeRuntime.voiceEngine.updateExternalListeningState(listening = true)
                        }

                        override fun onRmsChanged(rmsdB: Float) {
                            val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                            _voiceRmsLevel.value = normalized
                            AndeeRuntime.voiceEngine.updateExternalListeningState(
                                listening = true,
                                rms = normalized
                            )
                        }

                        override fun onBufferReceived(buffer: ByteArray?) {}

                        override fun onEndOfSpeech() {
                            _voiceRmsLevel.value = 0f
                            AndeeRuntime.voiceEngine.updateExternalListeningState(
                                listening = true,
                                rms = 0f
                            )
                        }

                        override fun onError(error: Int) {
                            _isVoiceListening.value = false
                            _voiceRmsLevel.value = 0f
                            _partialVoiceTranscript.value = ""
                            AndeeRuntime.voiceEngine.bluetoothRouter.releaseBluetoothMicRoute()
                            val message = when (error) {
                                SpeechRecognizer.ERROR_AUDIO -> "Gagal merekam audio mikrofon."
                                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Izin mikrofon belum diberikan."
                                SpeechRecognizer.ERROR_NETWORK,
                                SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Koneksi jaringan untuk suara bermasalah."
                                SpeechRecognizer.ERROR_NO_MATCH -> "Suara tidak terdengar jelas, coba lagi."
                                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Waktu bicara habis tanpa suara."
                                else -> "Pengenalan suara terhenti (kode $error)."
                            }
                            AndeeRuntime.voiceEngine.updateExternalListeningState(
                                listening = false,
                                partial = "",
                                rms = 0f,
                                error = message
                            )
                            onError?.invoke(message)
                        }

                        override fun onResults(results: Bundle?) {
                            _isVoiceListening.value = false
                            _voiceRmsLevel.value = 0f
                            AndeeRuntime.voiceEngine.bluetoothRouter.releaseBluetoothMicRoute()
                            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            val command = matches?.firstOrNull()?.trim().orEmpty()
                            _partialVoiceTranscript.value = ""
                            AndeeRuntime.voiceEngine.updateExternalListeningState(
                                listening = false,
                                partial = "",
                                rms = 0f
                            )
                            if (command.isNotEmpty()) {
                                if (onCommandCaptured != null) {
                                    onCommandCaptured(command)
                                } else {
                                    AndeeRuntime.orchestrator.submitTurn(command, TurnTrigger.USER_VOICE)
                                }
                            } else {
                                onError?.invoke("Suara kosong, coba lagi.")
                            }
                        }

                        override fun onPartialResults(partialResults: Bundle?) {
                            val partial = partialResults
                                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                ?.firstOrNull()
                                .orEmpty()
                            if (partial.isNotBlank()) {
                                _partialVoiceTranscript.value = partial
                                AndeeRuntime.voiceEngine.updateExternalListeningState(
                                    listening = true,
                                    partial = partial
                                )
                            }
                        }

                        override fun onEvent(eventType: Int, params: Bundle?) {}
                    })
                }
            }.getOrElse { err ->
                runCatching { AndeeRuntime.voiceEngine.bluetoothRouter.releaseBluetoothMicRoute() }
                val msg = "Gagal memulai layanan suara (${err.javaClass.simpleName})."
                AndeeRuntime.voiceEngine.updateExternalListeningState(listening = false, error = msg)
                onError?.invoke(msg)
                return@post
            }
            speechRecognizer = createdRecognizer

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                )
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, localeTag)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, localeTag)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            if (btRouted) {
                mainHandler.postDelayed({
                    runCatching { speechRecognizer?.startListening(intent) }.onFailure { err ->
                        runCatching { AndeeRuntime.voiceEngine.bluetoothRouter.releaseBluetoothMicRoute() }
                        _isVoiceListening.value = false
                        val msg = "Gagal menjalankan mikrofon suara (${err.javaClass.simpleName})."
                        AndeeRuntime.voiceEngine.updateExternalListeningState(listening = false, error = msg)
                        onError?.invoke(msg)
                    }
                }, 180L)
            } else {
                runCatching { speechRecognizer?.startListening(intent) }.onFailure { err ->
                    runCatching { AndeeRuntime.voiceEngine.bluetoothRouter.releaseBluetoothMicRoute() }
                    _isVoiceListening.value = false
                    val msg = "Gagal menjalankan mikrofon suara (${err.javaClass.simpleName})."
                    AndeeRuntime.voiceEngine.updateExternalListeningState(listening = false, error = msg)
                    onError?.invoke(msg)
                }
            }
        }
    }

    fun stopVoiceCommandCapture() {
        mainHandler.post {
            _isVoiceListening.value = false
            _voiceRmsLevel.value = 0f
            _partialVoiceTranscript.value = ""
            runCatching { speechRecognizer?.stopListening() }
            runCatching { AndeeRuntime.voiceEngine.bluetoothRouter.releaseBluetoothMicRoute() }
            runCatching {
                AndeeRuntime.voiceEngine.updateExternalListeningState(
                    listening = false,
                    partial = "",
                    rms = 0f
                )
            }
        }
    }

    fun readCurrentActivePackage(): String {
        return activeOrFallbackRoot()?.packageName?.toString()
            ?: _lastActivePackage.value
    }

    fun readBrowserUrlHint(): String? {
        val urlBarIds = setOf(
            "url_bar",
            "url_field",
            "location_bar",
            "location_bar_status",
            "address_bar",
            "omnibox_text",
            "mozac_browser_toolbar_url_view",
            "search_box_text",
            "browser_url",
            "url"
        )
        val topThresholdY = (resources.displayMetrics.heightPixels * 0.24f).toInt().coerceAtLeast(180)
        var fallbackTopUrl: String? = null

        for (root in candidateRoots()) {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            var visited = 0
            while (queue.isNotEmpty() && visited < 220) {
                val node = queue.removeFirst()
                visited++
                if (node.isVisibleToUser) {
                    val id = node.viewIdResourceName?.substringAfterLast('/')?.lowercase().orEmpty()
                    val text = node.text?.toString()?.trim().orEmpty()
                    val desc = node.contentDescription?.toString()?.trim().orEmpty()
                    val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        node.hintText?.toString()?.trim().orEmpty()
                    } else ""

                    val isUrlBar = id in urlBarIds || id.contains("url_bar") || id.contains("address_bar")
                    if (isUrlBar) {
                        listOf(text, desc, hint).firstNotNullOfOrNull {
                            ScreenScanAnalyzer.normalizeCandidateUrl(it)
                        }?.let { return it }
                    }

                    if (fallbackTopUrl == null) {
                        val rect = Rect()
                        node.getBoundsInScreen(rect)
                        if (rect.top in 0..topThresholdY || text.contains("http", ignoreCase = true)) {
                            fallbackTopUrl = listOf(text, desc)
                                .firstNotNullOfOrNull { ScreenScanAnalyzer.normalizeCandidateUrl(it) }
                        }
                    }
                }
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { queue.add(it) }
                }
            }
        }
        return fallbackTopUrl
    }

    /**
     * Membaca struktur layar. Setiap elemen diberi nomor `[n]`.
     * @param publishIndex true bila snapshot ini yang akan dilihat AI; nomor elemennya disimpan
     *   sehingga tool bisa memakai query "#n". Snapshot internal (deteksi selesai, helper) memakai false
     *   agar tidak menimpa nomor yang sedang dirujuk AI.
     */
    fun readScreenSnapshot(
        maxNodes: Int = 90,
        publishIndex: Boolean = false,
        maxTextChars: Int = 65
    ): String {
        val root = activeOrFallbackRoot()
            ?: candidateRoots().firstOrNull()
            ?: return "Tidak ada jendela aktif yang terbaca."
        val activePkg = root.packageName?.toString()
            ?: _lastActivePackage.value
        val metrics = resources.displayMetrics
        val lines = mutableListOf<String>()
        lines.add("Package aktif: $activePkg | Layar: ${metrics.widthPixels}x${metrics.heightPixels} px")
        val collected = mutableListOf<IndexedElement>()
        traverseNodes(root, lines, collected, maxNodes, depth = 0, maxTextChars = maxTextChars)
        if (publishIndex) {
            indexedElements = collected.withIndex().associate { (i, el) -> (i + 1) to el }
        }
        return lines.joinToString("\n")
    }

    /**
     * Menunggu sampai layar "diam": tidak ada event perubahan UI selama [quietMs].
     * Menggantikan jeda tetap (550/1000 ms) — lebih cepat bila aplikasi cepat, dan tidak membaca
     * layar setengah-jadi bila aplikasi lambat. Mengembalikan lama menunggu (ms).
     */
    suspend fun awaitUiIdle(
        minWaitMs: Long = 200L,
        quietMs: Long = 300L,
        maxWaitMs: Long = 2500L,
        expectChangeWithinMs: Long = 0L
    ): Long {
        val start = SystemClock.uptimeMillis()
        delay(minWaitMs.coerceAtLeast(0L))
        while (true) {
            val now = SystemClock.uptimeMillis()
            if (now - start >= maxWaitMs) break
            val sawChangeSinceStart = lastUiChangeEventAt >= start
            // Untuk aksi navigasi (buka app/URL), aplikasi bisa lambat mulai merespons:
            // tunggu sampai ada perubahan pertama (maks. expectChangeWithinMs) sebelum menilai "diam".
            if (!sawChangeSinceStart && now - start < expectChangeWithinMs) {
                delay(50L)
                continue
            }
            if (now - lastUiChangeEventAt >= quietMs) break
            delay(50L)
        }
        return SystemClock.uptimeMillis() - start
    }

    /** Penanda waktu sebelum aksi; dipakai [uiChangedSince] untuk laporan efek aksi. */
    fun uiChangeMarker(): Long = SystemClock.uptimeMillis()

    /** True bila ada event perubahan UI (dari aplikasi lain) sejak [marker]. */
    fun uiChangedSince(marker: Long): Boolean = lastUiChangeEventAt >= marker

    /**
     * Hasil baca ulang `type_text` terakhir: true = isi kolom cocok, false = tidak cocok,
     * null = tidak bisa dicek (kolom sandi / gagal dibaca).
     */
    @Volatile
    var lastTypedReadback: Boolean? = null
        private set

    /** Cari teks di SELURUH elemen yang terlihat (tidak dibatasi 90 node seperti snapshot). */
    fun screenContainsText(query: String): Boolean {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return false
        var visited = 0
        for (root in candidateRoots()) {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            while (queue.isNotEmpty() && visited < 2500) {
                val n = queue.removeFirst()
                visited++
                if (n.isVisibleToUser) {
                    val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) n.hintText else null
                    if (listOf(n.text, n.contentDescription, hint).any { it?.toString()?.lowercase()?.contains(q) == true }) {
                        return true
                    }
                }
                for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
            }
        }
        return false
    }

    fun currentActivePackage(): String =
        activeOrFallbackRoot()?.packageName?.toString()?.takeIf { it.isNotBlank() }
            ?: _lastActivePackage.value

    /** Adaptor untuk [StepConditions] (syarat expect / expect_gone / expect_app / wait_stable). */
    val screenProbe: ScreenProbe = object : ScreenProbe {
        override fun containsText(query: String): Boolean = screenContainsText(query)
        override fun activePackage(): String = currentActivePackage()
        override suspend fun awaitStable(maxWaitMs: Long) {
            awaitUiIdle(minWaitMs = 200L, quietMs = 400L, maxWaitMs = maxWaitMs)
        }
        override suspend fun pause(ms: Long) = delay(ms)
    }

    /** Deskripsi singkat elemen bernomor, mis. `#12 Button "Kirim"`, atau null bila nomor tidak dikenal. */
    fun describeElementRef(query: String?): String? {
        val idx = parseElementRef(query) ?: return null
        val el = indexedElements[idx] ?: return null
        return "#$idx ${el.label}"
    }

    /**
     * Mengubah "#12" menjadi teks/ID elemennya (untuk Skill yang direkam, karena nomor elemen
     * hanya berlaku pada satu snapshot). Query yang bukan nomor dikembalikan apa adanya.
     */
    fun portableQueryForRef(query: String?): String? {
        val idx = parseElementRef(query) ?: return query
        return indexedElements[idx]?.portableQuery?.takeIf { it.isNotBlank() } ?: query
    }

    private fun nodeSignature(node: AccessibilityNodeInfo): String {
        // Isi kolom input berubah saat diketik, jadi untuk kolom edit pakai hint, bukan teks.
        val text = if (node.isEditable) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) node.hintText?.toString()?.trim().orEmpty().take(45) else ""
        } else {
            node.text?.toString()?.trim().orEmpty().take(65)
        }
        val desc = node.contentDescription?.toString()?.trim().orEmpty().take(55)
        val viewId = node.viewIdResourceName?.substringAfterLast('/')?.trim().orEmpty()
        val cls = node.className?.toString()?.substringAfterLast('.')?.trim().orEmpty()
        return "$cls|$text|$desc|$viewId".lowercase()
    }

    /**
     * Mencari ulang node untuk nomor elemen. Node lama dipakai bila masih valid (refresh berhasil,
     * terlihat, dan tanda pengenalnya sama). Bila tidak, dicari node dengan tanda pengenal yang sama
     * yang posisinya paling dekat (mis. setelah layar sedikit bergeser). Bila tidak ada, null —
     * TIDAK menebak elemen lain, agar AI membaca layar ulang.
     */
    private fun resolveIndexedNode(idx: Int): AccessibilityNodeInfo? {
        val el = indexedElements[idx] ?: return null
        val node = el.node
        val stillValid = runCatching {
            node.refresh() && node.isVisibleToUser && nodeSignature(node) == el.signature
        }.getOrDefault(false)
        if (stillValid) return node

        // Cari pengganti hanya di jendela yang sama: bila sudah pindah ke layar/Activity lain,
        // jangan mengetuk elemen "mirip" di layar baru.
        val originalWindowId = runCatching { node.windowId }.getOrDefault(-1)
        var best: AccessibilityNodeInfo? = null
        var bestDist = Long.MAX_VALUE
        val rect = Rect()
        for (root in candidateRoots()) {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            while (queue.isNotEmpty()) {
                val n = queue.removeFirst()
                if (n.isVisibleToUser &&
                    (originalWindowId == -1 || n.windowId == originalWindowId) &&
                    nodeSignature(n) == el.signature
                ) {
                    n.getBoundsInScreen(rect)
                    val dx = (rect.centerX() - el.bounds.centerX()).toLong()
                    val dy = (rect.centerY() - el.bounds.centerY()).toLong()
                    val dist = dx * dx + dy * dy
                    if (dist < bestDist) {
                        bestDist = dist
                        best = n
                    }
                }
                for (i in 0 until n.childCount) {
                    n.getChild(i)?.let { queue.add(it) }
                }
            }
        }
        return best
    }

    private fun findFallbackAppRoot(): AccessibilityNodeInfo? {
        return runCatching { windows }.getOrDefault(emptyList())
            .filter { win ->
                win.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                    win.root != null &&
                    win.root?.packageName?.toString() != packageName
            }
            .sortedByDescending { win ->
                (if (win.isFocused) 2 else 0) + (if (win.isActive) 1 else 0)
            }
            .firstOrNull()
            ?.root
    }

    suspend fun captureScreenBitmap(): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return suspendCancellableCoroutine { cont ->
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        val buffer = screenshot.hardwareBuffer
                        val bitmap = try {
                            Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                                ?.copy(Bitmap.Config.ARGB_8888, false)
                        } finally {
                            buffer.close()
                        }
                        if (cont.isActive) cont.resume(bitmap)
                    }

                    override fun onFailure(errorCode: Int) {
                        if (cont.isActive) cont.resume(null)
                    }
                }
            )
        }
    }

    suspend fun captureResizedScreenBitmap(maxDimensionPx: Int = 1080): Bitmap? {
        val raw = captureScreenBitmap() ?: return null
        val maxSide = maxOf(raw.width, raw.height)
        if (maxSide <= maxDimensionPx || maxDimensionPx <= 0) {
            return raw
        }
        val scale = maxDimensionPx.toFloat() / maxSide.toFloat()
        val targetW = (raw.width * scale).toInt().coerceAtLeast(1)
        val targetH = (raw.height * scale).toInt().coerceAtLeast(1)
        return runCatching {
            val scaled = Bitmap.createScaledBitmap(raw, targetW, targetH, true)
            if (scaled != raw) {
                raw.recycle()
            }
            scaled
        }.getOrElse { raw }
    }

    private fun traverseNodes(
        node: AccessibilityNodeInfo?,
        out: MutableList<String>,
        collected: MutableList<IndexedElement>,
        maxNodes: Int,
        depth: Int,
        maxTextChars: Int = 65
    ) {
        if (node == null || out.size >= maxNodes) return

        val text = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            node.hintText?.toString()?.trim().orEmpty()
        } else ""
        val viewId = node.viewIdResourceName?.substringAfterLast('/')?.trim().orEmpty()
        val shortClass = node.className?.toString()?.substringAfterLast('.')?.trim().orEmpty()
        val isInteresting = text.isNotEmpty() ||
            desc.isNotEmpty() ||
            hint.isNotEmpty() ||
            node.isClickable ||
            node.isEditable ||
            node.isScrollable ||
            node.isCheckable

        if (isInteresting && node.isVisibleToUser) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            val cx = rect.centerX()
            val cy = rect.centerY()
            val flags = buildList {
                if (node.isClickable) add("click")
                if (node.isLongClickable) add("long")
                if (node.isEditable) add("edit")
                if (node.isPassword) add("pass")
                if (node.isScrollable) add("scroll")
                if (node.isCheckable) add(if (node.isChecked) "checked" else "unchecked")
                if (node.isFocused) add("focused")
            }.joinToString(",")
            val skipPriority = ScreenAdDetector.isSkipOrCloseAdControl(
                text = text,
                desc = desc,
                viewId = viewId,
                adContextActive = false
            )
            val isSponsored = skipPriority == 0 &&
                ScreenAdDetector.containsSponsoredIndicator("$text $desc $hint", viewId)
            val elementNumber = collected.size + 1
            val shortLabel = buildString {
                if (shortClass.isNotEmpty()) append(shortClass)
                val main = text.ifEmpty { desc.ifEmpty { hint.ifEmpty { viewId } } }
                if (main.isNotEmpty()) append(" \"${main.take(40)}\"")
            }.trim()
            collected.add(
                IndexedElement(
                    node = node,
                    bounds = Rect(rect),
                    signature = nodeSignature(node),
                    label = shortLabel,
                    portableQuery = text.ifEmpty { desc.ifEmpty { hint.ifEmpty { viewId } } }.take(65)
                )
            )
            val label = buildString {
                append("[$elementNumber] ")
                if (skipPriority >= 80 && (node.isClickable || node.parent?.isClickable == true)) {
                    append("[TOMBOL_LEWATI_IKLAN] ")
                } else if (isSponsored) {
                    append("[IKLAN] ")
                }
                val descCharsLimit = maxTextChars.coerceAtLeast(55)
                if (shortClass.isNotEmpty()) append("[$shortClass] ")
                if (text.isNotEmpty()) append("text=\"${text.take(maxTextChars)}\" ")
                if (desc.isNotEmpty()) append("desc=\"${desc.take(descCharsLimit)}\" ")
                if (hint.isNotEmpty() && hint != text) append("hint=\"${hint.take(45)}\" ")
                if (viewId.isNotEmpty()) append("id=$viewId ")
                append("pos=($cx,$cy)")
                if (flags.isNotEmpty()) append(" [$flags]")
            }
            out.add("${"  ".repeat(depth.coerceAtMost(4))}- $label")
        }

        for (i in 0 until node.childCount) {
            if (out.size >= maxNodes) break
            traverseNodes(node.getChild(i), out, collected, maxNodes, depth + 1, maxTextChars)
        }
    }

    suspend fun tapAt(x: Float, y: Float, indicatorLabel: String = "Ketuk layar"): Boolean {
        AndeeRuntime.emitScreenTouchIndicator(
            type = ScreenTouchActionType.TAP,
            startX = x,
            startY = y,
            label = indicatorLabel,
            durationMs = 360L
        )
        return tapAtMainDisplay(x, y)
    }

    private suspend fun tapAtMainDisplay(x: Float, y: Float): Boolean = suspendCancellableCoroutine { cont ->
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 90L))
            .build()
        val dispatched = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(false)
                }
            },
            null
        )
        if (!dispatched && cont.isActive) cont.resume(false)
    }

    suspend fun tapNode(query: String): Boolean {
        val cleanQuery = query.trim()
        val target = findMatchingNodeAcrossWindows(cleanQuery) ?: return false

        val rect = Rect()
        target.getBoundsInScreen(rect)
        val hasBounds = rect.width() > 0 && rect.height() > 0
        val label = if (cleanQuery.isNotBlank()) "Ketuk: ${cleanQuery.take(20)}" else "Ketuk tombol"

        var clickable: AccessibilityNodeInfo? = target
        while (clickable != null && !clickable.isClickable) {
            clickable = clickable.parent
        }
        if (clickable != null) {
            val clickRect = Rect()
            clickable.getBoundsInScreen(clickRect)
            val cx = if (clickRect.width() > 0) clickRect.centerX().toFloat() else rect.centerX().toFloat()
            val cy = if (clickRect.height() > 0) clickRect.centerY().toFloat() else rect.centerY().toFloat()
            if (hasBounds || (clickRect.width() > 0 && clickRect.height() > 0)) {
                AndeeRuntime.emitScreenTouchIndicator(
                    type = ScreenTouchActionType.TAP,
                    startX = cx,
                    startY = cy,
                    label = label,
                    durationMs = 360L
                )
            }
            if (clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
        }

        if (!hasBounds) return false
        return tapAt(rect.centerX().toFloat(), rect.centerY().toFloat(), indicatorLabel = label)
    }

    suspend fun longPressAt(
        x: Float,
        y: Float,
        durationMs: Long = 650L,
        indicatorLabel: String = "Tahan layar"
    ): Boolean {
        AndeeRuntime.emitScreenTouchIndicator(
            type = ScreenTouchActionType.LONG_PRESS,
            startX = x,
            startY = y,
            label = indicatorLabel,
            durationMs = durationMs.coerceIn(450L, 1500L)
        )
        return longPressAtMainDisplay(x, y, durationMs)
    }

    private suspend fun longPressAtMainDisplay(x: Float, y: Float, durationMs: Long): Boolean =
        suspendCancellableCoroutine { cont ->
            val path = Path().apply { moveTo(x, y) }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(450L, 1500L)))
                .build()
            val dispatched = dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                },
                null
            )
            if (!dispatched && cont.isActive) cont.resume(false)
        }

    suspend fun longPressNode(query: String): Boolean {
        val cleanQuery = query.trim()
        val target = findMatchingNodeAcrossWindows(cleanQuery) ?: return false
        val rect = Rect()
        target.getBoundsInScreen(rect)
        val hasBounds = rect.width() > 0 && rect.height() > 0
        val label = if (cleanQuery.isNotBlank()) "Tahan: ${cleanQuery.take(20)}" else "Tahan elemen"

        var longClickable: AccessibilityNodeInfo? = target
        while (longClickable != null && !longClickable.isLongClickable) {
            longClickable = longClickable.parent
        }
        if (longClickable != null) {
            if (hasBounds) {
                AndeeRuntime.emitScreenTouchIndicator(
                    type = ScreenTouchActionType.LONG_PRESS,
                    startX = rect.centerX().toFloat(),
                    startY = rect.centerY().toFloat(),
                    label = label,
                    durationMs = 650L
                )
            }
            if (longClickable.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) {
                return true
            }
        }

        if (!hasBounds) return false
        return longPressAt(rect.centerX().toFloat(), rect.centerY().toFloat(), indicatorLabel = label)
    }

    suspend fun swipe(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long = 320L,
        indicatorLabel: String = ScreenTouchIndicator.inferSwipeLabel(startX, startY, endX, endY)
    ): Boolean {
        AndeeRuntime.emitScreenTouchIndicator(
            type = ScreenTouchActionType.SWIPE,
            startX = startX,
            startY = startY,
            endX = endX,
            endY = endY,
            label = indicatorLabel,
            durationMs = durationMs.coerceIn(180L, 2500L)
        )
        return swipeMainDisplay(startX, startY, endX, endY, durationMs)
    }

    private suspend fun swipeMainDisplay(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long
    ): Boolean = suspendCancellableCoroutine { cont ->
        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(80L, 2500L)))
            .build()
        val dispatched = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(false)
                }
            },
            null
        )
        if (!dispatched && cont.isActive) cont.resume(false)
    }

    suspend fun dragDrop(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long = 650L,
        indicatorLabel: String = "Seret & lepas"
    ): Boolean {
        AndeeRuntime.emitScreenTouchIndicator(
            type = ScreenTouchActionType.DRAG,
            startX = startX,
            startY = startY,
            endX = endX,
            endY = endY,
            label = indicatorLabel,
            durationMs = (380L + durationMs).coerceIn(450L, 2200L)
        )
        return dragDropMainDisplay(startX, startY, endX, endY, durationMs)
    }

    private suspend fun dragDropMainDisplay(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long
    ): Boolean = suspendCancellableCoroutine { cont ->
        val safeDragDuration = durationMs.coerceIn(250L, 2000L)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // Phase 1: hold at start point to trigger drag-and-drop pickup (launcher icons, lists, etc.)
            val holdPath = Path().apply { moveTo(startX, startY) }
            val holdStroke = GestureDescription.StrokeDescription(holdPath, 0L, 380L, true)
            val holdGesture = GestureDescription.Builder().addStroke(holdStroke).build()

            val phase1Dispatched = dispatchGesture(
                holdGesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        // Phase 2: smoothly continue dragging from start to destination and release
                        val dragPath = Path().apply {
                            moveTo(startX, startY)
                            lineTo(endX, endY)
                        }
                        val moveStroke = holdStroke.continueStroke(dragPath, 0L, safeDragDuration, false)
                        val moveGesture = GestureDescription.Builder().addStroke(moveStroke).build()
                        val phase2Dispatched = dispatchGesture(
                            moveGesture,
                            object : GestureResultCallback() {
                                override fun onCompleted(gestureDescription: GestureDescription?) {
                                    if (cont.isActive) cont.resume(true)
                                }

                                override fun onCancelled(gestureDescription: GestureDescription?) {
                                    if (cont.isActive) cont.resume(false)
                                }
                            },
                            null
                        )
                        if (!phase2Dispatched && cont.isActive) cont.resume(false)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                },
                null
            )
            if (!phase1Dispatched && cont.isActive) cont.resume(false)
        } else {
            val dragPath = Path().apply {
                moveTo(startX, startY)
                lineTo(endX, endY)
            }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(dragPath, 0L, (380L + safeDragDuration).coerceIn(450L, 2200L)))
                .build()
            val dispatched = dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                },
                null
            )
            if (!dispatched && cont.isActive) cont.resume(false)
        }
    }

    suspend fun dragNode(fromQuery: String, toQuery: String): Boolean {
        val fromNode = findMatchingNodeAcrossWindows(fromQuery.trim()) ?: return false
        val toNode = findMatchingNodeAcrossWindows(toQuery.trim()) ?: return false

        val fromRect = Rect()
        val toRect = Rect()
        fromNode.getBoundsInScreen(fromRect)
        toNode.getBoundsInScreen(toRect)

        if (fromRect.width() <= 0 || fromRect.height() <= 0) return false
        if (toRect.width() <= 0 || toRect.height() <= 0) return false

        return dragDrop(
            startX = fromRect.centerX().toFloat(),
            startY = fromRect.centerY().toFloat(),
            endX = toRect.centerX().toFloat(),
            endY = toRect.centerY().toFloat()
        )
    }

    fun typeText(text: String, targetQuery: String?, submit: Boolean = false): Boolean {
        val targetNode = findEditableAcrossWindows(targetQuery?.trim()) ?: return false

        val rect = Rect()
        targetNode.getBoundsInScreen(rect)
        if (rect.width() > 0 && rect.height() > 0) {
            AndeeRuntime.emitScreenTouchIndicator(
                type = ScreenTouchActionType.TYPE,
                startX = rect.centerX().toFloat(),
                startY = rect.centerY().toFloat(),
                label = if (targetNode.isPassword) "Ketik sandi" else "Ketik teks",
                durationMs = 750L
            )
        }

        targetNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        targetNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)

        val setTextArgs = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        var written = targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, setTextArgs)

        if (!written) {
            // Fallback: copy to clipboard and trigger ACTION_PASTE for WebViews/custom editors
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            if (clipboard != null) {
                clipboard.setPrimaryClip(ClipData.newPlainText("andee_auto_write", text))
                written = targetNode.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            }
        }

        // Baca ulang isi kolom (konsep ActionEffect Mika): pastikan teks benar-benar masuk.
        lastTypedReadback = if (written && !targetNode.isPassword) {
            runCatching {
                targetNode.refresh()
                fun norm(s: String) = s.lowercase().replace(Regex("\\s+"), " ").trim()
                norm(targetNode.text?.toString().orEmpty()).contains(norm(text).take(60))
            }.getOrNull()
        } else null

        if (written && submit) {
            var submitted = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                submitted = targetNode.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            }
            if (!submitted) {
                val submitBtn = findSubmitButtonAcrossWindows()
                submitBtn?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
        }
        return written
    }

    /**
     * Injects a Vault secret directly into a password/input field without ever logging it.
     */
    fun fillSecretSafely(secretValue: String, targetQuery: String? = null): Boolean {
        val roots = candidateRoots()
        if (roots.isEmpty()) return false

        val refIdx = parseElementRef(targetQuery)
        val targetedNode = if (refIdx != null) {
            val node = resolveIndexedNode(refIdx) ?: return false
            if (node.isEditable) node else findPasswordNode(node) ?: findFirstEditable(node) ?: return false
        } else if (!targetQuery.isNullOrBlank()) {
            roots.firstNotNullOfOrNull { root ->
                val match = findMatchingNode(root, targetQuery, preferClickableNonEditable = false)
                when {
                    match == null -> null
                    match.isEditable -> match
                    else -> findPasswordNode(match) ?: findFirstEditable(match)
                }
            }
        } else null

        val passwordNode = targetedNode
            ?: roots.firstNotNullOfOrNull { findPasswordNode(it) }
            ?: roots.firstNotNullOfOrNull { root ->
                root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isVisibleToUser && it.isEditable }
            }
            ?: roots.firstNotNullOfOrNull { findFirstEditable(it) }
            ?: return false

        passwordNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, secretValue)
        }
        return passwordNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    /**
     * Fills a non-password username/email field when requested alongside Vault login execution.
     */
    fun fillAccountHintIfVisible(accountHint: String): Boolean {
        val cleanHint = accountHint.trim()
        if (cleanHint.isBlank()) return false
        val hintKeys = listOf("email", "e-mail", "username", "user", "akun", "account", "telepon", "phone", "hp")
        val targetNode = candidateRoots().firstNotNullOfOrNull { root ->
            findNonPasswordAccountField(root, hintKeys)
        } ?: return false

        targetNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, cleanHint)
        }
        return targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun findNonPasswordAccountField(
        root: AccessibilityNodeInfo,
        hintKeys: List<String>
    ): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var firstNonPasswordEditable: AccessibilityNodeInfo? = null
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser && node.isEditable && !node.isPassword) {
                if (firstNonPasswordEditable == null) {
                    firstNonPasswordEditable = node
                }
                val text = node.text?.toString()?.lowercase().orEmpty()
                val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
                val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    node.hintText?.toString()?.lowercase().orEmpty()
                } else ""
                val id = node.viewIdResourceName?.lowercase().orEmpty()
                val combined = "$text $desc $hint $id"
                if (hintKeys.any { combined.contains(it) }) {
                    return node
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return firstNonPasswordEditable
    }

    suspend fun scroll(direction: String): Boolean {
        val metrics = resources.displayMetrics
        val w = metrics.widthPixels.toFloat()
        val h = metrics.heightPixels.toFloat()
        val cx = w * 0.5f
        val cy = h * 0.5f

        val (startX, startY, endX, endY) = when (direction.lowercase()) {
            "down" -> listOf(cx, h * 0.72f, cx, h * 0.28f)
            "up" -> listOf(cx, h * 0.28f, cx, h * 0.72f)
            "left" -> listOf(w * 0.8f, cy, w * 0.2f, cy)
            "right" -> listOf(w * 0.2f, cy, w * 0.8f, cy)
            else -> listOf(cx, h * 0.72f, cx, h * 0.28f)
        }
        return swipe(
            startX,
            startY,
            endX,
            endY,
            durationMs = 320L,
            indicatorLabel = ScreenTouchIndicator.formatDirectionLabel(direction)
        )
    }

    fun performNavAction(action: String): Boolean {
        val globalId = when (action.trim().lowercase()) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> GLOBAL_ACTION_QUICK_SETTINGS
            "power_dialog" -> GLOBAL_ACTION_POWER_DIALOG
            "lock_screen" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) GLOBAL_ACTION_LOCK_SCREEN
                else return false
            }
            "screenshot" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) GLOBAL_ACTION_TAKE_SCREENSHOT
                else return false
            }
            "all_apps" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) GLOBAL_ACTION_ACCESSIBILITY_ALL_APPS
                else return false
            }
            "dismiss_notifications" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE
                else return false
            }
            else -> return false
        }
        return performGlobalAction(globalId)
    }

    fun openApp(appNameOrPackage: String): Boolean {
        return AppLauncherHelper.launchApp(this, appNameOrPackage).launched
    }

    /**
     * Fallback notification action executor using Accessibility notification shade UI
     * when a notification doesn't expose an inline PendingIntent or RemoteInput.
     */
    suspend fun performNotificationShadeAction(
        target: DetectedNotification,
        actionType: String,
        replyText: String?
    ): Boolean {
        val openedShade = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
        if (!openedShade) return false
        delay(500L)

        val shadeRoots = buildList {
            runCatching { rootInActiveWindow }.getOrNull()?.let { add(it) }
            runCatching { windows }.getOrDefault(emptyList()).forEach { win ->
                val r = win.root
                if (r != null && (win.type == AccessibilityWindowInfo.TYPE_SYSTEM ||
                        win.type == AccessibilityWindowInfo.TYPE_APPLICATION) &&
                    none { it == r }
                ) {
                    add(r)
                }
            }
        }

        val notifNode = shadeRoots.firstNotNullOfOrNull { root ->
            findMatchingNode(root, target.title)
                ?: target.text.take(24).takeIf { it.isNotBlank() }?.let { findMatchingNode(root, it) }
                ?: findMatchingNode(root, target.appName)
        } ?: return false

        // Walk up slightly to the enclosing notification row/container to locate its action buttons
        var container: AccessibilityNodeInfo? = notifNode
        for (step in 0 until 4) {
            val parent = container?.parent ?: break
            container = parent
        }
        val searchRoot = container ?: notifNode

        if (actionType == "open") {
            var clickable: AccessibilityNodeInfo? = notifNode
            while (clickable != null && !clickable.isClickable) {
                clickable = clickable.parent
            }
            if (clickable?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return true
            val rect = Rect()
            notifNode.getBoundsInScreen(rect)
            return rect.width() > 0 && rect.height() > 0 && tapAt(rect.centerX().toFloat(), rect.centerY().toFloat())
        }

        val actionButton = findNotificationShadeButton(searchRoot, actionType)
        if (actionButton != null) {
            val clicked = actionButton.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            if (clicked) {
                if (actionType == "reply" && !replyText.isNullOrBlank()) {
                    delay(400L)
                    return typeText(replyText, targetQuery = null, submit = true)
                }
                return true
            }
        }

        // For archive / dismiss / delete when no explicit button is visible, swipe the notification horizontally
        if (actionType == "archive" || actionType == "dismiss" || actionType == "delete") {
            val rect = Rect()
            notifNode.getBoundsInScreen(rect)
            if (rect.width() > 40 && rect.height() > 0) {
                val y = rect.centerY().toFloat()
                val startX = (rect.left + rect.width() * 0.25f)
                val endX = (rect.right + rect.width() * 0.65f)
                return swipe(startX, y, endX, y, durationMs = 260L)
            }
        }
        return false
    }

    private fun findNotificationShadeButton(
        root: AccessibilityNodeInfo,
        normalizedAction: String
    ): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser && node.isClickable) {
                val label = node.text?.toString().orEmpty()
                val desc = node.contentDescription?.toString().orEmpty()
                if (NotificationActionHub.matchesActionLabel(label, normalizedAction) ||
                    NotificationActionHub.matchesActionLabel(desc, normalizedAction)
                ) {
                    return node
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return null
    }

    private fun activeOrFallbackRoot(): AccessibilityNodeInfo? {
        val active = runCatching { rootInActiveWindow }.getOrNull()
        if (active != null && active.packageName?.toString() != packageName) {
            return active
        }
        return findFallbackAppRoot() ?: active
    }

    private fun candidateRoots(): List<AccessibilityNodeInfo> {
        val roots = mutableListOf<AccessibilityNodeInfo>()
        val active = runCatching { rootInActiveWindow }.getOrNull()
        active?.takeIf { it.packageName?.toString() != packageName }?.let { roots.add(it) }
        runCatching { windows }.getOrDefault(emptyList()).forEach { win ->
            val r = win.root
            if (r != null &&
                win.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                r.packageName?.toString() != packageName &&
                roots.none { it == r }
            ) {
                roots.add(r)
            }
        }
        if (roots.isEmpty()) {
            active?.let { roots.add(it) }
        }
        return roots
    }

    suspend fun scrollAndTap(
        query: String,
        direction: String = "down",
        maxScrolls: Int = 4
    ): Boolean {
        if (tapNode(query)) return true
        repeat(maxScrolls.coerceIn(1, 6)) {
            if (!scroll(direction)) return false
            awaitUiIdle(minWaitMs = 150L, quietMs = 250L, maxWaitMs = 1200L)
            if (tapNode(query)) return true
        }
        return false
    }

    suspend fun findAndTapButtonByKeywords(
        keywords: List<String>,
        excludeKeywords: List<String> = emptyList()
    ): String? {
        val kwLower = keywords.map { it.lowercase() }
        val exLower = excludeKeywords.map { it.lowercase() }
        for (root in candidateRoots()) {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            var bestNode: AccessibilityNodeInfo? = null
            var bestScore = Int.MIN_VALUE
            var bestLabel = ""

            while (queue.isNotEmpty()) {
                val node = queue.removeFirst()
                if (node.isVisibleToUser && !node.isEditable) {
                    val text = node.text?.toString()?.trim().orEmpty()
                    val desc = node.contentDescription?.toString()?.trim().orEmpty()
                    val combined = "$text $desc".lowercase().trim()
                    if (combined.isNotBlank() && exLower.none { combined.contains(it) }) {
                        val matchedKw = kwLower.firstOrNull { kw ->
                            text.equals(kw, ignoreCase = true) ||
                                desc.equals(kw, ignoreCase = true) ||
                                combined.contains(kw)
                        }
                        if (matchedKw != null) {
                            var clickable: AccessibilityNodeInfo? = node
                            var depthUp = 0
                            while (clickable != null && !clickable.isClickable && depthUp < 4) {
                                clickable = clickable.parent
                                depthUp++
                            }
                            if (clickable != null && clickable.isClickable) {
                                var score = 50
                                if (text.equals(matchedKw, ignoreCase = true) || desc.equals(matchedKw, ignoreCase = true)) {
                                    score += 60
                                }
                                if (node.isClickable) score += 20
                                if (score > bestScore) {
                                    bestScore = score
                                    bestNode = clickable
                                    bestLabel = text.ifBlank { desc }
                                }
                            }
                        }
                    }
                }
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { queue.add(it) }
                }
            }

            if (bestNode != null) {
                if (bestNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return bestLabel
                }
                val rect = Rect()
                bestNode.getBoundsInScreen(rect)
                if (rect.width() > 0 && rect.height() > 0 && tapAt(rect.centerX().toFloat(), rect.centerY().toFloat())) {
                    return bestLabel
                }
            }
        }
        return null
    }

    /**
     * Smartly taps the first real content card/result on screen (skipping top search bars,
     * filter chips, ad badges, and bottom navigation bars).
     */
    suspend fun tapFirstContentResult(query: String = ""): Boolean {
        val h = resources.displayMetrics.heightPixels
        val w = resources.displayMetrics.widthPixels
        val minContentY = (h * 0.16f).toInt()
        val maxContentY = (h * 0.88f).toInt()
        val queryTokens = query.lowercase().split(" ").filter { it.length >= 2 }
        val adOrNoiseWords = listOf(
            "sponsored", "iklan", "ads", "subscribe", "langganan",
            "bagikan", "share", "shorts", "filter", "telusuri", "search",
            "penelusuran suara", "voice search", "kembali", "navigate up"
        )

        var bestNode: AccessibilityNodeInfo? = null
        var bestScore = Int.MIN_VALUE

        for (root in candidateRoots()) {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            while (queue.isNotEmpty()) {
                val node = queue.removeFirst()
                if (node.isVisibleToUser && node.isClickable && !node.isEditable) {
                    val rect = Rect()
                    node.getBoundsInScreen(rect)
                    val cy = rect.centerY()
                    if (cy in minContentY..maxContentY && rect.width() > w * 0.35f && rect.height() > 80) {
                        val combinedText = collectSubtreeText(node).lowercase()
                        val subtreeIds = collectSubtreeViewIds(node).lowercase()
                        val isAdCard = ScreenAdDetector.containsSponsoredIndicator(combinedText, subtreeIds)
                        val isNoise = adOrNoiseWords.any { combinedText == it || combinedText.startsWith("$it ") }
                        if (combinedText.isNotBlank() && !isAdCard && !isNoise) {
                            var score = 40
                            if (rect.height() > 150) score += 25
                            if (rect.width() > w * 0.65f) score += 20
                            val tokenHits = queryTokens.count { combinedText.contains(it) }
                            score += tokenHits * 18
                            // Slightly prefer items higher up in the content feed
                            score -= ((cy - minContentY) / 140)
                            if (score > bestScore) {
                                bestScore = score
                                bestNode = node
                            }
                        }
                    }
                }
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { queue.add(it) }
                }
            }
        }

        val chosen = bestNode ?: return false
        if (chosen.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        val rect = Rect()
        chosen.getBoundsInScreen(rect)
        return rect.width() > 0 && rect.height() > 0 && tapAt(rect.centerX().toFloat(), rect.centerY().toFloat())
    }

    /**
     * Attempts to skip or close an active visible ad / promotional overlay if a clickable
     * skip/close candidate is currently present on screen. Returns tapped label or null.
     */
    suspend fun dismissVisibleAdIfPossible(): String? {
        val snapshot = readScreenSnapshot(maxNodes = 65)
        val report = ScreenAdDetector.analyzeSnapshot(snapshot)
        val candidate = report.skipOrCloseCandidates.firstOrNull() ?: return null
        if (candidate.label.isNotBlank() && tapNode(candidate.label)) {
            return candidate.label
        }
        val x = candidate.x
        val y = candidate.y
        if (x != null && y != null && x > 0f && y > 0f && tapAt(x, y)) {
            return candidate.label.ifBlank { "tombol tutup iklan" }
        }
        return null
    }

    private fun collectSubtreeText(node: AccessibilityNodeInfo?, depth: Int = 0): String {
        if (node == null || depth > 4) return ""
        val parts = mutableListOf<String>()
        node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { parts.add(it) }
        node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { parts.add(it) }
        for (i in 0 until node.childCount) {
            val childText = collectSubtreeText(node.getChild(i), depth + 1)
            if (childText.isNotEmpty()) parts.add(childText)
        }
        return parts.joinToString(" ").take(240)
    }

    private fun collectSubtreeViewIds(node: AccessibilityNodeInfo?, depth: Int = 0): String {
        if (node == null || depth > 4) return ""
        val parts = mutableListOf<String>()
        node.viewIdResourceName?.substringAfterLast('/')?.trim()?.takeIf { it.isNotEmpty() }?.let { parts.add(it) }
        for (i in 0 until node.childCount) {
            val childIds = collectSubtreeViewIds(node.getChild(i), depth + 1)
            if (childIds.isNotEmpty()) parts.add(childIds)
        }
        return parts.joinToString(" ").take(180)
    }

    private fun findMatchingNodeAcrossWindows(
        query: String,
        preferClickableNonEditable: Boolean = true
    ): AccessibilityNodeInfo? {
        if (query.isBlank()) return null
        // Rujukan nomor elemen ("#12") → node pasti dari snapshot; tidak jatuh ke pencarian teks.
        parseElementRef(query)?.let { return resolveIndexedNode(it) }
        for (root in candidateRoots()) {
            val match = findMatchingNode(root, query, preferClickableNonEditable)
            if (match != null) return match
        }
        return null
    }

    private fun findEditableAcrossWindows(targetQuery: String?): AccessibilityNodeInfo? {
        parseElementRef(targetQuery)?.let { idx ->
            val node = resolveIndexedNode(idx) ?: return null
            return if (node.isEditable) node else findFirstEditable(node)
        }
        for (root in candidateRoots()) {
            if (!targetQuery.isNullOrBlank()) {
                val match = findMatchingNode(root, targetQuery, preferClickableNonEditable = false)
                if (match != null) {
                    if (match.isEditable) return match
                    val nestedEditable = findFirstEditable(match)
                    if (nestedEditable != null) return nestedEditable
                }
            }
        }
        for (root in candidateRoots()) {
            val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (focused != null && focused.isVisibleToUser && focused.isEditable) return focused
            val first = findFirstEditable(root)
            if (first != null) return first
        }
        return null
    }

    private fun findSubmitButtonAcrossWindows(): AccessibilityNodeInfo? {
        val keywords = listOf("kirim", "send", "search", "cari", "enter", "go", "done", "selesai")
        for (root in candidateRoots()) {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            while (queue.isNotEmpty()) {
                val node = queue.removeFirst()
                if (node.isVisibleToUser && node.isClickable && !node.isEditable) {
                    val text = node.text?.toString()?.lowercase().orEmpty()
                    val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
                    val id = node.viewIdResourceName?.lowercase().orEmpty()
                    if (keywords.any { kw -> text == kw || desc.contains(kw) || id.contains(kw) }) {
                        return node
                    }
                }
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { queue.add(it) }
                }
            }
        }
        return null
    }

    private fun findMatchingNode(
        root: AccessibilityNodeInfo,
        query: String,
        preferClickableNonEditable: Boolean = true
    ): AccessibilityNodeInfo? {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return null
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var bestMatch: AccessibilityNodeInfo? = null
        var bestScore = Int.MIN_VALUE

        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser) {
                val text = node.text?.toString()?.trim()?.lowercase().orEmpty()
                val desc = node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
                val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    node.hintText?.toString()?.trim()?.lowercase().orEmpty()
                } else ""
                val id = node.viewIdResourceName?.substringAfterLast('/')?.lowercase().orEmpty()

                val targetsAdControl = queryTargetsAdControl(q)

                val matches = text.contains(q) || desc.contains(q) || hint.contains(q) || id.contains(q)
                if (matches) {
                    var score = 0
                    when {
                        text == q || desc == q -> score += 120
                        text.startsWith(q) || desc.startsWith(q) -> score += 80
                        hint == q || hint.startsWith(q) -> score += 60
                        text.contains(q) || desc.contains(q) -> score += 45
                        else -> score += 25
                    }
                    if (!targetsAdControl && ScreenAdDetector.containsSponsoredIndicator("$text $desc $hint", id)) {
                        score -= 140
                    } else if (targetsAdControl && ScreenAdDetector.isSkipOrCloseAdControl(text, desc, id, adContextActive = true) > 0) {
                        score += 50
                    }
                    if (preferClickableNonEditable) {
                        if (node.isEditable) {
                            score -= 55 // Avoid hitting search input boxes when tapping results
                        } else if (node.isClickable || node.parent?.isClickable == true) {
                            score += 35
                        }
                    } else if (node.isEditable) {
                        score += 50
                    }
                    if (score > bestScore) {
                        bestScore = score
                        bestMatch = node
                    }
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return bestMatch
    }

    private fun findPasswordNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser && node.isEditable && node.isPassword) {
                return node
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return null
    }

    private fun findFirstEditable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser && node.isEditable) return node
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return null
    }

    /**
     * True bila query memang menargetkan tombol iklan. Dicek per KATA utuh — versi lama memakai
     * `contains("ad")` sehingga "Add", "Download", "Upload", "Ada" ikut dianggap tombol iklan.
     */
    private fun queryTargetsAdControl(q: String): Boolean {
        val words = q.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }.toSet()
        val adWords = setOf("skip", "lewati", "tutup", "close", "iklan", "ad", "ads")
        return words.any { it in adWords }
    }

    /** "#12", "# 12", atau "[12]" → 12. Angka polos ("5") TIDAK dianggap nomor agar tetap bisa mengetuk teks "5". */
    private fun parseElementRef(query: String?): Int? {
        val q = query?.trim().orEmpty()
        val m = ELEMENT_REF_REGEX.matchEntire(q) ?: return null
        return (m.groupValues[1].ifEmpty { m.groupValues[2] }).toIntOrNull()?.takeIf { it > 0 }
    }
}
