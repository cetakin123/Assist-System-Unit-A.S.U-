package com.example.ui.components

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.BluetoothAudio
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.example.core.OrbCharacter
import com.example.core.OrbMood
import com.example.core.PostTaskVoicePhase
import com.example.core.ScreenControlOverlayState
import com.example.device.BluetoothMicStatus

/**
 * Non-touchable full-screen glowing perimeter frame shown via TYPE_ACCESSIBILITY_OVERLAY
 * whenever A.S.U is actively controlling the device screen.
 */
class ScreenControlBorderView(context: Context) : View(context) {
    private var pulseFraction = 0.5f
    private var primaryColorInt = android.graphics.Color.CYAN
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 10f
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 22f
    }
    private val rect = RectF()

    private val animator = ValueAnimator.ofFloat(0.25f, 1f).apply {
        duration = 1100L
        repeatMode = ValueAnimator.REVERSE
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            pulseFraction = it.animatedValue as Float
            invalidate()
        }
    }

    fun setAccentColor(color: Color) {
        primaryColorInt = color.toArgb()
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!animator.isStarted) animator.start()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val r = (primaryColorInt shr 16) and 0xFF
        val g = (primaryColorInt shr 8) and 0xFF
        val b = primaryColorInt and 0xFF

        val outerAlpha = (55 + (70 * pulseFraction)).toInt().coerceIn(0, 255)
        val innerAlpha = (140 + (100 * pulseFraction)).toInt().coerceIn(0, 255)

        glowPaint.color = android.graphics.Color.argb(outerAlpha, r, g, b)
        strokePaint.color = android.graphics.Color.argb(innerAlpha, r, g, b)

        rect.set(11f, 11f, w - 11f, h - 11f)
        canvas.drawRoundRect(rect, 44f, 44f, glowPaint)
        rect.set(5f, 5f, w - 5f, h - 5f)
        canvas.drawRoundRect(rect, 44f, 44f, strokePaint)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ScreenControlOverlayCard(
    overlayState: ScreenControlOverlayState,
    character: OrbCharacter,
    mood: OrbMood,
    isListening: Boolean,
    isSpeaking: Boolean,
    voiceRms: Float,
    partialTranscript: String = "",
    bluetoothMicStatus: BluetoothMicStatus = BluetoothMicStatus(),
    onStopControl: () -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    onVoiceFollowUp: () -> Unit,
    onSubmitFollowUpText: (String) -> Unit,
    onRequestFocusForInput: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    when (overlayState) {
        ScreenControlOverlayState.Hidden -> Unit

        is ScreenControlOverlayState.Controlling -> {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = Color(0xEC0B1324),
                border = BorderStroke(1.5.dp, character.primaryColor.copy(alpha = 0.85f)),
                tonalElevation = 10.dp,
                modifier = modifier
                    .widthIn(max = 460.dp)
                    .padding(horizontal = 12.dp)
                    .testTag("screen_control_active_overlay")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    AndeeOrbAvatar(
                        character = character,
                        mood = mood,
                        isListening = isListening,
                        isSpeaking = isSpeaking,
                        voiceRms = voiceRms,
                        size = 44.dp
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "${overlayState.agentName} Mengendalikan Layar",
                                style = MaterialTheme.typography.labelLarge,
                                color = character.primaryColor,
                                fontWeight = FontWeight.Bold
                            )
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = character.primaryColor.copy(alpha = 0.18f)
                            ) {
                                Text(
                                    text = "${overlayState.step}/${overlayState.maxSteps}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                        Text(
                            text = "${overlayState.currentAction} (${overlayState.targetApp})",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFE2E8F0)
                        )
                        if (bluetoothMicStatus.isRoutedToBluetooth) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.BluetoothAudio,
                                    contentDescription = "Mic Bluetooth Aktif",
                                    tint = Color(0xFF38BDF8),
                                    modifier = Modifier.size(12.dp)
                                )
                                Text(
                                    text = "Mic: ${bluetoothMicStatus.deviceName ?: "Bluetooth"}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFF38BDF8)
                                )
                            }
                        }
                    }
                    FilledIconButton(
                        onClick = onStopControl,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("btn_overlay_stop_control"),
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = Color(0xFFEF4444),
                            contentColor = Color.White
                        )
                    ) {
                        Icon(Icons.Filled.Stop, contentDescription = "Hentikan kontrol layar")
                    }
                }
            }
        }

        is ScreenControlOverlayState.RequestingHelpOrConfirm -> {
            var showTextInput by remember(overlayState.requestId) { mutableStateOf(false) }
            var followUpText by remember(overlayState.requestId) { mutableStateOf("") }

            Surface(
                shape = RoundedCornerShape(22.dp),
                color = Color(0xF20D1528),
                border = BorderStroke(1.5.dp, character.primaryColor),
                tonalElevation = 12.dp,
                modifier = modifier
                    .widthIn(max = 480.dp)
                    .padding(horizontal = 12.dp)
                    .testTag("screen_control_confirm_overlay")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        val avatarMood = when {
                            overlayState.postTaskPhase == PostTaskVoicePhase.READING_RESULT || isSpeaking -> OrbMood.SPEAKING
                            isListening || overlayState.postTaskPhase == PostTaskVoicePhase.LISTENING_FOLLOW_UP -> OrbMood.LISTENING
                            overlayState.postTaskPhase == PostTaskVoicePhase.MIC_WINDOW_EXPIRED -> OrbMood.HAPPY
                            else -> OrbMood.ALERT
                        }
                        AndeeOrbAvatar(
                            character = character,
                            mood = avatarMood,
                            isListening = avatarMood == OrbMood.LISTENING,
                            isSpeaking = avatarMood == OrbMood.SPEAKING,
                            voiceRms = voiceRms,
                            size = 46.dp
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = overlayState.title,
                                style = MaterialTheme.typography.titleSmall,
                                color = Color.White,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Layar aktif: ${overlayState.targetApp}",
                                style = MaterialTheme.typography.labelSmall,
                                color = character.primaryColor
                            )
                        }
                        FilledIconButton(
                            onClick = {
                                onRequestFocusForInput(false)
                                onCancel()
                            },
                            modifier = Modifier.size(48.dp),
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = Color.White.copy(alpha = 0.08f),
                                contentColor = Color(0xFFCBD5E1)
                            )
                        ) {
                            Icon(Icons.Filled.Close, contentDescription = "Tutup overlay konfirmasi")
                        }
                    }

                    if (!overlayState.badgeUrl.isNullOrBlank()) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = character.primaryColor.copy(alpha = 0.14f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Link,
                                    contentDescription = "Link artikel terdeteksi",
                                    tint = character.primaryColor,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = overlayState.badgeUrl,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = character.primaryColor,
                                    maxLines = 1
                                )
                            }
                        }
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 260.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        Text(
                            text = overlayState.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color(0xFFE2E8F0)
                        )
                    }

                    val showPhaseCard = overlayState.postTaskPhase != PostTaskVoicePhase.NONE ||
                        overlayState.isContinuousListening ||
                        isListening ||
                        bluetoothMicStatus.isAvailable
                    if (showPhaseCard) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = character.primaryColor.copy(alpha = 0.14f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = when {
                                            overlayState.postTaskPhase == PostTaskVoicePhase.READING_RESULT || isSpeaking ->
                                                Icons.Filled.RecordVoiceOver
                                            bluetoothMicStatus.isRoutedToBluetooth ->
                                                Icons.Filled.BluetoothAudio
                                            else -> Icons.Filled.GraphicEq
                                        },
                                        contentDescription = null,
                                        tint = character.primaryColor,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = when {
                                            overlayState.postTaskPhase == PostTaskVoicePhase.READING_RESULT ->
                                                "Membacakan hasil & menanyakan \"Masih ada lagi yang bisa saya bantu?\"..."
                                            partialTranscript.isNotBlank() ->
                                                "\"$partialTranscript\""
                                            overlayState.postTaskPhase == PostTaskVoicePhase.LISTENING_FOLLOW_UP ||
                                                isListening ||
                                                overlayState.isContinuousListening -> {
                                                val micLabel = if (bluetoothMicStatus.isRoutedToBluetooth) {
                                                    " via ${bluetoothMicStatus.deviceName ?: "Bluetooth"}"
                                                } else ""
                                                val timerSuffix = if (overlayState.remainingMicSeconds > 0) {
                                                    " (${overlayState.remainingMicSeconds} dtk hitung mundur)"
                                                } else ""
                                                "Masih ada lagi yang bisa saya bantu?$micLabel$timerSuffix — silakan bicara atau katakan \"Selesai\""
                                            }
                                            overlayState.postTaskPhase == PostTaskVoicePhase.MIC_WINDOW_EXPIRED ->
                                                "Waktu mikrofon habis — ketuk 'Dengarkan' bila masih ada lagi, atau 'Selesai'"
                                            bluetoothMicStatus.isAvailable ->
                                                "Mic Bluetooth siap: ${bluetoothMicStatus.deviceName ?: "Headset"}"
                                            else -> ""
                                        },
                                        style = MaterialTheme.typography.labelMedium,
                                        color = Color.White
                                    )
                                }
                                if (overlayState.postTaskPhase == PostTaskVoicePhase.LISTENING_FOLLOW_UP &&
                                    overlayState.totalMicSeconds > 0
                                ) {
                                    val fraction = (overlayState.remainingMicSeconds.toFloat() /
                                        overlayState.totalMicSeconds.toFloat()).coerceIn(0f, 1f)
                                    LinearProgressIndicator(
                                        progress = { fraction },
                                        color = character.primaryColor,
                                        trackColor = Color.White.copy(alpha = 0.18f),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("overlay_mic_countdown_bar")
                                    )
                                }
                            }
                        }
                    }

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (!overlayState.isPostControlFollowUp) {
                            Button(
                                onClick = {
                                    onRequestFocusForInput(false)
                                    onConfirm()
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = character.primaryColor,
                                    contentColor = Color(0xFF06101F)
                                ),
                                modifier = Modifier.testTag("btn_overlay_confirm")
                            ) {
                                Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.size(4.dp))
                                Text(overlayState.confirmLabel)
                            }
                        } else {
                            Button(
                                onClick = {
                                    onRequestFocusForInput(false)
                                    onCancel()
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color(0xFFEF4444),
                                    contentColor = Color.White
                                ),
                                modifier = Modifier.testTag("btn_overlay_cancel")
                            ) {
                                Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.size(4.dp))
                                Text(overlayState.cancelLabel)
                            }
                        }

                        OutlinedButton(
                            onClick = {
                                onRequestFocusForInput(false)
                                onVoiceFollowUp()
                            },
                            modifier = Modifier.testTag("btn_overlay_voice_help")
                        ) {
                            Icon(Icons.Filled.Mic, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.size(4.dp))
                            Text(if (overlayState.isPostControlFollowUp) "Dengarkan" else "Bantuan Suara")
                        }

                        OutlinedButton(
                            onClick = {
                                val next = !showTextInput
                                showTextInput = next
                                onRequestFocusForInput(next)
                            },
                            modifier = Modifier.testTag("btn_overlay_toggle_text")
                        ) {
                            Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.size(4.dp))
                            Text(if (overlayState.isPostControlFollowUp) "Ketik Lanjutan" else "Ketik Bantuan")
                        }

                        if (!overlayState.isPostControlFollowUp) {
                            TextButton(
                                onClick = {
                                    onRequestFocusForInput(false)
                                    onCancel()
                                },
                                modifier = Modifier.testTag("btn_overlay_cancel")
                            ) {
                                Text(overlayState.cancelLabel, color = Color(0xFFFCA5A5))
                            }
                        }
                    }

                    AnimatedVisibility(visible = showTextInput) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = followUpText,
                                onValueChange = { followUpText = it },
                                placeholder = { Text("Tulis arahan / bantuan lanjutan...") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                keyboardActions = KeyboardActions(
                                    onSend = {
                                        if (followUpText.isNotBlank()) {
                                            val textToSend = followUpText.trim()
                                            followUpText = ""
                                            showTextInput = false
                                            onRequestFocusForInput(false)
                                            onSubmitFollowUpText(textToSend)
                                        }
                                    }
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("overlay_followup_input")
                            )
                            FilledIconButton(
                                onClick = {
                                    if (followUpText.isNotBlank()) {
                                        val textToSend = followUpText.trim()
                                        followUpText = ""
                                        showTextInput = false
                                        onRequestFocusForInput(false)
                                        onSubmitFollowUpText(textToSend)
                                    }
                                },
                                enabled = followUpText.isNotBlank(),
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.Send,
                                    contentDescription = "Kirim arahan lanjutan"
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
