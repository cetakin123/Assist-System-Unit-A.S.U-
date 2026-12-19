package com.example.device

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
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
import com.example.MainActivity
import com.example.R
import com.example.core.AndeeRuntime
import com.example.core.GeminiLiveConnectionState
import com.example.core.OrbMood
import com.example.core.ScreenControlOverlayState
import com.example.ui.components.LiveEyePaletteMode
import com.example.ui.components.MiniVisorAvatar
import com.example.ui.theme.AndeeTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Dedicated floating overlay service exclusively for A.S.U Live mode when minimized
 * or controlling the phone. Completely independent from FloatingOrbService.
 */
class LiveMiniVisorService : Service(), LifecycleOwner, ViewModelStoreOwner, SavedStateRegistryOwner {

    companion object {
        private const val CHANNEL_ID = "asu_live_mini_visor_channel"
        private const val NOTIF_ID = 1015
        private const val ACTION_STOP_LIVE = "com.example.action.STOP_LIVE_MINI_VISOR"

        private const val PREFS_NAME = "asu_live_visor_prefs"
        private const val KEY_CENTER_X = "live_visor_center_x"
        private const val KEY_CENTER_Y = "live_visor_center_y"

        const val VISOR_WIDTH_DP = 118f
        const val VISOR_HEIGHT_DP = 64f
        private const val PANEL_WIDTH_DP = 256f
        private const val PANEL_HEIGHT_DP = 104f
        private const val PANEL_GAP_DP = 8f

        private val _temporarilyHiddenForBanking = MutableStateFlow(false)
        val temporarilyHiddenForBanking: StateFlow<Boolean> = _temporarilyHiddenForBanking.asStateFlow()

        fun setTemporarilyHiddenForSensitiveApp(hidden: Boolean) {
            _temporarilyHiddenForBanking.value = hidden
        }

        fun isLiveStateActive(state: GeminiLiveConnectionState): Boolean =
            state == GeminiLiveConnectionState.CONNECTING ||
                state == GeminiLiveConnectionState.LIVE_LISTENING ||
                state == GeminiLiveConnectionState.THINKING_TOOL ||
                state == GeminiLiveConnectionState.LIVE_SPEAKING

        fun shouldShowLiveMiniVisor(
            isLiveActive: Boolean,
            isFullscreenLiveVisible: Boolean,
            canDrawOverlays: Boolean,
            isSensitivePaused: Boolean
        ): Boolean = isLiveActive &&
            !isFullscreenLiveVisible &&
            canDrawOverlays &&
            !isSensitivePaused

        private fun canDrawOverlaysSafe(context: Context): Boolean =
            runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)

        fun showForLiveControl(context: Context) {
            runCatching {
                val appCtx = context.applicationContext ?: context
                AndeeRuntime.ensureInitialized(appCtx)
                val settings = AndeeRuntime.settingsState.value
                val isSensitive = _temporarilyHiddenForBanking.value ||
                    SensitiveAppGuard.isProtectionCurrentlyActive(settings)
                val shouldShow = shouldShowLiveMiniVisor(
                    isLiveActive = true,
                    isFullscreenLiveVisible = AndeeRuntime.isLiveFaceFullscreenVisible.value,
                    canDrawOverlays = canDrawOverlaysSafe(appCtx),
                    isSensitivePaused = isSensitive
                )
                if (!shouldShow) return
                val intent = Intent(appCtx, LiveMiniVisorService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    appCtx.startForegroundService(intent)
                } else {
                    appCtx.startService(intent)
                }
            }
        }

        fun ensureShownIfLiveActive(context: Context) {
            runCatching {
                val appCtx = context.applicationContext ?: context
                AndeeRuntime.ensureInitialized(appCtx)
                val liveState = AndeeRuntime.geminiLiveEngine.uiState.value.connectionState
                if (isLiveStateActive(liveState)) {
                    showForLiveControl(appCtx)
                }
            }
        }

        fun stop(context: Context) {
            runCatching {
                val appCtx = context.applicationContext ?: context
                appCtx.stopService(Intent(appCtx, LiveMiniVisorService::class.java))
            }
        }

        private fun safeCoerceIn(value: Int, minVal: Int, maxVal: Int): Int =
            if (maxVal < minVal) minVal else value.coerceIn(minVal, maxVal)
    }

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val store = ViewModelStore()
    private val savedStateController = SavedStateRegistryController.create(this)

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val viewModelStore: ViewModelStore get() = store
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    private var windowManager: WindowManager? = null
    private var overlayView: ComposeView? = null
    private var windowLayoutParams: WindowManager.LayoutParams? = null

    private val _centerState = MutableStateFlow(IntOffset(180, 320))
    private val _screenSizeState = MutableStateFlow(IntSize(1080, 2400))
    private var explicitStopRequested = false
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var visibilityObserverJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        runCatching { savedStateController.performRestore(null) }
        if (lifecycleRegistry.currentState == Lifecycle.State.INITIALIZED) {
            runCatching { lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE) }
        }
        runCatching { AndeeRuntime.ensureInitialized(applicationContext) }
        updateScreenSizeMetrics()
        _centerState.value = runCatching { loadSavedCenter() }.getOrDefault(IntOffset(180, 320))

        val fgOk = startForegroundNotification()
        if (!fgOk || !canDrawOverlaysSafe(this)) {
            shutdownSelf()
            return
        }

        runCatching {
            if (lifecycleRegistry.currentState == Lifecycle.State.CREATED) {
                lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
                lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            }
        }

        AndeeRuntime.setLiveMiniVisorRunning(true)
        // Always ensure regular Orb/Visor stays hidden while Live Mini Visor is active
        FloatingOrbService.setTemporarilyHiddenForLiveMode(true)
        startVisibilityObserver()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_LIVE) {
            runCatching { AndeeRuntime.geminiLiveEngine.stopSession() }
            shutdownSelf()
            return START_NOT_STICKY
        }
        runCatching { AndeeRuntime.ensureInitialized(applicationContext) }
        FloatingOrbService.setTemporarilyHiddenForLiveMode(true)
        val liveState = AndeeRuntime.geminiLiveEngine.uiState.value.connectionState
        if (!isLiveStateActive(liveState) && !AndeeRuntime.isLiveFaceFullscreenVisible.value) {
            // Live might still be starting via tool execution; keep service alive briefly
            // and let visibilityObserver shut it down once Live goes DISCONNECTED.
        }
        return START_NOT_STICKY
    }

    private fun startVisibilityObserver() {
        visibilityObserverJob?.cancel()
        visibilityObserverJob = serviceScope.launch {
            var sawActiveLive = isLiveStateActive(AndeeRuntime.geminiLiveEngine.uiState.value.connectionState)
            combine(
                AndeeRuntime.geminiLiveEngine.uiState,
                AndeeRuntime.isLiveFaceFullscreenVisible,
                _temporarilyHiddenForBanking
            ) { liveUi, isFullscreen, isBankingHidden ->
                Triple(liveUi.connectionState, isFullscreen, isBankingHidden)
            }.collect { (connState, isFullscreen, isBankingHidden) ->
                val isActive = isLiveStateActive(connState)
                if (isActive) {
                    sawActiveLive = true
                }
                val isLiveModeBusy = isActive || isFullscreen
                FloatingOrbService.setTemporarilyHiddenForLiveMode(isLiveModeBusy)

                if (sawActiveLive && !isActive && connState == GeminiLiveConnectionState.DISCONNECTED) {
                    shutdownSelf()
                    return@collect
                }

                val shouldAttach = shouldShowLiveMiniVisor(
                    isLiveActive = isActive || !sawActiveLive,
                    isFullscreenLiveVisible = isFullscreen,
                    canDrawOverlays = canDrawOverlaysSafe(this@LiveMiniVisorService),
                    isSensitivePaused = isBankingHidden
                )
                if (shouldAttach && !explicitStopRequested) {
                    attachOverlay()
                } else {
                    detachOverlayOnly()
                }
            }
        }
    }

    private fun startForegroundNotification(): Boolean {
        return runCatching {
            val manager = getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager != null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.live_visor_channel_name),
                    NotificationManager.IMPORTANCE_LOW
                ).apply { setShowBadge(false) }
                manager.createNotificationChannel(channel)
            }

            val openLiveIntent = PendingIntent.getActivity(
                this,
                201,
                Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    putExtra(MainActivity.EXTRA_OPEN_LIVE_MODE, true)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val stopLiveIntent = PendingIntent.getService(
                this,
                202,
                Intent(this, LiveMiniVisorService::class.java).apply { action = ACTION_STOP_LIVE },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val notification = NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_asu_notif)
                .setContentTitle(getString(R.string.live_visor_notif_title))
                .setContentText(getString(R.string.live_visor_notif_body))
                .setContentIntent(openLiveIntent)
                .addAction(0, "Akhiri Live", stopLiveIntent)
                .setOngoing(true)
                .setSilent(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .build()

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIF_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIF_ID, notification)
            }
            true
        }.getOrDefault(false)
    }

    private fun attachOverlay(): Boolean {
        if (overlayView != null) return true
        if (!canDrawOverlaysSafe(this)) return false

        val wm = (getSystemService(WINDOW_SERVICE) as? WindowManager) ?: return false
        windowManager = wm
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        updateScreenSizeMetrics()
        val dm = resources.displayMetrics
        val initW = (VISOR_WIDTH_DP * dm.density).roundToInt().coerceAtLeast(118)
        val initH = (VISOR_HEIGHT_DP * dm.density).roundToInt().coerceAtLeast(64)
        val center = _centerState.value

        val params = WindowManager.LayoutParams(
            initW,
            initH,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = safeCoerceIn(center.x - initW / 2, 0, dm.widthPixels - initW)
            y = safeCoerceIn(center.y - initH / 2, 0, dm.heightPixels - initH)
        }
        windowLayoutParams = params

        val view = ComposeView(this).apply {
            setViewTreeLifecycleOwner(this@LiveMiniVisorService)
            setViewTreeViewModelStoreOwner(this@LiveMiniVisorService)
            setViewTreeSavedStateRegistryOwner(this@LiveMiniVisorService)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                val curCenter by _centerState.collectAsStateWithLifecycle()
                val screenSize by _screenSizeState.collectAsStateWithLifecycle()
                AndeeTheme(darkTheme = true) {
                    LiveMiniVisorOverlayContent(
                        center = curCenter,
                        screenWidthPx = screenSize.width,
                        screenHeightPx = screenSize.height,
                        onWindowFrameChanged = { l, t, w, h -> updateWindowBounds(l, t, w, h) },
                        onDragToCenter = { rawX, rawY ->
                            val metrics = resources.displayMetrics
                            val clamped = clampCenter(rawX, rawY, metrics.widthPixels, metrics.heightPixels, metrics.density)
                            _centerState.value = clamped
                            windowLayoutParams?.let { lp ->
                                val targetX = safeCoerceIn(clamped.x - lp.width / 2, 0, metrics.widthPixels - lp.width)
                                val targetY = safeCoerceIn(clamped.y - lp.height / 2, 0, metrics.heightPixels - lp.height)
                                if (lp.x != targetX || lp.y != targetY) {
                                    lp.x = targetX
                                    lp.y = targetY
                                    overlayView?.takeIf { it.isAttachedToWindow }?.let { v ->
                                        runCatching { windowManager?.updateViewLayout(v, lp) }
                                    }
                                }
                            }
                        },
                        onDragFinished = { saveCenter(_centerState.value) },
                        onExpandToLive = {
                            runCatching {
                                val launch = Intent(this@LiveMiniVisorService, MainActivity::class.java).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                    putExtra(MainActivity.EXTRA_OPEN_LIVE_MODE, true)
                                }
                                startActivity(launch)
                            }
                        },
                        onEndLive = {
                            runCatching { AndeeRuntime.geminiLiveEngine.stopSession() }
                            shutdownSelf()
                        }
                    )
                }
            }
        }

        return runCatching {
            wm.addView(view, params)
            overlayView = view
            true
        }.getOrElse {
            overlayView = null
            windowLayoutParams = null
            false
        }
    }

    private fun updateWindowBounds(left: Int, top: Int, width: Int, height: Int) {
        val view = overlayView ?: return
        if (!view.isAttachedToWindow) return
        val params = windowLayoutParams ?: return
        val safeW = width.coerceAtLeast(1)
        val safeH = height.coerceAtLeast(1)
        if (params.x == left && params.y == top && params.width == safeW && params.height == safeH) return
        params.x = left
        params.y = top
        params.width = safeW
        params.height = safeH
        runCatching { windowManager?.updateViewLayout(view, params) }
    }

    private fun detachOverlayOnly() {
        overlayView?.let { runCatching { windowManager?.removeView(it) } }
        overlayView = null
        windowLayoutParams = null
    }

    private fun loadSavedCenter(): IntOffset {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val dm = resources.displayMetrics
        val defaultX = (dm.widthPixels - (88f * dm.density)).roundToInt()
        val defaultY = (dm.heightPixels * 0.20f).roundToInt()
        return clampCenter(
            prefs.getInt(KEY_CENTER_X, defaultX),
            prefs.getInt(KEY_CENTER_Y, defaultY),
            dm.widthPixels,
            dm.heightPixels,
            dm.density
        )
    }

    private fun saveCenter(center: IntOffset) {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_CENTER_X, center.x)
            .putInt(KEY_CENTER_Y, center.y)
            .apply()
    }

    private fun updateScreenSizeMetrics() {
        val dm = resources.displayMetrics
        _screenSizeState.value = IntSize(
            width = dm.widthPixels.coerceAtLeast(160),
            height = dm.heightPixels.coerceAtLeast(160)
        )
    }

    private fun clampCenter(x: Int, y: Int, screenW: Int, screenH: Int, density: Float): IntOffset {
        val halfW = ((VISOR_WIDTH_DP * density) * 0.5f).roundToInt().coerceAtLeast(52)
        val halfH = ((VISOR_HEIGHT_DP * density) * 0.5f).roundToInt().coerceAtLeast(30)
        val topMin = (halfH + 24f * density).roundToInt()
        return IntOffset(
            x = safeCoerceIn(x, halfW, screenW - halfW),
            y = safeCoerceIn(y, topMin, (screenH - halfH - 24f * density).roundToInt())
        )
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateScreenSizeMetrics()
        val dm = resources.displayMetrics
        val cur = _centerState.value
        _centerState.value = clampCenter(cur.x, cur.y, dm.widthPixels, dm.heightPixels, dm.density)
    }

    private fun shutdownSelf() {
        explicitStopRequested = true
        detachOverlayOnly()
        AndeeRuntime.setLiveMiniVisorRunning(false)
        val stillFullscreen = AndeeRuntime.isLiveFaceFullscreenVisible.value
        val stillLive = isLiveStateActive(AndeeRuntime.geminiLiveEngine.uiState.value.connectionState)
        FloatingOrbService.setTemporarilyHiddenForLiveMode(stillFullscreen || stillLive)
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    override fun onDestroy() {
        visibilityObserverJob?.cancel()
        serviceScope.cancel()
        detachOverlayOnly()
        AndeeRuntime.setLiveMiniVisorRunning(false)
        val stillFullscreen = AndeeRuntime.isLiveFaceFullscreenVisible.value
        val stillLive = isLiveStateActive(AndeeRuntime.geminiLiveEngine.uiState.value.connectionState)
        FloatingOrbService.setTemporarilyHiddenForLiveMode(stillFullscreen || stillLive)
        val state = lifecycleRegistry.currentState
        if (state.isAtLeast(Lifecycle.State.RESUMED)) {
            runCatching { lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE) }
        }
        if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            runCatching { lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP) }
        }
        if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.CREATED)) {
            runCatching { lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY) }
        }
        store.clear()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    @Composable
    private fun LiveMiniVisorOverlayContent(
        center: IntOffset,
        screenWidthPx: Int,
        screenHeightPx: Int,
        onWindowFrameChanged: (left: Int, top: Int, width: Int, height: Int) -> Unit,
        onDragToCenter: (centerX: Int, centerY: Int) -> Unit,
        onDragFinished: () -> Unit,
        onExpandToLive: () -> Unit,
        onEndLive: () -> Unit
    ) {
        val settings by AndeeRuntime.settingsState.collectAsStateWithLifecycle()
        val liveState by AndeeRuntime.geminiLiveEngine.uiState.collectAsStateWithLifecycle()
        val overlayState by AndeeRuntime.orchestrator.screenOverlayState.collectAsStateWithLifecycle()
        val isRunning by AndeeRuntime.orchestrator.isRunning.collectAsStateWithLifecycle()

        val isSpeaking = liveState.connectionState == GeminiLiveConnectionState.LIVE_SPEAKING
        val isListening = liveState.connectionState == GeminiLiveConnectionState.LIVE_LISTENING && !liveState.isMuted
        val isThinking = liveState.connectionState == GeminiLiveConnectionState.CONNECTING ||
            liveState.connectionState == GeminiLiveConnectionState.THINKING_TOOL
        val isControlling = overlayState is ScreenControlOverlayState.Controlling

        val mood = when {
            liveState.connectionState == GeminiLiveConnectionState.ERROR -> OrbMood.ERROR
            isSpeaking -> OrbMood.SPEAKING
            isThinking -> OrbMood.THINKING
            isListening -> OrbMood.LISTENING
            isControlling -> OrbMood.EXECUTING
            else -> OrbMood.IDLE
        }

        val voiceRms = when {
            isSpeaking -> liveState.speakerRms
            isListening -> liveState.micRms
            else -> 0f
        }

        var showControls by remember { mutableStateOf(true) }
        val latestShowControls by rememberUpdatedState(showControls)
        val latestCenter by rememberUpdatedState(center)
        var visorTopLeftInRoot by remember { mutableStateOf(OffsetZero) }

        val density = LocalDensity.current
        val hostView = LocalView.current
        val touchSlop = LocalViewConfiguration.current.touchSlop

        val visorW = with(density) { VISOR_WIDTH_DP.dp.roundToPx() }
        val visorH = with(density) { VISOR_HEIGHT_DP.dp.roundToPx() }
        val panelW = with(density) { PANEL_WIDTH_DP.dp.roundToPx() }
        val panelH = with(density) { PANEL_HEIGHT_DP.dp.roundToPx() }
        val gapPx = with(density) { PANEL_GAP_DP.dp.roundToPx() }
        val padPx = with(density) { 8.dp.roundToPx() }
        val edgePadPx = with(density) { 10.dp.roundToPx() }

        val panelAbove = (center.y + visorH / 2 + gapPx + panelH) > (screenHeightPx - edgePadPx)

        val minX = if (showControls) {
            minOf(
                center.x - visorW / 2 - padPx,
                safeCoerceIn(center.x - panelW / 2, edgePadPx, screenWidthPx - panelW - edgePadPx)
            )
        } else {
            center.x - visorW / 2 - padPx
        }
        val maxX = if (showControls) {
            val panelLeft = safeCoerceIn(center.x - panelW / 2, edgePadPx, screenWidthPx - panelW - edgePadPx)
            maxOf(center.x + visorW / 2 + padPx, panelLeft + panelW)
        } else {
            center.x + visorW / 2 + padPx
        }
        val minY = if (showControls && panelAbove) {
            minOf(center.y - visorH / 2 - padPx, (center.y - visorH / 2 - gapPx - panelH).coerceAtLeast(0))
        } else {
            center.y - visorH / 2 - padPx
        }
        val maxY = if (showControls && !panelAbove) {
            maxOf(center.y + visorH / 2 + padPx, center.y + visorH / 2 + gapPx + panelH)
        } else {
            center.y + visorH / 2 + padPx
        }

        val winLeft = safeCoerceIn(minX, 0, screenWidthPx - visorW)
        val winTop = safeCoerceIn(minY, 0, screenHeightPx - visorH)
        val winRight = safeCoerceIn(maxX, minOf(winLeft + visorW, screenWidthPx), screenWidthPx)
        val winBottom = safeCoerceIn(maxY, minOf(winTop + visorH, screenHeightPx), screenHeightPx)
        val winWidth = (winRight - winLeft).coerceAtLeast(visorW)
        val winHeight = (winBottom - winTop).coerceAtLeast(visorH)

        LaunchedEffect(winLeft, winTop, winWidth, winHeight) {
            onWindowFrameChanged(winLeft, winTop, winWidth, winHeight)
        }

        val localVisorX = (center.x - winLeft) - visorW / 2
        val localVisorY = (center.y - winTop) - visorH / 2
        val accentColor = when {
            liveState.connectionState == GeminiLiveConnectionState.ERROR -> Color(0xFFF43F5E)
            isControlling -> Color(0xFF38BDF8)
            else -> Color(0xFF00E5FF)
        }

        Box(
            modifier = Modifier.size(
                width = with(density) { winWidth.toDp() },
                height = with(density) { winHeight.toDp() }
            )
        ) {
            if (showControls) {
                val panelLeftLocal = safeCoerceIn(
                    (center.x - winLeft) - panelW / 2,
                    0,
                    winWidth - panelW
                )
                val panelTopLocal = if (panelAbove) {
                    (localVisorY - gapPx - panelH).coerceAtLeast(0)
                } else {
                    safeCoerceIn(localVisorY + visorH + gapPx, 0, winHeight - panelH)
                }
                val guideText = when {
                    overlayState is ScreenControlOverlayState.Controlling -> {
                        val c = overlayState as ScreenControlOverlayState.Controlling
                        "${c.currentAction} (${c.step}/${c.maxSteps})"
                    }
                    !liveState.activeToolLabel.isNullOrBlank() -> "Menjalankan ${liveState.activeToolLabel}..."
                    isSpeaking && liveState.assistantTranscript.isNotBlank() -> liveState.assistantTranscript.takeLast(82)
                    isListening && liveState.userTranscript.isNotBlank() -> "\"${liveState.userTranscript.takeLast(64)}\""
                    liveState.assistantTranscript.isNotBlank() -> liveState.assistantTranscript.takeLast(82)
                    liveState.statusMessage.isNotBlank() -> liveState.statusMessage
                    else -> "A.S.U Live aktif"
                }
                val badgeText = when {
                    isControlling -> "A.S.U LIVE • KONTROL"
                    isSpeaking -> "A.S.U LIVE • BICARA"
                    liveState.isMuted -> "A.S.U LIVE • MIC MATI"
                    isListening -> "A.S.U LIVE • DENGAR"
                    else -> "A.S.U LIVE"
                }

                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = Color(0xF4060D1A),
                    border = BorderStroke(1.2.dp, accentColor.copy(alpha = 0.78f)),
                    shadowElevation = 10.dp,
                    modifier = Modifier
                        .offset { IntOffset(panelLeftLocal, panelTopLocal) }
                        .widthIn(max = PANEL_WIDTH_DP.dp)
                        .width(PANEL_WIDTH_DP.dp)
                        .testTag("live_mini_visor_controls")
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .background(
                                        color = when {
                                            liveState.isMuted -> Color(0xFFFB7185)
                                            isListening -> Color(0xFF34D399)
                                            else -> accentColor
                                        },
                                        shape = CircleShape
                                    )
                            )
                            Text(
                                text = badgeText,
                                color = accentColor,
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.4.sp
                            )
                        }
                        Text(
                            text = guideText,
                            color = Color.White,
                            fontSize = 11.sp,
                            lineHeight = 14.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(
                                onClick = { AndeeRuntime.geminiLiveEngine.toggleMute() },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .size(48.dp)
                                    .testTag("btn_live_visor_mute")
                            ) {
                                Icon(
                                    imageVector = if (liveState.isMuted) Icons.Filled.MicOff else Icons.Filled.Mic,
                                    contentDescription = if (liveState.isMuted) "Aktifkan mikrofon Live" else "Bisukan mikrofon Live",
                                    tint = if (liveState.isMuted) Color(0xFFFB7185) else Color(0xFF34D399),
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            IconButton(
                                onClick = {
                                    if (isControlling || isRunning) {
                                        AndeeRuntime.orchestrator.stopCurrentExecution()
                                    } else {
                                        onEndLive()
                                    }
                                },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .size(48.dp)
                                    .testTag("btn_live_visor_stop")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Stop,
                                    contentDescription = if (isControlling || isRunning) "Hentikan kontrol layar" else "Akhiri sesi Live",
                                    tint = Color(0xFFF43F5E),
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            IconButton(
                                onClick = onExpandToLive,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .size(48.dp)
                                    .testTag("btn_live_visor_expand")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.OpenInFull,
                                    contentDescription = "Perbesar ke mode A.S.U Live penuh",
                                    tint = Color(0xFF00E5FF),
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Draggable shrunk A.S.U Live Visor Mini (tapping toggles controls bar)
            Box(
                modifier = Modifier
                    .offset { IntOffset(localVisorX, localVisorY) }
                    .size(width = VISOR_WIDTH_DP.dp, height = VISOR_HEIGHT_DP.dp)
                    .onGloballyPositioned { coords ->
                        val p = coords.positionInRoot()
                        visorTopLeftInRoot = Pair(p.x, p.y)
                    }
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val loc = IntArray(2)
                            hostView.getLocationOnScreen(loc)
                            val startScreenX = loc[0] + visorTopLeftInRoot.first + down.position.x
                            val startScreenY = loc[1] + visorTopLeftInRoot.second + down.position.y
                            val startCenter = latestCenter
                            var dragging = false

                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) {
                                    if (dragging) {
                                        onDragFinished()
                                    } else {
                                        showControls = !latestShowControls
                                    }
                                    break
                                }
                                hostView.getLocationOnScreen(loc)
                                val curScreenX = loc[0] + visorTopLeftInRoot.first + change.position.x
                                val curScreenY = loc[1] + visorTopLeftInRoot.second + change.position.y
                                val dx = curScreenX - startScreenX
                                val dy = curScreenY - startScreenY
                                if (!dragging && hypot(dx.toDouble(), dy.toDouble()) > touchSlop) {
                                    dragging = true
                                }
                                if (dragging) {
                                    change.consume()
                                    onDragToCenter(
                                        (startCenter.x + dx).roundToInt(),
                                        (startCenter.y + dy).roundToInt()
                                    )
                                }
                            }
                        }
                    }
                    .testTag("live_mini_visor_avatar"),
                contentAlignment = Alignment.Center
            ) {
                MiniVisorAvatar(
                    character = settings.character,
                    mood = mood,
                    isListening = isListening,
                    isSpeaking = isSpeaking,
                    voiceRms = voiceRms,
                    width = VISOR_WIDTH_DP.dp,
                    height = VISOR_HEIGHT_DP.dp,
                    paletteMode = LiveEyePaletteMode.SIGNATURE_VISOR,
                    isLiveActive = true,
                    autoGazeEnabled = true
                )
            }
        }
    }
}

private val OffsetZero = 0f to 0f
