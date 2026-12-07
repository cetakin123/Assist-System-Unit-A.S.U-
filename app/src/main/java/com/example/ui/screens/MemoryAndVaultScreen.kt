package com.example.ui.screens

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.AgentSkillEntity
import com.example.data.MemoryNoteEntity
import com.example.device.InstalledAppInfo
import com.example.ui.AndeeViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MemoryAndVaultScreen(
    viewModel: AndeeViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val memories by viewModel.memories.collectAsStateWithLifecycle()
    val skills by viewModel.skills.collectAsStateWithLifecycle()
    val vaultSecrets by viewModel.vaultSecrets.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val installedApps by viewModel.installedApps.collectAsStateWithLifecycle()

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var showAddMemoryDialog by rememberSaveable { mutableStateOf(false) }
    var editingMemory by remember { mutableStateOf<MemoryNoteEntity?>(null) }
    var showSkillEditorDialog by rememberSaveable { mutableStateOf(false) }
    var editingSkill by remember { mutableStateOf<AgentSkillEntity?>(null) }
    var showAddVaultDialog by rememberSaveable { mutableStateOf(false) }
    val dateFormatter = remember { SimpleDateFormat("dd MMM HH:mm", Locale.getDefault()) }

    val appLabelByPackage = remember(installedApps) {
        installedApps.associate { it.packageName.lowercase() to it.label }
    }

    val openTargetAppWithFeedback: (String) -> Unit = { pkgOrName ->
        val res = viewModel.launchTargetApp(pkgOrName)
        if (!res.launched) {
            Toast.makeText(context, res.detail, Toast.LENGTH_SHORT).show()
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .widthIn(max = 720.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            SegmentedButton(
                selected = selectedTab == 0,
                onClick = { selectedTab = 0 },
                shape = SegmentedButtonDefaults.itemShape(index = 0, count = 3),
                icon = { Icon(Icons.Filled.Book, contentDescription = null, modifier = Modifier.size(16.dp)) },
                modifier = Modifier.testTag("tab_segment_notebook")
            ) {
                Text("Notebook (${memories.size})", maxLines = 1)
            }
            SegmentedButton(
                selected = selectedTab == 1,
                onClick = { selectedTab = 1 },
                shape = SegmentedButtonDefaults.itemShape(index = 1, count = 3),
                icon = { Icon(Icons.Filled.Bolt, contentDescription = null, modifier = Modifier.size(16.dp)) },
                modifier = Modifier.testTag("tab_segment_skills")
            ) {
                Text("Skills (${skills.size})", maxLines = 1)
            }
            SegmentedButton(
                selected = selectedTab == 2,
                onClick = { selectedTab = 2 },
                shape = SegmentedButtonDefaults.itemShape(index = 2, count = 3),
                icon = { Icon(Icons.Filled.Lock, contentDescription = null, modifier = Modifier.size(16.dp)) },
                modifier = Modifier.testTag("tab_segment_vault")
            ) {
                Text("Vault (${vaultSecrets.size})", maxLines = 1)
            }
        }

        if (selectedTab == 0) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.AutoAwesome,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Auto-Belajar & Referensi Aktif Agen",
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            text = "Semua catatan Notebook langsung menjadi ingatan referensi agen saat menjawab dan menjalankan tugas di tiap aplikasi.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = settings.autoLearnToNotebook,
                        onCheckedChange = { viewModel.setAutoLearnToNotebook(it) },
                        modifier = Modifier.testTag("switch_auto_learn_notebook")
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val pinnedCount = memories.count { it.isPinned }
                Text(
                    text = "${memories.size} catatan aktif • $pinnedCount disematkan",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FilledTonalButton(
                    onClick = {
                        editingMemory = null
                        showAddMemoryDialog = true
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("btn_add_memory")
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text("Catatan")
                }
            }

            if (memories.isEmpty()) {
                EmptyVaultOrNoteState(
                    icon = Icons.Filled.Book,
                    title = "Notebook Lokal Kosong",
                    subtitle = "Simpan preferensi, kontak, atau referensi di sini. A.S.U juga akan belajar otomatis dan selalu merujuk catatan ini."
                )
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(memories, key = { it.id }) { note ->
                        Card(
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = note.category.uppercase(),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        Text(
                                            text = "• Dirujuk ${note.usageCount}x",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Text(text = note.title, style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        text = note.content,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                IconButton(
                                    onClick = { viewModel.toggleMemoryPin(note.id, note.isPinned) },
                                    modifier = Modifier
                                        .size(48.dp)
                                        .testTag("btn_pin_memory_${note.id}")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.PushPin,
                                        contentDescription = "Sematkan catatan",
                                        tint = if (note.isPinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        editingMemory = note
                                        showAddMemoryDialog = true
                                    },
                                    modifier = Modifier
                                        .size(48.dp)
                                        .testTag("btn_edit_memory_${note.id}")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Edit,
                                        contentDescription = "Ubah catatan",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                IconButton(
                                    onClick = { viewModel.deleteMemory(note.id) },
                                    modifier = Modifier
                                        .size(48.dp)
                                        .testTag("btn_delete_memory_${note.id}")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Delete,
                                        contentDescription = "Hapus catatan",
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }
            }
        } else if (selectedTab == 1) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Bolt,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Skills Otomasi & Akses Aplikasi",
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            text = "Skill aktif otomatis dirujuk agen saat perintah atau aplikasi target cocok. Nama & aplikasi target dapat diubah kapan saja.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = settings.autoLearnSkills,
                        onCheckedChange = { viewModel.setAutoLearnSkills(it) },
                        modifier = Modifier.testTag("switch_auto_learn_skills")
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val activeCount = skills.count { it.isEnabled }
                Text(
                    text = "$activeCount dari ${skills.size} skill aktif dirujuk agen",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FilledTonalButton(
                    onClick = {
                        viewModel.refreshInstalledApps()
                        editingSkill = null
                        showSkillEditorDialog = true
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("btn_add_skill")
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text("Tambah Skill")
                }
            }

            if (skills.isEmpty()) {
                EmptyVaultOrNoteState(
                    icon = Icons.Filled.Bolt,
                    title = "Belum Ada Skill Otomasi",
                    subtitle = "Tambahkan skill dengan memilih aplikasi target atau jalankan tugas multi-langkah agar terekam otomatis."
                )
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(skills, key = { it.id }) { skill ->
                        val resolvedAppLabel = remember(skill.targetPackage, appLabelByPackage) {
                            appLabelByPackage[skill.targetPackage.trim().lowercase()]
                        }
                        Card(
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = if (skill.isAutoLearned) "AUTO-SKILL" else "MANUAL SKILL",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                            Text(
                                                text = "• Sukses ${skill.successCount}x (${skill.usageCount}x jalan)",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Text(
                                            text = skill.name,
                                            style = MaterialTheme.typography.titleMedium
                                        )
                                    }
                                    Switch(
                                        checked = skill.isEnabled,
                                        onCheckedChange = { viewModel.toggleSkillEnabled(skill.id, it) },
                                        modifier = Modifier.testTag("switch_skill_${skill.id}")
                                    )
                                }

                                Text(
                                    text = "Pemicu: \"${skill.triggerPhrase}\"",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = skill.stepsSummary,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )

                                if (skill.targetPackage.isNotBlank()) {
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 10.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.Apps,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp),
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                            Text(
                                                text = if (resolvedAppLabel != null) {
                                                    "Target: $resolvedAppLabel (${skill.targetPackage})"
                                                } else {
                                                    "Target: ${skill.targetPackage}"
                                                },
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                    }
                                }

                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    FilledTonalButton(
                                        onClick = { viewModel.runSkill(skill) },
                                        enabled = skill.isEnabled,
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("btn_run_skill_${skill.id}")
                                    ) {
                                        Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.size(6.dp))
                                        Text("Jalankan")
                                    }
                                    if (skill.targetPackage.isNotBlank()) {
                                        OutlinedButton(
                                            onClick = { openTargetAppWithFeedback(skill.targetPackage) },
                                            modifier = Modifier
                                                .defaultMinSize(minHeight = 48.dp)
                                                .testTag("btn_open_skill_app_${skill.id}")
                                        ) {
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Spacer(Modifier.size(6.dp))
                                            Text("Buka App")
                                        }
                                    }
                                    IconButton(
                                        onClick = {
                                            viewModel.refreshInstalledApps()
                                            editingSkill = skill
                                            showSkillEditorDialog = true
                                        },
                                        modifier = Modifier
                                            .size(48.dp)
                                            .testTag("btn_edit_skill_${skill.id}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Edit,
                                            contentDescription = "Ubah nama atau detail skill",
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    IconButton(
                                        onClick = { viewModel.deleteSkill(skill.id) },
                                        modifier = Modifier
                                            .size(48.dp)
                                            .testTag("btn_delete_skill_${skill.id}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Delete,
                                            contentDescription = "Hapus skill",
                                            tint = MaterialTheme.colorScheme.error
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } else {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Shield,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "Enkripsi AES-256-GCM (Android KeyStore). AI melihat daftar label Vault sebagai referensi aktif saat layar login muncul dan mengisikannya secara buta lewat tool fill_secret.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${vaultSecrets.size} label siap dipakai fill_secret",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FilledTonalButton(
                    onClick = { showAddVaultDialog = true },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("btn_add_vault_secret")
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text("Tambah Kredensial")
                }
            }

            if (vaultSecrets.isEmpty()) {
                EmptyVaultOrNoteState(
                    icon = Icons.Filled.Lock,
                    title = "Brankas Vault Kosong",
                    subtitle = "Tambahkan sandi atau PIN aplikasi agar A.S.U otomatis mengenali dan mengisinya lewat fill_secret saat login."
                )
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(vaultSecrets, key = { it.id }) { secret ->
                        Card(
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Lock,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.tertiary
                                )
                                Spacer(Modifier.size(12.dp))
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(text = secret.label, style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        text = "Petunjuk: ${secret.accountHint.ifBlank { "-" }} • AES-GCM",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    val lastUsedText = secret.lastUsedAt?.let {
                                        " • Terakhir: ${dateFormatter.format(Date(it))}"
                                    }.orEmpty()
                                    Text(
                                        text = "Dipakai ${secret.usageCount}x$lastUsedText",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                                IconButton(
                                    onClick = { viewModel.deleteVaultSecret(secret.id) },
                                    modifier = Modifier
                                        .size(48.dp)
                                        .testTag("btn_delete_vault_${secret.id}")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Delete,
                                        contentDescription = "Hapus kredensial",
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAddMemoryDialog) {
        val currentEditingNote = editingMemory
        MemoryEditorDialog(
            existing = currentEditingNote,
            onDismiss = {
                showAddMemoryDialog = false
                editingMemory = null
            },
            onSave = { title, category, content ->
                if (currentEditingNote == null) {
                    viewModel.saveMemory(title, content, category)
                } else {
                    viewModel.updateMemory(currentEditingNote.id, title, content, category)
                }
                showAddMemoryDialog = false
                editingMemory = null
            }
        )
    }

    if (showSkillEditorDialog) {
        val currentEditingSkill = editingSkill
        SkillEditorDialog(
            existing = currentEditingSkill,
            installedApps = installedApps,
            onDismiss = {
                showSkillEditorDialog = false
                editingSkill = null
            },
            onOpenTargetApp = openTargetAppWithFeedback,
            onSave = { name, triggerPhrase, targetPackage, stepsSummary ->
                if (currentEditingSkill == null) {
                    viewModel.saveManualSkill(
                        name = name,
                        triggerPhrase = triggerPhrase,
                        targetPackage = targetPackage,
                        stepsSummary = stepsSummary
                    )
                } else {
                    viewModel.updateSkill(
                        id = currentEditingSkill.id,
                        name = name,
                        triggerPhrase = triggerPhrase,
                        targetPackage = targetPackage,
                        stepsSummary = stepsSummary
                    )
                }
                showSkillEditorDialog = false
                editingSkill = null
            }
        )
    }

    if (showAddVaultDialog) {
        var label by rememberSaveable { mutableStateOf("") }
        var hint by rememberSaveable { mutableStateOf("") }
        var secret by rememberSaveable { mutableStateOf("") }

        AlertDialog(
            onDismissRequest = { showAddVaultDialog = false },
            title = { Text("Simpan ke Vault KeyStore") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = label,
                        onValueChange = { label = it },
                        label = { Text("Label (mis. email_kantor)") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("input_vault_label")
                    )
                    OutlinedTextField(
                        value = hint,
                        onValueChange = { hint = it },
                        label = { Text("Petunjuk Akun (non-rahasia)") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("input_vault_hint")
                    )
                    OutlinedTextField(
                        value = secret,
                        onValueChange = { secret = it },
                        label = { Text("Nilai Sandi / PIN") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("input_vault_secret")
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (label.isNotBlank() && secret.isNotBlank()) {
                            viewModel.saveVaultSecret(label, hint, secret)
                            showAddVaultDialog = false
                        }
                    },
                    modifier = Modifier.testTag("btn_save_vault_secret")
                ) { Text("Enkripsi & Simpan") }
            },
            dismissButton = {
                TextButton(onClick = { showAddVaultDialog = false }) { Text("Batal") }
            }
        )
    }
}

@Composable
private fun MemoryEditorDialog(
    existing: MemoryNoteEntity?,
    onDismiss: () -> Unit,
    onSave: (title: String, category: String, content: String) -> Unit
) {
    var title by rememberSaveable(existing?.id) { mutableStateOf(existing?.title.orEmpty()) }
    var category by rememberSaveable(existing?.id) { mutableStateOf(existing?.category ?: "Preferensi") }
    var content by rememberSaveable(existing?.id) { mutableStateOf(existing?.content.orEmpty()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) "Tambah Catatan Notebook" else "Ubah Catatan Notebook") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Judul") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("input_memory_title")
                )
                OutlinedTextField(
                    value = category,
                    onValueChange = { category = it },
                    label = { Text("Kategori") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("input_memory_category")
                )
                OutlinedTextField(
                    value = content,
                    onValueChange = { content = it },
                    label = { Text("Isi Catatan") },
                    minLines = 3,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("input_memory_content")
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (title.isNotBlank() && content.isNotBlank()) {
                        onSave(title.trim(), category.trim().ifBlank { "Catatan" }, content.trim())
                    }
                },
                modifier = Modifier.testTag("btn_save_memory")
            ) { Text("Simpan") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Batal") }
        }
    )
}

@Composable
private fun SkillEditorDialog(
    existing: AgentSkillEntity?,
    installedApps: List<InstalledAppInfo>,
    onDismiss: () -> Unit,
    onOpenTargetApp: (String) -> Unit,
    onSave: (name: String, triggerPhrase: String, targetPackage: String, stepsSummary: String) -> Unit
) {
    var name by rememberSaveable(existing?.id) { mutableStateOf(existing?.name.orEmpty()) }
    var triggerPhrase by rememberSaveable(existing?.id) { mutableStateOf(existing?.triggerPhrase.orEmpty()) }
    var targetPackage by rememberSaveable(existing?.id) { mutableStateOf(existing?.targetPackage.orEmpty()) }
    var stepsSummary by rememberSaveable(existing?.id) { mutableStateOf(existing?.stepsSummary.orEmpty()) }
    var showAppPicker by rememberSaveable { mutableStateOf(false) }

    val selectedAppInfo = remember(targetPackage, installedApps) {
        val clean = targetPackage.trim().lowercase()
        if (clean.isBlank()) null
        else installedApps.firstOrNull {
            it.packageName.lowercase() == clean || it.label.lowercase() == clean
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) "Tambah Skill Otomasi" else "Ubah Skill Otomasi") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Nama Skill") },
                    placeholder = { Text("Mis. Cek Tagihan Listrik") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("input_skill_name")
                )
                OutlinedTextField(
                    value = triggerPhrase,
                    onValueChange = { triggerPhrase = it },
                    label = { Text("Kalimat Pemicu") },
                    placeholder = { Text("Mis. Cek tagihan PLN bulan ini") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("input_skill_trigger")
                )

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Aplikasi Target & Akses Langsung",
                            style = MaterialTheme.typography.labelLarge
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Apps,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = selectedAppInfo?.label
                                        ?: targetPackage.trim().ifBlank { "Umum (Semua Aplikasi)" },
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (targetPackage.isNotBlank()) {
                                    Text(
                                        text = selectedAppInfo?.packageName ?: targetPackage.trim(),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            if (targetPackage.isNotBlank()) {
                                IconButton(
                                    onClick = { targetPackage = "" },
                                    modifier = Modifier
                                        .size(48.dp)
                                        .testTag("btn_clear_target_app")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Close,
                                        contentDescription = "Hapus aplikasi target"
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilledTonalButton(
                                onClick = { showAppPicker = true },
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("btn_pick_target_app")
                            ) {
                                Icon(Icons.Filled.Apps, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.size(6.dp))
                                Text("Pilih Aplikasi")
                            }
                            if (targetPackage.isNotBlank()) {
                                OutlinedButton(
                                    onClick = { onOpenTargetApp(targetPackage) },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("btn_test_open_target_app")
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.size(4.dp))
                                    Text("Buka")
                                }
                            }
                        }

                        OutlinedTextField(
                            value = targetPackage,
                            onValueChange = { targetPackage = it },
                            label = { Text("Atau ketik nama / package aplikasi") },
                            placeholder = { Text("Mis. com.whatsapp atau PLN Mobile") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("input_skill_target_package")
                        )
                    }
                }

                OutlinedTextField(
                    value = stepsSummary,
                    onValueChange = { stepsSummary = it },
                    label = { Text("Ringkasan Langkah") },
                    placeholder = { Text("1. Buka PLN Mobile -> 2. Pilih Tagihan -> 3. Bacakan total") },
                    minLines = 3,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("input_skill_steps")
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (name.isNotBlank() && stepsSummary.isNotBlank()) {
                        onSave(
                            name.trim(),
                            triggerPhrase.trim().ifBlank { name.trim() },
                            targetPackage.trim(),
                            stepsSummary.trim()
                        )
                    }
                },
                modifier = Modifier.testTag("btn_save_skill")
            ) { Text(if (existing == null) "Simpan Skill" else "Simpan Perubahan") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Batal") }
        }
    )

    if (showAppPicker) {
        TargetAppPickerDialog(
            installedApps = installedApps,
            selectedPackage = targetPackage,
            onSelect = { chosenPackage ->
                targetPackage = chosenPackage
                showAppPicker = false
            },
            onDismiss = { showAppPicker = false }
        )
    }
}

@Composable
private fun TargetAppPickerDialog(
    installedApps: List<InstalledAppInfo>,
    selectedPackage: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var searchQuery by rememberSaveable { mutableStateOf("") }
    val filteredApps = remember(installedApps, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isBlank()) installedApps
        else installedApps.filter {
            it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Pilih Aplikasi Target") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    label = { Text("Cari nama atau package aplikasi") },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("input_search_target_app")
                )

                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .clickable { onSelect("") }
                        .testTag("item_target_app_general")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Umum (Tanpa Aplikasi Target Khusus)",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        if (selectedPackage.isBlank()) {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = "Terpilih",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }

                if (installedApps.isEmpty()) {
                    Text(
                        text = "Daftar aplikasi belum dimuat atau tidak ada aplikasi launcher terdeteksi.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                } else if (filteredApps.isEmpty()) {
                    Text(
                        text = "Tidak ada aplikasi yang cocok dengan '$searchQuery'.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                    ) {
                        items(filteredApps, key = { it.packageName }) { app ->
                            val isSelected = selectedPackage.trim().equals(app.packageName, ignoreCase = true)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 52.dp)
                                    .clickable { onSelect(app.packageName) }
                                    .padding(horizontal = 8.dp, vertical = 8.dp)
                                    .testTag("item_target_app_${app.packageName}"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Apps,
                                    contentDescription = null,
                                    tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = app.label,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = app.packageName,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Filled.Check,
                                        contentDescription = "Terpilih",
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Tutup") }
        }
    )
}

@Composable
private fun EmptyVaultOrNoteState(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String
) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(40.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Text(text = title, style = MaterialTheme.typography.titleMedium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
