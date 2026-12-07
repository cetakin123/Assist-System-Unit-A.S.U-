package com.example.device

import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.os.Build
import android.provider.Settings
import com.example.core.ToolExecutionResult

/**
 * Handles direct Android system controls (Audio/Volume/Ringer, Flashlight Torch)
 * and opens exact Settings Panels / System Settings screens for toggles that Android
 * protects behind user/UI interaction (Wi-Fi, Bluetooth, Display, Battery, Location, etc.).
 */
object SystemControlHelper {

    fun execute(context: Context, action: String, value: String?): ToolExecutionResult {
        val act = action.trim().lowercase()
        val valClean = value?.trim()?.lowercase().orEmpty()

        return when (act) {
            "volume_up" -> adjustVolume(context, AudioManager.ADJUST_RAISE, resolveStream(valClean))
            "volume_down" -> adjustVolume(context, AudioManager.ADJUST_LOWER, resolveStream(valClean))
            "mute" -> adjustVolume(context, AudioManager.ADJUST_MUTE, resolveStream(valClean))
            "unmute" -> adjustVolume(context, AudioManager.ADJUST_UNMUTE, resolveStream(valClean))
            "volume_set", "set_volume" -> setVolumePercent(context, valClean)
            "ringer_mode", "set_ringer" -> setRingerMode(context, valClean)

            "flashlight", "torch", "senter" -> {
                val turnOn = valClean != "off" && valClean != "false" && valClean != "mati" && valClean != "0"
                toggleFlashlight(context, turnOn)
            }
            "flashlight_on", "torch_on", "senter_on" -> toggleFlashlight(context, true)
            "flashlight_off", "torch_off", "senter_off" -> toggleFlashlight(context, false)

            "wifi", "wi-fi" -> openSystemSetting(
                context,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Settings.Panel.ACTION_WIFI else Settings.ACTION_WIFI_SETTINGS,
                Settings.ACTION_WIFI_SETTINGS,
                "Wi-Fi"
            )
            "internet", "data", "mobile_data" -> openSystemSetting(
                context,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Settings.Panel.ACTION_INTERNET_CONNECTIVITY else Settings.ACTION_WIRELESS_SETTINGS,
                Settings.ACTION_WIRELESS_SETTINGS,
                "Internet & Konektivitas"
            )
            "volume_panel" -> openSystemSetting(
                context,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Settings.Panel.ACTION_VOLUME else Settings.ACTION_SOUND_SETTINGS,
                Settings.ACTION_SOUND_SETTINGS,
                "Panel Volume"
            )
            "sound", "audio", "suara" -> openSystemSetting(
                context, Settings.ACTION_SOUND_SETTINGS, Settings.ACTION_SETTINGS, "Suara & Getar"
            )
            "bluetooth" -> openSystemSetting(
                context, Settings.ACTION_BLUETOOTH_SETTINGS, Settings.ACTION_SETTINGS, "Bluetooth"
            )
            "display", "brightness", "kecerahan", "layar" -> openSystemSetting(
                context, Settings.ACTION_DISPLAY_SETTINGS, Settings.ACTION_SETTINGS, "Tampilan & Kecerahan"
            )
            "battery", "battery_saver", "baterai" -> openSystemSetting(
                context, Settings.ACTION_BATTERY_SAVER_SETTINGS, Settings.ACTION_SETTINGS, "Penghemat Baterai"
            )
            "location", "gps", "lokasi" -> openSystemSetting(
                context, Settings.ACTION_LOCATION_SOURCE_SETTINGS, Settings.ACTION_SETTINGS, "Lokasi / GPS"
            )
            "airplane", "pesawat" -> openSystemSetting(
                context, Settings.ACTION_AIRPLANE_MODE_SETTINGS, Settings.ACTION_WIRELESS_SETTINGS, "Mode Pesawat"
            )
            "nfc" -> openSystemSetting(
                context,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Settings.Panel.ACTION_NFC else Settings.ACTION_NFC_SETTINGS,
                Settings.ACTION_NFC_SETTINGS,
                "NFC"
            )
            "hotspot", "tethering" -> openSystemSetting(
                context, Settings.ACTION_WIRELESS_SETTINGS, Settings.ACTION_SETTINGS, "Jaringan & Hotspot"
            )
            "date_time", "waktu", "tanggal" -> openSystemSetting(
                context, Settings.ACTION_DATE_SETTINGS, Settings.ACTION_SETTINGS, "Tanggal & Waktu"
            )
            "language", "bahasa" -> openSystemSetting(
                context, Settings.ACTION_LOCALE_SETTINGS, Settings.ACTION_SETTINGS, "Bahasa & Masukan"
            )
            "apps", "aplikasi" -> openSystemSetting(
                context, Settings.ACTION_APPLICATION_SETTINGS, Settings.ACTION_SETTINGS, "Daftar Aplikasi"
            )
            "storage", "penyimpanan" -> openSystemSetting(
                context, Settings.ACTION_INTERNAL_STORAGE_SETTINGS, Settings.ACTION_SETTINGS, "Penyimpanan"
            )
            "security", "keamanan" -> openSystemSetting(
                context, Settings.ACTION_SECURITY_SETTINGS, Settings.ACTION_SETTINGS, "Keamanan"
            )
            "developer", "opsi_pengembang" -> openSystemSetting(
                context, Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS, Settings.ACTION_SETTINGS, "Opsi Pengembang"
            )
            "settings", "pengaturan" -> openSystemSetting(
                context, Settings.ACTION_SETTINGS, Settings.ACTION_SETTINGS, "Pengaturan Sistem"
            )

            else -> ToolExecutionResult.Failure(
                "Aksi sistem '$action' tidak dikenali. Gunakan: volume_up, volume_down, volume_set, mute, unmute, ringer_mode, flashlight_on/off, wifi, internet, bluetooth, sound, volume_panel, display, battery, location, airplane, nfc, hotspot, date_time, language, apps, storage, security, settings."
            )
        }
    }

    private fun resolveStream(raw: String): Int {
        return when (raw) {
            "ring", "dering" -> AudioManager.STREAM_RING
            "alarm" -> AudioManager.STREAM_ALARM
            "notification", "notif", "notifikasi" -> AudioManager.STREAM_NOTIFICATION
            else -> AudioManager.STREAM_MUSIC
        }
    }

    private fun adjustVolume(context: Context, direction: Int, stream: Int): ToolExecutionResult {
        return runCatching {
            val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            audio.adjustStreamVolume(stream, direction, AudioManager.FLAG_SHOW_UI)
            val current = audio.getStreamVolume(stream)
            val max = audio.getStreamMaxVolume(stream).coerceAtLeast(1)
            val pct = (current * 100) / max
            ToolExecutionResult.Success("Volume disesuaikan (level saat ini: $pct%).")
        }.getOrElse { err ->
            ToolExecutionResult.Failure("Gagal mengatur volume: ${err.localizedMessage ?: "izin ditolak"}")
        }
    }

    private fun setVolumePercent(context: Context, rawValue: String): ToolExecutionResult {
        val digits = rawValue.filter { it.isDigit() }.toIntOrNull()
            ?: return ToolExecutionResult.Failure("Nilai persentase volume (0-100) tidak valid: '$rawValue'.")
        val clampedPct = digits.coerceIn(0, 100)
        return runCatching {
            val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val stream = AudioManager.STREAM_MUSIC
            val max = audio.getStreamMaxVolume(stream)
            val targetIndex = ((clampedPct / 100f) * max).toInt().coerceIn(0, max)
            audio.setStreamVolume(stream, targetIndex, AudioManager.FLAG_SHOW_UI)
            ToolExecutionResult.Success("Volume media diatur ke $clampedPct% ($targetIndex/$max).")
        }.getOrElse { err ->
            ToolExecutionResult.Failure("Gagal mengatur volume: ${err.localizedMessage ?: "ditolak sistem"}")
        }
    }

    private fun setRingerMode(context: Context, modeStr: String): ToolExecutionResult {
        val targetMode = when (modeStr) {
            "vibrate", "getar" -> AudioManager.RINGER_MODE_VIBRATE
            "silent", "hening", "diam" -> AudioManager.RINGER_MODE_SILENT
            "normal", "ring", "dering" -> AudioManager.RINGER_MODE_NORMAL
            else -> return ToolExecutionResult.Failure("Mode dering tidak valid: '$modeStr' (gunakan normal | vibrate | silent).")
        }
        return runCatching {
            val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            audio.ringerMode = targetMode
            ToolExecutionResult.Success("Mode dering perangkat diubah ke '$modeStr'.")
        }.getOrElse { err ->
            openSystemSetting(context, Settings.ACTION_SOUND_SETTINGS, Settings.ACTION_SETTINGS, "Suara & Dering")
            ToolExecutionResult.Failure("Tidak bisa mengubah mode Dering langsung (${err.localizedMessage}); membuka Pengaturan Suara agar bisa diatur.")
        }
    }

    private fun toggleFlashlight(context: Context, turnOn: Boolean): ToolExecutionResult {
        return runCatching {
            val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val cameraId = cameraManager.cameraIdList.firstOrNull { id ->
                cameraManager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return ToolExecutionResult.Failure("Perangkat ini tidak memiliki lampu flash/senter.")

            cameraManager.setTorchMode(cameraId, turnOn)
            ToolExecutionResult.Success(if (turnOn) "Senter (flashlight) dinyalakan." else "Senter (flashlight) dimatikan.")
        }.getOrElse { err ->
            ToolExecutionResult.Failure("Gagal mengontrol senter: ${err.localizedMessage ?: "kamera sedang digunakan"}")
        }
    }

    private fun openSystemSetting(
        context: Context,
        primaryAction: String,
        fallbackAction: String,
        label: String
    ): ToolExecutionResult {
        val launched = runCatching {
            val intent = Intent(primaryAction).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            context.startActivity(intent)
            true
        }.getOrElse {
            runCatching {
                val fallback = Intent(fallbackAction).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                context.startActivity(fallback)
                true
            }.getOrDefault(false)
        }
        return if (launched) {
            ToolExecutionResult.Success("Membuka pengaturan $label di layar.")
        } else {
            ToolExecutionResult.Failure("Tidak dapat membuka pengaturan $label.")
        }
    }
}
