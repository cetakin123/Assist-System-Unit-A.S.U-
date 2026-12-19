package com.example.ui.screens

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloseFullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.RemoveRedEye
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.TrackChanges
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.core.AndeeRuntime
import com.example.core.GeminiLiveConnectionState
import com.example.core.LiveTransportMode
import com.example.core.OrbMood
import com.example.core.resolveLiveTransportMode
import com.example.data.SettingsRepository
import com.example.device.FloatingOrbService
import com.example.device.LiveMiniVisorService
import com.example.ui.AndeeViewModel
import com.example.ui.components.GazeTarget
import com.example.ui.components.LiveCameraPreviewBox
import com.example.ui.components.LiveCyberEyesCanvas
import com.example.ui.components.LiveEyePaletteMode
import com.example.ui.components.normalizeTouchToGaze
import kotlinx.coroutines.delay
import kotlin.math.hypot

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LiveFaceScreen(
    viewModel: AndeeViewModel,
    onRequestMicPermission: () -> Unit,
    onExit: () -> Unit,
    onSwitchToOrbMode: () -> Unit = onExit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val view = LocalView.current
    val activity = remember(context) { context.findActivity() }

    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val liveState by viewModel.geminiLiveState.collectAsStateWithLifecycle()
    val permissionStatus by viewModel.permissionStatus.collectAsStateWithLifecycle()

    var showHud by rememberSaveable { mutableStateOf(true) }
    var showVoiceMenu by remember { mutableStateOf(false) }
    var showTextComposer by rememberSaveable { mutableStateOf(false) }
    var composerText by rememberSaveable { mutableStateOf("") }
    var paletteMode by remember { mutableStateOf(LiveEyePaletteMode.SIGNATURE_VISOR) }
    var autoGazeEnabled by rememberSaveable { mutableStateOf(true) }
    var blinkTriggerNonce by remember { mutableIntStateOf(0) }
    var manualGazeTarget by remember { mutableStateOf<GazeTarget?>(null) }
    var lastTouchTimestampMs by remember { mutableLongStateOf(0L) }
    var isCameraExpandedFull by rememberSaveable { mutableStateOf(false) }
    var cameraErrorBanner by remember { mutableStateOf<String?>(null) }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.refreshPermissions()
        if (granted) {
            cameraErrorBanner = null
            viewModel.setLiveCameraEnabled(true)
        } else {
            cameraErrorBanner = "Izin kamera ditolak. Aktifkan izin kamera agar A.S.U Live bisa melihat."
        }
    }

    fun toggleLiveCameraWithPermission() {
        if (liveState.isCameraEnabled) {
            cameraErrorBanner = null
            viewModel.setLiveCameraEnabled(false)
            isCameraExpandedFull = false
            return
        }
        val hasCamera = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (hasCamera) {
            cameraErrorBanner = null
            viewModel.setLiveCameraEnabled(true)
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    val isSessionActive = liveState.connectionState == GeminiLiveConnectionState.CONNECTING ||
        liveState.connectionState == GeminiLiveConnectionState.LIVE_LISTENING ||
        liveState.connectionState == GeminiLiveConnectionState.THINKING_TOOL ||
        liveState.connectionState == GeminiLiveConnectionState.LIVE_SPEAKING

    val effectiveTransport = if (isSessionActive) {
        liveState.transportMode
    } else {
        resolveLiveTransportMode(settings)
    }

    val isLiveSpeaking = liveState.connectionState == GeminiLiveConnectionState.LIVE_SPEAKING
    val isLiveListening = liveState.connectionState == GeminiLiveConnectionState.LIVE_LISTENING && !liveState.isMuted
    val isLiveBusyThinking = liveState.connectionState == GeminiLiveConnectionState.CONNECTING ||
        liveState.connectionState == GeminiLiveConnectionState.THINKING_TOOL

    val effectiveMood = when {
        settings.sleepModeEnabled -> OrbMood.SLEEPY
        liveState.connectionState == GeminiLiveConnectionState.ERROR -> OrbMood.ERROR
        isLiveSpeaking -> OrbMood.SPEAKING
        isLiveBusyThinking -> OrbMood.THINKING
        isLiveListening -> OrbMood.LISTENING
        else -> OrbMood.IDLE
    }

    val effectiveVoiceRms = when {
        isLiveSpeaking -> liveState.speakerRms
        isLiveListening -> liveState.micRms
        else -> 0f
    }

    val liveLifecycleOwner = LocalLifecycleOwner.current

    // Lock landscape orientation, immersive fullscreen bars, keep-screen-on, separate Live from Orb, and stop Live + camera on exit
    DisposableEffect(activity, view, liveLifecycleOwner) {
        val window = activity?.window
        val previousOrientation = activity?.requestedOrientation
            ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

        AndeeRuntime.setLiveFaceFullscreenVisible(true)
        FloatingOrbService.setTemporarilyHiddenForLiveMode(true)

        val lifecycleObserver = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    AndeeRuntime.setLiveFaceFullscreenVisible(true)
                    FloatingOrbService.setTemporarilyHiddenForLiveMode(true)
                }
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    AndeeRuntime.setLiveFaceFullscreenVisible(false)
                    LiveMiniVisorService.ensureShownIfLiveActive(context)
                }
                else -> Unit
            }
        }
        liveLifecycleOwner.lifecycle.addObserver(lifecycleObserver)

        if (activity != null) {
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        if (window != null) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            val insetsController = WindowCompat.getInsetsController(window, view)
            insetsController.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            insetsController.hide(WindowInsetsCompat.Type.systemBars())
        }

        onDispose {
            liveLifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
            AndeeRuntime.setLiveFaceFullscreenVisible(false)
            viewModel.setLiveCameraEnabled(false)
            viewModel.stopGeminiLiveSession()
            LiveMiniVisorService.stop(context)
            FloatingOrbService.setTemporarilyHiddenForLiveMode(false)
            if (activity != null) {
                activity.requestedOrientation = previousOrientation
            }
            if (window != null) {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                val insetsController = WindowCompat.getInsetsController(window, view)
                insetsController.show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    // Auto-start real Gemini Live stream when entering Live mode or right after mic permission is granted
    LaunchedEffect(permissionStatus.microphoneGranted, settings.sleepModeEnabled) {
        val hasMic = permissionStatus.microphoneGranted || ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (hasMic && !settings.sleepModeEnabled && !isSessionActive) {
            viewModel.startGeminiLiveSession(onRequestMicPermission)
        }
    }

    BackHandler {
        onExit()
    }

    // Release manual gaze back to autonomous looking after 2.4s of inactivity
    LaunchedEffect(lastTouchTimestampMs) {
        if (lastTouchTimestampMs > 0L && manualGazeTarget != null) {
            delay(2400L)
            manualGazeTarget = null
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .testTag("live_face_root")
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val startPos = down.position
                    val hudHiddenAtDown = !showHud
                    var movedFar = false

                    fun updateGazeFromPosition(posX: Float, posY: Float) {
                        manualGazeTarget = normalizeTouchToGaze(
                            posX = posX,
                            posY = posY,
                            width = size.width.toFloat(),
                            height = size.height.toFloat()
                        )
                        lastTouchTimestampMs = System.currentTimeMillis()
                    }

                    updateGazeFromPosition(startPos.x, startPos.y)

                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id }
                            ?: event.changes.firstOrNull()
                            ?: break
                        if (!change.pressed) {
                            if (!movedFar && !change.isConsumed) {
                                blinkTriggerNonce++
                                if (hudHiddenAtDown && !showHud) {
                                    showHud = true
                                }
                            }
                            lastTouchTimestampMs = System.currentTimeMillis()
                            break
                        }
                        val pos = change.position
                        if (hypot(pos.x - startPos.x, pos.y - startPos.y) > 16f) {
                            movedFar = true
                        }
                        updateGazeFromPosition(pos.x, pos.y)
                    }
                }
            }
    ) {
        // 1. Fullscreen Layer: Animated Cyber Eyes Visor (default) OR Expanded Fullscreen Live Camera
        if (liveState.isCameraEnabled && isCameraExpandedFull) {
            LiveCameraPreviewBox(
                useFrontCamera = liveState.useFrontCamera,
                onFrameJpeg = { jpeg ->
                    cameraErrorBanner = null
                    viewModel.updateLiveCameraFrame(jpeg)
                },
                onCameraError = { msg -> cameraErrorBanner = msg },
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("live_camera_fullscreen")
            )
        } else {
            LiveCyberEyesCanvas(
                character = settings.character,
                mood = effectiveMood,
                isListening = isLiveListening,
                isSpeaking = isLiveSpeaking,
                voiceRms = effectiveVoiceRms,
                manualGazeTarget = manualGazeTarget,
                paletteMode = paletteMode,
                autoGazeEnabled = autoGazeEnabled,
                isDemoSpeaking = false,
                blinkTriggerNonce = blinkTriggerNonce,
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("live_cyber_eyes_canvas")
            )
        }

        // 2. Minimal Corner Restore Button when HUD is hidden (and optional aim-only mini window)
        if (!showHud) {
            if (liveState.isCameraEnabled) {
                LiveBottomMiniAimWindow(
                    isCameraExpandedFull = isCameraExpandedFull,
                    useFrontCamera = liveState.useFrontCamera,
                    hasCameraFrame = liveState.hasCameraFrame,
                    showControls = false,
                    character = settings.character,
                    mood = effectiveMood,
                    isListening = isLiveListening,
                    isSpeaking = isLiveSpeaking,
                    voiceRms = effectiveVoiceRms,
                    manualGazeTarget = manualGazeTarget,
                    paletteMode = paletteMode,
                    autoGazeEnabled = autoGazeEnabled,
                    blinkTriggerNonce = blinkTriggerNonce,
                    onFrameJpeg = { jpeg ->
                        cameraErrorBanner = null
                        viewModel.updateLiveCameraFrame(jpeg)
                    },
                    onCameraError = { msg -> cameraErrorBanner = msg },
                    onFlipCamera = { viewModel.toggleLiveCameraFacing() },
                    onAnalyzeNow = { viewModel.analyzeLiveCameraNow() },
                    onSwapLayout = { isCameraExpandedFull = !isCameraExpandedFull },
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .windowInsetsPadding(WindowInsets.safeDrawing)
                        .padding(start = 16.dp, bottom = 10.dp)
                )
            }
            IconButton(
                onClick = { showHud = true },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(12.dp)
                    .size(48.dp)
                    .testTag("btn_live_show_hud")
            ) {
                Icon(
                    imageVector = Icons.Filled.MoreVert,
                    contentDescription = stringResource(R.string.live_face_toggle_hud_desc),
                    tint = Color.White.copy(alpha = 0.34f)
                )
            }
        }

        // 3. Streamlined Live HUD Overlay (with bottom mini camera/visor aiming window)
        AnimatedVisibility(
            visible = showHud,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .imePadding()
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                val availableWidth = maxWidth
                // Top Bar: A.S.U Live Status (Gemini / Custom WS / Custom Voice HTTP) + Responsive Controls
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Live status badge
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = Color(0xCC0B0E17),
                        modifier = Modifier.border(
                            width = 1.dp,
                            color = Color.White.copy(alpha = 0.12f),
                            shape = RoundedCornerShape(999.dp)
                        )
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            val dotColor = when {
                                liveState.connectionState == GeminiLiveConnectionState.ERROR -> Color(0xFFEF4444)
                                isLiveListening -> Color(0xFFFB7185)
                                isLiveSpeaking -> Color(0xFFA855F7)
                                isLiveBusyThinking -> Color(0xFFFBBF24)
                                isSessionActive -> Color(0xFF00E5FF)
                                else -> Color(0xFF64748B)
                            }
                            Box(
                                modifier = Modifier
                                    .size(9.dp)
                                    .clip(CircleShape)
                                    .background(dotColor)
                            )
                            val agentTitle = settings.agentCallName.ifBlank { "A.S.U" }
                            val transportLabel = when (effectiveTransport) {
                                LiveTransportMode.GEMINI_CLOUD -> "Gemini Live"
                                LiveTransportMode.CUSTOM_WEBSOCKET -> "Custom WS"
                                LiveTransportMode.CUSTOM_HTTP_VOICE -> "Custom Voice"
                            }
                            val camTag = if (liveState.isCameraEnabled) " • Cam" else ""
                            val phaseLabel = when {
                                settings.sleepModeEnabled -> "Tidur"
                                liveState.connectionState == GeminiLiveConnectionState.CONNECTING -> "Menghubungkan..."
                                liveState.connectionState == GeminiLiveConnectionState.THINKING_TOOL ->
                                    liveState.activeToolLabel ?: "Memproses aksi"
                                liveState.connectionState == GeminiLiveConnectionState.LIVE_SPEAKING -> "Berbicara"
                                liveState.connectionState == GeminiLiveConnectionState.LIVE_LISTENING && liveState.isMuted ->
                                    "Mic Bisukan"
                                liveState.connectionState == GeminiLiveConnectionState.LIVE_LISTENING -> "Mendengarkan"
                                liveState.connectionState == GeminiLiveConnectionState.ERROR -> "Perlu Izin / Ulang"
                                else -> "Siap Live"
                            }
                            Text(
                                text = "$agentTitle • $transportLabel$camTag • $phaseLabel",
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White.copy(alpha = 0.92f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    // Top-right HUD controls
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        // Native Gemini Live Voice Picker
                        Box {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = Color(0xCC0B0E17),
                                modifier = Modifier
                                    .height(48.dp)
                                    .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(999.dp))
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable { showVoiceMenu = true }
                                    .testTag("btn_live_voice")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.RecordVoiceOver,
                                        contentDescription = stringResource(R.string.live_face_voice_picker_desc),
                                        tint = Color(0xFFA855F7),
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = settings.geminiLiveVoiceName,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color.White.copy(alpha = 0.92f)
                                    )
                                }
                            }

                            DropdownMenu(
                                expanded = showVoiceMenu,
                                onDismissRequest = { showVoiceMenu = false }
                            ) {
                                SettingsRepository.supportedGeminiLiveVoices.forEach { (voiceId, label) ->
                                    val selected = settings.geminiLiveVoiceName.equals(voiceId, ignoreCase = true)
                                    DropdownMenuItem(
                                        text = { Text(label) },
                                        trailingIcon = if (selected) {
                                            {
                                                Icon(
                                                    imageVector = Icons.Filled.Check,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.primary
                                                )
                                            }
                                        } else null,
                                        onClick = {
                                            showVoiceMenu = false
                                            viewModel.setGeminiLiveVoice(voiceId)
                                        }
                                    )
                                }
                            }
                        }

                        // Palette toggle (Signature Visor Neon vs Character Theme)
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = Color(0xCC0B0E17),
                            modifier = Modifier
                                .height(48.dp)
                                .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(999.dp))
                                .clip(RoundedCornerShape(999.dp))
                                .clickable {
                                    paletteMode = if (paletteMode == LiveEyePaletteMode.SIGNATURE_VISOR) {
                                        LiveEyePaletteMode.CHARACTER_THEME
                                    } else {
                                        LiveEyePaletteMode.SIGNATURE_VISOR
                                    }
                                }
                                .testTag("btn_live_palette")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Palette,
                                    contentDescription = stringResource(R.string.live_face_palette_desc),
                                    tint = if (paletteMode == LiveEyePaletteMode.SIGNATURE_VISOR) {
                                        Color(0xFF00E5FF)
                                    } else {
                                        settings.character.primaryColor
                                    },
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = if (paletteMode == LiveEyePaletteMode.SIGNATURE_VISOR) {
                                        stringResource(R.string.live_face_palette_visor)
                                    } else {
                                        stringResource(R.string.live_face_palette_character)
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White.copy(alpha = 0.9f)
                                )
                            }
                        }

                        // Auto-gaze toggle
                        IconButton(
                            onClick = { autoGazeEnabled = !autoGazeEnabled },
                            colors = IconButtonDefaults.iconButtonColors(
                                containerColor = Color(0xCC0B0E17),
                                contentColor = if (autoGazeEnabled) Color(0xFF00E5FF) else Color.White.copy(alpha = 0.55f)
                            ),
                            modifier = Modifier
                                .size(48.dp)
                                .border(1.dp, Color.White.copy(alpha = 0.12f), CircleShape)
                                .testTag("btn_live_autogaze")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.RemoveRedEye,
                                contentDescription = stringResource(R.string.live_face_autogaze_desc)
                            )
                        }

                        // Hide HUD for pure-black display
                        IconButton(
                            onClick = {
                                showHud = false
                                showVoiceMenu = false
                                showTextComposer = false
                            },
                            colors = IconButtonDefaults.iconButtonColors(
                                containerColor = Color(0xCC0B0E17),
                                contentColor = Color.White.copy(alpha = 0.88f)
                            ),
                            modifier = Modifier
                                .size(48.dp)
                                .border(1.dp, Color.White.copy(alpha = 0.12f), CircleShape)
                                .testTag("btn_live_toggle_hud")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.VisibilityOff,
                                contentDescription = stringResource(R.string.live_face_toggle_hud_desc)
                            )
                        }

                        // Quick switch to Floating Orb mode
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = Color(0xCC0B0E17),
                            modifier = Modifier
                                .height(48.dp)
                                .minimumInteractiveComponentSize()
                                .border(1.dp, Color(0xFF00E5FF).copy(alpha = 0.4f), RoundedCornerShape(999.dp))
                                .clip(RoundedCornerShape(999.dp))
                                .clickable(onClick = onSwitchToOrbMode)
                                .testTag("btn_live_switch_to_orb")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.TrackChanges,
                                    contentDescription = stringResource(R.string.live_switch_to_orb_desc),
                                    tint = Color(0xFF00E5FF),
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "Orb",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White.copy(alpha = 0.94f)
                                )
                            }
                        }

                        // Exit Fullscreen Landscape Mode
                        IconButton(
                            onClick = onExit,
                            colors = IconButtonDefaults.iconButtonColors(
                                containerColor = Color(0xCC0B0E17),
                                contentColor = Color.White
                            ),
                            modifier = Modifier
                                .size(48.dp)
                                .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape)
                                .testTag("btn_exit_live_face")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.FullscreenExit,
                                contentDescription = stringResource(R.string.live_face_exit_desc)
                            )
                        }
                    }
                }

                // Bottom Area: Non-overlapping Bottom Mini Camera/Visor Window + Transcript & Dock
                @Composable
                fun BottomDockSection(dockModifier: Modifier, dockHorizontalAlignment: Alignment.Horizontal) {
                    Column(
                        modifier = dockModifier,
                        horizontalAlignment = dockHorizontalAlignment,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val captionText = when {
                            !cameraErrorBanner.isNullOrBlank() -> cameraErrorBanner.orEmpty()
                            !liveState.errorMessage.isNullOrBlank() -> liveState.errorMessage.orEmpty()
                            liveState.assistantTranscript.isNotBlank() && isLiveSpeaking ->
                                liveState.assistantTranscript
                            liveState.userTranscript.isNotBlank() && isLiveListening ->
                                "\"${liveState.userTranscript}\""
                            liveState.assistantTranscript.isNotBlank() -> liveState.assistantTranscript
                            liveState.userTranscript.isNotBlank() -> "\"${liveState.userTranscript}\""
                            isSessionActive ->
                                liveState.statusMessage.ifBlank { stringResource(R.string.live_face_hint_active) }
                            else -> stringResource(R.string.live_face_hint_idle)
                        }
                        val captionColor = when {
                            !cameraErrorBanner.isNullOrBlank() || !liveState.errorMessage.isNullOrBlank() -> Color(0xFFFB7185)
                            isLiveListening && liveState.userTranscript.isNotBlank() -> Color(0xFF00E5FF)
                            else -> Color.White.copy(alpha = 0.9f)
                        }

                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = Color(0xBA0B0E17),
                            modifier = Modifier
                                .widthIn(max = 680.dp)
                                .border(1.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(16.dp))
                        ) {
                            Text(
                                text = captionText,
                                style = MaterialTheme.typography.bodyMedium,
                                color = captionColor,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                            )
                        }

                        // Optional compact landscape text input bar wired directly to live session
                        AnimatedVisibility(visible = showTextComposer) {
                            Surface(
                                shape = RoundedCornerShape(24.dp),
                                color = Color(0xE60B0E17),
                                modifier = Modifier
                                    .widthIn(max = 620.dp)
                                    .fillMaxWidth()
                                    .border(1.dp, Color(0xFF00E5FF).copy(alpha = 0.35f), RoundedCornerShape(24.dp))
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedTextField(
                                        value = composerText,
                                        onValueChange = { composerText = it },
                                        placeholder = {
                                            Text(
                                                "Ketik ke A.S.U Live (${settings.agentCallName})...",
                                                color = Color.White.copy(alpha = 0.45f)
                                            )
                                        },
                                        singleLine = true,
                                        shape = RoundedCornerShape(20.dp),
                                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                        keyboardActions = KeyboardActions(
                                            onSend = {
                                                if (composerText.isNotBlank()) {
                                                    viewModel.sendGeminiLiveText(composerText)
                                                    composerText = ""
                                                    showTextComposer = false
                                                }
                                            }
                                        ),
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedTextColor = Color.White,
                                            unfocusedTextColor = Color.White,
                                            focusedBorderColor = Color(0xFF00E5FF),
                                            unfocusedBorderColor = Color.White.copy(alpha = 0.25f)
                                        ),
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("live_text_input")
                                    )
                                    FilledIconButton(
                                        onClick = {
                                            if (composerText.isNotBlank()) {
                                                viewModel.sendGeminiLiveText(composerText)
                                                composerText = ""
                                                showTextComposer = false
                                            }
                                        },
                                        enabled = composerText.isNotBlank(),
                                        modifier = Modifier
                                            .size(48.dp)
                                            .testTag("btn_live_send_text")
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.Send,
                                            contentDescription = stringResource(R.string.live_face_send_text_desc)
                                        )
                                    }
                                    IconButton(
                                        onClick = { showTextComposer = false },
                                        modifier = Modifier.size(48.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Close,
                                            contentDescription = stringResource(R.string.live_face_close_text_desc),
                                            tint = Color.White.copy(alpha = 0.75f)
                                        )
                                    }
                                }
                            }
                        }

                        // 4-Control Bottom Dock: Keyboard, Camera Vision, Primary Live Pill, Mute Mic
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            IconButton(
                                onClick = { showTextComposer = !showTextComposer },
                                colors = IconButtonDefaults.iconButtonColors(
                                    containerColor = Color(0xCC0B0E17),
                                    contentColor = if (showTextComposer) Color(0xFF00E5FF) else Color.White.copy(alpha = 0.85f)
                                ),
                                modifier = Modifier
                                    .size(48.dp)
                                    .border(1.dp, Color.White.copy(alpha = 0.14f), CircleShape)
                                    .testTag("btn_live_keyboard")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Keyboard,
                                    contentDescription = "Ketik pesan teks ke sesi Live"
                                )
                            }

                            // Camera Vision Toggle (streams live frames + opens bottom mini aim window)
                            IconButton(
                                onClick = { toggleLiveCameraWithPermission() },
                                colors = IconButtonDefaults.iconButtonColors(
                                    containerColor = if (liveState.isCameraEnabled) {
                                        Color(0xCC06283D)
                                    } else {
                                        Color(0xCC0B0E17)
                                    },
                                    contentColor = if (liveState.isCameraEnabled) {
                                        Color(0xFF00E5FF)
                                    } else {
                                        Color.White.copy(alpha = 0.85f)
                                    }
                                ),
                                modifier = Modifier
                                    .size(48.dp)
                                    .border(
                                        width = 1.dp,
                                        color = if (liveState.isCameraEnabled) {
                                            Color(0xFF00E5FF).copy(alpha = 0.7f)
                                        } else {
                                            Color.White.copy(alpha = 0.14f)
                                        },
                                        shape = CircleShape
                                    )
                                    .testTag("btn_live_camera")
                            ) {
                                Icon(
                                    imageVector = if (liveState.isCameraEnabled) {
                                        Icons.Filled.Videocam
                                    } else {
                                        Icons.Filled.VideocamOff
                                    },
                                    contentDescription = if (liveState.isCameraEnabled) {
                                        stringResource(R.string.live_face_camera_on_desc)
                                    } else {
                                        stringResource(R.string.live_face_camera_off_desc)
                                    }
                                )
                            }

                            val micBrush = if (isSessionActive) {
                                Brush.horizontalGradient(listOf(Color(0xFFFB7185), Color(0xFFE11D48)))
                            } else {
                                Brush.horizontalGradient(listOf(Color(0xFFA855F7), Color(0xFF00E5FF)))
                            }
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = Color.Transparent,
                                modifier = Modifier
                                    .height(50.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(micBrush)
                                    .clickable {
                                        when {
                                            settings.sleepModeEnabled -> {
                                                viewModel.setSleepModeEnabled(false)
                                                viewModel.startGeminiLiveSession(onRequestMicPermission)
                                            }
                                            isSessionActive -> viewModel.stopGeminiLiveSession()
                                            else -> viewModel.startGeminiLiveSession(onRequestMicPermission)
                                        }
                                    }
                                    .testTag("btn_live_mic")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 20.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = when {
                                            liveState.connectionState == GeminiLiveConnectionState.CONNECTING -> Icons.Filled.GraphicEq
                                            isSessionActive -> Icons.Filled.Stop
                                            else -> Icons.Filled.Mic
                                        },
                                        contentDescription = stringResource(R.string.live_face_primary_action_desc),
                                        tint = Color.Black,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Text(
                                        text = when {
                                            settings.sleepModeEnabled -> "Bangunkan"
                                            liveState.connectionState == GeminiLiveConnectionState.CONNECTING -> "Menghubungkan..."
                                            isSessionActive -> "Hentikan Live"
                                            else -> "Mulai Live"
                                        },
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.Black
                                    )
                                }
                            }

                            // Mute / Unmute Microphone without disconnecting Live
                            IconButton(
                                onClick = { viewModel.toggleGeminiLiveMute() },
                                colors = IconButtonDefaults.iconButtonColors(
                                    containerColor = if (liveState.isMuted) {
                                        Color(0xFF7F1D1D).copy(alpha = 0.85f)
                                    } else {
                                        Color(0xCC0B0E17)
                                    },
                                    contentColor = if (liveState.isMuted) Color(0xFFFCA5A5) else Color(0xFF00E5FF)
                                ),
                                modifier = Modifier
                                    .size(48.dp)
                                    .border(1.dp, Color.White.copy(alpha = 0.14f), CircleShape)
                                    .testTag("btn_live_mute")
                            ) {
                                Icon(
                                    imageVector = if (liveState.isMuted) Icons.Filled.MicOff else Icons.Filled.Mic,
                                    contentDescription = if (liveState.isMuted) {
                                        stringResource(R.string.live_face_unmute_desc)
                                    } else {
                                        stringResource(R.string.live_face_mute_desc)
                                    }
                                )
                            }
                        }
                    }
                }

                if (!liveState.isCameraEnabled) {
                    BottomDockSection(
                        dockModifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.BottomCenter),
                        dockHorizontalAlignment = Alignment.CenterHorizontally
                    )
                } else {
                    val miniWindowWidth = if (availableWidth < 700.dp) 156.dp else 184.dp
                    val miniPreviewHeight = if (availableWidth < 700.dp) 82.dp else 98.dp
                    if (availableWidth >= 540.dp) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .align(Alignment.BottomCenter),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.Bottom
                        ) {
                            LiveBottomMiniAimWindow(
                                isCameraExpandedFull = isCameraExpandedFull,
                                useFrontCamera = liveState.useFrontCamera,
                                hasCameraFrame = liveState.hasCameraFrame,
                                showControls = true,
                                character = settings.character,
                                mood = effectiveMood,
                                isListening = isLiveListening,
                                isSpeaking = isLiveSpeaking,
                                voiceRms = effectiveVoiceRms,
                                manualGazeTarget = manualGazeTarget,
                                paletteMode = paletteMode,
                                autoGazeEnabled = autoGazeEnabled,
                                blinkTriggerNonce = blinkTriggerNonce,
                                onFrameJpeg = { jpeg ->
                                    cameraErrorBanner = null
                                    viewModel.updateLiveCameraFrame(jpeg)
                                },
                                onCameraError = { msg -> cameraErrorBanner = msg },
                                onFlipCamera = { viewModel.toggleLiveCameraFacing() },
                                onAnalyzeNow = { viewModel.analyzeLiveCameraNow() },
                                onSwapLayout = { isCameraExpandedFull = !isCameraExpandedFull },
                                windowWidth = miniWindowWidth,
                                previewHeight = miniPreviewHeight
                            )
                            BottomDockSection(
                                dockModifier = Modifier.weight(1f),
                                dockHorizontalAlignment = Alignment.CenterHorizontally
                            )
                        }
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .align(Alignment.BottomCenter),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            LiveBottomMiniAimWindow(
                                isCameraExpandedFull = isCameraExpandedFull,
                                useFrontCamera = liveState.useFrontCamera,
                                hasCameraFrame = liveState.hasCameraFrame,
                                showControls = true,
                                character = settings.character,
                                mood = effectiveMood,
                                isListening = isLiveListening,
                                isSpeaking = isLiveSpeaking,
                                voiceRms = effectiveVoiceRms,
                                manualGazeTarget = manualGazeTarget,
                                paletteMode = paletteMode,
                                autoGazeEnabled = autoGazeEnabled,
                                blinkTriggerNonce = blinkTriggerNonce,
                                onFrameJpeg = { jpeg ->
                                    cameraErrorBanner = null
                                    viewModel.updateLiveCameraFrame(jpeg)
                                },
                                onCameraError = { msg -> cameraErrorBanner = msg },
                                onFlipCamera = { viewModel.toggleLiveCameraFacing() },
                                onAnalyzeNow = { viewModel.analyzeLiveCameraNow() },
                                onSwapLayout = { isCameraExpandedFull = !isCameraExpandedFull },
                                windowWidth = miniWindowWidth,
                                previewHeight = miniPreviewHeight,
                                modifier = Modifier.align(Alignment.Start)
                            )
                            BottomDockSection(
                                dockModifier = Modifier.fillMaxWidth(),
                                dockHorizontalAlignment = Alignment.CenterHorizontally
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveBottomMiniAimWindow(
    isCameraExpandedFull: Boolean,
    useFrontCamera: Boolean,
    hasCameraFrame: Boolean,
    showControls: Boolean,
    character: com.example.core.OrbCharacter,
    mood: OrbMood,
    isListening: Boolean,
    isSpeaking: Boolean,
    voiceRms: Float,
    manualGazeTarget: GazeTarget?,
    paletteMode: LiveEyePaletteMode,
    autoGazeEnabled: Boolean,
    blinkTriggerNonce: Int,
    onFrameJpeg: (ByteArray) -> Unit,
    onCameraError: (String) -> Unit,
    onFlipCamera: () -> Unit,
    onAnalyzeNow: () -> Unit,
    onSwapLayout: () -> Unit,
    modifier: Modifier = Modifier,
    windowWidth: androidx.compose.ui.unit.Dp = 184.dp,
    previewHeight: androidx.compose.ui.unit.Dp = 98.dp
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = Color(0xDC080C16),
        modifier = modifier
            .width(windowWidth)
            .border(
                width = 1.25.dp,
                color = if (hasCameraFrame) {
                    Color(0xFF00E5FF).copy(alpha = 0.72f)
                } else {
                    Color(0xFFA855F7).copy(alpha = 0.55f)
                },
                shape = RoundedCornerShape(18.dp)
            )
            .testTag("live_camera_mini_window")
    ) {
        Column(
            modifier = Modifier.padding(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(previewHeight)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black)
            ) {
                if (isCameraExpandedFull) {
                    LiveCyberEyesCanvas(
                        character = character,
                        mood = mood,
                        isListening = isListening,
                        isSpeaking = isSpeaking,
                        voiceRms = voiceRms,
                        manualGazeTarget = manualGazeTarget,
                        paletteMode = paletteMode,
                        autoGazeEnabled = autoGazeEnabled,
                        isDemoSpeaking = false,
                        blinkTriggerNonce = blinkTriggerNonce,
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("live_cyber_eyes_canvas")
                    )
                } else {
                    LiveCameraPreviewBox(
                        useFrontCamera = useFrontCamera,
                        onFrameJpeg = onFrameJpeg,
                        onCameraError = onCameraError,
                        modifier = Modifier.fillMaxSize()
                    )
                }

                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .clickable(onClick = onSwapLayout)
                )

                // Compact live indicator chip in top-left of the mini window
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = Color(0xB3050810),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(
                                    if (hasCameraFrame) Color(0xFF22C55E) else Color(0xFFFBBF24)
                                )
                        )
                        Text(
                            text = if (isCameraExpandedFull) "VISOR MINI" else "KAMERA",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.92f)
                        )
                    }
                }
            }

            if (showControls) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = onFlipCamera,
                        colors = IconButtonDefaults.iconButtonColors(
                            containerColor = Color(0x9912192B),
                            contentColor = Color.White.copy(alpha = 0.92f)
                        ),
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("btn_live_camera_flip")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Cameraswitch,
                            contentDescription = stringResource(R.string.live_face_camera_flip_desc),
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    IconButton(
                        onClick = onAnalyzeNow,
                        colors = IconButtonDefaults.iconButtonColors(
                            containerColor = Color(0x9912192B),
                            contentColor = Color(0xFF00E5FF)
                        ),
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("btn_live_camera_analyze")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.AutoAwesome,
                            contentDescription = stringResource(R.string.live_face_camera_analyze_desc),
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    IconButton(
                        onClick = onSwapLayout,
                        colors = IconButtonDefaults.iconButtonColors(
                            containerColor = Color(0x9912192B),
                            contentColor = Color(0xFFA855F7)
                        ),
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("btn_live_camera_swap")
                    ) {
                        Icon(
                            imageVector = if (isCameraExpandedFull) {
                                Icons.Filled.CloseFullscreen
                            } else {
                                Icons.Filled.OpenInFull
                            },
                            contentDescription = stringResource(R.string.live_face_camera_swap_desc),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
