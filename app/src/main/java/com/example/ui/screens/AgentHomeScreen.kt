package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.BluetoothAudio
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.HeadsetMic
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.ChatBubbleItem
import com.example.core.ExecutionSafetyMode
import com.example.core.OrbMood
import com.example.core.PostTaskVoicePhase
import com.example.core.ScreenControlOverlayState
import com.example.device.TimeLocationReferenceHelper
import com.example.ui.AndeeViewModel
import com.example.ui.GitHubUpdateUiState
import com.example.ui.components.AndeeOrbAvatar
import kotlinx.coroutines.delay

@Composable
fun AgentHomeScreen(
    viewModel: AndeeViewModel,
    onRequestMicPermission: () -> Unit,
    onNavigateToPermissions: () -> Unit,
    onNavigateToLiveFace: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val perms by viewModel.permissionStatus.collectAsStateWithLifecycle()
    val mood by viewModel.currentMood.collectAsStateWithLifecycle()
    val isRunning by viewModel.isRunning.collectAsStateWithLifecycle()
    val isListening by viewModel.isListening.collectAsStateWithLifecycle()
    val isSpeaking by viewModel.isSpeaking.collectAsStateWithLifecycle()
    val voiceRms by viewModel.voiceRms.collectAsStateWithLifecycle()
    val partialTranscript by viewModel.partialTranscript.collectAsStateWithLifecycle()
    val statusBanner by viewModel.statusBanner.collectAsStateWithLifecycle()
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val isFloatingOrbRunning by viewModel.isFloatingOrbRunning.collectAsStateWithLifecycle()
    val latestNotification by viewModel.latestNotification.collectAsStateWithLifecycle()
    val bluetoothMic by viewModel.bluetoothMicStatus.collectAsStateWithLifecycle()
    val headsetStatus by viewModel.headsetModeStatus.collectAsStateWithLifecycle()
    val effectiveSilentState by viewModel.effectiveSilentState.collectAsStateWithLifecycle()
    val screenOverlayState by viewModel.screenOverlayState.collectAsStateWithLifecycle()
    val githubUpdateState by viewModel.githubUpdateState.collectAsStateWithLifecycle()

    val effectiveMood = if (settings.sleepModeEnabled) OrbMood.SLEEPY else mood
    val density = LocalDensity.current
    val isImeVisible = WindowInsets.ime.getBottom(density) > 0

    var inputText by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()
    var clockTickMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000L)
            clockTickMs = System.currentTimeMillis()
        }
    }

    val currentTimeRef = remember(clockTickMs, settings.referenceTimeZoneId) {
        TimeLocationReferenceHelper.readCurrentTimeReference(settings.referenceTimeZoneId, clockTickMs)
    }

    LaunchedEffect(messages.size, isRunning) {
        val totalItems = listState.layoutInfo.totalItemsCount
        if (totalItems > 0) {
            val rawTarget = if (isRunning) messages.size else messages.lastIndex
            val safeTarget = rawTarget.coerceIn(0, totalItems - 1)
            runCatching { listState.animateScrollToItem(safeTarget) }
        }
    }

    val quickPrompts = listOf(
        "Aktifkan mode headset",
        "Putar lagu Laskar Pelangi di YouTube",
        "Download WhatsApp di Play Store",
        "Buka browser dan cari resep nasi goreng",
        "Ringkas notifikasi masuk dengan Gemini",
        "Atur volume media ke 50%",
        "Nyalakan senter"
    )

    Column(
        modifier = modifier
            .fillMaxSize()
            .widthIn(max = 720.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Hero Orb Stage
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            settings.character.primaryColor.copy(alpha = 0.14f),
                            MaterialTheme.colorScheme.background
                        )
                    )
                )
                .padding(top = 8.dp, bottom = 6.dp, start = 16.dp, end = 16.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (perms.accessibilityEnabled) MaterialTheme.colorScheme.tertiary
                                        else MaterialTheme.colorScheme.error
                                    )
                            )
                            Text(
                                text = if (perms.accessibilityEnabled) "Body Aktif" else "Aksesibilitas Mati",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f),
                            modifier = Modifier
                                .testTag("btn_launch_live_face_mode")
                                .clickable { onNavigateToLiveFace() }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Fullscreen,
                                    contentDescription = "Buka Mode Live Landscape",
                                    modifier = Modifier.size(15.dp),
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = "Mode Live",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }

                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (isFloatingOrbRunning) {
                                settings.character.primaryColor.copy(alpha = 0.2f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                            modifier = Modifier
                                .testTag("toggle_floating_orb_chip")
                                .clickable { viewModel.toggleFloatingOrb(!isFloatingOrbRunning) }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.OpenInNew,
                                    contentDescription = "Toggle Floating Orb",
                                    modifier = Modifier.size(14.dp),
                                    tint = settings.character.primaryColor
                                )
                                Text(
                                    text = if (isFloatingOrbRunning) "Orb ON" else "Orb",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }

                AnimatedVisibility(visible = !isImeVisible) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        AndeeOrbAvatar(
                            character = settings.character,
                            mood = effectiveMood,
                            isListening = isListening,
                            isSpeaking = isSpeaking,
                            voiceRms = voiceRms,
                            size = 112.dp,
                            modifier = Modifier.testTag("hero_andee_orb"),
                            onClick = {
                                when {
                                    settings.sleepModeEnabled -> viewModel.setSleepModeEnabled(false)
                                    isRunning || isListening || isSpeaking -> viewModel.stopAllActions()
                                    else -> viewModel.startVoiceInput(onRequestMicPermission)
                                }
                            }
                        )

                        Text(
                            text = when {
                                settings.sleepModeEnabled -> "Mode Tidur aktif • A.S.U sedang nonaktif"
                                partialTranscript.isNotBlank() -> "\"$partialTranscript\""
                                else -> statusBanner
                            },
                            style = MaterialTheme.typography.labelLarge,
                            color = if (settings.sleepModeEnabled) {
                                MaterialTheme.colorScheme.secondary
                            } else {
                                settings.character.primaryColor
                            }
                        )
                        Text(
                            text = "${settings.agentCallName} (${settings.character.displayName}) • Panggilanmu: ${settings.userCallName} • Mood: ${effectiveMood.label}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
                ) {
                    // Sleep / Disabled mode pill
                    item {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (settings.sleepModeEnabled) {
                                MaterialTheme.colorScheme.secondaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                            modifier = Modifier
                                .testTag("chip_home_sleep_mode")
                                .clickable { viewModel.setSleepModeEnabled(!settings.sleepModeEnabled) }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    imageVector = if (settings.sleepModeEnabled) Icons.Filled.WbSunny else Icons.Filled.Bedtime,
                                    contentDescription = "Mode Tidur atau Nonaktif",
                                    tint = if (settings.sleepModeEnabled) {
                                        MaterialTheme.colorScheme.onSecondaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = if (settings.sleepModeEnabled) "Mode Tidur ON • Bangunkan" else "Mode Tidur",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (settings.sleepModeEnabled) {
                                        MaterialTheme.colorScheme.onSecondaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    }
                                )
                            }
                        }
                    }

                    // Silent mode / System silent profile pill
                    item {
                        val silentActive = effectiveSilentState.isEffectiveSilent
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (silentActive) {
                                MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.72f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                            modifier = Modifier
                                .testTag("chip_home_silent_mode")
                                .clickable { viewModel.setSilentModeEnabled(!settings.silentModeEnabled) }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    imageVector = if (silentActive) Icons.Filled.VolumeOff else Icons.Filled.VolumeUp,
                                    contentDescription = "Mode Senyap",
                                    tint = if (silentActive) {
                                        MaterialTheme.colorScheme.onErrorContainer
                                    } else {
                                        MaterialTheme.colorScheme.tertiary
                                    },
                                    modifier = Modifier.size(14.dp)
                                )
                                val silentPillText = when {
                                    settings.silentModeEnabled && effectiveSilentState.isSilentBySystemProfile ->
                                        "Senyap (Manual + HP)"
                                    settings.silentModeEnabled ->
                                        "Mode Senyap ON"
                                    effectiveSilentState.isSilentBySystemProfile ->
                                        "Senyap (Profil ${effectiveSilentState.systemRingerProfile.displayName})"
                                    else ->
                                        "Suara Aktif"
                                }
                                Text(
                                    text = silentPillText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (silentActive) {
                                        MaterialTheme.colorScheme.onErrorContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    }
                                )
                            }
                        }
                    }

                    // Headset mode pill
                    item {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (headsetStatus.isHeadsetModeActive) {
                                settings.character.primaryColor.copy(alpha = 0.22f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                            modifier = Modifier
                                .testTag("chip_home_headset_mode")
                                .clickable { viewModel.toggleHeadsetMode(!settings.headsetModeEnabled) }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    imageVector = if (headsetStatus.isHeadsetConnected) {
                                        Icons.Filled.BluetoothAudio
                                    } else {
                                        Icons.Filled.HeadsetMic
                                    },
                                    contentDescription = "Mode Headset Active Sensing",
                                    tint = if (headsetStatus.isHeadsetModeActive || headsetStatus.isHeadsetConnected) {
                                        settings.character.primaryColor
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.size(14.dp)
                                )
                                val headsetPillText = when {
                                    headsetStatus.isHeadsetModeActive && headsetStatus.isHeadsetConnected ->
                                        "Headset ON • ${headsetStatus.headsetName ?: "BT"}"
                                    headsetStatus.isHeadsetModeActive ->
                                        "Mode Headset ON"
                                    headsetStatus.isHeadsetConnected ->
                                        "Headset: ${headsetStatus.headsetName ?: "BT"}"
                                    else ->
                                        "Headset OFF"
                                }
                                Text(
                                    text = headsetPillText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }

                    // Time & Postal-Code Location Reference pill (Non-GPS)
                    item {
                        val hasPostal = settings.referencePostalCode.isNotBlank()
                        val locationSnippet = when {
                            settings.referenceLocationSummary.isNotBlank() ->
                                settings.referenceLocationSummary.substringBefore(',').trim()
                            hasPostal -> "Pos ${settings.referencePostalCode}"
                            else -> "Set Kode Pos"
                        }
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (hasPostal) {
                                settings.character.primaryColor.copy(alpha = 0.16f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                            modifier = Modifier
                                .testTag("chip_home_time_location")
                                .clickable { onNavigateToPermissions() }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    imageVector = if (hasPostal) Icons.Filled.LocationOn else Icons.Filled.Schedule,
                                    contentDescription = "Referensi Waktu dan Lokasi Kode Pos",
                                    tint = if (hasPostal) {
                                        settings.character.primaryColor
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = "${currentTimeRef.formattedTime} ${currentTimeRef.zoneShortLabel} • $locationSnippet",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }

                    // Ask Mode vs Autonomous Mode pill (Mika Safety Mode)
                    item {
                        val isAskMode = settings.executionSafetyMode == ExecutionSafetyMode.ASK_MODE
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (isAskMode) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.78f)
                            } else {
                                MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.72f)
                            },
                            modifier = Modifier
                                .testTag("chip_home_safety_mode")
                                .clickable {
                                    val nextMode = if (isAskMode) {
                                        ExecutionSafetyMode.AUTONOMOUS
                                    } else {
                                        ExecutionSafetyMode.ASK_MODE
                                    }
                                    viewModel.setExecutionSafetyMode(nextMode)
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    imageVector = if (isAskMode) Icons.Filled.Shield else Icons.Filled.Bolt,
                                    contentDescription = "Mode Keamanan Eksekusi",
                                    tint = if (isAskMode) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onTertiaryContainer
                                    },
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = if (isAskMode) "Ask Mode" else "Autonomous",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isAskMode) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onTertiaryContainer
                                    }
                                )
                            }
                        }
                    }

                }

                if (!settings.sleepModeEnabled &&
                    (settings.remappedButton.enabled || (perms.accessibilityEnabled && settings.volumeShortcutEnabled))
                ) {
                    val triggerText = if (settings.remappedButton.enabled) {
                        "Tombol Panggil (Remap): ${settings.remappedButton.formatSummary()}"
                    } else {
                        "Shortcut: Vol Naik 3x berturut-turut atau Vol Naik+Turun bersamaan"
                    }
                    Text(
                        text = triggerText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }
        }

        // Command Bar positioned in upper-middle area so soft keyboard never covers the text box
        Surface(
            tonalElevation = 4.dp,
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledIconButton(
                    onClick = {
                        when {
                            settings.sleepModeEnabled -> viewModel.setSleepModeEnabled(false)
                            isListening || isRunning || isSpeaking -> viewModel.stopAllActions()
                            else -> viewModel.startVoiceInput(onRequestMicPermission)
                        }
                    },
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("mic_button"),
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = when {
                            settings.sleepModeEnabled -> MaterialTheme.colorScheme.secondary
                            isListening || isRunning -> MaterialTheme.colorScheme.error
                            else -> settings.character.primaryColor
                        },
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    )
                ) {
                    Icon(
                        imageVector = when {
                            settings.sleepModeEnabled -> Icons.Filled.WbSunny
                            isRunning -> Icons.Filled.Stop
                            isListening -> Icons.Filled.GraphicEq
                            else -> Icons.Filled.Mic
                        },
                        contentDescription = when {
                            settings.sleepModeEnabled -> "Bangunkan A.S.U"
                            isListening -> "Berhenti mendengarkan"
                            else -> "Bicara"
                        }
                    )
                }

                OutlinedTextField(
                    value = inputText,
                    onValueChange = { inputText = it },
                    placeholder = {
                        Text(
                            if (settings.sleepModeEnabled) {
                                "Mode Tidur aktif • ketuk Bangunkan..."
                            } else {
                                "Ngobrol atau perintahkan ${settings.agentCallName}..."
                            }
                        )
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(24.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(
                        onSend = {
                            if (inputText.isNotBlank()) {
                                viewModel.sendCommand(inputText)
                                inputText = ""
                            }
                        }
                    ),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = settings.character.primaryColor,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outline
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("command_input")
                )

                FilledIconButton(
                    onClick = {
                        if (inputText.isNotBlank()) {
                            viewModel.sendCommand(inputText)
                            inputText = ""
                        }
                    },
                    enabled = inputText.isNotBlank() && !isRunning,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("send_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = "Kirim perintah"
                    )
                }
            }
        }

        // Sleep / Disabled Mode Banner
        AnimatedVisibility(visible = settings.sleepModeEnabled) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .testTag("sleep_mode_banner"),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f)
                ),
                shape = RoundedCornerShape(16.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Bedtime,
                        contentDescription = "Mode Tidur aktif",
                        tint = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Mode Tidur / Nonaktif Aktif",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        Text(
                            text = "Notifikasi suara, heartbeat, active sensing, & shortcut tombol dijeda.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f)
                        )
                    }
                    Button(
                        onClick = { viewModel.setSleepModeEnabled(false) },
                        modifier = Modifier.testTag("btn_wake_from_sleep")
                    ) {
                        Text("Bangunkan")
                    }
                }
            }
        }

        // Accessibility warning banner if not enabled yet
        AnimatedVisibility(visible = !perms.accessibilityEnabled) {
            Card(
                onClick = onNavigateToPermissions,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .testTag("accessibility_warning_banner"),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.error.copy(alpha = 0.14f)
                ),
                shape = RoundedCornerShape(16.dp)
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Warning,
                        contentDescription = "Peringatan Aksesibilitas",
                        tint = MaterialTheme.colorScheme.error
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Aksesibilitas belum aktif (Android Restricted Settings)",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Ketuk di sini untuk panduan 2 langkah membuka izin penuh.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // Automatic GitHub Update Banner (appears when a newer APK release is detected)
        val showHomeUpdateBanner = when (val st = githubUpdateState) {
            is GitHubUpdateUiState.ReleaseReady -> st.release.isUpdateAvailable
            is GitHubUpdateUiState.Downloading -> true
            is GitHubUpdateUiState.NeedsUnknownSourcePermission -> true
            is GitHubUpdateUiState.SignatureMismatch -> true
            else -> false
        }
        AnimatedVisibility(visible = showHomeUpdateBanner) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .testTag("home_github_update_banner"),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f)
                ),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    when (val st = githubUpdateState) {
                        is GitHubUpdateUiState.ReleaseReady -> {
                            val rel = st.release
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.SystemUpdate,
                                    contentDescription = "Pembaruan Tersedia",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Pembaruan A.S.U ${rel.tagName} tersedia!",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                    val subtitle = rel.body.lineSequence().firstOrNull { it.isNotBlank() }
                                        ?: "Rilis baru dari ${rel.repoFullName} siap dipasang."
                                    Text(
                                        text = subtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                                    )
                                }
                                IconButton(
                                    onClick = { viewModel.dismissGitHubUpdateBanner() },
                                    modifier = Modifier.testTag("btn_home_dismiss_update")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Close,
                                        contentDescription = "Tutup notifikasi pembaruan",
                                        tint = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                }
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (!rel.apkBrowserDownloadUrl.isNullOrBlank() || !rel.apkApiAssetUrl.isNullOrBlank()) {
                                    Button(
                                        onClick = {
                                            viewModel.downloadAndInstallGitHubUpdate(
                                                release = rel,
                                                tokenInput = settings.githubAccessToken
                                            )
                                        },
                                        modifier = Modifier.testTag("btn_home_download_update")
                                    ) {
                                        Text("Update ke ${rel.tagName}")
                                    }
                                } else {
                                    OutlinedButton(
                                        onClick = { viewModel.openGitHubReleaseInBrowser(rel.htmlUrl) },
                                        modifier = Modifier.testTag("btn_home_open_update_browser")
                                    ) {
                                        Text("Buka Rilis GitHub")
                                    }
                                }
                            }
                        }
                        is GitHubUpdateUiState.Downloading -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.SystemUpdate,
                                    contentDescription = "Mengunduh Pembaruan",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = "Mengunduh ${st.release.tagName} (${st.progressPct}%)...",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                            LinearProgressIndicator(
                                progress = { (st.progressPct / 100f).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        is GitHubUpdateUiState.NeedsUnknownSourcePermission -> {
                            Text(
                                text = "Izinkan instalasi aplikasi dari sumber ini untuk memasang ${st.release.tagName}.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { viewModel.retryPendingApkInstall(st.release) },
                                    modifier = Modifier.testTag("btn_home_retry_install_update")
                                ) {
                                    Text("Izinkan & Pasang")
                                }
                                TextButton(onClick = { viewModel.dismissGitHubUpdateBanner() }) {
                                    Text("Nanti")
                                }
                            }
                        }
                        is GitHubUpdateUiState.SignatureMismatch -> {
                            Text(
                                text = "Kunci tanda tangan ${st.release.tagName} berbeda dari versi lama (bentrok). Unduh di browser lalu uninstall versi lama sekali ini agar update berikutnya langsung menimpa.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (st.release.htmlUrl.isNotBlank()) {
                                    OutlinedButton(
                                        onClick = { viewModel.openGitHubReleaseInBrowser(st.release.htmlUrl) },
                                        modifier = Modifier.testTag("btn_home_open_browser_mismatch")
                                    ) {
                                        Text("Unduh Browser")
                                    }
                                }
                                Button(
                                    onClick = { viewModel.openAppDetailsForUninstall() },
                                    modifier = Modifier.testTag("btn_home_uninstall_old")
                                ) {
                                    Text("Info Aplikasi")
                                }
                                TextButton(onClick = { viewModel.dismissGitHubUpdateBanner() }) {
                                    Text("Tutup")
                                }
                            }
                        }
                        else -> Unit
                    }
                }
            }
        }

        // Live Accessibility Notification Summary & Voice Quick Actions Card
        val activeNotif = latestNotification?.takeIf { !it.isActedOn }
        AnimatedVisibility(visible = activeNotif != null) {
            if (activeNotif != null) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .testTag("live_notification_summary_card"),
                    colors = CardDefaults.cardColors(
                        containerColor = settings.character.primaryColor.copy(alpha = 0.12f)
                    ),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.NotificationsActive,
                                contentDescription = "Notifikasi Baru",
                                tint = settings.character.primaryColor
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${activeNotif.appName} • ${activeNotif.title}",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = activeNotif.geminiSummary
                                        ?: activeNotif.text.ifBlank { "Menyiapkan ringkasan Gemini..." },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            AssistChip(
                                onClick = {
                                    viewModel.startVoiceNotificationReply(activeNotif, onRequestMicPermission)
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.Reply,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                },
                                label = { Text("Balas (Suara)") },
                                modifier = Modifier.testTag("btn_voice_reply_notif")
                            )
                            AssistChip(
                                onClick = {
                                    viewModel.executeNotificationQuickAction("archive", activeNotif)
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Filled.Archive,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                },
                                label = { Text("Arsipkan") },
                                modifier = Modifier.testTag("btn_archive_notif")
                            )
                        }
                    }
                }
            }
        }

        // Post-Task Confirmation & Continuous Listening Card (in-app fallback & quick Selesai button)
        val confirmOverlay = screenOverlayState as? ScreenControlOverlayState.RequestingHelpOrConfirm
        AnimatedVisibility(visible = confirmOverlay != null) {
            if (confirmOverlay != null) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .testTag("inapp_task_confirm_card"),
                    colors = CardDefaults.cardColors(
                        containerColor = settings.character.primaryColor.copy(alpha = 0.15f)
                    ),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = confirmOverlay.title,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold
                        )
                        if (!confirmOverlay.badgeUrl.isNullOrBlank()) {
                            Text(
                                text = confirmOverlay.badgeUrl,
                                style = MaterialTheme.typography.labelSmall,
                                color = settings.character.primaryColor,
                                maxLines = 1
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 120.dp)
                                .verticalScroll(rememberScrollState())
                        ) {
                            Text(
                                text = confirmOverlay.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (confirmOverlay.postTaskPhase == PostTaskVoicePhase.READING_RESULT) {
                            Text(
                                text = "Membacakan hasil & menanyakan \"Masih ada lagi yang bisa saya bantu?\"... Mic segera aktif",
                                style = MaterialTheme.typography.labelMedium,
                                color = settings.character.primaryColor
                            )
                        } else if (confirmOverlay.postTaskPhase == PostTaskVoicePhase.LISTENING_FOLLOW_UP &&
                            confirmOverlay.totalMicSeconds > 0
                        ) {
                            val fraction = (confirmOverlay.remainingMicSeconds.toFloat() /
                                confirmOverlay.totalMicSeconds.toFloat()).coerceIn(0f, 1f)
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = "Masih ada lagi yang bisa saya bantu? (${confirmOverlay.remainingMicSeconds} dtk hitung mundur) — silakan bicara atau katakan \"Selesai\"",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = settings.character.primaryColor
                                )
                                LinearProgressIndicator(
                                    progress = { fraction },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("inapp_mic_countdown_bar")
                                )
                            }
                        } else if (confirmOverlay.postTaskPhase == PostTaskVoicePhase.MIC_WINDOW_EXPIRED) {
                            Text(
                                text = "Waktu mikrofon selesai. Ketuk Dengarkan Lagi bila masih ada yang perlu dibantu, atau Selesai.",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Button(
                                onClick = { viewModel.finishTaskConfirmation() },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error,
                                    contentColor = MaterialTheme.colorScheme.onError
                                ),
                                modifier = Modifier.testTag("btn_inapp_finish_task")
                            ) {
                                Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Selesai")
                            }
                            AssistChip(
                                onClick = { viewModel.continueTaskWithVoice() },
                                leadingIcon = {
                                    Icon(Icons.Filled.Mic, contentDescription = null, modifier = Modifier.size(16.dp))
                                },
                                label = {
                                    Text(
                                        when {
                                            confirmOverlay.postTaskPhase == PostTaskVoicePhase.READING_RESULT ->
                                                "Lewati & Dengarkan"
                                            isListening || confirmOverlay.isContinuousListening ->
                                                "Mendengarkan (${confirmOverlay.remainingMicSeconds}d)..."
                                            else ->
                                                "Dengarkan Lagi"
                                        }
                                    )
                                },
                                modifier = Modifier.testTag("btn_inapp_listen_more")
                            )
                        }
                    }
                }
            }
        }

        // Quick action chips
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(quickPrompts) { prompt ->
                AssistChip(
                    onClick = { viewModel.sendCommand(prompt) },
                    label = { Text(prompt, style = MaterialTheme.typography.labelLarge) },
                    colors = AssistChipDefaults.assistChipColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                )
            }
        }

        // Chat & Execution Stream
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(messages, key = { it.id }) { bubble ->
                AgentMessageBubble(
                    item = bubble,
                    agentName = settings.agentCallName,
                    isSpeaking = isSpeaking,
                    onSpeakMessage = if (!bubble.isUser && bubble.text.isNotBlank()) {
                        { viewModel.speakMessageText(bubble.text) }
                    } else null
                )
            }
            if (isRunning) {
                item(key = "typing_indicator") {
                    AgentTypingIndicatorBubble(
                        agentName = settings.agentCallName,
                        statusLabel = statusBanner
                    )
                }
            }
        }
    }
}

@Composable
private fun AgentMessageBubble(
    item: ChatBubbleItem,
    agentName: String = "A.S.U",
    isSpeaking: Boolean = false,
    onSpeakMessage: (() -> Unit)? = null
) {
    val alignment = if (item.isUser) Alignment.End else Alignment.Start
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = alignment
    ) {
        Surface(
            shape = RoundedCornerShape(
                topStart = 18.dp,
                topEnd = 18.dp,
                bottomStart = if (item.isUser) 18.dp else 4.dp,
                bottomEnd = if (item.isUser) 4.dp else 18.dp
            ),
            color = if (item.isUser) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            },
            modifier = Modifier.widthIn(max = 520.dp)
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                if (!item.isUser) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = if (item.mood != null) {
                                "$agentName • ${item.mood.label}"
                            } else {
                                agentName
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        if (onSpeakMessage != null) {
                            IconButton(
                                onClick = onSpeakMessage,
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("btn_speak_message_${item.id}")
                            ) {
                                Icon(
                                    imageVector = if (isSpeaking) Icons.Filled.Stop else Icons.Filled.VolumeUp,
                                    contentDescription = if (isSpeaking) "Hentikan suara" else "Bacakan pesan",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                }

                Text(
                    text = item.text,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )

                if (!item.thought.isNullOrBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Penalaran: ${item.thought}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (item.toolLogs.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.7f)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Build,
                                    contentDescription = "Log Tool",
                                    modifier = Modifier.size(12.dp),
                                    tint = MaterialTheme.colorScheme.secondary
                                )
                                Text(
                                    text = "Eksekusi Body (${item.toolLogs.size})",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.secondary
                                )
                            }
                            item.toolLogs.forEach { log ->
                                Text(
                                    text = "• $log",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AgentTypingIndicatorBubble(
    agentName: String,
    statusLabel: String
) {
    val transition = rememberInfiniteTransition(label = "typingDots")
    val dot1Alpha by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 550, delayMillis = 0),
            repeatMode = RepeatMode.Reverse
        ),
        label = "dot1"
    )
    val dot2Alpha by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 550, delayMillis = 180),
            repeatMode = RepeatMode.Reverse
        ),
        label = "dot2"
    )
    val dot3Alpha by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 550, delayMillis = 360),
            repeatMode = RepeatMode.Reverse
        ),
        label = "dot3"
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("agent_typing_indicator"),
        horizontalAlignment = Alignment.Start
    ) {
        Surface(
            shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 4.dp, bottomEnd = 18.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.85f)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(dot1Alpha, dot2Alpha, dot3Alpha).forEach { alpha ->
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = alpha))
                        )
                    }
                }
                Text(
                    text = statusLabel.ifBlank { "$agentName sedang mengetik..." },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

