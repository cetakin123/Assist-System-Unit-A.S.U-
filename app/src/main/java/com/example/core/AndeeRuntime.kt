package com.example.core

import android.content.Context
import com.example.data.AndeeDatabase
import com.example.data.AndeeRepository
import com.example.data.AndeeSettings
import com.example.data.CloudSyncRepository
import com.example.data.GoogleAuthManager
import com.example.data.SettingsRepository
import com.example.device.DetectedNotification
import com.example.device.DeviceCommsController
import com.example.device.DeviceLocationSyncHelper
import com.example.device.GpsLocationSyncResult
import com.example.device.HeadsetAndButtonManager
import com.example.device.PermissionsController
import com.example.device.PostalLocationResult
import com.example.device.TimeLocationReferenceHelper
import com.example.device.VoiceEngine
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Shared runtime container allowing MainActivity, ViewModel, AccessibilityService, and FloatingOrbService
 * to share one live AgentOrchestrator, VoiceEngine, HeadsetAndButtonManager, Auth/CloudSync, and Orb state.
 */
object AndeeRuntime {
    @Volatile
    private var initialized = false

    private lateinit var appContextRef: Context

    private val appScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, t ->
            android.util.Log.e("AndeeRuntime", "Uncaught runtime coroutine error", t)
        }
    )

    lateinit var repository: AndeeRepository
        private set
    lateinit var settingsRepository: SettingsRepository
        private set
    lateinit var permissionsController: PermissionsController
        private set
    lateinit var voiceEngine: VoiceEngine
        private set
    lateinit var headsetAndButtonManager: HeadsetAndButtonManager
        private set
    lateinit var orchestrator: AgentOrchestrator
        private set
    lateinit var geminiLiveEngine: GeminiLiveMaskEngine
        private set
    lateinit var googleAuthManager: GoogleAuthManager
        private set
    lateinit var cloudSyncRepository: CloudSyncRepository
        private set
    lateinit var settingsState: StateFlow<AndeeSettings>
        private set
    val skillLearningRecorder = SkillLearningRecorder()

    private val _isFloatingOrbRunning = MutableStateFlow(false)
    val isFloatingOrbRunning: StateFlow<Boolean> = _isFloatingOrbRunning.asStateFlow()

    private val _isLiveMiniVisorRunning = MutableStateFlow(false)
    val isLiveMiniVisorRunning: StateFlow<Boolean> = _isLiveMiniVisorRunning.asStateFlow()

    private val _isLiveFaceFullscreenVisible = MutableStateFlow(false)
    val isLiveFaceFullscreenVisible: StateFlow<Boolean> = _isLiveFaceFullscreenVisible.asStateFlow()

    private val _isMainUiForeground = MutableStateFlow(false)
    val isMainUiForeground: StateFlow<Boolean> = _isMainUiForeground.asStateFlow()

    private val touchEventSeq = java.util.concurrent.atomic.AtomicLong(0L)
    private val _screenTouchIndicator = MutableStateFlow<ScreenTouchIndicator?>(null)
    val screenTouchIndicator: StateFlow<ScreenTouchIndicator?> = _screenTouchIndicator.asStateFlow()

    fun setFloatingOrbRunning(running: Boolean) {
        _isFloatingOrbRunning.value = running
    }

    fun setLiveMiniVisorRunning(running: Boolean) {
        _isLiveMiniVisorRunning.value = running
    }

    fun setLiveFaceFullscreenVisible(visible: Boolean) {
        _isLiveFaceFullscreenVisible.value = visible
    }

    fun isLiveModeActive(): Boolean {
        val liveConn = if (initialized) {
            geminiLiveEngine.uiState.value.connectionState
        } else {
            GeminiLiveConnectionState.DISCONNECTED
        }
        return _isLiveFaceFullscreenVisible.value ||
            _isLiveMiniVisorRunning.value ||
            com.example.device.LiveMiniVisorService.isLiveStateActive(liveConn)
    }

    fun setMainUiForeground(inForeground: Boolean) {
        _isMainUiForeground.value = inForeground
    }

    fun emitScreenTouchIndicator(
        type: ScreenTouchActionType,
        startX: Float,
        startY: Float,
        endX: Float = startX,
        endY: Float = startY,
        label: String = "",
        durationMs: Long = 450L
    ) {
        val nextId = touchEventSeq.incrementAndGet()
        _screenTouchIndicator.value = ScreenTouchIndicator(
            id = nextId,
            type = type,
            startX = startX,
            startY = startY,
            endX = endX,
            endY = endY,
            label = label.trim().take(34),
            durationMs = durationMs.coerceIn(180L, 2600L),
            timestampMs = System.currentTimeMillis()
        )
    }

    fun clearScreenTouchIndicator() {
        _screenTouchIndicator.value = null
    }

    fun onAccessibilityNotificationDetected(notification: DetectedNotification) {
        if (!initialized) return
        runCatching { orchestrator.onNotificationDetected(notification) }
    }

    fun startCloudSyncForUser(uid: String) {
        if (!initialized) return
        runCatching { cloudSyncRepository.startSyncForUser(uid) }
    }

    suspend fun stopCloudSync() {
        if (!initialized) return
        runCatching { cloudSyncRepository.stopSync() }
    }

    fun ensureInitialized(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val appCtx = context.applicationContext ?: context
            appContextRef = appCtx
            runCatching { ensureAppCheckConfiguredIfUnset(appCtx) }
            val db = AndeeDatabase.getInstance(appCtx)
            repository = AndeeRepository(db)
            settingsRepository = SettingsRepository(appCtx)
            settingsState = settingsRepository.settingsFlow.stateIn(
                scope = appScope,
                started = SharingStarted.Eagerly,
                initialValue = AndeeSettings()
            )
            permissionsController = PermissionsController(appCtx)
            voiceEngine = VoiceEngine(appCtx)
            googleAuthManager = GoogleAuthManager(appCtx)
            cloudSyncRepository = CloudSyncRepository(
                context = appCtx,
                repository = repository,
                settingsRepository = settingsRepository,
                settingsState = settingsState
            )
            val sharedBrain = AgentBrain()
            val comms = DeviceCommsController(
                context = appCtx,
                permissions = permissionsController,
                repository = repository,
                onSpeakRequested = { message ->
                    val s = settingsState.value
                    val ringerProfile = voiceEngine.refreshSystemRingerProfile()
                    val isSilent = SettingsRepository.evaluateEffectiveSilentState(s, ringerProfile).isEffectiveSilent
                    if (!s.sleepModeEnabled && !isSilent) {
                        voiceEngine.speak(
                            text = message,
                            localeTag = s.voiceLocaleTag,
                            rate = s.speechRate,
                            pitch = s.speechPitch,
                            voicePreset = s.voicePreset,
                            customVoiceName = s.customTtsVoiceName
                        )
                    }
                },
                brain = sharedBrain,
                settingsProvider = { settingsState.value },
                onRequestOverlayConfirmation = { title, message, confirmLabel ->
                    orchestrator.requestOverlayConfirmation(title, message, confirmLabel)
                },
                onHeadsetModeCommand = { action, activeSensing ->
                    handleHeadsetModeToolAction(action, activeSensing)
                },
                onSetPostalLocation = { postal, country ->
                    resolveAndSavePostalLocationReference(postal, country)
                },
                onSyncGpsLocation = {
                    syncGpsLocationIfAvailable()
                }
            )
            orchestrator = AgentOrchestrator(
                brain = sharedBrain,
                comms = comms,
                repository = repository,
                permissions = permissionsController,
                voiceEngine = voiceEngine,
                settingsFlow = settingsState,
                skillLearningRecorder = skillLearningRecorder
            )
            geminiLiveEngine = GeminiLiveMaskEngine(
                context = appCtx,
                repository = repository,
                voiceEngine = voiceEngine,
                settingsProvider = { settingsState.value },
                agentBrain = sharedBrain,
                delegateToOrbTask = { taskPrompt ->
                    orchestrator.submitTurnAndAwait(
                        userPrompt = taskPrompt,
                        trigger = TurnTrigger.USER_VOICE
                    )
                },
                onSyncGpsLocation = {
                    syncGpsLocationIfAvailable()
                },
                onHeadsetModeCommand = { action, activeSensing ->
                    handleHeadsetModeToolAction(action, activeSensing)
                },
                onLiveDeviceControlStarted = {
                    com.example.device.LiveMiniVisorService.showForLiveControl(appCtx)
                }
            )
            headsetAndButtonManager = HeadsetAndButtonManager(
                context = appCtx,
                settingsRepository = settingsRepository,
                settingsState = settingsState,
                voiceEngine = voiceEngine,
                permissions = permissionsController,
                onSummonTriggered = { sourceLabel, inlineCmd ->
                    orchestrator.triggerVolumeShortcutVoiceCapture(
                        sourceLabel = sourceLabel,
                        inlineCommand = inlineCmd
                    )
                },
                onHeadsetAnnouncement = { msg ->
                    val s = settingsState.value
                    val ringerProfile = voiceEngine.refreshSystemRingerProfile()
                    if (SettingsRepository.shouldSpeakReplies(s, ringerProfile) && !voiceEngine.isListening.value) {
                        voiceEngine.speak(
                            text = msg,
                            localeTag = s.voiceLocaleTag,
                            rate = s.speechRate,
                            pitch = s.speechPitch,
                            voicePreset = s.voicePreset,
                            customVoiceName = s.customTtsVoiceName
                        )
                    }
                }
            )
            runCatching {
                headsetAndButtonManager.bindBusyStateProvider {
                    orchestrator.isRunning.value ||
                        voiceEngine.isListening.value ||
                        voiceEngine.isSpeaking.value ||
                        geminiLiveEngine.uiState.value.connectionState == GeminiLiveConnectionState.CONNECTING ||
                        geminiLiveEngine.uiState.value.connectionState == GeminiLiveConnectionState.LIVE_LISTENING ||
                        geminiLiveEngine.uiState.value.connectionState == GeminiLiveConnectionState.LIVE_SPEAKING ||
                        geminiLiveEngine.uiState.value.connectionState == GeminiLiveConnectionState.THINKING_TOOL ||
                        orchestrator.screenOverlayState.value !is ScreenControlOverlayState.Hidden
                }
            }
            runCatching {
                DeviceLocationSyncHelper.registerGpsProviderWatcher(appCtx) {
                    permissionsController.refresh()
                    if (settingsState.value.gpsAutoLocationEnabled &&
                        DeviceLocationSyncHelper.hasLocationPermission(appCtx)
                    ) {
                        appScope.launch(Dispatchers.IO) {
                            syncGpsLocationIfAvailable()
                        }
                    }
                }
            }
            initialized = true
        }
    }

    suspend fun syncGpsLocationIfAvailable(): Result<GpsLocationSyncResult> {
        if (!initialized) {
            return Result.failure(IllegalStateException("Runtime belum siap."))
        }
        val res = DeviceLocationSyncHelper.detectCurrentLocation(appContextRef)
        res.onSuccess { gps ->
            settingsRepository.setPostalLocationReference(
                postalCode = "",
                countryCode = gps.countryCode,
                locationSummary = gps.displaySummary,
                timeZoneId = gps.timeZoneId,
                latitude = gps.latitude,
                longitude = gps.longitude,
                source = gps.sourceLabel
            )
            repository.replacePinnedReferenceMemory(
                title = "Referensi Lokasi Pengguna (GPS Otomatis)",
                content = "${gps.displaySummary} (zona ${gps.timeZoneId}, sumber ${gps.sourceLabel}, koordinat ${"%.4f".format(java.util.Locale.US, gps.latitude)}, ${"%.4f".format(java.util.Locale.US, gps.longitude)}).",
                category = "Referensi"
            )
            repository.logTimeline(
                source = "REFERENCE",
                summary = "Lokasi GPS: ${gps.cityOrRegency.ifBlank { gps.displaySummary }}",
                detail = "${gps.displaySummary} (${gps.sourceLabel})",
                status = "OK"
            )
        }
        return res
    }

    private fun handleHeadsetModeToolAction(action: String, activeSensing: Boolean?): String {
        val bt = voiceEngine.bluetoothRouter.refreshStatus()
        val curSettings = settingsState.value
        val norm = action.trim().lowercase()
        val targetEnable = when (norm) {
            "enable", "on", "aktif", "aktifkan", "nyalakan", "true" -> true
            "disable", "off", "mati", "matikan", "nonaktifkan", "false" -> false
            "toggle" -> !curSettings.headsetModeEnabled
            "status", "cek" -> {
                val statusStr = if (curSettings.headsetModeEnabled || (curSettings.headsetActiveSensingEnabled && bt.isHeadsetConnected)) {
                    "aktif"
                } else {
                    "nonaktif"
                }
                val btStr = if (bt.isHeadsetConnected) {
                    "Headset Bluetooth '${bt.deviceName ?: "Tersambung"}' terdeteksi (${if (bt.supportsMic) "mendukung mic" else "audio saja"})."
                } else {
                    "Belum ada headset Bluetooth terhubung."
                }
                val sensingStr = if (curSettings.headsetActiveSensingEnabled) "Active Sensing ON" else "Active Sensing OFF"
                return "Mode Headset saat ini $statusStr ($sensingStr). $btStr"
            }
            else -> !curSettings.headsetModeEnabled
        }

        headsetAndButtonManager.setHeadsetModeManual(
            enable = targetEnable,
            enableActiveSensingToo = activeSensing ?: if (targetEnable) true else null,
            speakFeedback = false
        )

        val sensingNote = when {
            activeSensing == true -> " beserta Active Sensing"
            activeSensing == false -> " (Active Sensing dimatikan)"
            targetEnable -> " dengan Active Sensing"
            else -> ""
        }
        val btDeviceSuffix = if (bt.isHeadsetConnected) {
            " pada ${bt.deviceName ?: "headset Bluetooth"}."
        } else if (targetEnable) {
            ". Aku siap mendeteksi saat headset Bluetooth tersambung."
        } else {
            "."
        }
        return if (targetEnable) {
            "Mode headset$sensingNote diaktifkan$btDeviceSuffix"
        } else {
            "Mode headset dimatikan$btDeviceSuffix"
        }
    }

    suspend fun resolveAndSavePostalLocationReference(
        postalCode: String,
        countryCode: String = "ID"
    ): Result<PostalLocationResult> {
        if (!initialized) {
            return Result.failure(IllegalStateException("Runtime belum siap."))
        }
        val res = TimeLocationReferenceHelper.resolvePostalCodeLocation(postalCode, countryCode)
        res.onSuccess { loc ->
            settingsRepository.setPostalLocationReference(
                postalCode = loc.postalCode,
                countryCode = loc.countryCode,
                locationSummary = loc.displaySummary,
                timeZoneId = loc.inferredTimeZoneId,
                latitude = loc.approximateLat,
                longitude = loc.approximateLon,
                source = loc.sourceLabel
            )
            val coordNote = if (loc.approximateLat != null && loc.approximateLon != null) {
                " | perkiraan: ${loc.approximateLat}, ${loc.approximateLon}"
            } else ""
            repository.replacePinnedReferenceMemory(
                title = "Referensi Lokasi & Kode Pos Pengguna",
                content = "Kode pos ${loc.postalCode} — ${loc.displaySummary} (zona ${loc.inferredTimeZoneId}, sumber ${loc.sourceLabel}, non-GPS$coordNote).",
                category = "Referensi"
            )
            repository.logTimeline(
                source = "REFERENCE",
                summary = "Lokasi Kode Pos: ${loc.postalCode}",
                detail = "${loc.displaySummary} (${loc.sourceLabel})",
                status = "OK"
            )
        }
        return res
    }
}
