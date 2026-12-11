package com.example.device

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.data.awaitTask
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import java.util.Locale
import java.util.TimeZone
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class GpsLocationSyncResult(
    val latitude: Double,
    val longitude: Double,
    val areaOrDistrict: String,
    val cityOrRegency: String,
    val provinceOrState: String,
    val countryCode: String,
    val countryName: String,
    val displaySummary: String,
    val timeZoneId: String,
    val sourceLabel: String
)

sealed interface GpsSyncUiState {
    data object Idle : GpsSyncUiState
    data object Detecting : GpsSyncUiState
    data class Ready(val summary: String, val updatedAtMs: Long) : GpsSyncUiState
    data class GpsOffOrDenied(val reason: String) : GpsSyncUiState
}

object DeviceLocationSyncHelper {
    private const val TAG = "DeviceLocationSync"

    private val _gpsSyncState = MutableStateFlow<GpsSyncUiState>(GpsSyncUiState.Idle)
    val gpsSyncState: StateFlow<GpsSyncUiState> = _gpsSyncState.asStateFlow()

    private var receiverRegistered = false

    fun registerGpsProviderWatcher(
        context: Context,
        onGpsTurnedOn: () -> Unit
    ) {
        if (receiverRegistered) return
        val appCtx = context.applicationContext ?: context
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action == LocationManager.PROVIDERS_CHANGED_ACTION) {
                    if (isGpsEnabled(appCtx)) {
                        onGpsTurnedOn()
                    } else {
                        _gpsSyncState.value = GpsSyncUiState.GpsOffOrDenied(
                            "GPS perangkat dimatikan. Nyalakan GPS untuk sinkronisasi lokasi otomatis."
                        )
                    }
                }
            }
        }
        runCatching {
            val filter = IntentFilter(LocationManager.PROVIDERS_CHANGED_ACTION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appCtx.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                appCtx.registerReceiver(receiver, filter)
            }
            receiverRegistered = true
        }.onFailure { err ->
            Log.w(TAG, "Failed to register GPS provider watcher", err)
        }
    }

    fun hasLocationPermission(context: Context): Boolean {
        val fine = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    fun isGpsEnabled(context: Context): Boolean {
        return runCatching {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
                ?: return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                lm.isLocationEnabled
            } else {
                lm.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                    lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
            }
        }.getOrDefault(false)
    }

    @SuppressLint("MissingPermission")
    suspend fun detectCurrentLocation(context: Context): Result<GpsLocationSyncResult> =
        withContext(Dispatchers.IO) {
            if (!hasLocationPermission(context)) {
                val msg = "Izin lokasi belum diberikan. Ketuk Izinkan Lokasi untuk sinkronisasi GPS otomatis."
                _gpsSyncState.value = GpsSyncUiState.GpsOffOrDenied(msg)
                return@withContext Result.failure(SecurityException(msg))
            }
            if (!isGpsEnabled(context)) {
                val msg = "GPS perangkat sedang mati. Nyalakan GPS agar A.S.U langsung menyinkronkan lokasimu."
                _gpsSyncState.value = GpsSyncUiState.GpsOffOrDenied(msg)
                return@withContext Result.failure(IllegalStateException(msg))
            }

            _gpsSyncState.value = GpsSyncUiState.Detecting
            val location = fetchBestLocation(context)
            if (location == null) {
                val msg = "GPS aktif, namun sinyal koordinat belum tersedia. Pastikan berada di area terbuka lalu coba lagi."
                _gpsSyncState.value = GpsSyncUiState.GpsOffOrDenied(msg)
                return@withContext Result.failure(IllegalStateException(msg))
            }

            val address = reverseGeocodeAddress(context, location.latitude, location.longitude)
            val area = address?.subLocality?.trim().orEmpty()
                .ifBlank { address?.thoroughfare?.trim().orEmpty() }
            val city = address?.subAdminArea?.trim().orEmpty()
                .ifBlank { address?.locality?.trim().orEmpty() }
            val province = address?.adminArea?.trim().orEmpty()
            val countryCode = address?.countryCode?.trim()?.uppercase(Locale.US).orEmpty().ifBlank { "ID" }
            val countryName = address?.countryName?.trim().orEmpty().ifBlank {
                if (countryCode == "ID") "Indonesia" else countryCode
            }

            val summaryParts = listOf(area, city, province, countryName)
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .distinct()
            val displaySummary = if (summaryParts.isNotEmpty()) {
                summaryParts.joinToString(", ")
            } else {
                "Koordinat ${"%.4f".format(Locale.US, location.latitude)}, ${"%.4f".format(Locale.US, location.longitude)}"
            }

            val tzId = TimeZone.getDefault().id
            val result = GpsLocationSyncResult(
                latitude = location.latitude,
                longitude = location.longitude,
                areaOrDistrict = area,
                cityOrRegency = city,
                provinceOrState = province,
                countryCode = countryCode,
                countryName = countryName,
                displaySummary = displaySummary,
                timeZoneId = tzId,
                sourceLabel = "GPS Otomatis (${location.provider ?: "Fused"})"
            )
            _gpsSyncState.value = GpsSyncUiState.Ready(
                summary = displaySummary,
                updatedAtMs = System.currentTimeMillis()
            )
            Result.success(result)
        }

    @SuppressLint("MissingPermission")
    private suspend fun fetchBestLocation(context: Context): Location? {
        val fused = runCatching { LocationServices.getFusedLocationProviderClient(context) }.getOrNull()
        if (fused != null) {
            val tokenSource = CancellationTokenSource()
            val current = withTimeoutOrNull(8_000L) {
                runCatching {
                    fused.getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, tokenSource.token)
                        .awaitTask()
                }.getOrNull()
            }
            if (current != null) return current

            val lastFused = withTimeoutOrNull(3_000L) {
                runCatching { fused.lastLocation.awaitTask() }.getOrNull()
            }
            if (lastFused != null) return lastFused
        }

        val lm = runCatching {
            context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        }.getOrNull() ?: return null
        val providers = listOf(
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER,
            LocationManager.PASSIVE_PROVIDER
        )
        return providers.mapNotNull { provider ->
            runCatching { lm.getLastKnownLocation(provider) }.getOrNull()
        }.maxByOrNull { it.time }
    }

    private suspend fun reverseGeocodeAddress(
        context: Context,
        latitude: Double,
        longitude: Double
    ): Address? {
        if (!Geocoder.isPresent()) return null
        val geocoder = Geocoder(context, Locale("id", "ID"))
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            withTimeoutOrNull(5_000L) {
                suspendCancellableCoroutine { cont ->
                    runCatching {
                        geocoder.getFromLocation(latitude, longitude, 1) { list ->
                            if (cont.isActive) cont.resume(list.firstOrNull())
                        }
                    }.onFailure {
                        if (cont.isActive) cont.resume(null)
                    }
                }
            }
        } else {
            @Suppress("DEPRECATION")
            runCatching { geocoder.getFromLocation(latitude, longitude, 1)?.firstOrNull() }.getOrNull()
        }
    }
}
