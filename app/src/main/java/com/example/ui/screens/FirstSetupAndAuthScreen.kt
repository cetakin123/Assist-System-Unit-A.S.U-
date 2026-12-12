package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Login
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.OrbMood
import com.example.data.AndeeSettings
import com.example.data.AuthUiState
import com.example.device.PermissionStatusSnapshot
import com.example.ui.components.AndeeOrbAvatar

@Composable
fun FirstSetupAndAuthScreen(
    authState: AuthUiState,
    settings: AndeeSettings,
    permissionStatus: PermissionStatusSnapshot,
    signedInEmail: String?,
    firebaseConfigRevision: Int = 0,
    onGoogleSignInClick: () -> Unit,
    onGoogleBrowserSignInClick: (() -> Unit)? = null,
    onImportGoogleServicesClick: (() -> Unit)? = null,
    onRequestLocationPermission: () -> Unit,
    onRequestMicPermission: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenAccessibilitySetup: () -> Unit,
    onToggleBankingSafeMode: (Boolean) -> Unit,
    onToggleGpsAutoSync: (Boolean) -> Unit,
    onFinishFirstSetup: (agentName: String, userCallName: String) -> Unit,
    modifier: Modifier = Modifier
) {
    val isSignedIn = authState is AuthUiState.SignedIn
    val isLoading = authState is AuthUiState.Loading
    val errorMsg = (authState as? AuthUiState.Error)?.message

    var agentNameInput by rememberSaveable(settings.agentCallName) {
        mutableStateOf(settings.agentCallName.ifBlank { "A.S.U" })
    }
    var userCallInput by rememberSaveable(settings.userCallName) {
        mutableStateOf(settings.userCallName.ifBlank { "Bos" })
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        settings.character.primaryColor.copy(alpha = 0.16f),
                        MaterialTheme.colorScheme.background,
                        MaterialTheme.colorScheme.background
                    )
                )
            )
            .windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 620.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            AndeeOrbAvatar(
                character = settings.character,
                mood = if (isSignedIn) OrbMood.HAPPY else OrbMood.EXCITED,
                isListening = false,
                isSpeaking = false,
                voiceRms = 0f,
                size = 112.dp
            )

            Surface(
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.CloudSync,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = stringResource(R.string.setup_sync_badge),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            Text(
                text = if (!isSignedIn) {
                    stringResource(R.string.setup_title)
                } else {
                    "Konfigurasi Awal Perangkat"
                },
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )

            Text(
                text = if (!isSignedIn) {
                    stringResource(R.string.setup_subtitle)
                } else {
                    "Akun Google tersambung ($signedInEmail). Sesuaikan panggilan serta izin cepat agar ingatan, lokasi GPS, A.S.U Live, dan Orb langsung bekerja."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )

            if (!isSignedIn) {
                Card(
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        SetupFeatureRow(
                            icon = Icons.Filled.CloudSync,
                            title = "Ingatan & Kebiasaan Lintas Perangkat",
                            desc = "Semua catatan memori, skill belajar, dan gaya bicara tersinkron otomatis di semua HP milikmu."
                        )
                        SetupFeatureRow(
                            icon = Icons.Filled.LocationOn,
                            title = "Deteksi Lokasi Otomatis via GPS",
                            desc = "Saat GPS aktif, A.S.U langsung menyesuaikan wilayah & zona waktu tanpa perlu mengetik kode pos."
                        )
                        SetupFeatureRow(
                            icon = Icons.Filled.Security,
                            title = "Mode Aman Perbankan",
                            desc = "Otomatis menyembunyikan Orb dan menjeda pemindaian aksesibilitas saat aplikasi bank/e-wallet dibuka."
                        )
                    }
                }

                val firebaseDiag = remember(firebaseConfigRevision, authState) {
                    com.example.core.lastFirebaseInitDiagnostic
                }
                val bannerError = errorMsg ?: firebaseDiag?.let {
                    "Konfigurasi Firebase belum aktif di APK ini. Jika memakai APK dari GitHub Actions, isi GitHub Secret GOOGLE_SERVICES_JSON lalu build ulang, atau export APK langsung dari AI Studio, atau muat file google-services.json di bawah."
                }
                if (!bannerError.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.75f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = bannerError,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            if (onImportGoogleServicesClick != null &&
                                (firebaseDiag != null || bannerError.contains("google-services.json", ignoreCase = true))
                            ) {
                                OutlinedButton(
                                    onClick = onImportGoogleServicesClick,
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(
                                        1.dp,
                                        MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.45f)
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .minimumInteractiveComponentSize()
                                        .testTag("btn_import_google_services")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.UploadFile,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onErrorContainer,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.size(8.dp))
                                    Text(
                                        text = "Pilih File google-services.json",
                                        color = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                }
                            }
                        }
                    }
                }

                Button(
                    onClick = onGoogleSignInClick,
                    enabled = !isLoading,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .height(54.dp)
                        .testTag("btn_google_sign_in")
                ) {
                    if (isLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                        Spacer(Modifier.size(10.dp))
                        Text("Menghubungkan Akun Google...")
                    } else {
                        Icon(Icons.Filled.Login, contentDescription = null)
                        Spacer(Modifier.size(10.dp))
                        Text(
                            text = stringResource(R.string.setup_sign_in_google),
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                }

                if (onGoogleBrowserSignInClick != null) {
                    OutlinedButton(
                        onClick = onGoogleBrowserSignInClick,
                        enabled = !isLoading,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .testTag("btn_google_sign_in_browser")
                    ) {
                        Text(
                            text = if (!errorMsg.isNullOrBlank()) {
                                "Login Google via Browser (Alternatif POCO / MIUI)"
                            } else {
                                "Gagal setelah pilih akun? Login via Browser"
                            },
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                // Step 2: Initial Device Configuration (Persona + Permissions + Safe Mode)
                Card(
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = "1. Identitas & Panggilan",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        OutlinedTextField(
                            value = agentNameInput,
                            onValueChange = { agentNameInput = it },
                            label = { Text("Nama Panggilan Asisten") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("setup_input_agent_name")
                        )
                        OutlinedTextField(
                            value = userCallInput,
                            onValueChange = { userCallInput = it },
                            label = { Text("A.S.U Memanggilmu") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("setup_input_user_name")
                        )
                    }
                }

                Card(
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "2. Izin & Perlindungan Perangkat Ini",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )

                        SetupPermissionRow(
                            icon = Icons.Filled.LocationOn,
                            title = "Lokasi Otomatis (GPS)",
                            granted = permissionStatus.locationGranted,
                            actionLabel = "Izinkan",
                            onAction = onRequestLocationPermission,
                            testTag = "btn_setup_grant_location"
                        )
                        SetupPermissionRow(
                            icon = Icons.Filled.Mic,
                            title = "Mikrofon (Live & Orb)",
                            granted = permissionStatus.microphoneGranted,
                            actionLabel = "Izinkan",
                            onAction = onRequestMicPermission,
                            testTag = "btn_setup_grant_mic"
                        )
                        SetupPermissionRow(
                            icon = Icons.Filled.Layers,
                            title = "Floating Orb Overlay",
                            granted = permissionStatus.overlayEnabled,
                            actionLabel = "Atur",
                            onAction = onOpenOverlaySettings,
                            testTag = "btn_setup_grant_overlay"
                        )
                        SetupPermissionRow(
                            icon = Icons.Filled.AccessibilityNew,
                            title = "Aksesibilitas Layar",
                            granted = permissionStatus.accessibilityEnabled,
                            actionLabel = "Aktifkan",
                            onAction = onOpenAccessibilitySetup,
                            testTag = "btn_setup_grant_accessibility"
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Mode Aman Perbankan",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = "Sembunyikan Orb & jeda pemindaian saat buka m-banking.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = settings.bankingSafeModeEnabled,
                                onCheckedChange = onToggleBankingSafeMode,
                                modifier = Modifier.testTag("switch_setup_banking_safe")
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Sinkron Lokasi Saat GPS Nyala",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = "Otomatis perbarui kota & zona waktu tanpa kode pos.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = settings.gpsAutoLocationEnabled,
                                onCheckedChange = onToggleGpsAutoSync,
                                modifier = Modifier.testTag("switch_setup_gps_sync")
                            )
                        }
                    }
                }

                Button(
                    onClick = { onFinishFirstSetup(agentNameInput, userCallInput) },
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .height(54.dp)
                        .testTag("btn_finish_first_setup")
                ) {
                    Text(
                        text = "Selesai & Masuk ke A.S.U",
                        style = MaterialTheme.typography.titleMedium
                    )
                }
            }
        }
    }
}

@Composable
private fun SetupFeatureRow(
    icon: ImageVector,
    title: String,
    desc: String
) {
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .padding(8.dp)
                    .size(20.dp)
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = desc,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SetupPermissionRow(
    icon: ImageVector,
    title: String,
    granted: Boolean,
    actionLabel: String,
    onAction: () -> Unit,
    testTag: String
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.48f),
        border = if (granted) BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.55f)) else null,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (granted) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
            }
            if (granted) {
                Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = "$title aktif",
                    tint = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.size(22.dp)
                )
            } else {
                OutlinedButton(
                    onClick = onAction,
                    colors = ButtonDefaults.outlinedButtonColors(),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag(testTag)
                ) {
                    Text(actionLabel)
                }
            }
        }
    }
}
