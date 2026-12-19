package com.example.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.core.OrbCharacter
import com.example.core.OrbMood

/**
 * Compact OLED Mini Visor avatar rendering animated LED cyber eyes & mouth
 * inside a sleek floating visor capsule.
 */
@Composable
fun MiniVisorAvatar(
    character: OrbCharacter,
    mood: OrbMood,
    isListening: Boolean,
    isSpeaking: Boolean,
    voiceRms: Float,
    modifier: Modifier = Modifier,
    width: Dp = 112.dp,
    height: Dp = 62.dp,
    paletteMode: LiveEyePaletteMode = LiveEyePaletteMode.SIGNATURE_VISOR,
    isLiveActive: Boolean = false,
    isRecording: Boolean = false,
    autoGazeEnabled: Boolean = true
) {
    val isActive = isListening || isSpeaking || isLiveActive || isRecording ||
        mood == OrbMood.THINKING || mood == OrbMood.EXECUTING

    val pulseAlpha = if (isActive) {
        val transition = rememberInfiniteTransition(label = "mini_visor_glow")
        transition.animateFloat(
            initialValue = 0.55f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = if (isSpeaking) 480 else 950),
                repeatMode = RepeatMode.Reverse
            ),
            label = "mini_visor_pulse_alpha"
        ).value
    } else {
        0.65f
    }

    val accentColor = when {
        mood == OrbMood.ERROR -> Color(0xFFF43F5E)
        mood == OrbMood.ALERT -> Color(0xFFF59E0B)
        isRecording -> Color(0xFF34D399)
        mood == OrbMood.SLEEPY -> Color(0xFF818CF8)
        isLiveActive -> Color(0xFF00E5FF)
        paletteMode == LiveEyePaletteMode.SIGNATURE_VISOR -> Color(0xFF38BDF8)
        else -> character.primaryColor
    }

    val secondaryBorderColor = when {
        mood == OrbMood.ERROR -> Color(0xFFFB7185)
        isRecording -> Color(0xFF10B981)
        isLiveActive -> Color(0xFFA855F7)
        else -> character.secondaryColor
    }

    val cornerRadius = height * 0.42f
    val visorShape = RoundedCornerShape(cornerRadius)
    val statusDotColor = when {
        mood == OrbMood.ERROR -> Color(0xFFF43F5E)
        isRecording -> Color(0xFFF43F5E)
        isSpeaking -> Color(0xFF00E5FF)
        isListening -> Color(0xFF34D399)
        mood == OrbMood.THINKING || mood == OrbMood.EXECUTING -> Color(0xFFFBBF24)
        isLiveActive -> Color(0xFF22D3EE)
        mood == OrbMood.SLEEPY -> Color(0xFF818CF8)
        else -> accentColor.copy(alpha = 0.72f)
    }

    Box(
        modifier = modifier
            .size(width = width, height = height)
            .shadow(
                elevation = if (isActive) 12.dp else 6.dp,
                shape = visorShape,
                ambientColor = accentColor.copy(alpha = 0.45f),
                spotColor = accentColor.copy(alpha = 0.65f)
            )
            .clip(visorShape)
            .background(Color.Black)
            .border(
                width = if (isActive) 1.8.dp else 1.25.dp,
                brush = Brush.linearGradient(
                    colors = listOf(
                        secondaryBorderColor.copy(alpha = (0.55f + 0.4f * pulseAlpha).coerceAtMost(1f)),
                        accentColor.copy(alpha = (0.65f + 0.35f * pulseAlpha).coerceAtMost(1f))
                    )
                ),
                shape = visorShape
            )
    ) {
        // Pure OLED LED cyber eyes & mouth lip-sync
        LiveCyberEyesCanvas(
            character = character,
            mood = mood,
            paletteMode = paletteMode,
            isListening = isListening,
            isSpeaking = isSpeaking,
            voiceRms = voiceRms,
            manualGazeTarget = null,
            autoGazeEnabled = autoGazeEnabled,
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 4.dp, vertical = 2.dp)
        )

        // Subtle visor glass reflection, side notch accents & inner rim
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            if (w <= 4f || h <= 4f) return@Canvas

            val cr = h * 0.40f
            // Top curved glass sheen
            drawRoundRect(
                brush = Brush.verticalGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.14f),
                        Color.White.copy(alpha = 0.03f),
                        Color.Transparent
                    ),
                    startY = 0f,
                    endY = h * 0.42f
                ),
                topLeft = Offset(2f, 1.5f),
                size = Size(w - 4f, h * 0.42f),
                cornerRadius = CornerRadius(cr, cr)
            )

            // Crisp inner cyber frame highlight
            drawRoundRect(
                color = accentColor.copy(alpha = 0.16f * pulseAlpha),
                topLeft = Offset(3f, 3f),
                size = Size(w - 6f, h - 6f),
                cornerRadius = CornerRadius((cr - 2f).coerceAtLeast(4f), (cr - 2f).coerceAtLeast(4f)),
                style = Stroke(width = 1.dp.toPx())
            )

            // Tiny side visor sensor bars
            val barH = h * 0.24f
            val barTop = (h - barH) * 0.5f
            val barAlpha = 0.42f + 0.45f * pulseAlpha
            drawLine(
                color = accentColor.copy(alpha = barAlpha),
                start = Offset(4.dp.toPx(), barTop),
                end = Offset(4.dp.toPx(), barTop + barH),
                strokeWidth = 1.6.dp.toPx()
            )
            drawLine(
                color = accentColor.copy(alpha = barAlpha),
                start = Offset(w - 4.dp.toPx(), barTop),
                end = Offset(w - 4.dp.toPx(), barTop + barH),
                strokeWidth = 1.6.dp.toPx()
            )
        }

        // Tiny status beacon inside top-right visor glass
        if (isActive || isLiveActive || mood == OrbMood.SLEEPY) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 6.dp, end = 9.dp)
                    .size(if (height >= 54.dp) 6.5.dp else 5.dp)
                    .background(statusDotColor.copy(alpha = pulseAlpha), CircleShape)
            )
        }
    }
}
