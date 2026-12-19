package com.example.device

import android.app.ActivityManager
import android.app.AlarmManager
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
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.TrackChanges
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.WbSunny
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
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
import androidx.compose.ui.text.style.TextAlign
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
import com.example.core.FloatingOrbMenuLayout
import com.example.core.GeminiLiveConnectionState
import com.example.core.OrbMood
import com.example.core.ScreenControlOverlayState
import com.example.core.SkillLearningState
import com.example.data.SettingsRepository
import com.example.ui.components.LiveEyePaletteMode
import com.example.ui.components.MiniVisorAvatar
import com.example.ui.theme.AndeeTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

data class OrbMenuOffset(
    val xPx: Float,
    val yPx: Float,
    val angleDeg: Float
)

data class OrbMenuPlacement(
    val offsets: List<OrbMenuOffset>,
    val radialRadiusPx: Float,
    val startAngleDeg: Float,
    val sweepAngleDeg: Float,
    val placedAbove: Boolean
)

/**
 * System-wide WindowManager Floating Orb Overlay for A.S.U.
 * - Persists across Recents clearing via stopWithTask=false, preferences, AlarmManager wakeup,
 *   and AccessibilityService watchdog without heavy background memory/CPU overhead.
 * - Supports smooth screen-wide dragging + anchor-locked Radial or Vertical menu layouts.
 * - Hosts Mode Belajar ("Teach Mode") button & live recording pill.
 */
class FloatingOrbService : Service(), LifecycleOwner, ViewModelStoreOwner, SavedStateRegistryOwner {

    companion object {
        private const val CHANNEL_ID = "andee_floating_orb_channel"
        private const val NOTIF_ID = 1009
        private const val ACTION_STOP_ORB = "com.example.action.STOP_ORB"
        private const val ACTION_RESTART_ORB = "com.example.action.RESTART_ORB"
        private const val RESTART_REQUEST_CODE = 1090

        const val VISOR_BASE_WIDTH_DP = 112f
        const val VISOR_BASE_HEIGHT_DP = 64f

        private const val PREFS_NAME = "asu_orb_prefs"
        private const val KEY_PREFERRED_ALIVE = "orb_preferred_alive"
        private const val KEY_DISMISSED_WHILE_HIDDEN = "orb_dismissed_while_hidden"
        private const val KEY_ORB_CENTER_X = "orb_center_x"
        private const val KEY_ORB_CENTER_Y = "orb_center_y"

        private val _temporarilyHiddenForBanking = MutableStateFlow(false)
        val temporarilyHiddenForBanking: kotlinx.coroutines.flow.StateFlow<Boolean> =
            _temporarilyHiddenForBanking.asStateFlow()

        fun setTemporarilyHiddenForSensitiveApp(hidden: Boolean) {
            _temporarilyHiddenForBanking.value = hidden
        }

        fun canScheduleBackgroundFgsRestart(sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
            sdkInt < Build.VERSION_CODES.S

        fun isAppProcessInForeground(context: Context): Boolean =
            runCatching {
                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                    ?: return false
                val targetPkg = context.packageName
                am.runningAppProcesses?.any { proc ->
                    proc.processName == targetPkg &&
                        (proc.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND ||
                            proc.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE)
                } ?: false
            }.getOrDefault(false)

        fun isOrbPreferredAlive(context: Context): Boolean =
            runCatching {
                context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .getBoolean(KEY_PREFERRED_ALIVE, false)
            }.getOrDefault(false)

        private fun setOrbPreferredAlive(context: Context, alive: Boolean) {
            runCatching {
                context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(KEY_PREFERRED_ALIVE, alive)
                    .apply()
            }
        }

        fun isDismissedWhileHidden(context: Context): Boolean =
            runCatching {
                context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .getBoolean(KEY_DISMISSED_WHILE_HIDDEN, false)
            }.getOrDefault(false)

        fun setDismissedWhileHidden(context: Context, dismissed: Boolean) {
            runCatching {
                context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(KEY_DISMISSED_WHILE_HIDDEN, dismissed)
                    .apply()
            }
        }

        fun shouldAutoShowOrbOnAppHidden(
            autoShowOrbWhenAppHidden: Boolean,
            sleepModeEnabled: Boolean,
            canDrawOverlays: Boolean,
            isOrbAlreadyRunning: Boolean,
            dismissedWhileHidden: Boolean
        ): Boolean = autoShowOrbWhenAppHidden &&
            !sleepModeEnabled &&
            canDrawOverlays &&
            !isOrbAlreadyRunning &&
            !dismissedWhileHidden

        fun shouldShowMiniVisorForLiveControl(
            isLiveActive: Boolean,
            sleepModeEnabled: Boolean,
            canDrawOverlays: Boolean,
            isOrbAlreadyRunning: Boolean,
            isSensitivePaused: Boolean
        ): Boolean = isLiveActive &&
            !sleepModeEnabled &&
            canDrawOverlays &&
            !isOrbAlreadyRunning &&
            !isSensitivePaused

        fun isLiveStateActive(state: GeminiLiveConnectionState): Boolean =
            state == GeminiLiveConnectionState.CONNECTING ||
                state == GeminiLiveConnectionState.LIVE_LISTENING ||
                state == GeminiLiveConnectionState.THINKING_TOOL ||
                state == GeminiLiveConnectionState.LIVE_SPEAKING

        private fun canDrawOverlaysSafe(context: Context): Boolean =
            runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)

        private fun buildRestartPendingIntent(context: Context): PendingIntent {
            val restartIntent = Intent(context, FloatingOrbService::class.java).apply {
                action = ACTION_RESTART_ORB
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                PendingIntent.getForegroundService(context, RESTART_REQUEST_CODE, restartIntent, flags)
            } else {
                PendingIntent.getService(context, RESTART_REQUEST_CODE, restartIntent, flags)
            }
        }

        private fun cancelRestartAlarm(context: Context) {
            runCatching {
                val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
                alarmManager?.cancel(buildRestartPendingIntent(context))
            }
        }

        fun start(context: Context) {
            if (!canDrawOverlaysSafe(context)) return
            setDismissedWhileHidden(context, false)
            setOrbPreferredAlive(context, true)
            cancelRestartAlarm(context)
            val intent = Intent(context, FloatingOrbService::class.java)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        fun stop(context: Context) {
            setDismissedWhileHidden(context, true)
            setOrbPreferredAlive(context, false)
            cancelRestartAlarm(context)
            runCatching {
                context.stopService(Intent(context, FloatingOrbService::class.java))
            }
        }

        fun onMainActivityResumed(context: Context) {
            setDismissedWhileHidden(context, false)
            ensureRunningIfPreferred(context)
        }

        fun ensureAutoShownWhenAppHidden(context: Context) {
            runCatching {
                val appCtx = context.applicationContext ?: context
                AndeeRuntime.ensureInitialized(appCtx)
                val settings = AndeeRuntime.settingsState.value
                val shouldShow = shouldAutoShowOrbOnAppHidden(
                    autoShowOrbWhenAppHidden = settings.autoShowOrbWhenAppHidden,
                    sleepModeEnabled = settings.sleepModeEnabled,
                    canDrawOverlays = canDrawOverlaysSafe(appCtx),
                    isOrbAlreadyRunning = AndeeRuntime.isFloatingOrbRunning.value,
                    dismissedWhileHidden = isDismissedWhileHidden(appCtx)
                )
                if (shouldShow) {
                    start(appCtx)
                }
            }
        }

        fun showForLiveControl(context: Context) {
            runCatching {
                val appCtx = context.applicationContext ?: context
                AndeeRuntime.ensureInitialized(appCtx)
                val settings = AndeeRuntime.settingsState.value
                val isSensitive = _temporarilyHiddenForBanking.value ||
                    SensitiveAppGuard.isProtectionCurrentlyActive(settings)
                val shouldShow = shouldShowMiniVisorForLiveControl(
                    isLiveActive = true,
                    sleepModeEnabled = settings.sleepModeEnabled,
                    canDrawOverlays = canDrawOverlaysSafe(appCtx),
                    isOrbAlreadyRunning = AndeeRuntime.isFloatingOrbRunning.value,
                    isSensitivePaused = isSensitive
                )
                if (shouldShow) {
                    start(appCtx)
                }
            }
        }

        fun ensureShownForLiveIfActive(context: Context) {
            runCatching {
                val appCtx = context.applicationContext ?: context
                AndeeRuntime.ensureInitialized(appCtx)
                val liveState = AndeeRuntime.geminiLiveEngine.uiState.value.connectionState
                if (isLiveStateActive(liveState)) {
                    showForLiveControl(appCtx)
                }
            }
        }

        fun ensureRunningIfPreferred(context: Context) {
            if (!isOrbPreferredAlive(context)) return
            if (AndeeRuntime.isFloatingOrbRunning.value) return
            if (!canDrawOverlaysSafe(context)) return
            runCatching {
                val intent = Intent(context, FloatingOrbService::class.java).apply {
                    action = ACTION_RESTART_ORB
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        /**
         * Pure geometric solver for radial (circle / edge-adaptive inward arc) and vertical
         * floating menu positions relative to the orb center, clamped cleanly inside screen bounds.
         */
        fun computeOrbMenuPlacement(
            itemCount: Int,
            layout: FloatingOrbMenuLayout,
            orbCenterX: Float,
            orbCenterY: Float,
            screenWidth: Int,
            screenHeight: Int,
            orbDiameterPx: Float,
            itemSizePx: Float,
            radialRadiusPx: Float,
            verticalGapPx: Float,
            edgePaddingPx: Float
        ): OrbMenuPlacement {
            if (itemCount <= 0) {
                return OrbMenuPlacement(
                    offsets = emptyList(),
                    radialRadiusPx = radialRadiusPx,
                    startAngleDeg = -90f,
                    sweepAngleDeg = 0f,
                    placedAbove = orbCenterY > screenHeight * 0.5f
                )
            }

            val halfItem = itemSizePx * 0.5f
            val minCenterX = edgePaddingPx + halfItem
            val maxCenterX = (screenWidth - edgePaddingPx - halfItem).coerceAtLeast(minCenterX)
            val minCenterY = edgePaddingPx + halfItem
            val maxCenterY = (screenHeight - edgePaddingPx - halfItem).coerceAtLeast(minCenterY)

            if (layout == FloatingOrbMenuLayout.VERTICAL) {
                val placedAbove = orbCenterY > screenHeight * 0.52f
                val firstCenterOffset = orbDiameterPx * 0.5f + verticalGapPx + halfItem
                val step = itemSizePx + verticalGapPx
                val offsets = (0 until itemCount).map { idx ->
                    val rawDy = if (placedAbove) {
                        -(firstCenterOffset + idx * step)
                    } else {
                        firstCenterOffset + idx * step
                    }
                    val clampedAbsX = orbCenterX.coerceIn(minCenterX, maxCenterX)
                    val clampedAbsY = (orbCenterY + rawDy).coerceIn(minCenterY, maxCenterY)
                    OrbMenuOffset(
                        xPx = clampedAbsX - orbCenterX,
                        yPx = clampedAbsY - orbCenterY,
                        angleDeg = if (placedAbove) -90f else 90f
                    )
                }
                return OrbMenuPlacement(
                    offsets = offsets,
                    radialRadiusPx = radialRadiusPx,
                    startAngleDeg = if (placedAbove) -90f else 90f,
                    sweepAngleDeg = 0f,
                    placedAbove = placedAbove
                )
            }

            // Radial layout: adapt sweep sector if orb is near screen edges so every button fits on-screen
            val clearNeed = radialRadiusPx + halfItem + edgePaddingPx
            val nearLeft = orbCenterX < clearNeed
            val nearRight = (screenWidth - orbCenterX) < clearNeed
            val nearTop = orbCenterY < clearNeed
            val nearBottom = (screenHeight - orbCenterY) < clearNeed

            val (startDeg, sweepDeg, isPartialArc) = when {
                nearLeft && nearTop -> Triple(0f, 92f, true)
                nearLeft && nearBottom -> Triple(-92f, 92f, true)
                nearRight && nearTop -> Triple(88f, 92f, true)
                nearRight && nearBottom -> Triple(178f, 92f, true)
                nearLeft -> Triple(-88f, 176f, true)
                nearRight -> Triple(92f, 176f, true)
                nearTop -> Triple(12f, 156f, true)
                nearBottom -> Triple(-168f, 156f, true)
                else -> Triple(-90f, 360f, false)
            }

            val effectiveRadius = if (!isPartialArc) {
                maxOf(radialRadiusPx, (itemCount * itemSizePx) / (2f * PI.toFloat()) * 1.12f)
            } else {
                val sweepRad = (sweepDeg * PI / 180.0).toFloat().coerceAtLeast(1.1f)
                val arcNeed = if (itemCount > 1) {
                    ((itemCount - 1) * itemSizePx * 0.96f) / sweepRad
                } else {
                    radialRadiusPx
                }
                maxOf(radialRadiusPx, arcNeed).coerceAtMost(minOf(screenWidth, screenHeight) * 0.42f)
            }

            val offsets = (0 until itemCount).map { idx ->
                val angleDeg = if (!isPartialArc) {
                    startDeg + (sweepDeg * idx / itemCount.toFloat())
                } else if (itemCount == 1) {
                    startDeg + sweepDeg * 0.5f
                } else {
                    startDeg + (sweepDeg * idx / (itemCount - 1).toFloat())
                }

                // For tight 90-deg corner arcs with >= 6 items, stagger odd items on an outer tier
                val tierMultiplier = if (isPartialArc && sweepDeg <= 105f && itemCount >= 6 && idx % 2 == 1) {
                    1.34f
                } else {
                    1f
                }
                val r = effectiveRadius * tierMultiplier
                val rad = angleDeg * (PI / 180.0)
                val rawX = (cos(rad) * r).toFloat()
                val rawY = (sin(rad) * r).toFloat()

                val clampedAbsX = (orbCenterX + rawX).coerceIn(minCenterX, maxCenterX)
                val clampedAbsY = (orbCenterY + rawY).coerceIn(minCenterY, maxCenterY)
                OrbMenuOffset(
                    xPx = clampedAbsX - orbCenterX,
                    yPx = clampedAbsY - orbCenterY,
                    angleDeg = angleDeg
                )
            }

            return OrbMenuPlacement(
                offsets = offsets,
                radialRadiusPx = effectiveRadius,
                startAngleDeg = startDeg,
                sweepAngleDeg = sweepDeg,
                placedAbove = orbCenterY > screenHeight * 0.52f
            )
        }

        internal fun safeCoerceIn(value: Int, minVal: Int, maxVal: Int): Int {
            val safeMax = maxOf(minVal, maxVal)
            return value.coerceIn(minVal, safeMax)
        }

        internal fun computeOrbWindowBox(
            orbCenter: IntOffset,
            expanded: Boolean,
            layout: FloatingOrbMenuLayout,
            placement: OrbMenuPlacement,
            showStatusPill: Boolean,
            pillPlacedAbove: Boolean,
            orbPx: Int,
            radialItemPx: Int,
            verticalPanelWidthPx: Int,
            verticalPanelHeightPx: Int,
            pillWidthPx: Int,
            pillHeightPx: Int,
            pillGapPx: Int,
            glowPadPx: Int,
            edgePaddingPx: Int,
            screenWidthPx: Int,
            screenHeightPx: Int,
            orbHeightPx: Int = orbPx
        ): OrbWindowBox {
            val safeOrbW = orbPx.coerceAtLeast(1)
            val safeOrbH = orbHeightPx.coerceAtLeast(1)
            val safeScreenW = screenWidthPx.coerceAtLeast(safeOrbW)
            val safeScreenH = screenHeightPx.coerceAtLeast(safeOrbH)

            var minX = orbCenter.x - safeOrbW / 2 - glowPadPx
            var maxX = orbCenter.x + safeOrbW / 2 + glowPadPx
            var minY = orbCenter.y - safeOrbH / 2 - glowPadPx
            var maxY = orbCenter.y + safeOrbH / 2 + glowPadPx

            if (expanded) {
                if (layout == FloatingOrbMenuLayout.RADIAL) {
                    placement.offsets.forEach { off ->
                        val cx = (orbCenter.x + off.xPx).roundToInt()
                        val cy = (orbCenter.y + off.yPx).roundToInt()
                        minX = minOf(minX, cx - radialItemPx / 2 - glowPadPx)
                        maxX = maxOf(maxX, cx + radialItemPx / 2 + glowPadPx)
                        minY = minOf(minY, cy - radialItemPx / 2 - glowPadPx)
                        maxY = maxOf(maxY, cy + radialItemPx / 2 + glowPadPx)
                    }
                } else {
                    val panelLeft = safeCoerceIn(
                        orbCenter.x - verticalPanelWidthPx / 2,
                        edgePaddingPx,
                        safeScreenW - verticalPanelWidthPx - edgePaddingPx
                    )
                    val panelTop = if (placement.placedAbove) {
                        (orbCenter.y - safeOrbH / 2 - pillGapPx - verticalPanelHeightPx).coerceAtLeast(edgePaddingPx)
                    } else {
                        safeCoerceIn(
                            orbCenter.y + safeOrbH / 2 + pillGapPx,
                            0,
                            safeScreenH - verticalPanelHeightPx - edgePaddingPx
                        )
                    }
                    minX = minOf(minX, panelLeft - glowPadPx)
                    maxX = maxOf(maxX, panelLeft + verticalPanelWidthPx + glowPadPx)
                    minY = minOf(minY, panelTop - glowPadPx)
                    maxY = maxOf(maxY, panelTop + verticalPanelHeightPx + glowPadPx)
                }
            }

            if (showStatusPill) {
                val pillLeft = safeCoerceIn(
                    orbCenter.x - pillWidthPx / 2,
                    edgePaddingPx,
                    safeScreenW - pillWidthPx - edgePaddingPx
                )
                val pillTop = if (pillPlacedAbove) {
                    (orbCenter.y - safeOrbH / 2 - pillGapPx - pillHeightPx).coerceAtLeast(0)
                } else {
                    orbCenter.y + safeOrbH / 2 + pillGapPx
                }
                minX = minOf(minX, pillLeft)
                maxX = maxOf(maxX, pillLeft + pillWidthPx)
                minY = minOf(minY, pillTop)
                maxY = maxOf(maxY, pillTop + pillHeightPx)
            }

            val clampedLeft = safeCoerceIn(minX, 0, safeScreenW - safeOrbW)
            val clampedTop = safeCoerceIn(minY, 0, safeScreenH - safeOrbH)
            val rightMin = minOf(clampedLeft + safeOrbW, safeScreenW)
            val bottomMin = minOf(clampedTop + safeOrbH, safeScreenH)
            val clampedRight = safeCoerceIn(maxX, rightMin, safeScreenW)
            val clampedBottom = safeCoerceIn(maxY, bottomMin, safeScreenH)

            return OrbWindowBox(
                left = clampedLeft,
                top = clampedTop,
                width = (clampedRight - clampedLeft).coerceAtLeast(safeOrbW),
                height = (clampedBottom - clampedTop).coerceAtLeast(safeOrbH)
            )
        }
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

    private val _orbCenterState = MutableStateFlow(IntOffset(96, 380))
    private val _screenSizeState = MutableStateFlow(IntSize(1080, 2400))
    private val _collapseRevision = MutableStateFlow(0)
    private var explicitStopRequested = false
    private var hasEnteredForeground = false
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var bankingObserverJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        runCatching { savedStateController.performRestore(null) }
        if (lifecycleRegistry.currentState == Lifecycle.State.INITIALIZED) {
            runCatching { lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE) }
        }
        runCatching { AndeeRuntime.ensureInitialized(applicationContext) }
        updateScreenSizeMetrics()
        _orbCenterState.value = runCatching { loadSavedOrbCenter() }.getOrDefault(IntOffset(96, 380))
        val fgOk = startForegroundNotification()
        if (!fgOk || !canDrawOverlaysSafe(this)) {
            explicitStopRequested = true
            AndeeRuntime.setFloatingOrbRunning(false)
            runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
            stopSelf()
            return
        }
        runCatching {
            if (lifecycleRegistry.currentState == Lifecycle.State.CREATED) {
                lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
                lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            }
        }
        if (!_temporarilyHiddenForBanking.value) {
            val overlayAttached = attachOverlay()
            if (!overlayAttached) {
                explicitStopRequested = true
                setOrbPreferredAlive(applicationContext, false)
                AndeeRuntime.setFloatingOrbRunning(false)
                runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
                stopSelf()
                return
            }
        }
        startBankingSafetyObserver()
        AndeeRuntime.setFloatingOrbRunning(true)
    }

    private fun startBankingSafetyObserver() {
        bankingObserverJob?.cancel()
        bankingObserverJob = serviceScope.launch {
            _temporarilyHiddenForBanking.collect { hidden ->
                if (hidden) {
                    detachOverlayOnly()
                } else if (!explicitStopRequested && canDrawOverlaysSafe(this@FloatingOrbService)) {
                    attachOverlay()
                }
            }
        }
    }

    private fun detachOverlayOnly() {
        overlayView?.let { runCatching { windowManager?.removeView(it) } }
        overlayView = null
        windowLayoutParams = null
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_ORB) {
            explicitStopRequested = true
            setDismissedWhileHidden(applicationContext, true)
            setOrbPreferredAlive(applicationContext, false)
            cancelRestartAlarm(applicationContext)
            if (!hasEnteredForeground) {
                startForegroundNotification()
            }
            AndeeRuntime.setFloatingOrbRunning(false)
            runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
            stopSelf()
            return START_NOT_STICKY
        }
        explicitStopRequested = false
        val fgOk = hasEnteredForeground || startForegroundNotification()
        if (!fgOk || !canDrawOverlaysSafe(this)) {
            explicitStopRequested = true
            setOrbPreferredAlive(applicationContext, false)
            AndeeRuntime.setFloatingOrbRunning(false)
            runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
            stopSelf()
            return START_NOT_STICKY
        }
        setOrbPreferredAlive(applicationContext, true)
        runCatching { AndeeRuntime.ensureInitialized(applicationContext) }
        if (!_temporarilyHiddenForBanking.value && overlayView == null && !attachOverlay()) {
            explicitStopRequested = true
            setOrbPreferredAlive(applicationContext, false)
            AndeeRuntime.setFloatingOrbRunning(false)
            runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
            stopSelf()
            return START_NOT_STICKY
        }
        AndeeRuntime.setFloatingOrbRunning(true)
        return START_STICKY
    }

    private fun scheduleRestartAlarmIfPreferred() {
        if (!canScheduleBackgroundFgsRestart()) return
        if (!explicitStopRequested && isOrbPreferredAlive(applicationContext) && canDrawOverlaysSafe(this)) {
            runCatching {
                val alarmManager = getSystemService(Context.ALARM_SERVICE) as? AlarmManager
                val triggerAt = SystemClock.elapsedRealtime() + 450L
                val pending = buildRestartPendingIntent(applicationContext)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    alarmManager?.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pending)
                } else {
                    alarmManager?.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pending)
                }
            }
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        scheduleRestartAlarmIfPreferred()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_UI_HIDDEN || level == 10 || level == 15) {
            _collapseRevision.value = _collapseRevision.value + 1
        }
    }

    private fun loadSavedOrbCenter(): IntOffset {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val metrics = resources.displayMetrics
        val defaultX = (52f * metrics.density).roundToInt()
        val defaultY = (metrics.heightPixels * 0.34f).roundToInt()
        val savedX = prefs.getInt(KEY_ORB_CENTER_X, defaultX)
        val savedY = prefs.getInt(KEY_ORB_CENTER_Y, defaultY)
        return clampCenter(savedX, savedY, metrics.widthPixels, metrics.heightPixels, metrics.density)
    }

    private fun saveOrbCenter(center: IntOffset) {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_ORB_CENTER_X, center.x)
            .putInt(KEY_ORB_CENTER_Y, center.y)
            .apply()
    }

    private fun updateScreenSizeMetrics() {
        val dm = resources.displayMetrics
        _screenSizeState.value = IntSize(
            width = dm.widthPixels.coerceAtLeast(160),
            height = dm.heightPixels.coerceAtLeast(160)
        )
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateScreenSizeMetrics()
        val dm = resources.displayMetrics
        val cur = _orbCenterState.value
        _orbCenterState.value = clampCenter(cur.x, cur.y, dm.widthPixels, dm.heightPixels, dm.density)
        _collapseRevision.value = _collapseRevision.value + 1
    }

    private fun clampCenter(
        x: Int,
        y: Int,
        screenW: Int,
        screenH: Int,
        density: Float
    ): IntOffset {
        val orbScale = AndeeRuntime.settingsState.value.orbScale
        val halfW = ((VISOR_BASE_WIDTH_DP * orbScale * density) * 0.5f).roundToInt().coerceAtLeast(48)
        val halfH = ((VISOR_BASE_HEIGHT_DP * orbScale * density) * 0.5f).roundToInt().coerceAtLeast(30)
        val topMin = (halfH + 24f * density).roundToInt()
        val clampedX = safeCoerceIn(x, halfW, screenW - halfW)
        val clampedY = safeCoerceIn(y, topMin, (screenH - halfH - 24f * density).roundToInt())
        return IntOffset(clampedX, clampedY)
    }

    private fun startForegroundNotification(): Boolean {
        return runCatching {
            val manager = getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager != null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.orb_service_channel_name),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    setShowBadge(false)
                }
                manager.createNotificationChannel(channel)
            }

            val openAppIntent = PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE
            )

            val stopOrbIntent = PendingIntent.getService(
                this,
                1,
                Intent(this, FloatingOrbService::class.java).apply { action = ACTION_STOP_ORB },
                PendingIntent.FLAG_IMMUTABLE
            )

            val notification = NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_asu_notif)
                .setContentTitle(getString(R.string.orb_service_notif_title))
                .setContentText(getString(R.string.orb_service_notif_body))
                .setContentIntent(openAppIntent)
                .addAction(0, "Tutup Orb", stopOrbIntent)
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
            hasEnteredForeground = true
            true
        }.getOrDefault(false)
    }

    private fun attachOverlay(): Boolean {
        if (overlayView != null) return true
        if (!canDrawOverlaysSafe(this)) {
            return false
        }

        val wm = (getSystemService(WINDOW_SERVICE) as? WindowManager) ?: return false
        windowManager = wm
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        updateScreenSizeMetrics()
        val metrics = resources.displayMetrics
        val orbScale = AndeeRuntime.settingsState.value.orbScale
        val visorWidthPx = ((VISOR_BASE_WIDTH_DP * orbScale * metrics.density).roundToInt()).coerceAtLeast(112)
        val visorHeightPx = ((VISOR_BASE_HEIGHT_DP * orbScale * metrics.density).roundToInt()).coerceAtLeast(64)
        val initialCenter = _orbCenterState.value

        val params = WindowManager.LayoutParams(
            visorWidthPx,
            visorHeightPx,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = safeCoerceIn(initialCenter.x - visorWidthPx / 2, 0, metrics.widthPixels - visorWidthPx)
            y = safeCoerceIn(initialCenter.y - visorHeightPx / 2, 0, metrics.heightPixels - visorHeightPx)
        }
        windowLayoutParams = params

        val view = ComposeView(this).apply {
            setViewTreeLifecycleOwner(this@FloatingOrbService)
            setViewTreeViewModelStoreOwner(this@FloatingOrbService)
            setViewTreeSavedStateRegistryOwner(this@FloatingOrbService)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                val center by _orbCenterState.collectAsStateWithLifecycle()
                val screenSize by _screenSizeState.collectAsStateWithLifecycle()
                val collapseRev by _collapseRevision.collectAsStateWithLifecycle()
                AndeeTheme(darkTheme = true) {
                    FloatingOrbOverlayContent(
                        orbCenter = center,
                        collapseRevision = collapseRev,
                        screenWidthPx = screenSize.width,
                        screenHeightPx = screenSize.height,
                        onWindowFrameChanged = { left, top, width, height ->
                            updateWindowBounds(left, top, width, height)
                        },
                        onDragToCenter = { rawX, rawY ->
                            val dm = resources.displayMetrics
                            val clamped = clampCenter(rawX, rawY, dm.widthPixels, dm.heightPixels, dm.density)
                            _orbCenterState.value = clamped
                            windowLayoutParams?.let { lp ->
                                val targetX = safeCoerceIn(clamped.x - lp.width / 2, 0, dm.widthPixels - lp.width)
                                val targetY = safeCoerceIn(clamped.y - lp.height / 2, 0, dm.heightPixels - lp.height)
                                if (lp.x != targetX || lp.y != targetY) {
                                    lp.x = targetX
                                    lp.y = targetY
                                    overlayView?.takeIf { it.isAttachedToWindow }?.let { v ->
                                        runCatching { windowManager?.updateViewLayout(v, lp) }
                                    }
                                }
                            }
                        },
                        onDragFinished = {
                            saveOrbCenter(_orbCenterState.value)
                        },
                        onOpenMainApp = {
                            runCatching {
                                val launch = Intent(this@FloatingOrbService, MainActivity::class.java).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                }
                                startActivity(launch)
                            }
                        },
                        onOpenLiveMode = {
                            runCatching {
                                val launch = Intent(this@FloatingOrbService, MainActivity::class.java).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                    putExtra(MainActivity.EXTRA_OPEN_LIVE_MODE, true)
                                }
                                startActivity(launch)
                            }
                        },
                        onCloseOrb = {
                            explicitStopRequested = true
                            setDismissedWhileHidden(applicationContext, true)
                            setOrbPreferredAlive(applicationContext, false)
                            cancelRestartAlarm(applicationContext)
                            AndeeRuntime.setFloatingOrbRunning(false)
                            runCatching { ServiceCompat.stopForeground(this@FloatingOrbService, ServiceCompat.STOP_FOREGROUND_REMOVE) }
                            stopSelf()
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
        if (params.x == left && params.y == top && params.width == safeW && params.height == safeH) {
            return
        }
        params.x = left
        params.y = top
        params.width = safeW
        params.height = safeH
        runCatching { windowManager?.updateViewLayout(view, params) }
    }

    override fun onDestroy() {
        bankingObserverJob?.cancel()
        serviceScope.cancel()
        detachOverlayOnly()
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
        AndeeRuntime.setFloatingOrbRunning(false)
        scheduleRestartAlarmIfPreferred()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}

private data class OrbQuickMenuEntry(
    val id: String,
    val icon: ImageVector,
    val label: String,
    val contentDescription: String,
    val tint: Color,
    val testTag: String,
    val isHighlighted: Boolean = false,
    val onClick: () -> Unit
)

internal data class OrbWindowBox(
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int
)

@Composable
private fun FloatingOrbOverlayContent(
    orbCenter: IntOffset,
    collapseRevision: Int,
    screenWidthPx: Int,
    screenHeightPx: Int,
    onWindowFrameChanged: (left: Int, top: Int, width: Int, height: Int) -> Unit,
    onDragToCenter: (centerX: Int, centerY: Int) -> Unit,
    onDragFinished: () -> Unit,
    onOpenMainApp: () -> Unit,
    onOpenLiveMode: () -> Unit,
    onCloseOrb: () -> Unit
) {
    val settings by AndeeRuntime.settingsState.collectAsStateWithLifecycle()
    val mood by AndeeRuntime.orchestrator.currentMood.collectAsStateWithLifecycle()
    val isRunning by AndeeRuntime.orchestrator.isRunning.collectAsStateWithLifecycle()
    val statusBanner by AndeeRuntime.orchestrator.statusBanner.collectAsStateWithLifecycle()
    val learningState by AndeeRuntime.orchestrator.learningState.collectAsStateWithLifecycle()
    val isListening by AndeeRuntime.voiceEngine.isListening.collectAsStateWithLifecycle()
    val isSpeaking by AndeeRuntime.voiceEngine.isSpeaking.collectAsStateWithLifecycle()
    val voiceRms by AndeeRuntime.voiceEngine.voiceRmsNormalized.collectAsStateWithLifecycle()
    val systemRingerProfile by AndeeRuntime.voiceEngine.systemRingerProfile.collectAsStateWithLifecycle()
    val partialTranscript by AndeeRuntime.voiceEngine.partialTranscript.collectAsStateWithLifecycle()
    val liveState by AndeeRuntime.geminiLiveEngine.uiState.collectAsStateWithLifecycle()
    val overlayState by AndeeRuntime.orchestrator.screenOverlayState.collectAsStateWithLifecycle()

    val isLiveSessionActive = FloatingOrbService.isLiveStateActive(liveState.connectionState)
    val isLiveSpeaking = isLiveSessionActive && liveState.connectionState == GeminiLiveConnectionState.LIVE_SPEAKING
    val isLiveListening = isLiveSessionActive &&
        liveState.connectionState == GeminiLiveConnectionState.LIVE_LISTENING &&
        !liveState.isMuted
    val isLiveThinking = isLiveSessionActive && (
        liveState.connectionState == GeminiLiveConnectionState.CONNECTING ||
            liveState.connectionState == GeminiLiveConnectionState.THINKING_TOOL
        )
    val isScreenControlling = overlayState is ScreenControlOverlayState.Controlling

    val effectiveIsListening = isLiveListening || isListening
    val effectiveIsSpeaking = isLiveSpeaking || isSpeaking
    val effectiveVoiceRms = when {
        isLiveSpeaking -> liveState.speakerRms
        isLiveListening -> liveState.micRms
        else -> voiceRms
    }

    val silentState = SettingsRepository.evaluateEffectiveSilentState(settings, systemRingerProfile)
    val orbMood = when {
        settings.sleepModeEnabled -> OrbMood.SLEEPY
        learningState.isRecording -> OrbMood.FOCUSED
        learningState.isSaving -> OrbMood.THINKING
        isLiveSessionActive && liveState.connectionState == GeminiLiveConnectionState.ERROR -> OrbMood.ERROR
        isLiveSpeaking -> OrbMood.SPEAKING
        isLiveThinking -> OrbMood.THINKING
        isLiveListening -> OrbMood.LISTENING
        isScreenControlling -> OrbMood.EXECUTING
        else -> mood
    }

    var expanded by remember { mutableStateOf(false) }
    LaunchedEffect(collapseRevision) {
        if (collapseRevision > 0) {
            expanded = false
        }
    }

    val orbScope = rememberCoroutineScope()
    val density = LocalDensity.current
    val hostView = LocalView.current
    val touchSlop = LocalViewConfiguration.current.touchSlop

    val menuItems = remember(
        settings.sleepModeEnabled,
        settings.floatingOrbMenuLayout,
        settings.character,
        settings.agentCallName,
        silentState.isEffectiveSilent,
        isRunning,
        isSpeaking,
        learningState.isRecording,
        learningState.isSaving
    ) {
        buildList {
            if (!settings.sleepModeEnabled && !learningState.isRecording) {
                add(
                    OrbQuickMenuEntry(
                        id = "scan",
                        icon = Icons.Filled.DocumentScanner,
                        label = "Scan",
                        contentDescription = "Scan layar dan rangkum artikel dengan AI",
                        tint = Color(0xFF38BDF8),
                        testTag = "btn_orb_scan_screen",
                        onClick = {
                            expanded = false
                            orbScope.launch {
                                runCatching {
                                    delay(160L)
                                    AndeeRuntime.orchestrator.scanCurrentScreen(
                                        onPermissionMissing = onOpenMainApp
                                    )
                                }
                            }
                        }
                    )
                )
                add(
                    OrbQuickMenuEntry(
                        id = "voice",
                        icon = Icons.Filled.Mic,
                        label = "Bicara",
                        contentDescription = "Bicara dengan ${settings.agentCallName}",
                        tint = settings.character.primaryColor,
                        testTag = "btn_orb_voice",
                        onClick = {
                            expanded = false
                            AndeeRuntime.orchestrator.startVoiceTurn(onPermissionMissing = onOpenMainApp)
                        }
                    )
                )
            }

            if (!settings.sleepModeEnabled) {
                add(
                    OrbQuickMenuEntry(
                        id = "learn",
                        icon = when {
                            learningState.isRecording -> Icons.Filled.Save
                            else -> Icons.Filled.Psychology
                        },
                        label = when {
                            learningState.isSaving -> "Simpan..."
                            learningState.isRecording -> "Simpan"
                            else -> "Belajar"
                        },
                        contentDescription = if (learningState.isRecording) {
                            "Selesai dan simpan langkah yang direkam ke Skill"
                        } else {
                            "Aktifkan Mode Belajar untuk merekam tombol dan geseran menjadi Skill"
                        },
                        tint = if (learningState.isRecording) Color(0xFF34D399) else Color(0xFFF472B6),
                        testTag = "btn_orb_learn_mode",
                        isHighlighted = learningState.isRecording,
                        onClick = {
                            expanded = false
                            AndeeRuntime.orchestrator.toggleFloatingLearningMode(
                                onPermissionMissing = onOpenMainApp
                            )
                        }
                    )
                )
            }

            if (learningState.isRecording) {
                add(
                    OrbQuickMenuEntry(
                        id = "cancel_learn",
                        icon = Icons.Filled.Close,
                        label = "Batal",
                        contentDescription = "Batalkan rekaman Mode Belajar",
                        tint = Color(0xFFFB7185),
                        testTag = "btn_orb_cancel_learn",
                        onClick = {
                            expanded = false
                            AndeeRuntime.orchestrator.cancelFloatingLearningMode()
                        }
                    )
                )
            } else if (isRunning || isSpeaking) {
                add(
                    OrbQuickMenuEntry(
                        id = "stop",
                        icon = Icons.Filled.Stop,
                        label = "Stop",
                        contentDescription = "Hentikan aksi aktif",
                        tint = Color(0xFFFB7185),
                        testTag = "btn_orb_stop",
                        onClick = {
                            expanded = false
                            AndeeRuntime.orchestrator.stopCurrentExecution()
                        }
                    )
                )
            }

            add(
                OrbQuickMenuEntry(
                    id = "sleep",
                    icon = if (settings.sleepModeEnabled) Icons.Filled.WbSunny else Icons.Filled.Bedtime,
                    label = if (settings.sleepModeEnabled) "Bangun" else "Tidur",
                    contentDescription = if (settings.sleepModeEnabled) "Bangunkan dari mode tidur" else "Aktifkan mode tidur",
                    tint = if (settings.sleepModeEnabled) Color(0xFFFBBF24) else Color(0xFFA5B4FC),
                    testTag = "btn_orb_sleep_toggle",
                    onClick = {
                        expanded = false
                        orbScope.launch {
                            runCatching {
                                AndeeRuntime.settingsRepository.setSleepModeEnabled(!settings.sleepModeEnabled)
                            }
                        }
                    }
                )
            )

            add(
                OrbQuickMenuEntry(
                    id = "silent",
                    icon = if (silentState.isEffectiveSilent) Icons.Filled.VolumeOff else Icons.Filled.VolumeUp,
                    label = if (silentState.isEffectiveSilent) "Senyap" else "Suara",
                    contentDescription = "Ubah mode senyap",
                    tint = if (silentState.isEffectiveSilent) Color(0xFFFCA5A5) else Color(0xFF6EE7B7),
                    testTag = "btn_orb_silent_toggle",
                    onClick = {
                        expanded = false
                        orbScope.launch {
                            runCatching {
                                AndeeRuntime.settingsRepository.setSilentModeEnabled(!settings.silentModeEnabled)
                            }
                        }
                    }
                )
            )

            add(
                OrbQuickMenuEntry(
                    id = "layout_toggle",
                    icon = if (settings.floatingOrbMenuLayout == FloatingOrbMenuLayout.RADIAL) {
                        Icons.Filled.ViewAgenda
                    } else {
                        Icons.Filled.TrackChanges
                    },
                    label = if (settings.floatingOrbMenuLayout == FloatingOrbMenuLayout.RADIAL) {
                        "Vertikal"
                    } else {
                        "Melingkar"
                    },
                    contentDescription = "Ubah tata letak menu orb antara Melingkar dan Vertikal",
                    tint = Color(0xFF93C5FD),
                    testTag = "btn_orb_layout_toggle",
                    onClick = {
                        val next = if (settings.floatingOrbMenuLayout == FloatingOrbMenuLayout.RADIAL) {
                            FloatingOrbMenuLayout.VERTICAL
                        } else {
                            FloatingOrbMenuLayout.RADIAL
                        }
                        orbScope.launch {
                            runCatching {
                                AndeeRuntime.settingsRepository.setFloatingOrbMenuLayout(next)
                            }
                        }
                    }
                )
            )

            add(
                OrbQuickMenuEntry(
                    id = "live_mode",
                    icon = Icons.Filled.Face,
                    label = "Live",
                    contentDescription = "Pindah cepat ke mode A.S.U Live",
                    tint = Color(0xFF00E5FF),
                    testTag = "btn_orb_live_mode",
                    onClick = {
                        expanded = false
                        onOpenLiveMode()
                    }
                )
            )

            add(
                OrbQuickMenuEntry(
                    id = "open_app",
                    icon = Icons.Filled.OpenInNew,
                    label = "Buka",
                    contentDescription = "Buka aplikasi A.S.U",
                    tint = Color.White,
                    testTag = "btn_orb_open_app",
                    onClick = {
                        expanded = false
                        onOpenMainApp()
                    }
                )
            )

            add(
                OrbQuickMenuEntry(
                    id = "close_orb",
                    icon = Icons.Filled.Close,
                    label = "Tutup",
                    contentDescription = "Tutup Floating Orb",
                    tint = Color(0xFF94A3B8),
                    testTag = "btn_orb_close",
                    onClick = onCloseOrb
                )
            )
        }
    }

    val showStatusPill = (!expanded && (
        learningState.isRecording ||
            learningState.isSaving ||
            isLiveSessionActive ||
            isScreenControlling ||
            settings.sleepModeEnabled ||
            isRunning ||
            isListening ||
            isSpeaking ||
            silentState.isEffectiveSilent ||
            mood != OrbMood.IDLE
        )) || (expanded && (learningState.isRecording || isLiveSessionActive))

    val visorWidthDp = (FloatingOrbService.VISOR_BASE_WIDTH_DP * settings.orbScale).dp
    val visorHeightDp = (FloatingOrbService.VISOR_BASE_HEIGHT_DP * settings.orbScale).dp
    val visorWidthPx = with(density) { visorWidthDp.roundToPx() }
    val visorHeightPx = with(density) { visorHeightDp.roundToPx() }
    val radialItemDp = 54.dp
    val radialItemPx = with(density) { radialItemDp.roundToPx() }
    val radialRadiusPx = with(density) { (114f + (settings.orbScale - 1f).coerceAtLeast(0f) * 26f).dp.toPx() }
    val verticalPanelWidthDp = 166.dp
    val verticalPanelWidthPx = with(density) { verticalPanelWidthDp.roundToPx() }
    val verticalItemPx = with(density) { 48.dp.roundToPx() }
    val verticalGapPx = with(density) { 4.dp.toPx() }
    val edgePaddingPx = with(density) { 10.dp.toPx() }
    val glowPadPx = with(density) { if (expanded) 16.dp.roundToPx() else 8.dp.roundToPx() }
    val showLiveGuidePill = isLiveSessionActive && !learningState.isRecording
    val pillMaxWidthDp = when {
        learningState.isRecording -> 256.dp
        showLiveGuidePill -> 268.dp
        else -> 218.dp
    }
    val pillWidthPx = with(density) { pillMaxWidthDp.roundToPx() }
    val pillHeightPx = with(density) {
        when {
            learningState.isRecording -> 68.dp.roundToPx()
            showLiveGuidePill -> 108.dp.roundToPx()
            else -> 64.dp.roundToPx()
        }
    }
    val pillGapPx = with(density) { if (learningState.isRecording || showLiveGuidePill) 8.dp.roundToPx() else 5.dp.roundToPx() }

    val placement = remember(
        menuItems.size,
        settings.floatingOrbMenuLayout,
        orbCenter,
        screenWidthPx,
        screenHeightPx,
        visorWidthPx,
        radialItemPx,
        verticalItemPx
    ) {
        val itemMetric = if (settings.floatingOrbMenuLayout == FloatingOrbMenuLayout.RADIAL) {
            radialItemPx.toFloat()
        } else {
            verticalItemPx.toFloat()
        }
        FloatingOrbService.computeOrbMenuPlacement(
            itemCount = menuItems.size,
            layout = settings.floatingOrbMenuLayout,
            orbCenterX = orbCenter.x.toFloat(),
            orbCenterY = orbCenter.y.toFloat(),
            screenWidth = screenWidthPx,
            screenHeight = screenHeightPx,
            orbDiameterPx = visorWidthPx.toFloat(),
            itemSizePx = itemMetric,
            radialRadiusPx = radialRadiusPx,
            verticalGapPx = verticalGapPx,
            edgePaddingPx = edgePaddingPx
        )
    }

    val verticalPanelHeightPx = remember(menuItems.size, verticalItemPx, verticalGapPx, screenHeightPx) {
        val natural = menuItems.size * verticalItemPx +
            (menuItems.size - 1).coerceAtLeast(0) * verticalGapPx.roundToInt() +
            with(density) { 16.dp.roundToPx() }
        natural.coerceAtMost((screenHeightPx * 0.56f).roundToInt().coerceAtLeast(160))
    }

    val pillPlacedAbove = remember(orbCenter.y, screenHeightPx, visorHeightPx, pillHeightPx, expanded, settings.floatingOrbMenuLayout, placement.placedAbove) {
        if (expanded && settings.floatingOrbMenuLayout == FloatingOrbMenuLayout.VERTICAL && !placement.placedAbove) {
            true
        } else {
            (orbCenter.y + visorHeightPx / 2 + pillGapPx + pillHeightPx) > (screenHeightPx - edgePaddingPx)
        }
    }

    val windowBox = remember(
        orbCenter,
        expanded,
        settings.floatingOrbMenuLayout,
        placement,
        showStatusPill,
        pillPlacedAbove,
        visorWidthPx,
        visorHeightPx,
        radialItemPx,
        verticalPanelWidthPx,
        verticalPanelHeightPx,
        pillWidthPx,
        pillHeightPx,
        glowPadPx,
        screenWidthPx,
        screenHeightPx
    ) {
        FloatingOrbService.computeOrbWindowBox(
            orbCenter = orbCenter,
            expanded = expanded,
            layout = settings.floatingOrbMenuLayout,
            placement = placement,
            showStatusPill = showStatusPill,
            pillPlacedAbove = pillPlacedAbove,
            orbPx = visorWidthPx,
            orbHeightPx = visorHeightPx,
            radialItemPx = radialItemPx,
            verticalPanelWidthPx = verticalPanelWidthPx,
            verticalPanelHeightPx = verticalPanelHeightPx,
            pillWidthPx = pillWidthPx,
            pillHeightPx = pillHeightPx,
            pillGapPx = pillGapPx,
            glowPadPx = glowPadPx,
            edgePaddingPx = edgePaddingPx.roundToInt(),
            screenWidthPx = screenWidthPx,
            screenHeightPx = screenHeightPx
        )
    }

    LaunchedEffect(windowBox) {
        onWindowFrameChanged(windowBox.left, windowBox.top, windowBox.width, windowBox.height)
    }

    val expandProgress by animateFloatAsState(
        targetValue = if (expanded) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 310f),
        label = "orb_menu_expand"
    )

    val latestCenter by rememberUpdatedState(orbCenter)
    val latestIsRunning by rememberUpdatedState(isRunning)
    val latestIsListening by rememberUpdatedState(effectiveIsListening)
    val latestIsSpeaking by rememberUpdatedState(effectiveIsSpeaking)
    val latestIsLiveActive by rememberUpdatedState(isLiveSessionActive)
    val latestIsScreenControlling by rememberUpdatedState(isScreenControlling)
    val latestIsRecording by rememberUpdatedState(learningState.isRecording)
    var orbTopLeftInRoot by remember { mutableStateOf(Offset.Zero) }

    val boxWidthDp = with(density) { windowBox.width.toDp() }
    val boxHeightDp = with(density) { windowBox.height.toDp() }
    val orbLocalCenterX = orbCenter.x - windowBox.left
    val orbLocalCenterY = orbCenter.y - windowBox.top
    val orbLocalLeft = orbLocalCenterX - visorWidthPx / 2
    val orbLocalTop = orbLocalCenterY - visorHeightPx / 2

    val accentColor = when {
        learningState.isRecording -> Color(0xFF34D399)
        isLiveSessionActive -> Color(0xFF00E5FF)
        settings.sleepModeEnabled -> Color(0xFF818CF8)
        else -> settings.character.primaryColor
    }

    Box(
        modifier = Modifier.size(boxWidthDp, boxHeightDp)
    ) {
        // 1. Orbital Glow Ring & Connector Rays in RADIAL mode
        if (expandProgress > 0.02f && settings.floatingOrbMenuLayout == FloatingOrbMenuLayout.RADIAL) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                if (size.width <= 1f || size.height <= 1f) return@Canvas
                val center = Offset(orbLocalCenterX.toFloat(), orbLocalCenterY.toFloat())
                val r = (placement.radialRadiusPx * expandProgress).coerceAtLeast(1f)
                val auraR = (r + radialItemPx * 0.65f).coerceAtLeast(1f)

                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            accentColor.copy(alpha = 0.22f * expandProgress),
                            settings.character.secondaryColor.copy(alpha = 0.12f * expandProgress),
                            Color.Transparent
                        ),
                        center = center,
                        radius = auraR
                    ),
                    radius = auraR,
                    center = center
                )

                drawCircle(
                    color = accentColor.copy(alpha = 0.42f * expandProgress),
                    radius = r,
                    center = center,
                    style = Stroke(
                        width = 1.5.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 10f), 0f)
                    )
                )

                placement.offsets.forEach { off ->
                    val target = Offset(
                        center.x + off.xPx * expandProgress,
                        center.y + off.yPx * expandProgress
                    )
                    drawLine(
                        color = accentColor.copy(alpha = 0.28f * expandProgress),
                        start = center,
                        end = target,
                        strokeWidth = 1.dp.toPx()
                    )
                }
            }
        }

        // 2. Radial Menu Buttons (melingkari orb)
        if (expandProgress > 0.02f && settings.floatingOrbMenuLayout == FloatingOrbMenuLayout.RADIAL) {
            menuItems.forEachIndexed { index, item ->
                val off = placement.offsets.getOrNull(index) ?: return@forEachIndexed
                val staggerStart = (index * 0.045f).coerceAtMost(0.35f)
                val itemProgress = ((expandProgress - staggerStart) / (1f - staggerStart)).coerceIn(0f, 1f)
                val itemX = (orbLocalCenterX + off.xPx * itemProgress - radialItemPx * 0.5f).roundToInt()
                val itemY = (orbLocalCenterY + off.yPx * itemProgress - radialItemPx * 0.5f).roundToInt()

                OrbRadialNodeButton(
                    item = item,
                    modifier = Modifier
                        .offset { IntOffset(itemX, itemY) }
                        .size(radialItemDp)
                        .graphicsLayer {
                            val scale = 0.45f + 0.55f * itemProgress
                            scaleX = scale
                            scaleY = scale
                            alpha = itemProgress
                        }
                )
            }
        }

        // 3. Vertical Menu Panel (above or below orb)
        if (expandProgress > 0.02f && settings.floatingOrbMenuLayout == FloatingOrbMenuLayout.VERTICAL) {
            val panelLeftLocal = FloatingOrbService.safeCoerceIn(
                orbLocalCenterX - verticalPanelWidthPx / 2,
                0,
                windowBox.width - verticalPanelWidthPx
            )
            val panelTopLocal = if (placement.placedAbove) {
                (orbLocalTop - pillGapPx - verticalPanelHeightPx).coerceAtLeast(0)
            } else {
                FloatingOrbService.safeCoerceIn(
                    orbLocalTop + visorHeightPx + pillGapPx,
                    0,
                    windowBox.height - verticalPanelHeightPx
                )
            }

            Surface(
                shape = RoundedCornerShape(22.dp),
                color = Color(0xF00B1324),
                border = BorderStroke(1.dp, accentColor.copy(alpha = 0.42f)),
                tonalElevation = 10.dp,
                shadowElevation = 10.dp,
                modifier = Modifier
                    .offset { IntOffset(panelLeftLocal, panelTopLocal) }
                    .width(verticalPanelWidthDp)
                    .heightIn(max = with(density) { verticalPanelHeightPx.toDp() })
                    .graphicsLayer {
                        val s = 0.84f + 0.16f * expandProgress
                        scaleX = s
                        scaleY = s
                        alpha = expandProgress
                    }
            ) {
                Column(
                    modifier = Modifier
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    menuItems.forEach { item ->
                        OrbVerticalMenuRow(item = item)
                    }
                }
            }
        }

        // 4. Mode Belajar Live Recording HUD / Gelembung Berpikir (Thinking Bubble)
        if (showStatusPill) {
            val pillLeftLocal = FloatingOrbService.safeCoerceIn(
                orbLocalCenterX - pillWidthPx / 2,
                0,
                windowBox.width - pillWidthPx
            )
            val pillTopLocal = if (pillPlacedAbove) {
                (orbLocalTop - pillGapPx - pillHeightPx).coerceAtLeast(0)
            } else {
                FloatingOrbService.safeCoerceIn(
                    orbLocalTop + visorHeightPx + pillGapPx,
                    0,
                    windowBox.height - pillHeightPx
                )
            }

            Box(
                modifier = Modifier
                    .offset { IntOffset(pillLeftLocal, pillTopLocal) }
                    .width(pillMaxWidthDp),
                contentAlignment = Alignment.Center
            ) {
                when {
                    learningState.isRecording -> {
                        ModeBelajarStatusPill(
                            learningState = learningState,
                            onSave = {
                                expanded = false
                                AndeeRuntime.orchestrator.toggleFloatingLearningMode(onPermissionMissing = onOpenMainApp)
                            },
                            onCancel = {
                                expanded = false
                                AndeeRuntime.orchestrator.cancelFloatingLearningMode()
                            }
                        )
                    }
                    showLiveGuidePill -> {
                        val guideText = when {
                            overlayState is ScreenControlOverlayState.Controlling -> {
                                val c = overlayState as ScreenControlOverlayState.Controlling
                                "${c.currentAction} (${c.step}/${c.maxSteps})"
                            }
                            !liveState.activeToolLabel.isNullOrBlank() ->
                                "Menjalankan ${liveState.activeToolLabel}..."
                            isLiveSpeaking && liveState.assistantTranscript.isNotBlank() ->
                                liveState.assistantTranscript.takeLast(82)
                            isLiveListening && liveState.userTranscript.isNotBlank() ->
                                "\"${liveState.userTranscript.takeLast(64)}\""
                            liveState.assistantTranscript.isNotBlank() ->
                                liveState.assistantTranscript.takeLast(82)
                            liveState.statusMessage.isNotBlank() -> liveState.statusMessage
                            else -> "A.S.U Live memandu..."
                        }
                        MiniVisorLiveGuidePill(
                            statusText = guideText,
                            isSpeaking = isLiveSpeaking,
                            isListening = isLiveListening,
                            isMuted = liveState.isMuted,
                            isControllingScreen = isScreenControlling || isRunning,
                            accentColor = accentColor,
                            onToggleMute = { AndeeRuntime.geminiLiveEngine.toggleMute() },
                            onStopOrEnd = {
                                if (isScreenControlling || isRunning) {
                                    AndeeRuntime.orchestrator.stopCurrentExecution()
                                } else {
                                    AndeeRuntime.geminiLiveEngine.stopSession()
                                }
                            },
                            onReturnToLive = {
                                expanded = false
                                onOpenLiveMode()
                            }
                        )
                    }
                    else -> {
                        val label = when {
                            learningState.isSaving -> "Menyimpan Skill..."
                            settings.sleepModeEnabled -> "Zzz... Mode Tidur"
                            overlayState is ScreenControlOverlayState.Controlling -> {
                                val c = overlayState as ScreenControlOverlayState.Controlling
                                "${c.currentAction} (${c.step}/${c.maxSteps})"
                            }
                            partialTranscript.isNotBlank() -> "\"${partialTranscript.take(40)}\""
                            effectiveIsListening -> "Mendengarkan..."
                            effectiveIsSpeaking -> "Sedang berbicara..."
                            isRunning -> statusBanner.ifBlank { orbMood.label }
                            silentState.isSilentBySystemProfile -> "Mode Senyap (HP)"
                            silentState.isEffectiveSilent -> "Mode Senyap"
                            statusBanner.isNotBlank() && statusBanner != "Siap membantu" -> statusBanner
                            else -> orbMood.label
                        }
                        val isActiveThinking = isRunning || effectiveIsListening || effectiveIsSpeaking || learningState.isSaving
                        OrbThinkingBubble(
                            text = label,
                            accentColor = accentColor,
                            isThinkingOrActive = isActiveThinking,
                            placedAbove = pillPlacedAbove
                        )
                    }
                }
            }
        }

        // 5. Draggable & Tappable Floating Mini Visor (anchor-locked)
        Box(
            modifier = Modifier
                .offset { IntOffset(orbLocalLeft, orbLocalTop) }
                .size(width = visorWidthDp, height = visorHeightDp)
                .onGloballyPositioned { coords ->
                    orbTopLeftInRoot = coords.positionInRoot()
                }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val loc = IntArray(2)
                        hostView.getLocationOnScreen(loc)
                        val startScreenX = loc[0] + orbTopLeftInRoot.x + down.position.x
                        val startScreenY = loc[1] + orbTopLeftInRoot.y + down.position.y
                        val startCenter = latestCenter
                        var dragging = false

                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                if (dragging) {
                                    onDragFinished()
                                } else {
                                    when {
                                        latestIsRecording -> {
                                            expanded = false
                                            AndeeRuntime.orchestrator.toggleFloatingLearningMode(
                                                onPermissionMissing = onOpenMainApp
                                            )
                                        }
                                        latestIsLiveActive -> {
                                            expanded = !expanded
                                        }
                                        latestIsScreenControlling || latestIsRunning || latestIsListening || latestIsSpeaking -> {
                                            AndeeRuntime.orchestrator.stopCurrentExecution()
                                        }
                                        else -> {
                                            expanded = !expanded
                                        }
                                    }
                                }
                                break
                            }

                            hostView.getLocationOnScreen(loc)
                            val curScreenX = loc[0] + orbTopLeftInRoot.x + change.position.x
                            val curScreenY = loc[1] + orbTopLeftInRoot.y + change.position.y
                            val totalDx = curScreenX - startScreenX
                            val totalDy = curScreenY - startScreenY

                            if (!dragging && hypot(totalDx.toDouble(), totalDy.toDouble()) > touchSlop) {
                                dragging = true
                                expanded = false
                            }
                            if (dragging) {
                                change.consume()
                                onDragToCenter(
                                    (startCenter.x + totalDx).roundToInt(),
                                    (startCenter.y + totalDy).roundToInt()
                                )
                            }
                        }
                    }
                }
                .testTag("floating_mini_visor"),
            contentAlignment = Alignment.Center
        ) {
            MiniVisorAvatar(
                character = settings.character,
                mood = orbMood,
                isListening = effectiveIsListening,
                isSpeaking = effectiveIsSpeaking,
                voiceRms = effectiveVoiceRms,
                width = visorWidthDp,
                height = visorHeightDp,
                paletteMode = LiveEyePaletteMode.SIGNATURE_VISOR,
                isLiveActive = isLiveSessionActive || isScreenControlling,
                isRecording = learningState.isRecording,
                autoGazeEnabled = expanded || isLiveSessionActive || isScreenControlling ||
                    learningState.isRecording || effectiveIsSpeaking || effectiveIsListening
            )

            if (learningState.isRecording) {
                ModeBelajarOrbBadge(
                    stepCount = learningState.steps.size,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 2.dp, end = 6.dp)
                )
            }
        }
    }
}

@Composable
private fun MiniVisorLiveGuidePill(
    statusText: String,
    isSpeaking: Boolean,
    isListening: Boolean,
    isMuted: Boolean,
    isControllingScreen: Boolean,
    accentColor: Color,
    onToggleMute: () -> Unit,
    onStopOrEnd: () -> Unit,
    onReturnToLive: () -> Unit
) {
    val badgeLabel = when {
        isControllingScreen -> "KONTROL LIVE"
        isSpeaking -> "BERBICARA"
        isMuted -> "MIC MATI"
        isListening -> "MENDENGARKAN"
        else -> "LIVE AKTIF"
    }
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = Color(0xF2091122),
        border = BorderStroke(1.2.dp, accentColor.copy(alpha = 0.72f)),
        shadowElevation = 8.dp,
        tonalElevation = 8.dp,
        modifier = Modifier
            .widthIn(max = 264.dp)
            .testTag("mini_visor_live_guide_pill")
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
                            if (isMuted) Color(0xFFFB7185) else if (isListening) Color(0xFF34D399) else accentColor,
                            CircleShape
                        )
                )
                Text(
                    text = badgeLabel,
                    color = accentColor,
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.5.sp
                )
            }
            Text(
                text = statusText,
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
                    onClick = onToggleMute,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .size(48.dp)
                        .testTag("btn_visor_live_mute")
                ) {
                    Icon(
                        imageVector = if (isMuted) Icons.Filled.MicOff else Icons.Filled.Mic,
                        contentDescription = if (isMuted) "Aktifkan mikrofon Live" else "Bisukan mikrofon Live",
                        tint = if (isMuted) Color(0xFFFB7185) else Color(0xFF34D399),
                        modifier = Modifier.size(20.dp)
                    )
                }
                IconButton(
                    onClick = onStopOrEnd,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .size(48.dp)
                        .testTag("btn_visor_live_stop")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Stop,
                        contentDescription = if (isControllingScreen) "Hentikan kontrol layar" else "Akhiri sesi Live",
                        tint = Color(0xFFF43F5E),
                        modifier = Modifier.size(20.dp)
                    )
                }
                IconButton(
                    onClick = onReturnToLive,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .size(48.dp)
                        .testTag("btn_visor_open_live_full")
                ) {
                    Icon(
                        imageVector = Icons.Filled.OpenInFull,
                        contentDescription = "Kembali ke tampilan Live penuh",
                        tint = Color(0xFF00E5FF),
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun ModeBelajarOrbBadge(
    stepCount: Int,
    modifier: Modifier = Modifier
) {
    val pulseTransition = rememberInfiniteTransition(label = "learn_rec_pulse")
    val alpha by pulseTransition.animateFloat(
        initialValue = 0.55f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(650),
            repeatMode = RepeatMode.Reverse
        ),
        label = "rec_dot_alpha"
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        modifier = modifier
            .background(Color(0xEE111827), CircleShape)
            .border(1.dp, Color(0xFF34D399).copy(alpha = 0.75f), CircleShape)
            .padding(horizontal = 5.dp, vertical = 2.dp)
    ) {
        Icon(
            imageVector = Icons.Filled.FiberManualRecord,
            contentDescription = "Mode Belajar sedang merekam",
            tint = Color(0xFFF43F5E).copy(alpha = alpha),
            modifier = Modifier.size(8.dp)
        )
        Text(
            text = "$stepCount",
            color = Color.White,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun ModeBelajarStatusPill(
    learningState: SkillLearningState,
    onSave: () -> Unit,
    onCancel: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = Color(0xF00B1324),
        border = BorderStroke(1.dp, Color(0xFF34D399).copy(alpha = 0.65f)),
        tonalElevation = 8.dp
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 252.dp)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = Icons.Filled.FiberManualRecord,
                    contentDescription = null,
                    tint = Color(0xFFF43F5E),
                    modifier = Modifier.size(9.dp)
                )
                Text(
                    text = "Belajar • ${learningState.steps.size} langkah",
                    color = Color(0xFF6EE7B7),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "Simpan",
                    color = Color(0xFF06121C),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF34D399))
                        .clickable(onClick = onSave)
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                        .testTag("btn_orb_pill_save_skill")
                )
                Text(
                    text = "Batal",
                    color = Color(0xFFFCA5A5),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onCancel)
                        .padding(horizontal = 5.dp, vertical = 3.dp)
                        .testTag("btn_orb_pill_cancel_skill")
                )
            }
            if (learningState.lastActionFeedback.isNotBlank()) {
                Text(
                    text = learningState.lastActionFeedback,
                    color = Color.White.copy(alpha = 0.9f),
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun OrbRadialNodeButton(
    item: OrbQuickMenuEntry,
    modifier: Modifier = Modifier
) {
    val bgColor = if (item.isHighlighted) Color(0xF5112824) else Color(0xEE0B1324)
    val borderColor = if (item.isHighlighted) item.tint else item.tint.copy(alpha = 0.55f)

    Column(
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clip(CircleShape)
            .background(bgColor, CircleShape)
            .border(1.2.dp, borderColor, CircleShape)
            .clickable(onClick = item.onClick)
            .padding(4.dp)
            .testTag(item.testTag),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = item.icon,
            contentDescription = item.contentDescription,
            tint = item.tint,
            modifier = Modifier.size(19.dp)
        )
        Text(
            text = item.label,
            color = item.tint,
            fontSize = 8.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Clip,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun OrbVerticalMenuRow(item: OrbQuickMenuEntry) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (item.isHighlighted) item.tint.copy(alpha = 0.16f) else Color.Transparent)
            .clickable(onClick = item.onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp)
            .testTag(item.testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .background(item.tint.copy(alpha = 0.16f), CircleShape)
                .border(0.8.dp, item.tint.copy(alpha = 0.5f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = item.icon,
                contentDescription = item.contentDescription,
                tint = item.tint,
                modifier = Modifier.size(16.dp)
            )
        }
        Text(
            text = item.label,
            color = Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun OrbThinkingBubble(
    text: String,
    accentColor: Color,
    isThinkingOrActive: Boolean,
    placedAbove: Boolean,
    modifier: Modifier = Modifier
) {
    val dotAlpha = if (isThinkingOrActive) {
        val pulseTransition = rememberInfiniteTransition(label = "orb_thought_bubble_pulse")
        pulseTransition.animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(680),
                repeatMode = RepeatMode.Reverse
            ),
            label = "orb_thought_dot_alpha"
        ).value
    } else {
        0.75f
    }

    @Composable
    fun ThoughtConnectorDots() {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.5.dp),
            modifier = Modifier.padding(vertical = 1.dp)
        ) {
            if (!placedAbove) {
                Box(
                    modifier = Modifier
                        .offset(x = (-6).dp)
                        .size(5.dp)
                        .background(Color(0xEE0A1222), CircleShape)
                        .border(0.8.dp, accentColor.copy(alpha = 0.55f * dotAlpha), CircleShape)
                )
                Box(
                    modifier = Modifier
                        .offset(x = (-2).dp)
                        .size(8.dp)
                        .background(Color(0xF00A1222), CircleShape)
                        .border(0.9.dp, accentColor.copy(alpha = 0.65f * dotAlpha), CircleShape)
                )
            } else {
                Box(
                    modifier = Modifier
                        .offset(x = (-2).dp)
                        .size(8.dp)
                        .background(Color(0xF00A1222), CircleShape)
                        .border(0.9.dp, accentColor.copy(alpha = 0.65f * dotAlpha), CircleShape)
                )
                Box(
                    modifier = Modifier
                        .offset(x = (-6).dp)
                        .size(5.dp)
                        .background(Color(0xEE0A1222), CircleShape)
                        .border(0.8.dp, accentColor.copy(alpha = 0.55f * dotAlpha), CircleShape)
                )
            }
        }
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
    ) {
        if (!placedAbove) {
            ThoughtConnectorDots()
        }
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = Color(0xF00A1222),
            border = BorderStroke(
                width = 1.dp,
                color = accentColor.copy(alpha = if (isThinkingOrActive) 0.62f else 0.42f)
            ),
            shadowElevation = 6.dp,
            tonalElevation = 4.dp
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier
                    .widthIn(max = 204.dp)
                    .padding(horizontal = 11.dp, vertical = 6.dp)
            ) {
                if (isThinkingOrActive) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .background(accentColor.copy(alpha = dotAlpha), CircleShape)
                    )
                }
                Text(
                    text = text,
                    color = Color.White,
                    fontSize = 10.5.sp,
                    lineHeight = 13.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
            }
        }
        if (placedAbove) {
            ThoughtConnectorDots()
        }
    }
}
