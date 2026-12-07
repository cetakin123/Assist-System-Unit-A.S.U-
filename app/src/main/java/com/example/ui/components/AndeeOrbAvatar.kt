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
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.OrbCharacter
import com.example.core.OrbMood
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Signature expressive robotic-bat LED-visor companion for Andee,
 * adapting the robotic bat helmet drawable across 6 character color themes
 * and 19 animated LED dot-matrix expressions.
 */
@Composable
fun AndeeOrbAvatar(
    character: OrbCharacter,
    mood: OrbMood,
    isListening: Boolean,
    isSpeaking: Boolean,
    voiceRms: Float,
    modifier: Modifier = Modifier,
    size: Dp = 148.dp,
    lowPowerIdle: Boolean = false,
    onClick: (() -> Unit)? = null
) {
    val isLowPowerStatic = lowPowerIdle &&
        (mood == OrbMood.IDLE || mood == OrbMood.SLEEPY) &&
        !isListening &&
        !isSpeaking

    val breathePhase: Float
    val orbitAngle: Float
    val speechWave: Float

    if (isLowPowerStatic) {
        breathePhase = 0f
        orbitAngle = 0f
        speechWave = 0f
    } else {
        val infiniteTransition = rememberInfiniteTransition(label = "orb_motion")

        val animBreathe by infiniteTransition.animateFloat(
            initialValue = 0f,
            targetValue = (2f * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 3200, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "breathe"
        )

        val animOrbit by infiniteTransition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2400, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "orbit"
        )

        val animSpeech by infiniteTransition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 400, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "speech_wave"
        )

        breathePhase = animBreathe
        orbitAngle = animOrbit
        speechWave = animSpeech
    }

    var autoBlink by remember { mutableStateOf(false) }
    LaunchedEffect(mood, isLowPowerStatic) {
        if (!isLowPowerStatic && (mood == OrbMood.IDLE || mood == OrbMood.LISTENING || mood == OrbMood.SPEAKING)) {
            while (true) {
                delay(3400L)
                autoBlink = true
                delay(140L)
                autoBlink = false
            }
        } else {
            autoBlink = false
        }
    }

    val smoothRms: Float
    if (isLowPowerStatic) {
        smoothRms = 0f
    } else {
        val animatedRms by animateFloatAsState(
            targetValue = if (isListening) voiceRms else if (isSpeaking) 0.4f + speechWave * 0.45f else 0f,
            animationSpec = spring(dampingRatio = 0.65f, stiffness = 320f),
            label = "rms_smooth"
        )
        smoothRms = animatedRms
    }

    val effectiveMood = if (autoBlink && mood != OrbMood.BLINK) OrbMood.BLINK else mood

    val accentColor = when (effectiveMood) {
        OrbMood.ERROR -> Color(0xFFFB7185)
        OrbMood.ALERT, OrbMood.WORRIED -> Color(0xFFFBBF24)
        OrbMood.SUCCESS -> Color(0xFF34D399)
        else -> character.glowColor
    }

    val primaryLedColor = when (effectiveMood) {
        OrbMood.ERROR -> Color(0xFFFB7185)
        OrbMood.SUCCESS -> Color(0xFF34D399)
        OrbMood.ALERT -> Color(0xFFFBBF24)
        else -> character.primaryColor
    }

    val secondaryLedColor = when (effectiveMood) {
        OrbMood.ERROR -> Color(0xFFF43F5E)
        OrbMood.SUCCESS -> Color(0xFF10B981)
        OrbMood.ALERT -> Color(0xFFF59E0B)
        else -> character.glowColor
    }

    val helmetFilter = remember(character) {
        when (character) {
            OrbCharacter.CLASSIC_CYAN -> ColorFilter.colorMatrix(
                ColorMatrix().apply { setToSaturation(0.95f) }
            )
            OrbCharacter.FROST_CORE -> ColorFilter.colorMatrix(
                ColorMatrix().apply { setToSaturation(0.35f) }
            )
            else -> null
        }
    }

    val interactiveModifier = if (onClick != null) {
        Modifier.clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            role = Role.Button,
            onClick = onClick
        )
    } else {
        Modifier
    }

    val density = LocalDensity.current
    val sizePx = with(density) { size.toPx() }
    val floatOffsetPx = sin(breathePhase) * (sizePx * 0.022f)
    val headScale = 0.88f * (1f + smoothRms * 0.05f)
    val headDp = size * headScale

    Box(
        modifier = modifier
            .size(size)
            .semantics {
                contentDescription = "A.S.U ${character.displayName}, ekspresi ${mood.label}"
            }
            .then(interactiveModifier),
        contentAlignment = Alignment.Center
    ) {
        // 1. Background aura, voice waveform rings, and orbiting thinking particles
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = this.size.width
            val h = this.size.height
            if (w <= 1f || h <= 1f) return@Canvas
            val minDim = minOf(w, h)
            val center = Offset(w / 2f, h / 2f + floatOffsetPx)
            val auraBase = (minDim * 0.38f).coerceAtLeast(1f)

            val auraRadius = (auraBase * (1.28f + smoothRms * 0.35f + sin(breathePhase) * 0.04f)).coerceAtLeast(1f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        accentColor.copy(alpha = 0.44f + smoothRms * 0.28f),
                        character.secondaryColor.copy(alpha = 0.16f),
                        Color.Transparent
                    ),
                    center = center,
                    radius = auraRadius
                ),
                radius = auraRadius,
                center = center
            )

            if (isListening || isSpeaking || effectiveMood == OrbMood.EXECUTING) {
                val ringRadius = (auraBase * (1.14f + smoothRms * 0.22f)).coerceAtLeast(1f)
                drawCircle(
                    color = accentColor.copy(alpha = 0.55f),
                    radius = ringRadius,
                    center = center,
                    style = Stroke(width = (minDim * 0.016f).coerceAtLeast(1f))
                )
            }

            if (effectiveMood == OrbMood.THINKING || effectiveMood == OrbMood.EXECUTING) {
                val orbitR = auraBase * 1.24f
                for (i in 0 until 3) {
                    val deg = (orbitAngle + i * 120f) * (PI / 180.0)
                    val dotCenter = Offset(
                        x = center.x + (cos(deg) * orbitR).toFloat(),
                        y = center.y + (sin(deg) * orbitR).toFloat()
                    )
                    drawCircle(
                        color = primaryLedColor.copy(alpha = 0.92f - i * 0.2f),
                        radius = (minDim * 0.025f).coerceAtLeast(0.5f),
                        center = dotCenter
                    )
                }
            }
        }

        // 2. Robotic Bat Helmet Base + Animated LED Dot-Matrix Visor Face
        Box(
            modifier = Modifier
                .size(headDp)
                .offset { IntOffset(0, floatOffsetPx.roundToInt()) },
            contentAlignment = Alignment.Center
        ) {
            Image(
                painter = painterResource(id = R.drawable.andee_bat_visor_base),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                colorFilter = helmetFilter,
                modifier = Modifier.fillMaxSize()
            )

            Canvas(modifier = Modifier.fillMaxSize()) {
                drawBatVisorLedFace(
                    mood = effectiveMood,
                    primaryLed = primaryLedColor,
                    secondaryLed = secondaryLedColor,
                    eyeHighlight = character.eyeColor,
                    breathePhase = breathePhase,
                    speechLevel = if (isSpeaking) speechWave else smoothRms
                )
            }
        }
    }
}

private fun DrawScope.drawBatVisorLedFace(
    mood: OrbMood,
    primaryLed: Color,
    secondaryLed: Color,
    eyeHighlight: Color,
    breathePhase: Float,
    speechLevel: Float
) {
    val w = size.width
    val h = size.height
    if (w <= 1f || h <= 1f) return

    // Exact normalized visor coordinates matching andee_bat_visor_base.png (512x512)
    val leftEyeCenter = Offset(w * 0.335f, h * 0.625f)
    val rightEyeCenter = Offset(w * 0.665f, h * 0.625f)
    val mouthCenter = Offset(w * 0.50f, h * 0.752f)
    val step = w * 0.0205f
    val dotR = (step * 0.39f).coerceAtLeast(0.5f)

    // Subtle visor ambient glow matching current persona/mood
    drawOval(
        brush = Brush.radialGradient(
            colors = listOf(primaryLed.copy(alpha = 0.14f), Color.Transparent),
            center = Offset(w * 0.50f, h * 0.67f),
            radius = (w * 0.32f).coerceAtLeast(1f)
        ),
        topLeft = Offset(w * 0.20f, h * 0.50f),
        size = androidx.compose.ui.geometry.Size(w * 0.60f, h * 0.30f)
    )

    when (mood) {
        OrbMood.IDLE -> {
            drawBatSlantedLedEye(leftEyeCenter, step, dotR, isLeft = true, topColor = secondaryLed, bottomColor = primaryLed)
            drawBatSlantedLedEye(rightEyeCenter, step, dotR, isLeft = false, topColor = secondaryLed, bottomColor = primaryLed)
            drawBatFangLedMouth(mouthCenter, step, dotR, secondaryLed)
        }

        OrbMood.BLINK -> {
            drawLedPattern(leftEyeCenter, step, dotR, primaryLed, listOf("1111111"))
            drawLedPattern(rightEyeCenter, step, dotR, primaryLed, listOf("1111111"))
            drawLedPattern(mouthCenter, step, dotR, secondaryLed, listOf("0111110"))
        }

        OrbMood.HAPPY, OrbMood.PROUD -> {
            val happyEye = listOf(
                "0011100",
                "0110110",
                "1100011"
            )
            drawLedPattern(leftEyeCenter, step, dotR, primaryLed, happyEye)
            drawLedPattern(rightEyeCenter, step, dotR, primaryLed, happyEye)
            drawBatFangSmileMouth(mouthCenter, step, dotR, secondaryLed)
        }

        OrbMood.EXCITED, OrbMood.SUCCESS -> {
            val arcEye = listOf(
                "0011100",
                "0111110",
                "1100011"
            )
            drawLedPattern(leftEyeCenter, step, dotR, primaryLed, arcEye)
            drawLedPattern(rightEyeCenter, step, dotR, primaryLed, arcEye)
            val openGrin = listOf(
                "1111111",
                "0111110",
                "0011100"
            )
            drawLedPattern(mouthCenter, step, dotR, secondaryLed, openGrin)
            drawGlowLedDot(Offset(w * 0.22f, h * 0.55f), dotR * 1.15f, eyeHighlight)
            drawGlowLedDot(Offset(w * 0.78f, h * 0.55f), dotR * 1.15f, eyeHighlight)
        }

        OrbMood.SHY -> {
            val shift = step * 0.8f
            val cuteEye = listOf(
                "01110",
                "11111",
                "11111",
                "01110"
            )
            drawLedPattern(leftEyeCenter.copy(x = leftEyeCenter.x + shift), step, dotR, primaryLed, cuteEye)
            drawLedPattern(rightEyeCenter.copy(x = rightEyeCenter.x + shift), step, dotR, primaryLed, cuteEye)
            // Rosy LED cheek blush
            val blushColor = Color(0xFFFB7185)
            drawLedPattern(Offset(w * 0.27f, h * 0.72f), step * 0.85f, dotR * 0.85f, blushColor, listOf("1010", "0101"))
            drawLedPattern(Offset(w * 0.73f, h * 0.72f), step * 0.85f, dotR * 0.85f, blushColor, listOf("1010", "0101"))
            drawBatFangLedMouth(mouthCenter, step, dotR, secondaryLed)
        }

        OrbMood.THINKING -> {
            val glance = sin(breathePhase * 1.5f) * step * 1.6f
            val roundEye = listOf(
                "01110",
                "11111",
                "11111",
                "01110"
            )
            val squintEye = listOf(
                "01110",
                "11111",
                "01110"
            )
            drawLedPattern(leftEyeCenter.copy(x = leftEyeCenter.x + glance), step, dotR, primaryLed, roundEye)
            drawLedPattern(rightEyeCenter.copy(x = rightEyeCenter.x + glance), step, dotR, primaryLed, squintEye)
            drawLedPattern(mouthCenter, step, dotR, secondaryLed, listOf("1001001"))
        }

        OrbMood.FOCUSED, OrbMood.EXECUTING -> {
            val pulse = if (mood == OrbMood.EXECUTING) ((sin(breathePhase * 3f) + 1f) * 0.5f) else 0.5f
            val visorBar = listOf(
                "1111111",
                "1111111"
            )
            drawLedPattern(leftEyeCenter, step, dotR, primaryLed, visorBar)
            drawLedPattern(rightEyeCenter, step, dotR, primaryLed, visorBar)
            val scanX = w * (0.40f + pulse * 0.20f)
            drawGlowLedDot(Offset(scanX, mouthCenter.y), dotR * 1.3f, eyeHighlight)
            drawLedPattern(mouthCenter, step, dotR, secondaryLed.copy(alpha = 0.7f), listOf("1010101"))
        }

        OrbMood.LISTENING -> {
            val wideEye = listOf(
                "0011100",
                "0111110",
                "1111111",
                "1111111",
                "0111110",
                "0011100"
            )
            drawLedPattern(leftEyeCenter, step, dotR, primaryLed, wideEye)
            drawLedPattern(rightEyeCenter, step, dotR, primaryLed, wideEye)
            // Voice-reactive EQ bars in mouth
            val cols = 7
            for (c in -3..3) {
                val barH = if ((c + 3) % 2 == 0) (1 + (speechLevel * 2.2f).roundToInt()) else 1
                for (r in 0 until barH.coerceAtMost(3)) {
                    drawGlowLedDot(
                        Offset(mouthCenter.x + c * step, mouthCenter.y - (r - 0.5f) * step * 0.85f),
                        dotR * 0.9f,
                        secondaryLed
                    )
                }
            }
        }

        OrbMood.SPEAKING -> {
            drawBatSlantedLedEye(leftEyeCenter, step, dotR, isLeft = true, topColor = secondaryLed, bottomColor = primaryLed)
            drawBatSlantedLedEye(rightEyeCenter, step, dotR, isLeft = false, topColor = secondaryLed, bottomColor = primaryLed)
            val openMouth = if (speechLevel > 0.45f) {
                listOf(
                    "1111111",
                    "1011101",
                    "0111110"
                )
            } else {
                listOf(
                    "1111111",
                    "0100010"
                )
            }
            drawLedPattern(mouthCenter, step, dotR, secondaryLed, openMouth)
        }

        OrbMood.SURPRISED -> {
            val ringEye = listOf(
                "01110",
                "10001",
                "10001",
                "01110"
            )
            drawLedPattern(leftEyeCenter, step, dotR, primaryLed, ringEye)
            drawLedPattern(rightEyeCenter, step, dotR, primaryLed, ringEye)
            drawLedPattern(mouthCenter, step, dotR, secondaryLed, listOf("0110", "1001", "0110"))
        }

        OrbMood.CONFUSED -> {
            val roundEye = listOf("01110", "11111", "11111", "01110")
            val flatEye = listOf("111111", "111111")
            drawLedPattern(leftEyeCenter, step, dotR, primaryLed, roundEye)
            drawLedPattern(rightEyeCenter, step, dotR, primaryLed, flatEye)
            val wavy = listOf(
                "1100011",
                "0011100"
            )
            drawLedPattern(mouthCenter, step, dotR, secondaryLed, wavy)
        }

        OrbMood.SAD, OrbMood.WORRIED -> {
            val sadL = listOf(
                "0000111",
                "0011110",
                "1111000"
            )
            val sadR = listOf(
                "1110000",
                "0111100",
                "0001111"
            )
            drawLedPattern(leftEyeCenter, step, dotR, primaryLed, sadL)
            drawLedPattern(rightEyeCenter, step, dotR, primaryLed, sadR)
            val frown = listOf(
                "0011100",
                "0100010",
                "1000001"
            )
            drawLedPattern(mouthCenter, step, dotR, secondaryLed, frown)
        }

        OrbMood.SLEEPY -> {
            val sleepArc = listOf(
                "1000001",
                "0111110"
            )
            drawLedPattern(leftEyeCenter, step, dotR, primaryLed, sleepArc)
            drawLedPattern(rightEyeCenter, step, dotR, primaryLed, sleepArc)
            drawLedPattern(mouthCenter, step, dotR, secondaryLed, listOf("0110", "0110"))
        }

        OrbMood.ALERT -> {
            drawBatSlantedLedEye(leftEyeCenter, step * 1.05f, dotR, isLeft = true, topColor = primaryLed, bottomColor = eyeHighlight)
            drawBatSlantedLedEye(rightEyeCenter, step * 1.05f, dotR, isLeft = false, topColor = primaryLed, bottomColor = eyeHighlight)
            drawLedPattern(mouthCenter, step, dotR, secondaryLed, listOf("1111111", "1000001"))
        }

        OrbMood.ERROR -> {
            val xEye = listOf(
                "10001",
                "01010",
                "00100",
                "01010",
                "10001"
            )
            drawLedPattern(leftEyeCenter, step, dotR, primaryLed, xEye)
            drawLedPattern(rightEyeCenter, step, dotR, primaryLed, xEye)
            drawLedPattern(mouthCenter, step, dotR, secondaryLed, listOf("0111110", "1000001"))
        }
    }
}

private fun DrawScope.drawBatSlantedLedEye(
    center: Offset,
    step: Float,
    dotR: Float,
    isLeft: Boolean,
    topColor: Color,
    bottomColor: Color
) {
    // Crisp slanted bat eye grid matching the user's attached robotic bat icon
    val pattern = listOf(
        "10000000",
        "11000000",
        "11110000",
        "01111100",
        "00111111",
        "00011110"
    )
    val rows = pattern.size
    val cols = pattern[0].length
    for (r in 0 until rows) {
        val rowColor = if (r < 2) topColor else bottomColor
        for (c in 0 until cols) {
            val ch = if (isLeft) pattern[r][c] else pattern[r][cols - 1 - c]
            if (ch == '1') {
                val dx = (c - (cols - 1) / 2f) * step
                val dy = (r - (rows - 1) / 2f) * step
                drawGlowLedDot(Offset(center.x + dx, center.y + dy), dotR, rowColor)
            }
        }
    }
}

private fun DrawScope.drawBatFangLedMouth(
    center: Offset,
    step: Float,
    dotR: Float,
    color: Color
) {
    val fangPattern = listOf(
        "111111111",
        "011000110",
        "001000100"
    )
    drawLedPattern(center, step * 1.02f, dotR * 0.96f, color, fangPattern)
}

private fun DrawScope.drawBatFangSmileMouth(
    center: Offset,
    step: Float,
    dotR: Float,
    color: Color
) {
    val smilePattern = listOf(
        "100000001",
        "111111111",
        "011000110",
        "001000100"
    )
    drawLedPattern(center, step * 1.02f, dotR * 0.96f, color, smilePattern)
}

private fun DrawScope.drawLedPattern(
    center: Offset,
    step: Float,
    dotR: Float,
    color: Color,
    rows: List<String>
) {
    val rowCount = rows.size
    val colCount = rows.maxOfOrNull { it.length } ?: 0
    for (r in 0 until rowCount) {
        val line = rows[r]
        for (c in line.indices) {
            if (line[c] == '1') {
                val dx = (c - (colCount - 1) / 2f) * step
                val dy = (r - (rowCount - 1) / 2f) * step
                drawGlowLedDot(Offset(center.x + dx, center.y + dy), dotR, color)
            }
        }
    }
}

private fun DrawScope.drawGlowLedDot(center: Offset, radius: Float, color: Color) {
    drawCircle(
        color = color.copy(alpha = 0.32f),
        radius = radius * 1.9f,
        center = center
    )
    drawCircle(
        color = color,
        radius = radius,
        center = center
    )
}
