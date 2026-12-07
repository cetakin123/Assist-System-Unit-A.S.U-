package com.example.device

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class BluetoothMicStatus(
    val isAvailable: Boolean = false,
    val deviceName: String? = null,
    val isBleAudio: Boolean = false,
    val isRoutedToBluetooth: Boolean = false,
    val isHeadsetConnected: Boolean = false,
    val supportsMic: Boolean = false
)

/**
 * Detects connected Bluetooth headsets (both audio A2DP and microphone-capable HFP SCO / BLE Audio)
 * and routes communication audio to the Bluetooth microphone during SpeechRecognizer capture.
 */
class BluetoothAudioRouter(context: Context) {
    private val audioManager = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _status = MutableStateFlow(BluetoothMicStatus())
    val status: StateFlow<BluetoothMicStatus> = _status.asStateFlow()

    private var savedAudioMode: Int? = null
    private var scoStarted = false
    private var commDeviceActive = false
    private var onStatusChangedListener: ((BluetoothMicStatus, BluetoothMicStatus) -> Unit)? = null

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            refreshStatus()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            refreshStatus()
        }
    }

    init {
        runCatching { audioManager?.registerAudioDeviceCallback(deviceCallback, mainHandler) }
        runCatching { refreshStatus() }
    }

    fun setOnStatusChangedListener(listener: ((previous: BluetoothMicStatus, current: BluetoothMicStatus) -> Unit)?) {
        onStatusChangedListener = listener
    }

    fun refreshStatus(): BluetoothMicStatus {
        val am = audioManager ?: return BluetoothMicStatus().also { _status.value = it }
        return runCatching {
            val prev = _status.value
            val btInput = findBluetoothMicInputDevice(am)
            val btComm = findBluetoothCommunicationDevice(am)
            val btOutput = findBluetoothOutputDevice(am)
            val micDevice = btComm ?: btInput
            val anyHeadsetDevice = micDevice ?: btOutput

            val supportsMic = micDevice != null
            val isHeadsetConnected = anyHeadsetDevice != null
            val deviceName = anyHeadsetDevice?.productName?.toString()?.trim()?.takeIf { it.isNotBlank() }
                ?: if (isHeadsetConnected) "Headset Bluetooth" else null

            val updated = BluetoothMicStatus(
                isAvailable = supportsMic,
                deviceName = deviceName,
                isBleAudio = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    anyHeadsetDevice?.type == AudioDeviceInfo.TYPE_BLE_HEADSET,
                isRoutedToBluetooth = prev.isRoutedToBluetooth && supportsMic,
                isHeadsetConnected = isHeadsetConnected,
                supportsMic = supportsMic
            )
            _status.value = updated
            if (prev.isHeadsetConnected != updated.isHeadsetConnected ||
                prev.supportsMic != updated.supportsMic ||
                prev.deviceName != updated.deviceName
            ) {
                runCatching { onStatusChangedListener?.invoke(prev, updated) }
            }
            updated
        }.getOrElse { _status.value }
    }

    /**
     * Routes communication/recording audio to a connected Bluetooth headset mic if available and enabled.
     * Returns true if Bluetooth routing was activated.
     */
    fun activateBluetoothMicIfAvailable(preferBluetooth: Boolean): Boolean {
        if (!preferBluetooth) return false
        val am = audioManager ?: return false
        val currentStatus = refreshStatus()
        if (!currentStatus.supportsMic) return false

        return runCatching {
            if (savedAudioMode == null) {
                savedAudioMode = am.mode
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val target = findBluetoothCommunicationDevice(am)
                if (target != null) {
                    am.mode = AudioManager.MODE_IN_COMMUNICATION
                    val ok = am.setCommunicationDevice(target)
                    commDeviceActive = ok
                    if (ok) {
                        _status.value = currentStatus.copy(isRoutedToBluetooth = true)
                    }
                    return@runCatching ok
                }
            }
            @Suppress("DEPRECATION")
            if (am.isBluetoothScoAvailableOffCall || currentStatus.supportsMic) {
                am.mode = AudioManager.MODE_IN_COMMUNICATION
                am.startBluetoothSco()
                am.isBluetoothScoOn = true
                scoStarted = true
                _status.value = currentStatus.copy(isRoutedToBluetooth = true)
                true
            } else {
                false
            }
        }.getOrDefault(false)
    }

    fun releaseBluetoothMicRoute() {
        val am = audioManager ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && commDeviceActive) {
                am.clearCommunicationDevice()
                commDeviceActive = false
            }
            if (scoStarted) {
                @Suppress("DEPRECATION")
                am.isBluetoothScoOn = false
                @Suppress("DEPRECATION")
                am.stopBluetoothSco()
                scoStarted = false
            }
            savedAudioMode?.let { prev ->
                am.mode = prev
                savedAudioMode = null
            }
        }
        _status.value = _status.value.copy(isRoutedToBluetooth = false)
    }

    fun release() {
        onStatusChangedListener = null
        releaseBluetoothMicRoute()
        runCatching { audioManager?.unregisterAudioDeviceCallback(deviceCallback) }
    }

    private fun findBluetoothMicInputDevice(am: AudioManager): AudioDeviceInfo? {
        val inputs = runCatching { am.getDevices(AudioManager.GET_DEVICES_INPUTS) }.getOrNull().orEmpty()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            inputs.firstOrNull { it.isSource && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET }?.let { return it }
        }
        return inputs.firstOrNull { it.isSource && it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
    }

    private fun findBluetoothCommunicationDevice(am: AudioManager): AudioDeviceInfo? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        val devices = runCatching { am.availableCommunicationDevices }.getOrNull().orEmpty()
        devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLE_HEADSET }?.let { return it }
        return devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
    }

    private fun findBluetoothOutputDevice(am: AudioManager): AudioDeviceInfo? {
        val outputs = runCatching { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull().orEmpty()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            outputs.firstOrNull { it.isSink && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET }?.let { return it }
        }
        return outputs.firstOrNull {
            it.isSink && (it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
        }
    }
}
