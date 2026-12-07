package com.example

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.AndeeRuntime
import com.example.core.OrbMood
import com.example.device.AndeeAccessibilityService
import com.example.device.PermissionsController
import com.example.ui.components.AndeeOrbAvatar
import com.example.ui.theme.AndeeTheme

/**
 * Dedicated Activity directing the user to Android Accessibility settings specifically
 * for AndeeAccessibilityService, including Android 13-16 Restricted Settings guidance.
 */
class AccessibilitySetupActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AndeeRuntime.ensureInitialized(applicationContext)
        enableEdgeToEdge()
        setContent {
            AndeeTheme(darkTheme = true) {
                AccessibilitySetupScreen(
                    onNavigateBack = { finish() }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AccessibilitySetupScreen(
    onNavigateBack: () -> Unit
) {
    val context = LocalContext.current
    val permissionsController = remember { PermissionsController(context) }
    val settings by AndeeRuntime.settingsState.collectAsStateWithLifecycle()
    val serviceConnected by AndeeAccessibilityService.isConnected.collectAsStateWithLifecycle()
    var isAccessibilityEnabled by remember { mutableStateOf(permissionsController.isAccessibilityEnabled()) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, serviceConnected) {
        isAccessibilityEnabled = permissionsController.isAccessibilityEnabled()
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                isAccessibilityEnabled = permissionsController.isAccessibilityEnabled()
                AndeeRuntime.permissionsController.refresh()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.accessibility_setup_title)) },
                navigationIcon = {
                    IconButton(
                        onClick = onNavigateBack,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Kembali"
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                AndeeOrbAvatar(
                    character = settings.character,
                    mood = if (isAccessibilityEnabled) OrbMood.HAPPY else OrbMood.ALERT,
                    isListening = false,
                    isSpeaking = false,
                    voiceRms = 0f,
                    size = 132.dp
                )

                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = if (isAccessibilityEnabled) {
                        MaterialTheme.colorScheme.tertiary.copy(alpha = 0.16f)
                    } else {
                        MaterialTheme.colorScheme.error.copy(alpha = 0.14f)
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = if (isAccessibilityEnabled) Icons.Filled.CheckCircle else Icons.Filled.Warning,
                            contentDescription = null,
                            tint = if (isAccessibilityEnabled) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error
                        )
                        Column {
                            Text(
                                text = if (isAccessibilityEnabled) {
                                    "Layanan Aksesibilitas A.S.U Aktif"
                                } else {
                                    "Layanan Aksesibilitas Belum Aktif"
                                },
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = if (isAccessibilityEnabled) {
                                    "A.S.U siap membaca layar, mengaktifkan shortcut volume 3x, dan menjalankan gestur."
                                } else {
                                    "Ketuk tombol di bawah untuk langsung membuka pengaturan Aksesibilitas A.S.U."
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                Button(
                    onClick = { openAppSpecificAccessibilitySettings(context) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp)
                        .testTag("open_accessibility_settings_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.AccessibilityNew,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.size(8.dp))
                    Text("Buka Pengaturan Aksesibilitas A.S.U")
                }

                Card(
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Jika opsi A.S.U berwarna abu-abu (Android 13–16)",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = "1. Ketuk 'Buka Info Aplikasi' di bawah.\n" +
                                "2. Tekan ikon menu ⋮ di pojok kanan atas Info Aplikasi.\n" +
                                "3. Pilih 'Izinkan setelan terbatas' (Allow restricted settings).\n" +
                                "4. Kembali ke layar ini lalu tekan 'Buka Pengaturan Aksesibilitas A.S.U'.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedButton(
                            onClick = { openAppDetailsSettings(context) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("open_restricted_app_info_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.LockOpen,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.size(8.dp))
                            Text("Buka Info Aplikasi (Setelan Terbatas)")
                        }
                    }
                }
            }
        }
    }
}

private fun openAppSpecificAccessibilitySettings(context: Context) {
    val serviceComponent = ComponentName(context, AndeeAccessibilityService::class.java).flattenToString()
    val args = Bundle().apply {
        putString(":settings:fragment_args_key", serviceComponent)
    }
    val targetedIntent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
        putExtra(":settings:fragment_args_key", serviceComponent)
        putExtra(":settings:show_fragment_args", args)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    try {
        context.startActivity(targetedIntent)
    } catch (_: Exception) {
        val fallback = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(fallback) }
    }
}

private fun openAppDetailsSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
        data = Uri.fromParts("package", context.packageName, null)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }
}
