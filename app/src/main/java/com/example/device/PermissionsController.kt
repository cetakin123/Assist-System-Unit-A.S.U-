package com.example.device

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class PermissionStatusSnapshot(
    val accessibilityEnabled: Boolean = false,
    val overlayEnabled: Boolean = false,
    val microphoneGranted: Boolean = false,
    val cameraGranted: Boolean = false,
    val notificationsGranted: Boolean = false,
    val notificationListenerEnabled: Boolean = false,
    val bluetoothGranted: Boolean = true,
    val canInstallPackages: Boolean = true,
    val locationGranted: Boolean = false,
    val gpsProviderEnabled: Boolean = false
) {
    val coreReadyCount: Int
        get() = listOf(
            accessibilityEnabled,
            overlayEnabled,
            microphoneGranted,
            notificationsGranted
        ).count { it }
}

class PermissionsController(private val context: Context) {
    private val _status = MutableStateFlow(readCurrentStatus())
    val status: StateFlow<PermissionStatusSnapshot> = _status.asStateFlow()

    fun refresh() {
        _status.value = readCurrentStatus()
    }

    fun readCurrentStatus(): PermissionStatusSnapshot {
        val fineGranted = runCatching {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        val coarseGranted = runCatching {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

        return PermissionStatusSnapshot(
            accessibilityEnabled = isAccessibilityEnabled(),
            overlayEnabled = runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false),
            microphoneGranted = runCatching {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
            }.getOrDefault(false),
            cameraGranted = runCatching {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.CAMERA
                ) == PackageManager.PERMISSION_GRANTED
            }.getOrDefault(false),
            notificationsGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                runCatching {
                    ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.POST_NOTIFICATIONS
                    ) == PackageManager.PERMISSION_GRANTED
                }.getOrDefault(false)
            } else {
                true
            },
            notificationListenerEnabled = isNotificationListenerEnabled(),
            bluetoothGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching {
                    ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.BLUETOOTH_CONNECT
                    ) == PackageManager.PERMISSION_GRANTED
                }.getOrDefault(false)
            } else {
                true
            },
            canInstallPackages = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(true)
            } else {
                true
            },
            locationGranted = fineGranted || coarseGranted,
            gpsProviderEnabled = isLocationProviderEnabled()
        )
    }

    fun isLocationProviderEnabled(): Boolean {
        return runCatching {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? android.location.LocationManager
                ?: return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                lm.isLocationEnabled
            } else {
                lm.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER) ||
                    lm.isProviderEnabled(android.location.LocationManager.NETWORK_PROVIDER)
            }
        }.getOrDefault(false)
    }

    fun openLocationSettings() {
        runCatching {
            val intent = Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.onFailure {
            openAppInfoForRestrictedSettings()
        }
    }

    fun isAccessibilityEnabled(): Boolean {
        if (AndeeAccessibilityService.isConnected.value) return true
        return runCatching {
            val expected = ComponentName(context, AndeeAccessibilityService::class.java).flattenToString()
            val enabledServices = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            enabledServices.split(':').any { it.equals(expected, ignoreCase = true) }
        }.getOrDefault(false)
    }

    fun isNotificationListenerEnabled(): Boolean {
        return runCatching {
            val expected = ComponentName(context, AndeeNotificationListener::class.java).flattenToString()
            val enabledListeners = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            ) ?: return false
            enabledListeners.split(':').any { it.equals(expected, ignoreCase = true) }
        }.getOrDefault(false)
    }

    fun openAppInfoForRestrictedSettings() {
        runCatching {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    fun openAccessibilitySettings() {
        val serviceComponent = ComponentName(context, AndeeAccessibilityService::class.java).flattenToString()
        val args = android.os.Bundle().apply {
            putString(":settings:fragment_args_key", serviceComponent)
        }
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            putExtra(":settings:fragment_args_key", serviceComponent)
            putExtra(":settings:show_fragment_args", args)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            context.startActivity(intent)
        }.onFailure {
            runCatching {
                val fallback = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(fallback)
            }
        }
    }

    fun openAccessibilitySetupActivity() {
        runCatching {
            val intent = Intent(context, com.example.AccessibilitySetupActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    fun openOverlaySettings() {
        runCatching {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${context.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.onFailure {
            openAppInfoForRestrictedSettings()
        }
    }

    fun openNotificationListenerSettings() {
        runCatching {
            val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.onFailure {
            openAppInfoForRestrictedSettings()
        }
    }

    fun openUnknownAppSourcesSettings() {
        runCatching { GitHubAppUpdater.openUnknownAppSourcesSettings(context) }
    }
}
