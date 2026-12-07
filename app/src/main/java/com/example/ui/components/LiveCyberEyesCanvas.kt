package com.example.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.lerp
import com.example.core.OrbCharacter
import com.example.core.OrbMood
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * Palette mode for the fullscreen Live Cyber Eyes canvas.
 * SIGNATURE_VISOR reproduces the exact Neon Violet -> Electric Cyan LED dot-matrix
 * eyes and purple fang mouth from the robotic bat visor concept.
 */
enum class LiveEyePaletteMode {
    SIGNATURE_VISOR,
    CHARACTER_THEME
}

/**
 * Predefined 2D gaze target in normalized space:
 * x in [-1f (left), +1f (right)], y in [-1f (up), +1f (down)].
 */
data class GazeTarget(
    val x: Float = 0f,
    val y: Float = 0f
)

/**
 * Maps a touch coordinate on the fullscreen canvas into normalized 2D gaze coordinates
 * in [-1f, +1f] across all directions (left/right, up/down, diagonals, center).
 */
fun normalizeTouchToGaze(
    posX: Float,
    posY: Float,
    width: Float,
    height: Float
): GazeTarget {
    val safeW = width.coerceAtLeast(1f)
    val safeH = height.coerceAtLeast(1f)
    val nx = (((posX / safeW) - 0.5f) * 2.2f).coerceIn(-1f, 1f)
    val ny = (((posY / safeH) - 0.5f) * 2.2f).coerceIn(-1f, 1f)
    return GazeTarget(nx, ny)
}

private val SIGNATURE_TOP_VIOLET = Color(0xFFB34DFF)
private val SIGNATURE_MID_INDIGO = Color(0xFF6B66FF)
private val SIGNATURE_BOTTOM_CYAN = Color(0xFF00E5FF)
private val SIGNATURE_MOUTH_VIOLET = Color(0xFFA855F7)

// 16x10 HD slanted robotic-bat LED eye grid (left eye; right eye mirrors columns)
private val SIGNATURE_BAT_EYE_GRID = listOf(
    "1100000000000000",
    "1111000000000000",
    "1111110000000000",
    "1111111100000000",
    "0111111111000000",
    "0111111111110000",
    "0011111111111100",
    "0011111111111111",
    "0001111111111110",
    "0000011111111000"
)

// Wide attentive HD LED eye grid when listening
private val ATTENTIVE_WIDE_EYE_GRID = listOf(
    "1110000000000000",
    "1111100000000000",
    "1111111000000000",
    "1111111110000000",
    "0111111111100000",
    "0111111111111000",
    "0011111111111110",
    "0011111111111111",
    "0001111111111111",
    "0000111111111110",
    "0000001111111000"
)

// Signature cute twin-fang HD LED mouth (15x5)
private val SIGNATURE_FANG_MOUTH = listOf(
    "001111111111100",
    "111110000011111",
    "011100000001110",
    "001100000001100",
    "000100000001000"
)

private val SPEECH_MOUTH_FRAMES = listOf(
    // 0: Fang resting / consonant closure
    listOf(
        "001111111111100",
        "111110000011111",
        "011100000001110",
        "001100000001100",
        "000100000001000"
    ),
    // 1: Slightly parted talking mouth
    listOf(
        "011111111111110",
        "111000000000111",
        "011111111111110",
        "001100000001100",
        "000100000001000"
    ),
    // 2: Medium open glowing syllable mouth
    listOf(
        "011111111111110",
        "111100000001111",
        "110001111100011",
        "011111111111110",
        "000111111111000"
    ),
    // 3: Wide open expressive speaking mouth
    listOf(
        "011111111111110",
        "111100000001111",
        "110001111100011",
        "110011111110011",
        "011100000001110",
        "001111111111100"
    )
)

/**
 * Fullscreen landscape-optimized Canvas rendering the glowing LED dot-matrix eyes & fang mouth
 * on a pure OLED-black (#000000) background, with smooth blinking, 2D all-direction gaze,
 * and live voice-reactive speaking animation.
 */
@Composable
fun LiveCyberEyesCanvas(
    character: OrbCharacter,
    mood: OrbMood,
    isListening: Boolean,
    isSpeaking: Boolean,
    voiceRms: Float,
    manualGazeTarget: GazeTarget?,
    paletteMode: LiveEyePaletteMode = LiveEyePaletteMode.SIGNATURE_VISOR,
    autoGazeEnabled: Boolean = true,
    isDemoSpeaking: Boolean = false,
    blinkTriggerNonce: Int = 0,
    modifier: Modifier = Modifier
) {
    val infiniteTransition = rememberInfiniteTransition(label = "live_eyes_motion")

    val breathePhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "breathe"
    )

    val speechCycle by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 760, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "speech_cycle"
    )

    val pulsePhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "ambient_pulse"
    )

    val activeSpeaking = isSpeaking || isDemoSpeaking || mood == OrbMood.SPEAKING

    // Smooth organic blink state (0f = fully open, 1f = closed)
    var blinkTarget by remember { mutableFloatStateOf(0f) }
    val blinkProgress by animateFloatAsState(
        targetValue = blinkTarget,
        animationSpec = tween(
            durationMillis = if (blinkTarget > 0.5f) 95 else 135,
            easing = FastOutSlowInEasing
        ),
        label = "blink_progress"
    )

    // External tap/button blink trigger
    LaunchedEffect(blinkTriggerNonce) {
        if (blinkTriggerNonce > 0) {
            blinkTarget = 1f
            delay(110L)
            blinkTarget = 0f
        }
    }

    // Autonomous natural blinking loop (including occasional double-blinks)
    LaunchedEffect(mood, activeSpeaking, isListening) {
        if (mood == OrbMood.SLEEPY || mood == OrbMood.BLINK) {
            blinkTarget = 0f
            return@LaunchedEffect
        }
        val rng = Random(System.currentTimeMillis())
        while (true) {
            val intervalMs = when {
                activeSpeaking -> rng.nextLong(2200L, 4200L)
                isListening -> rng.nextLong(3000L, 5000L)
                else -> rng.nextLong(2400L, 4600L)
            }
            delay(intervalMs)
            blinkTarget = 1f
            delay(105L)
            blinkTarget = 0f

            // 22% chance of natural double-blink
            if (rng.nextFloat() < 0.22f) {
                delay(160L)
                blinkTarget = 1f
                delay(95L)
                blinkTarget = 0f
            }
        }
    }

    // Autonomous all-direction gaze choreography when user isn't dragging/pointing
    var autoGaze by remember { mutableStateOf(GazeTarget(0f, 0f)) }
    var gazeStepIndex by remember { mutableIntStateOf(0) }

    LaunchedEffect(mood, isListening, activeSpeaking, autoGazeEnabled, manualGazeTarget != null) {
        if (manualGazeTarget != null) return@LaunchedEffect

        if (isListening) {
            autoGaze = GazeTarget(0f, -0.05f)
            while (true) {
                delay(1600L)
                autoGaze = GazeTarget(0.08f, -0.04f)
                delay(1200L)
                autoGaze = GazeTarget(-0.08f, -0.04f)
                delay(1200L)
                autoGaze = GazeTarget(0f, 0f)
            }
        } else if (mood == OrbMood.THINKING) {
            val thinkPoints = listOf(
                GazeTarget(-0.72f, -0.68f),
                GazeTarget(0.72f, -0.68f),
                GazeTarget(-0.45f, -0.80f),
                GazeTarget(0.45f, -0.55f)
            )
            while (true) {
                autoGaze = thinkPoints[gazeStepIndex % thinkPoints.size]
                gazeStepIndex++
                delay(1450L)
            }
        } else if (mood == OrbMood.SHY) {
            autoGaze = GazeTarget(0.65f, 0.52f)
        } else if (activeSpeaking) {
            val conversationalPoints = listOf(
                GazeTarget(0f, 0f),
                GazeTarget(-0.28f, -0.14f),
                GazeTarget(0f, 0.05f),
                GazeTarget(0.32f, -0.12f),
                GazeTarget(0f, 0f),
                GazeTarget(-0.18f, 0.16f)
            )
            while (true) {
                autoGaze = conversationalPoints[gazeStepIndex % conversationalPoints.size]
                gazeStepIndex++
                delay(1300L)
            }
        } else if (autoGazeEnabled) {
            // Curious 360-degree / all-direction exploration
            val allDirections = listOf(
                GazeTarget(0f, 0f),        // Center
                GazeTarget(-0.88f, 0f),     // Far Left
                GazeTarget(0.88f, 0f),      // Far Right
                GazeTarget(0f, -0.82f),     // Up
                GazeTarget(0.75f, -0.66f),  // Top-Right
                GazeTarget(-0.75f, -0.66f), // Top-Left
                GazeTarget(0f, 0.78f),      // Down
                GazeTarget(-0.74f, 0.64f),  // Bottom-Left
                GazeTarget(0.74f, 0.64f),   // Bottom-Right
                GazeTarget(0f, 0f)          // Back to User
            )
            val rng = Random(System.currentTimeMillis() + 7)
            while (true) {
                autoGaze = allDirections[gazeStepIndex % allDirections.size]
                gazeStepIndex++
                delay(rng.nextLong(1350L, 2550L))
            }
        } else {
            autoGaze = GazeTarget(0f, 0f)
        }
    }

    val desiredGaze = manualGazeTarget ?: autoGaze
    val smoothGazeX by animateFloatAsState(
        targetValue = desiredGaze.x.coerceIn(-1f, 1f),
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 210f),
        label = "gaze_x"
    )
    val smoothGazeY by animateFloatAsState(
        targetValue = desiredGaze.y.coerceIn(-1f, 1f),
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 210f),
        label = "gaze_y"
    )

    // Smooth voice energy for both listening & speaking
    val simulatedSpeechRms = if (activeSpeaking) {
        val waveA = (sin(speechCycle * 2f) + 1f) * 0.5f
        val waveB = (sin(speechCycle * 3.5f + 1.1f) + 1f) * 0.5f
        val syllableEnergy = (0.35f + 0.45f * waveA + 0.25f * waveB).coerceIn(0.15f, 1f)
        maxOf(voiceRms, syllableEnergy)
    } else if (isListening) {
        maxOf(voiceRms, 0.16f + pulsePhase * 0.14f)
    } else {
        0f
    }

    val smoothSpeechLevel by animateFloatAsState(
        targetValue = simulatedSpeechRms,
        animationSpec = spring(dampingRatio = 0.62f, stiffness = 380f),
        label = "speech_level"
    )

    // Choose color palette
    val topColor: Color
    val midColor: Color
    val bottomColor: Color
    val mouthColor: Color

    if (mood == OrbMood.ERROR) {
        topColor = Color(0xFFFB7185)
        midColor = Color(0xFFF43F5E)
        bottomColor = Color(0xFFE11D48)
        mouthColor = Color(0xFFFB7185)
    } else if (mood == OrbMood.ALERT) {
        topColor = Color(0xFFFBBF24)
        midColor = Color(0xFFF59E0B)
        bottomColor = Color(0xFFEA580C)
        mouthColor = Color(0xFFFBBF24)
    } else if (paletteMode == LiveEyePaletteMode.SIGNATURE_VISOR) {
        topColor = SIGNATURE_TOP_VIOLET
        midColor = SIGNATURE_MID_INDIGO
        bottomColor = SIGNATURE_BOTTOM_CYAN
        mouthColor = SIGNATURE_MOUTH_VIOLET
    } else {
        topColor = character.secondaryColor.let { sec ->
            lerp(character.primaryColor, sec, 0.38f)
        }
        midColor = character.primaryColor
        bottomColor = character.glowColor
        mouthColor = character.primaryColor
    }

    Canvas(modifier = modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        if (w <= 4f || h <= 4f) return@Canvas

        // 1. Pure pitch-black OLED background (#000000)
        drawRect(color = Color.Black)

        // 2. Subtle ambient visor depth glow behind the eyes (preserves deep black edges)
        val unit = minOf(w * 0.46f, h * 0.85f).coerceAtLeast(1f)
        val breatheY = sin(breathePhase) * (unit * 0.018f)
        val speakingBounceY = if (activeSpeaking) {
            -abs(sin(speechCycle * 2f)) * (unit * 0.022f * smoothSpeechLevel)
        } else {
            0f
        }

        // Gaze offset across the screen
        val maxPanX = (w * 0.14f).coerceAtLeast(1f)
        val maxPanY = (h * 0.15f).coerceAtLeast(1f)
        val panX = smoothGazeX * maxPanX
        val panY = smoothGazeY * maxPanY + breatheY + speakingBounceY

        // 3D perspective separation & foreshortening when looking left/right
        val baseEyeSpread = (w * 0.185f).coerceIn(unit * 0.30f, w * 0.25f)
        val leftEyeScaleX = (1f - smoothGazeX * 0.09f).coerceIn(0.84f, 1.12f)
        val rightEyeScaleX = (1f + smoothGazeX * 0.09f).coerceIn(0.84f, 1.12f)
        val eyeSquashY = (1f - abs(smoothGazeY) * 0.07f).coerceIn(0.88f, 1f)

        val centerY = h * 0.43f + panY
        val leftEyeCenter = Offset(w * 0.5f - baseEyeSpread + panX, centerY)
        val rightEyeCenter = Offset(w * 0.5f + baseEyeSpread + panX, centerY)

        // Mouth moves slightly less than eyes for subtle 3D parallax head-turn feel
        val mouthCenter = Offset(
            x = w * 0.5f + panX * 0.52f,
            y = h * 0.69f + panY * 0.58f
        )

        // Subtle dark ambient halo behind left & right eyes
        val eyeHaloRadius = (unit * 0.42f).coerceAtLeast(1f)
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    bottomColor.copy(alpha = 0.08f + smoothSpeechLevel * 0.05f),
                    topColor.copy(alpha = 0.035f),
                    Color.Transparent
                ),
                center = leftEyeCenter,
                radius = eyeHaloRadius
            ),
            radius = eyeHaloRadius,
            center = leftEyeCenter
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    bottomColor.copy(alpha = 0.08f + smoothSpeechLevel * 0.05f),
                    topColor.copy(alpha = 0.035f),
                    Color.Transparent
                ),
                center = rightEyeCenter,
                radius = eyeHaloRadius
            ),
            radius = eyeHaloRadius,
            center = rightEyeCenter
        )

        // Compact high-density HD LED dot grid (~30% more compact overall, ~2.3x micro-LED density)
        val eyeStep = (unit * 0.0315f).coerceAtLeast(1.5f)
        val dotR = (eyeStep * 0.34f).coerceAtLeast(0.8f)
        val effectiveBlink = if (mood == OrbMood.BLINK) 1f else blinkProgress

        // 3. Draw Eyes according to mood + smooth blink + 2D directional focus
        when (mood) {
            OrbMood.HAPPY, OrbMood.PROUD -> {
                val happyArc = listOf(
                    "00011111000",
                    "00111111100",
                    "01110001110",
                    "11100000111",
                    "11000000011"
                )
                drawLiveLedEyePattern(
                    center = leftEyeCenter,
                    step = eyeStep,
                    dotR = dotR,
                    rows = happyArc,
                    mirrorCols = false,
                    topColor = topColor,
                    midColor = midColor,
                    bottomColor = bottomColor,
                    gazeX = smoothGazeX,
                    gazeY = smoothGazeY,
                    blinkProgress = effectiveBlink,
                    scaleX = leftEyeScaleX,
                    scaleY = eyeSquashY
                )
                drawLiveLedEyePattern(
                    center = rightEyeCenter,
                    step = eyeStep,
                    dotR = dotR,
                    rows = happyArc,
                    mirrorCols = true,
                    topColor = topColor,
                    midColor = midColor,
                    bottomColor = bottomColor,
                    gazeX = smoothGazeX,
                    gazeY = smoothGazeY,
                    blinkProgress = effectiveBlink,
                    scaleX = rightEyeScaleX,
                    scaleY = eyeSquashY
                )
            }

            OrbMood.EXCITED, OrbMood.SUCCESS -> {
                val excitedArc = listOf(
                    "00011111000",
                    "00111111100",
                    "01111011110",
                    "11100000111",
                    "11000000011"
                )
                drawLiveLedEyePattern(
                    center = leftEyeCenter,
                    step = eyeStep,
                    dotR = dotR,
                    rows = excitedArc,
                    mirrorCols = false,
                    topColor = topColor,
                    midColor = midColor,
                    bottomColor = bottomColor,
                    gazeX = smoothGazeX,
                    gazeY = smoothGazeY,
                    blinkProgress = effectiveBlink,
                    scaleX = leftEyeScaleX,
                    scaleY = eyeSquashY
                )
                drawLiveLedEyePattern(
                    center = rightEyeCenter,
                    step = eyeStep,
                    dotR = dotR,
                    rows = excitedArc,
                    mirrorCols = true,
                    topColor = topColor,
                    midColor = midColor,
                    bottomColor = bottomColor,
                    gazeX = smoothGazeX,
                    gazeY = smoothGazeY,
                    blinkProgress = effectiveBlink,
                    scaleX = rightEyeScaleX,
                    scaleY = eyeSquashY
                )
                // Festive corner sparkles
                val sparkR = dotR * (0.85f + pulsePhase * 0.35f)
                drawGlowLed(Offset(leftEyeCenter.x - eyeStep * 6.8f, leftEyeCenter.y - eyeStep * 3.5f), sparkR, bottomColor)
                drawGlowLed(Offset(rightEyeCenter.x + eyeStep * 6.8f, rightEyeCenter.y - eyeStep * 3.5f), sparkR, bottomColor)
            }

            OrbMood.SURPRISED -> {
                val ringEye = listOf(
                    "001111100",
                    "011111110",
                    "111000111",
                    "111000111",
                    "111000111",
                    "011111110",
                    "001111100"
                )
                drawLiveLedEyePattern(
                    center = leftEyeCenter,
                    step = eyeStep,
                    dotR = dotR,
                    rows = ringEye,
                    mirrorCols = false,
                    topColor = topColor,
                    midColor = midColor,
                    bottomColor = bottomColor,
                    gazeX = smoothGazeX,
                    gazeY = smoothGazeY,
                    blinkProgress = effectiveBlink,
                    scaleX = leftEyeScaleX,
                    scaleY = eyeSquashY
                )
                drawLiveLedEyePattern(
                    center = rightEyeCenter,
                    step = eyeStep,
                    dotR = dotR,
                    rows = ringEye,
                    mirrorCols = true,
                    topColor = topColor,
                    midColor = midColor,
                    bottomColor = bottomColor,
                    gazeX = smoothGazeX,
                    gazeY = smoothGazeY,
                    blinkProgress = effectiveBlink,
                    scaleX = rightEyeScaleX,
                    scaleY = eyeSquashY
                )
            }

            OrbMood.CONFUSED -> {
                val wideCuriosity = listOf(
                    "001111100",
                    "011111110",
                    "111111111",
                    "111111111",
                    "011111110",
                    "001111100"
                )
                val squintCuriosity = listOf(
                    "111111111",
                    "111111111",
                    "011111110"
                )
                drawLiveLedEyePattern(
                    center = leftEyeCenter,
                    step = eyeStep,
                    dotR = dotR,
                    rows = wideCuriosity,
                    mirrorCols = false,
                    topColor = topColor,
                    midColor = midColor,
                    bottomColor = bottomColor,
                    gazeX = smoothGazeX,
                    gazeY = smoothGazeY,
                    blinkProgress = effectiveBlink,
                    scaleX = leftEyeScaleX,
                    scaleY = eyeSquashY
                )
                drawLiveLedEyePattern(
                    center = rightEyeCenter,
                    step = eyeStep,
                    dotR = dotR,
                    rows = squintCuriosity,
                    mirrorCols = true,
                    topColor = topColor,
                    midColor = midColor,
                    bottomColor = bottomColor,
                    gazeX = smoothGazeX,
                    gazeY = smoothGazeY,
                    blinkProgress = effectiveBlink,
                    scaleX = rightEyeScaleX,
                    scaleY = eyeSquashY
                )
            }

            OrbMood.SAD, OrbMood.WORRIED -> {
                val sadEye = listOf(
                    "000000011100",
                    "000011111110",
                    "001111111110",
                    "111111111000",
                    "111111100000",
                    "011110000000"
                )
                drawLiveLedEyePattern(
                    center = leftEyeCenter,
                    step = eyeStep,
                    dotR = dotR,
                    rows = sadEye,
                    mirrorCols = false,
                    topColor = topColor,
                    midColor = midColor,
                    bottomColor = bottomColor,
                    gazeX = smoothGazeX,
                    gazeY = smoothGazeY,
                    blinkProgress = effectiveBlink,
                    scaleX = leftEyeScaleX,
                    scaleY = eyeSquashY
                )
                drawLiveLedEyePattern(
                    center = rightEyeCenter,
                    step = eyeStep,
                    dotR = dotR,
                    rows = sadEye,
                    mirrorCols = true,
                    topColor = topColor,
                    midColor = midColor,
                    bottomColor = bottomColor,
                    gazeX = smoothGazeX,
                    gazeY = smoothGazeY,
                    blinkProgress = effectiveBlink,
                    scaleX = rightEyeScaleX,
                    scaleY = eyeSquashY
                )
            }

            OrbMood.SLEEPY -> {
                val sleepyLid = listOf(
                    "10000000001",
                    "11111111111",
                    "01111111110"
                )
                drawLiveLedEyePattern(
                    center = leftEyeCenter,
                    step = eyeStep,
                    dotR = dotR * 0.92f,
                    rows = sleepyLid,
                    mirrorCols = false,
                    topColor = topColor.copy(alpha = 0.72f),
                    midColor = midColor.copy(alpha = 0.72f),
                    bottomColor = bottomColor.copy(alpha = 0.72f),
                    gazeX = smoothGazeX,
                    gazeY = smoothGazeY,
                    blinkProgress = 0.15f,
                    scaleX = leftEyeScaleX,
                    scaleY = eyeSquashY
                )
                drawLiveLedEyePattern(
                    center = rightEyeCenter,
                    step = eyeStep,
                    dotR = dotR * 0.92f,
                    rows = sleepyLid,
                    mirrorCols = true,
                    topColor = topColor.copy(alpha = 0.72f),
                    midColor = midColor.copy(alpha = 0.72f),
                    bottomColor = bottomColor.copy(alpha = 0.72f),
                    gazeX = smoothGazeX,
                    gazeY = smoothGazeY,
                    blinkProgress = 0.15f,
                    scaleX = rightEyeScaleX,
                    scaleY = eyeSquashY
                )
            }

            OrbMood.ERROR -> {
                val xEye = listOf(
                    "110000011",
                    "011000110",
                    "001101100",
                    "000111000",
                    "001101100",
                    "011000110",
                    "110000011"
                )
                drawLiveLedEyePattern(
                    center = leftEyeCenter,
                    step = eyeStep,
                    dotR = dotR,
                    rows = xEye,
                    mirrorCols = false,
                    topColor = topColor,
                    midColor = midColor,
                    bottomColor = bottomColor,
                    gazeX = smoothGazeX,
                    gazeY = smoothGazeY,
                    blinkProgress = effectiveBlink,
                    scaleX = leftEyeScaleX,
                    scaleY = eyeSquashY
                )
                drawLiveLedEyePattern(
                    center = rightEyeCenter,
                    step = eyeStep,
                    dotR = dotR,
                    rows = xEye,
                    mirrorCols = true,
                    topColor = topColor,
                    midColor = midColor,
                    bottomColor = bottomColor,
                    gazeX = smoothGazeX,
                    gazeY = smoothGazeY,
                    blinkProgress = effectiveBlink,
                    scaleX = rightEyeScaleX,
                    scaleY = eyeSquashY
                )
            }

            OrbMood.SHY -> {
                val cuteEye = listOf(
                    "001111100",
                    "011111110",
                    "111111111",
                    "111111111",
                    "011111110",
                    "001111100"
                )
                drawLiveLedEyePattern(
                    center = leftEyeCenter,
                    step = eyeStep,
                    dotR = dotR,
                    rows = cuteEye,
                    mirrorCols = false,
                    topColor = topColor,
                    midColor = midColor,
                    bottomColor = bottomColor,
                    gazeX = smoothGazeX,
                    gazeY = smoothGazeY,
                    blinkProgress = effectiveBlink,
                    scaleX = leftEyeScaleX,
                    scaleY = eyeSquashY
                )
                drawLiveLedEyePattern(
                    center = rightEyeCenter,
                    step = eyeStep,
                    dotR = dotR,
                    rows = cuteEye,
                    mirrorCols = true,
                    topColor = topColor,
                    midColor = midColor,
                    bottomColor = bottomColor,
                    gazeX = smoothGazeX,
                    gazeY = smoothGazeY,
                    blinkProgress = effectiveBlink,
                    scaleX = rightEyeScaleX,
                    scaleY = eyeSquashY
                )
                // Rosy LED cheek blush
                val blushColor = Color(0xFFFB7185)
                val blushGrid = listOf("10101", "01010")
                drawSimpleLedPattern(
                    center = Offset(leftEyeCenter.x - eyeStep * 2.5f, leftEyeCenter.y + eyeStep * 5.2f),
                    step = eyeStep * 0.72f,
                    dotR = dotR * 0.72f,
                    color = blushColor,
                    rows = blushGrid
                )
                drawSimpleLedPattern(
                    center = Offset(rightEyeCenter.x + eyeStep * 2.5f, rightEyeCenter.y + eyeStep * 5.2f),
                    step = eyeStep * 0.72f,
                    dotR = dotR * 0.72f,
                    color = blushColor,
                    rows = blushGrid
                )
            }

            else -> {
                // Signature preview.webp slanted Violet-to-Cyan LED dot-matrix eyes!
                val eyeGrid = if (isListening || mood == OrbMood.LISTENING) {
                    ATTENTIVE_WIDE_EYE_GRID
                } else {
                    SIGNATURE_BAT_EYE_GRID
                }
                val listeningBoost = if (isListening) 1f + smoothSpeechLevel * 0.08f else 1f
                drawLiveLedEyePattern(
                    center = leftEyeCenter,
                    step = eyeStep * listeningBoost,
                    dotR = dotR * listeningBoost,
                    rows = eyeGrid,
                    mirrorCols = false,
                    topColor = topColor,
                    midColor = midColor,
                    bottomColor = bottomColor,
                    gazeX = smoothGazeX,
                    gazeY = smoothGazeY,
                    blinkProgress = effectiveBlink,
                    scaleX = leftEyeScaleX,
                    scaleY = eyeSquashY
                )
                drawLiveLedEyePattern(
                    center = rightEyeCenter,
                    step = eyeStep * listeningBoost,
                    dotR = dotR * listeningBoost,
                    rows = eyeGrid,
                    mirrorCols = true,
                    topColor = topColor,
                    midColor = midColor,
                    bottomColor = bottomColor,
                    gazeX = smoothGazeX,
                    gazeY = smoothGazeY,
                    blinkProgress = effectiveBlink,
                    scaleX = rightEyeScaleX,
                    scaleY = eyeSquashY
                )
            }
        }

        // 4. Draw Animated Mouth (Speaking / Listening EQ / Fang Smile / Mood)
        val mouthStep = (eyeStep * 0.86f).coerceAtLeast(1.4f)
        val mouthDotR = (mouthStep * 0.35f).coerceAtLeast(0.75f)

        when {
            activeSpeaking -> {
                // Multi-frame speaking animation driven by smoothSpeechLevel + speechCycle
                val frameIndex = when {
                    smoothSpeechLevel > 0.72f -> 3
                    smoothSpeechLevel > 0.48f -> 2
                    smoothSpeechLevel > 0.24f -> 1
                    else -> 0
                }
                val mouthPattern = SPEECH_MOUTH_FRAMES[frameIndex]
                val dynamicColor = lerp(mouthColor, bottomColor, (smoothSpeechLevel * 0.45f).coerceIn(0f, 1f))
                drawSimpleLedPattern(
                    center = mouthCenter,
                    step = mouthStep,
                    dotR = mouthDotR * (0.95f + smoothSpeechLevel * 0.16f),
                    color = dynamicColor,
                    rows = mouthPattern
                )
            }

            isListening || mood == OrbMood.LISTENING -> {
                // Voice-reactive listening equalizer bars inside fang mouth width
                val barCount = 9
                val half = barCount / 2
                for (i in -half..half) {
                    val envelope = 1f - (abs(i).toFloat() / (half + 1f)) * 0.55f
                    val osc = (sin(speechCycle * 2.3f + i * 0.85f) + 1f) * 0.5f
                    val levels = (1 + ((smoothSpeechLevel * 2.8f + osc * 0.8f) * envelope).roundToInt())
                        .coerceIn(1, 4)
                    val colColor = lerp(mouthColor, bottomColor, envelope * 0.65f)
                    for (r in 0 until levels) {
                        val dy = (r - (levels - 1) / 2f) * mouthStep * 0.92f
                        drawGlowLed(
                            center = Offset(mouthCenter.x + i * mouthStep, mouthCenter.y + dy),
                            radius = mouthDotR * 0.95f,
                            color = colColor
                        )
                    }
                }
            }

            mood == OrbMood.THINKING || mood == OrbMood.EXECUTING -> {
                // Scanning LED indicator across mouth line
                val scanNorm = (sin(breathePhase * 2.6f) + 1f) * 0.5f
                val activeCol = (scanNorm * 8f).roundToInt().coerceIn(0, 8)
                for (c in 0..8) {
                    val dist = abs(c - activeCol)
                    val colAlpha = when (dist) {
                        0 -> 1f
                        1 -> 0.55f
                        else -> 0.22f
                    }
                    val cColor = if (dist == 0) bottomColor else mouthColor.copy(alpha = colAlpha)
                    val rMul = if (dist == 0) 1.2f else 0.9f
                    drawGlowLed(
                        center = Offset(mouthCenter.x + (c - 4) * mouthStep, mouthCenter.y),
                        radius = mouthDotR * rMul,
                        color = cColor
                    )
                }
            }

            mood == OrbMood.SAD || mood == OrbMood.WORRIED || mood == OrbMood.ERROR -> {
                val frown = listOf(
                    "00011111000",
                    "01100000110",
                    "10000000001"
                )
                drawSimpleLedPattern(mouthCenter, mouthStep, mouthDotR, mouthColor, frown)
            }

            mood == OrbMood.SURPRISED -> {
                val oMouth = listOf(
                    "01110",
                    "11011",
                    "11011",
                    "01110"
                )
                drawSimpleLedPattern(mouthCenter, mouthStep, mouthDotR, mouthColor, oMouth)
            }

            mood == OrbMood.HAPPY || mood == OrbMood.PROUD || mood == OrbMood.EXCITED || mood == OrbMood.SUCCESS -> {
                val happyFangs = listOf(
                    "10000000001",
                    "11111111111",
                    "01110001110",
                    "00100000100"
                )
                drawSimpleLedPattern(mouthCenter, mouthStep, mouthDotR, mouthColor, happyFangs)
            }

            else -> {
                // Signature preview.webp cute LED fang mouth
                drawSimpleLedPattern(mouthCenter, mouthStep, mouthDotR, mouthColor, SIGNATURE_FANG_MOUTH)
            }
        }
    }
}

private fun DrawScope.drawLiveLedEyePattern(
    center: Offset,
    step: Float,
    dotR: Float,
    rows: List<String>,
    mirrorCols: Boolean,
    topColor: Color,
    midColor: Color,
    bottomColor: Color,
    gazeX: Float,
    gazeY: Float,
    blinkProgress: Float,
    scaleX: Float,
    scaleY: Float
) {
    val rowCount = rows.size
    val colCount = rows.maxOfOrNull { it.length } ?: return
    if (rowCount == 0 || colCount == 0) return

    // Normalize step & dot radius so narrower mood grids stay consistent with the 16-col HD eye size
    val colScale = (16f / colCount.toFloat()).coerceIn(1f, 1.45f)
    val effectiveStep = step * colScale
    val effectiveDotR = dotR * colScale

    val lidCompression = (1f - blinkProgress * 0.90f).coerceIn(0.10f, 1f)
    val effectiveScaleY = scaleY * lidCompression

    // Gaze focus center inside the grid so directional look shifts the bright core/iris glow
    val focusCol = (colCount - 1) / 2f + gazeX * (colCount * 0.28f)
    val focusRow = (rowCount - 1) / 2f + gazeY * (rowCount * 0.30f)

    // For slanted eye, blinking closes along a slight slant matching the eye's angle
    val slantFactor = if (mirrorCols) -0.18f else 0.18f

    for (r in 0 until rowCount) {
        val rowNorm = if (rowCount > 1) r.toFloat() / (rowCount - 1) else 0.5f
        val baseRowColor = if (rowNorm < 0.45f) {
            lerp(topColor, midColor, (rowNorm / 0.45f).coerceIn(0f, 1f))
        } else {
            lerp(midColor, bottomColor, ((rowNorm - 0.45f) / 0.55f).coerceIn(0f, 1f))
        }

        val line = rows[r]
        for (c in 0 until colCount) {
            val sourceCol = if (mirrorCols) colCount - 1 - c else c
            val ch = if (sourceCol in line.indices) line[sourceCol] else '0'
            if (ch == '1') {
                val relC = c - (colCount - 1) / 2f
                val relR = r - (rowCount - 1) / 2f

                // Slanted eyelid midline when blinking
                val blinkMidY = relC * slantFactor * blinkProgress
                val dx = relC * effectiveStep * scaleX
                val dy = (relR * effectiveScaleY + blinkMidY) * effectiveStep

                // Highlight dots closer to gaze focus for vivid directional pupil feel
                val distToFocus = hypot(c - focusCol, r - focusRow)
                val focusBoost = (1f - (distToFocus / (colCount * 0.42f))).coerceIn(0f, 1f)
                val finalColor = lerp(baseRowColor, Color.White, focusBoost * 0.30f)
                val finalRadius = effectiveDotR * (1f + focusBoost * 0.14f) * (1f - blinkProgress * 0.15f)

                drawGlowLed(
                    center = Offset(center.x + dx, center.y + dy),
                    radius = finalRadius.coerceAtLeast(0.7f),
                    color = finalColor
                )
            }
        }
    }
}

private fun DrawScope.drawSimpleLedPattern(
    center: Offset,
    step: Float,
    dotR: Float,
    color: Color,
    rows: List<String>
) {
    val rowCount = rows.size
    val colCount = rows.maxOfOrNull { it.length } ?: 0
    if (rowCount == 0 || colCount == 0) return
    val colScale = (15f / colCount.toFloat()).coerceIn(1f, 1.45f)
    val effectiveStep = step * colScale
    val effectiveDotR = dotR * colScale
    for (r in 0 until rowCount) {
        val line = rows[r]
        for (c in line.indices) {
            if (line[c] == '1') {
                val dx = (c - (colCount - 1) / 2f) * effectiveStep
                val dy = (r - (rowCount - 1) / 2f) * effectiveStep
                drawGlowLed(
                    center = Offset(center.x + dx, center.y + dy),
                    radius = effectiveDotR,
                    color = color
                )
            }
        }
    }
}

private fun DrawScope.drawGlowLed(
    center: Offset,
    radius: Float,
    color: Color
) {
    // Tight outer OLED bloom so micro-LED dots remain razor-sharp and HD
    drawCircle(
        color = color.copy(alpha = 0.11f),
        radius = radius * 1.72f,
        center = center
    )
    // Crisp inner neon halo
    drawCircle(
        color = color.copy(alpha = 0.28f),
        radius = radius * 1.24f,
        center = center
    )
    // Sharp glowing LED dot
    drawCircle(
        color = color,
        radius = radius,
        center = center
    )
    // Pinpoint specular diode core
    drawCircle(
        color = Color.White.copy(alpha = 0.50f),
        radius = (radius * 0.34f).coerceAtLeast(0.35f),
        center = Offset(center.x - radius * 0.14f, center.y - radius * 0.14f)
    )
}
