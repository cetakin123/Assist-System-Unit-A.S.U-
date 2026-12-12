package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.BrainMode
import com.example.data.SettingsRepository
import com.example.ui.AndeeViewModel
import com.example.ui.CustomEndpointUiStatus
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class EndpointPreset(
    val label: String,
    val url: String,
    val model: String
)

private val endpointPresets = listOf(
    EndpointPreset("OpenAI", "https://api.openai.com/v1/chat/completions", "gpt-4o-mini"),
    EndpointPreset("OpenAI Realtime WS", "wss://api.openai.com/v1/realtime?model=gpt-4o-realtime-preview", "gpt-4o-realtime-preview"),
    EndpointPreset("DeepSeek", "https://api.deepseek.com/chat/completions", "deepseek-chat"),
    EndpointPreset("OpenRouter", "https://openrouter.ai/api/v1/chat/completions", "openai/gpt-4o-mini"),
    EndpointPreset("Groq", "https://api.groq.com/openai/v1/chat/completions", "llama-3.3-70b-versatile"),
    EndpointPreset("Ollama Lokal", "http://10.0.2.2:11434/v1/chat/completions", "llama3.2")
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ActivityAndBrainScreen(
    viewModel: AndeeViewModel,
    modifier: Modifier = Modifier
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val tasks by viewModel.scheduledTasks.collectAsStateWithLifecycle()
    val timeline by viewModel.timelineEvents.collectAsStateWithLifecycle()
    val endpointStatus by viewModel.customEndpointStatus.collectAsStateWithLifecycle()
    val geminiStatus by viewModel.geminiTestStatus.collectAsStateWithLifecycle()
    val detectedModels by viewModel.detectedModels.collectAsStateWithLifecycle()
    val isDetectingModels by viewModel.isDetectingModels.collectAsStateWithLifecycle()
    val modelsDetectionNote by viewModel.modelsDetectionNote.collectAsStateWithLifecycle()

    var showAddTaskDialog by rememberSaveable { mutableStateOf(false) }
    var urlInput by rememberSaveable { mutableStateOf("") }
    var modelInput by rememberSaveable { mutableStateOf("") }
    var keyInput by rememberSaveable { mutableStateOf("") }
    var isDirty by rememberSaveable { mutableStateOf(false) }
    var modelManuallyEdited by rememberSaveable { mutableStateOf(false) }
    var showApiKey by rememberSaveable { mutableStateOf(false) }
    var modelMenuExpanded by remember { mutableStateOf(false) }

    LaunchedEffect(settings.customEndpointUrl, settings.customModelName, settings.customApiKey) {
        if (!isDirty) {
            urlInput = settings.customEndpointUrl
            modelInput = settings.customModelName
            keyInput = settings.customApiKey
        }
    }

    LaunchedEffect(endpointStatus) {
        if (endpointStatus is CustomEndpointUiStatus.Saved || endpointStatus is CustomEndpointUiStatus.Success) {
            isDirty = false
            modelManuallyEdited = false
            urlInput = settings.customEndpointUrl
            modelInput = settings.customModelName
            keyInput = settings.customApiKey
        }
    }

    // Automatically detect available models whenever Custom Endpoint URL or API key changes
    LaunchedEffect(settings.brainMode, urlInput, keyInput) {
        if (settings.brainMode == BrainMode.CUSTOM_OPENAI && urlInput.isNotBlank()) {
            delay(650L)
            viewModel.detectModelsFromUrl(urlInput, keyInput) { autoModel ->
                if (!modelManuallyEdited && modelInput.isBlank()) {
                    modelInput = autoModel
                }
            }
        }
    }

    val timeFormatter = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .widthIn(max = 720.dp),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Brain Architecture Mode (Gemini AI Logic vs Custom OpenAI-Compatible Endpoint)
        item {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Filled.AutoAwesome, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text("Arsitektur Otak AI (Brain Mode)", style = MaterialTheme.typography.titleLarge)
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BrainMode.entries.forEach { mode ->
                            FilterChip(
                                selected = settings.brainMode == mode,
                                onClick = { viewModel.setBrainMode(mode) },
                                label = {
                                    Text(
                                        if (mode == BrainMode.GEMINI_CLOUD) "Gemini AI Logic" else "Custom Endpoint"
                                    )
                                }
                            )
                        }
                    }

                    if (settings.brainMode == BrainMode.GEMINI_CLOUD) {
                        Text(
                            text = "Aktif menggunakan Firebase AI Logic dengan fallback otomatis & App Check tanpa perlu API key.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Text(
                            text = "Pilih Model Gemini AI Logic:",
                            style = MaterialTheme.typography.labelLarge
                        )

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            SettingsRepository.supportedGeminiModels.forEach { (modelId, label) ->
                                FilterChip(
                                    selected = settings.geminiModelName == modelId,
                                    onClick = {
                                        viewModel.setGeminiModelName(modelId)
                                        viewModel.clearGeminiTestFeedback()
                                    },
                                    label = { Text(label) }
                                )
                            }
                        }

                        if (geminiStatus !is CustomEndpointUiStatus.Idle) {
                            EndpointStatusBanner(status = geminiStatus)
                        }

                        OutlinedButton(
                            onClick = { viewModel.testGeminiConnection(settings.geminiModelName) },
                            enabled = geminiStatus !is CustomEndpointUiStatus.Testing,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("btn_test_gemini_logic")
                        ) {
                            Icon(Icons.Filled.NetworkCheck, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.size(6.dp))
                            Text("Uji Koneksi Gemini (${settings.geminiModelName})")
                        }
                    } else {
                        Text(
                            text = "Preset cepat (OpenAI-compatible):",
                            style = MaterialTheme.typography.labelLarge
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(endpointPresets) { preset ->
                                AssistChip(
                                    onClick = {
                                        urlInput = preset.url
                                        modelInput = preset.model
                                        isDirty = true
                                        modelManuallyEdited = false
                                        viewModel.clearCustomEndpointFeedback()
                                        viewModel.detectModelsFromUrl(preset.url, keyInput)
                                    },
                                    label = { Text(preset.label) }
                                )
                            }
                        }

                        OutlinedTextField(
                            value = urlInput,
                            onValueChange = {
                                urlInput = it
                                isDirty = true
                                modelManuallyEdited = false
                                viewModel.clearCustomEndpointFeedback()
                            },
                            label = { Text("Custom Endpoint URL (HTTP / WebSocket Live)") },
                            supportingText = {
                                val isWsPreview = urlInput.isNotBlank() &&
                                    SettingsRepository.isWebSocketLiveEndpoint(urlInput)
                                Text(
                                    if (isWsPreview) {
                                        "Mode A.S.U Live: Realtime WebSocket (audio PCM dua arah + kamera otomatis)."
                                    } else {
                                        "Mode A.S.U Live: Voice HTTP otomatis (atau gunakan wss://.../realtime untuk WebSocket penuh)."
                                    }
                                )
                            },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("custom_endpoint_url_input")
                        )

                        // Auto-detected Model Selector Dropdown + Manual Input
                        ExposedDropdownMenuBox(
                            expanded = modelMenuExpanded && detectedModels.isNotEmpty(),
                            onExpandedChange = { modelMenuExpanded = it }
                        ) {
                            OutlinedTextField(
                                value = modelInput,
                                onValueChange = {
                                    modelInput = it
                                    isDirty = true
                                    modelManuallyEdited = true
                                    viewModel.clearCustomEndpointFeedback()
                                },
                                label = { Text("Model ID (Terdeteksi otomatis dari URL)") },
                                supportingText = {
                                    Text(modelsDetectionNote ?: "Pilih dari daftar atau ketik manual")
                                },
                                trailingIcon = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (isDetectingModels) {
                                            CircularProgressIndicator(
                                                modifier = Modifier
                                                    .padding(end = 4.dp)
                                                    .size(18.dp),
                                                strokeWidth = 2.dp
                                            )
                                        } else {
                                            IconButton(
                                                onClick = {
                                                    modelManuallyEdited = false
                                                    viewModel.detectModelsFromUrl(urlInput, keyInput) { first ->
                                                        if (modelInput.isBlank()) modelInput = first
                                                    }
                                                },
                                                modifier = Modifier.size(48.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Filled.Refresh,
                                                    contentDescription = "Deteksi ulang model dari URL"
                                                )
                                            }
                                        }
                                        ExposedDropdownMenuDefaults.TrailingIcon(expanded = modelMenuExpanded)
                                    }
                                },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .menuAnchor(MenuAnchorType.PrimaryEditable, enabled = true)
                                    .testTag("custom_endpoint_model_input")
                            )

                            ExposedDropdownMenu(
                                expanded = modelMenuExpanded && detectedModels.isNotEmpty(),
                                onDismissRequest = { modelMenuExpanded = false }
                            ) {
                                detectedModels.take(25).forEach { candidateModel ->
                                    DropdownMenuItem(
                                        text = { Text(candidateModel) },
                                        onClick = {
                                            modelInput = candidateModel
                                            isDirty = true
                                            modelManuallyEdited = true
                                            modelMenuExpanded = false
                                            viewModel.clearCustomEndpointFeedback()
                                        }
                                    )
                                }
                            }
                        }

                        if (detectedModels.isNotEmpty()) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(detectedModels.take(8)) { suggestedModel ->
                                    FilterChip(
                                        selected = modelInput == suggestedModel,
                                        onClick = {
                                            modelInput = suggestedModel
                                            isDirty = true
                                            modelManuallyEdited = true
                                            viewModel.clearCustomEndpointFeedback()
                                        },
                                        label = { Text(suggestedModel) }
                                    )
                                }
                            }
                        }

                        OutlinedTextField(
                            value = keyInput,
                            onValueChange = {
                                keyInput = it
                                isDirty = true
                                viewModel.clearCustomEndpointFeedback()
                            },
                            label = { Text("Bearer API Key (opsional untuk lokal)") },
                            visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(
                                    onClick = { showApiKey = !showApiKey },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        imageVector = if (showApiKey) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                        contentDescription = if (showApiKey) "Sembunyikan API key" else "Tampilkan API key"
                                    )
                                }
                            },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("custom_endpoint_key_input")
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Filter ToolSchemas.forHub() (sembunyikan Vault & Notebook)",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f)
                            )
                            Switch(
                                checked = settings.stripPrivateToolsForCustomEndpoint,
                                onCheckedChange = { viewModel.setStripPrivateTools(it) }
                            )
                        }

                        if (isDirty) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.secondary.copy(alpha = 0.14f)
                            ) {
                                Text(
                                    text = "Perubahan belum disimpan — ketuk Simpan & Aktifkan atau Uji Koneksi agar dipakai oleh agen.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(10.dp)
                                )
                            }
                        }

                        if (endpointStatus !is CustomEndpointUiStatus.Idle) {
                            EndpointStatusBanner(status = endpointStatus)
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = {
                                    viewModel.saveCustomEndpoint(urlInput, modelInput, keyInput)
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("btn_save_custom_endpoint")
                            ) {
                                Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.size(6.dp))
                                Text("Simpan & Aktifkan")
                            }
                            OutlinedButton(
                                onClick = {
                                    viewModel.testCustomEndpoint(urlInput, modelInput, keyInput)
                                },
                                enabled = endpointStatus !is CustomEndpointUiStatus.Testing,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("btn_test_custom_endpoint")
                            ) {
                                Icon(Icons.Filled.NetworkCheck, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.size(6.dp))
                                Text("Uji Koneksi")
                            }
                        }
                    }
                }
            }
        }

        // Heartbeat Proactive Scheduler
        item {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Filled.Schedule, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                            Column {
                                Text("Heartbeat Proaktif", style = MaterialTheme.typography.titleLarge)
                                Text(
                                    "Jalankan tugas terjadwal secara senyap di latar belakang.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Switch(
                            checked = settings.heartbeatEnabled,
                            onCheckedChange = { viewModel.setHeartbeatEnabled(it) }
                        )
                    }

                    OutlinedButton(
                        onClick = { showAddTaskDialog = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(6.dp))
                        Text("Tambah Tugas Rutin")
                    }

                    tasks.forEach { task ->
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(task.title, style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        "Setiap ${task.intervalMinutes} menit • ${task.instruction}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(
                                    checked = task.isEnabled,
                                    onCheckedChange = { viewModel.toggleScheduledTask(task.id, it) }
                                )
                                IconButton(
                                    onClick = { viewModel.deleteScheduledTask(task.id) },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(Icons.Filled.Delete, contentDescription = "Hapus tugas")
                                }
                            }
                        }
                    }
                }
            }
        }

        // Activity Timeline Header
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Filled.History, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Text("Timeline Aktivitas", style = MaterialTheme.typography.titleLarge)
                }
                if (timeline.isNotEmpty()) {
                    IconButton(
                        onClick = { viewModel.clearTimeline() },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(Icons.Filled.DeleteSweep, contentDescription = "Bersihkan timeline")
                    }
                }
            }
        }

        if (timeline.isEmpty()) {
            item {
                Text(
                    text = "Belum ada riwayat aksi agen. Mulai perintah di tab Agen untuk melihat jejak eksekusi.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            items(timeline, key = { it.id }) { event ->
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "${event.source} • ${event.status}",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (event.status == "OK") MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error
                            )
                            Text(
                                text = timeFormatter.format(Date(event.createdAt)),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(text = event.summary, style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = event.detail,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }

    if (showAddTaskDialog) {
        var title by rememberSaveable { mutableStateOf("") }
        var instruction by rememberSaveable { mutableStateOf("") }
        var interval by rememberSaveable { mutableStateOf("30") }

        AlertDialog(
            onDismissRequest = { showAddTaskDialog = false },
            title = { Text("Tugas Heartbeat Baru") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it },
                        label = { Text("Nama Tugas") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = instruction,
                        onValueChange = { instruction = it },
                        label = { Text("Instruksi untuk A.S.U") },
                        minLines = 2,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = interval,
                        onValueChange = { interval = it.filter { ch -> ch.isDigit() } },
                        label = { Text("Interval (menit)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (title.isNotBlank() && instruction.isNotBlank()) {
                            viewModel.addScheduledTask(
                                title = title.trim(),
                                instruction = instruction.trim(),
                                intervalMinutes = (interval.toIntOrNull() ?: 30).coerceAtLeast(1)
                            )
                            showAddTaskDialog = false
                        }
                    }
                ) { Text("Tambah") }
            },
            dismissButton = {
                TextButton(onClick = { showAddTaskDialog = false }) { Text("Batal") }
            }
        )
    }
}

@Composable
private fun EndpointStatusBanner(status: CustomEndpointUiStatus) {
    val isError = status is CustomEndpointUiStatus.Error
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (isError) {
            MaterialTheme.colorScheme.error.copy(alpha = 0.14f)
        } else {
            MaterialTheme.colorScheme.tertiary.copy(alpha = 0.14f)
        },
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            when (status) {
                is CustomEndpointUiStatus.Testing -> {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text("Menguji koneksi ke model AI...", style = MaterialTheme.typography.bodyMedium)
                }
                is CustomEndpointUiStatus.Saved -> {
                    Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.tertiary)
                    Text(status.message, style = MaterialTheme.typography.bodyMedium)
                }
                is CustomEndpointUiStatus.Success -> {
                    Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.tertiary)
                    Text(status.message, style = MaterialTheme.typography.bodyMedium)
                }
                is CustomEndpointUiStatus.Error -> {
                    Icon(Icons.Filled.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                    Text(status.message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                }
                CustomEndpointUiStatus.Idle -> Unit
            }
        }
    }
}
