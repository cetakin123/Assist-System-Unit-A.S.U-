package com.example.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.BuildConfig
import com.example.core.AndeeRuntime
import com.example.core.AudioAndSleepEffectiveState
import com.example.core.BrainMode
import com.example.core.ButtonPressType
import com.example.core.ButtonRecordingState
import com.example.core.ExecutionSafetyMode
import com.example.core.FloatingOrbMenuLayout
import com.example.core.GeminiLiveUiState
import com.example.core.HeadsetModeStatus
import com.example.core.OrbCharacter
import com.example.core.OrbMood
import com.example.core.OverlayDecision
import com.example.core.RecordedButtonCandidate
import com.example.core.ScreenControlOverlayState
import com.example.core.SkillLearningState
import com.example.core.SystemRingerProfile
import com.example.core.TurnTrigger
import com.example.core.VoicePreset
import com.example.data.AgentSkillEntity
import com.example.data.AndeeSettings
import com.example.data.AuthUiState
import com.example.data.CloudSyncStatus
import com.example.data.MemoryNoteEntity
import com.example.data.ScheduledTaskEntity
import com.example.data.SettingsBackupCodec
import com.example.data.SettingsRepository
import com.example.data.TimelineEventEntity
import com.example.data.VaultSecretEntity
import com.example.device.AndeeAccessibilityService
import com.example.device.ApkInstallOutcome
import com.example.device.AppLaunchResult
import com.example.device.AppLauncherHelper
import com.example.device.BluetoothMicStatus
import com.example.device.DetectedNotification
import com.example.device.DeviceLocationSyncHelper
import com.example.device.FloatingOrbService
import com.example.device.GitHubAppUpdater
import com.example.device.GitHubReleaseInfo
import com.example.device.GitHubRepoSummary
import com.example.device.GpsSyncUiState
import com.example.device.InstalledAppInfo
import com.example.device.NotificationActionHub
import com.example.device.PermissionStatusSnapshot
import com.example.device.SensitiveAppGuard
import com.example.device.TtsVoiceInfo
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AndeeViewModel(application: Application) : AndroidViewModel(application) {

    init {
        AndeeRuntime.ensureInitialized(application)
    }

    private val bgExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        android.util.Log.e("AndeeViewModel", "Unhandled background coroutine exception", throwable)
    }

    private val repository = AndeeRuntime.repository
    private val settingsRepo = AndeeRuntime.settingsRepository
    val permissionsController = AndeeRuntime.permissionsController
    val voiceEngine = AndeeRuntime.voiceEngine
    val orchestrator = AndeeRuntime.orchestrator

    val settings: StateFlow<AndeeSettings> = AndeeRuntime.settingsState
    val permissionStatus: StateFlow<PermissionStatusSnapshot> = permissionsController.status
    val isFloatingOrbRunning: StateFlow<Boolean> = AndeeRuntime.isFloatingOrbRunning
    val latestNotification: StateFlow<DetectedNotification?> = NotificationActionHub.latestNotification
    val detectedNotifications: StateFlow<List<DetectedNotification>> = NotificationActionHub.notifications

    val currentMood = orchestrator.currentMood
    val isRunning = orchestrator.isRunning
    val statusBanner = orchestrator.statusBanner
    val messages = orchestrator.messages

    val isListening = voiceEngine.isListening
    val isSpeaking = voiceEngine.isSpeaking
    val ttsReady = voiceEngine.ttsReady
    val voiceError = voiceEngine.voiceError
    val partialTranscript = voiceEngine.partialTranscript
    val voiceRms = voiceEngine.voiceRmsNormalized
    val availableTtsVoices: StateFlow<List<TtsVoiceInfo>> = voiceEngine.availableVoices
    val bluetoothMicStatus: StateFlow<BluetoothMicStatus> = voiceEngine.bluetoothMicStatus
    val systemRingerProfile: StateFlow<SystemRingerProfile> = voiceEngine.systemRingerProfile
    val effectiveSilentState: StateFlow<AudioAndSleepEffectiveState> = combine(
        settings,
        systemRingerProfile
    ) { s, ringer ->
        SettingsRepository.evaluateEffectiveSilentState(s, ringer)
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        SettingsRepository.evaluateEffectiveSilentState(settings.value, systemRingerProfile.value)
    )
    val headsetModeStatus: StateFlow<HeadsetModeStatus> = AndeeRuntime.headsetAndButtonManager.headsetStatus
    val buttonRecordingState: StateFlow<ButtonRecordingState> = AndeeRuntime.headsetAndButtonManager.recordingState
    val screenOverlayState: StateFlow<ScreenControlOverlayState> = orchestrator.screenOverlayState
    val learningState: StateFlow<SkillLearningState> = orchestrator.learningState
    val geminiLiveState: StateFlow<GeminiLiveUiState> = AndeeRuntime.geminiLiveEngine.uiState
    val authState: StateFlow<AuthUiState> = AndeeRuntime.googleAuthManager.authState
    val cloudSyncStatus: StateFlow<CloudSyncStatus> = AndeeRuntime.cloudSyncRepository.status
    val gpsSyncState: StateFlow<GpsSyncUiState> = DeviceLocationSyncHelper.gpsSyncState
    val activeProtectedPackage: StateFlow<String?> = SensitiveAppGuard.activeProtectedPackage
    val manualSafePaused: StateFlow<Boolean> = SensitiveAppGuard.manualSafePaused

    val memories: StateFlow<List<MemoryNoteEntity>> = repository.memories
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val vaultSecrets: StateFlow<List<VaultSecretEntity>> = repository.vaultSecrets
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val timelineEvents: StateFlow<List<TimelineEventEntity>> = repository.timelineEvents
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val scheduledTasks: StateFlow<List<ScheduledTaskEntity>> = repository.scheduledTasks
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val skills: StateFlow<List<AgentSkillEntity>> = repository.skills
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _installedApps = MutableStateFlow<List<InstalledAppInfo>>(emptyList())
    val installedApps: StateFlow<List<InstalledAppInfo>> = _installedApps

    private val _personalizationSavedMessage = MutableStateFlow<String?>(null)
    val personalizationSavedMessage: StateFlow<String?> = _personalizationSavedMessage

    private val _githubUpdateState = MutableStateFlow<GitHubUpdateUiState>(GitHubUpdateUiState.Idle)
    val githubUpdateState: StateFlow<GitHubUpdateUiState> = _githubUpdateState
    private var pendingDownloadedApk: File? = null
    private var lastAutoUpdateCheckMs: Long = 0L
    private var lastAutoCheckedRepo: String = ""
    private var autoUpdateCheckJob: Job? = null

    private val _geminiTestStatus =
        MutableStateFlow<CustomEndpointUiStatus>(CustomEndpointUiStatus.Idle)
    val geminiTestStatus: StateFlow<CustomEndpointUiStatus> = _geminiTestStatus

    private val _customEndpointStatus =
        MutableStateFlow<CustomEndpointUiStatus>(CustomEndpointUiStatus.Idle)
    val customEndpointStatus: StateFlow<CustomEndpointUiStatus> = _customEndpointStatus

    private val _detectedModels = MutableStateFlow<List<String>>(
        SettingsRepository.suggestModelsForUrl("https://api.openai.com/v1/chat/completions")
    )
    val detectedModels: StateFlow<List<String>> = _detectedModels

    private val _isDetectingModels = MutableStateFlow(false)
    val isDetectingModels: StateFlow<Boolean> = _isDetectingModels

    private val _modelsDetectionNote = MutableStateFlow<String?>(null)
    val modelsDetectionNote: StateFlow<String?> = _modelsDetectionNote

    private var detectModelsJob: Job? = null

    private val _settingsBackupStatus =
        MutableStateFlow<SettingsBackupUiStatus>(SettingsBackupUiStatus.Idle)
    val settingsBackupStatus: StateFlow<SettingsBackupUiStatus> = _settingsBackupStatus

    private val _settingsImportRevision = MutableStateFlow(0)
    val settingsImportRevision: StateFlow<Int> = _settingsImportRevision

    init {
        viewModelScope.launch(Dispatchers.IO + bgExceptionHandler) {
            _installedApps.value = runCatching {
                AppLauncherHelper.getInstalledLauncherApps(application)
            }.getOrDefault(emptyList())
        }
        viewModelScope.launch(bgExceptionHandler) {
            AndeeRuntime.settingsState.collect { current ->
                runCatching {
                    val parsed = GitHubAppUpdater.parseGitHubRepoInput(current.githubRepoOrUser)
                    if (parsed != null) {
                        val repoKey = "${parsed.first}/${parsed.second}"
                        if (!repoKey.equals(lastAutoCheckedRepo, ignoreCase = true)) {
                            autoCheckGitHubUpdateIfConfigured(force = false)
                        }
                    }
                }
            }
        }
    }

    fun refreshInstalledApps() {
        viewModelScope.launch(Dispatchers.IO) {
            _installedApps.value = runCatching {
                AppLauncherHelper.getInstalledLauncherApps(getApplication())
            }.getOrDefault(emptyList())
        }
    }

    fun refreshPermissions() {
        permissionsController.refresh()
    }

    fun sendCommand(text: String) {
        orchestrator.submitTurn(text, TurnTrigger.USER_TEXT)
    }

    fun startVoiceInput(onMicrophonePermissionNeeded: () -> Unit) {
        orchestrator.startVoiceTurn(onMicrophonePermissionNeeded)
    }

    fun stopAllActions() {
        orchestrator.stopCurrentExecution()
    }

    fun startGeminiLiveSession(onPermissionNeeded: () -> Unit) {
        AndeeRuntime.geminiLiveEngine.startSession(
            overrideVoiceName = settings.value.geminiLiveVoiceName,
            onPermissionNeeded = onPermissionNeeded
        )
    }

    fun stopGeminiLiveSession() {
        AndeeRuntime.geminiLiveEngine.stopSession()
    }

    fun toggleGeminiLiveMute() {
        AndeeRuntime.geminiLiveEngine.toggleMute()
    }

    fun sendGeminiLiveText(text: String) {
        AndeeRuntime.geminiLiveEngine.sendTextMessage(text)
    }

    fun setGeminiLiveVoice(voiceName: String) {
        viewModelScope.launch {
            settingsRepo.setGeminiLiveVoiceName(voiceName)
            AndeeRuntime.geminiLiveEngine.restartWithVoice(voiceName)
        }
    }

    fun setLiveCameraEnabled(enabled: Boolean) {
        AndeeRuntime.geminiLiveEngine.setCameraEnabled(enabled)
    }

    fun toggleLiveCameraFacing() {
        AndeeRuntime.geminiLiveEngine.toggleCameraFacing()
    }

    fun updateLiveCameraFrame(jpegBytes: ByteArray) {
        AndeeRuntime.geminiLiveEngine.updateCameraFrame(jpegBytes)
    }

    fun analyzeLiveCameraNow() {
        AndeeRuntime.geminiLiveEngine.analyzeCurrentCameraFrame()
    }

    fun previewMood(mood: OrbMood) {
        orchestrator.setMood(mood)
    }

    fun toggleFloatingOrb(enable: Boolean) {
        val ctx = getApplication<Application>()
        if (enable) {
            if (permissionsController.readCurrentStatus().overlayEnabled) {
                FloatingOrbService.start(ctx)
            } else {
                permissionsController.openOverlaySettings()
            }
        } else {
            FloatingOrbService.stop(ctx)
        }
    }

    fun selectCharacter(character: OrbCharacter) {
        viewModelScope.launch { settingsRepo.setCharacter(character) }
    }

    fun setAutoSpeak(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setAutoSpeak(enabled) }
    }

    fun setAutoSummarizeNotifications(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setAutoSummarizeNotifications(enabled) }
    }

    fun setAutoSpeakNotificationSummaries(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setAutoSpeakNotificationSummaries(enabled) }
    }

    fun startVoiceNotificationReply(
        notification: DetectedNotification,
        onMicrophonePermissionNeeded: () -> Unit
    ) {
        orchestrator.startVoiceNotificationReply(notification, onMicrophonePermissionNeeded)
    }

    fun executeNotificationQuickAction(action: String, notification: DetectedNotification) {
        orchestrator.submitTurn(
            userPrompt = "Jalankan aksi '$action' pada notifikasi id ${notification.id} dari ${notification.title} (${notification.appName})",
            trigger = TurnTrigger.USER_TEXT
        )
    }

    fun setVoiceLocale(tag: String) {
        voiceEngine.refreshAvailableVoices(tag)
        viewModelScope.launch { settingsRepo.setVoiceLocale(tag) }
    }

    fun setSpeechRate(rate: Float) {
        viewModelScope.launch { settingsRepo.setSpeechRate(rate) }
    }

    fun setSpeechPitch(pitch: Float) {
        viewModelScope.launch { settingsRepo.setSpeechPitch(pitch) }
    }

    fun setVoicePreset(preset: VoicePreset) {
        viewModelScope.launch { settingsRepo.setVoicePreset(preset) }
    }

    fun setCustomTtsVoiceName(voiceName: String) {
        viewModelScope.launch { settingsRepo.setCustomTtsVoiceName(voiceName) }
    }

    fun refreshTtsVoices() {
        voiceEngine.refreshAvailableVoices(settings.value.voiceLocaleTag)
    }

    fun openInstallTtsDataSettings() {
        voiceEngine.openInstallTtsDataSettings()
    }

    fun setOrbScale(scale: Float) {
        viewModelScope.launch { settingsRepo.setOrbScale(scale) }
    }

    fun setFloatingOrbMenuLayout(layout: FloatingOrbMenuLayout) {
        viewModelScope.launch { settingsRepo.setFloatingOrbMenuLayout(layout) }
    }

    fun setAutoShowOrbWhenAppHidden(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setAutoShowOrbWhenAppHidden(enabled) }
    }

    fun toggleLearningMode() {
        orchestrator.toggleFloatingLearningMode()
    }

    fun clearPersonalizationSavedMessage() {
        _personalizationSavedMessage.value = null
    }

    fun savePersonalization(
        agentCallName: String,
        userCallName: String,
        languageStyle: String,
        behaviorPersonality: String
    ) {
        viewModelScope.launch {
            settingsRepo.setPersonalization(
                agentCallName = agentCallName,
                userCallName = userCallName,
                languageStyle = languageStyle,
                behaviorPersonality = behaviorPersonality
            )
            val cleanAgent = agentCallName.trim().ifBlank { "A.S.U" }
            val cleanUser = userCallName.trim().ifBlank { "Bos" }
            _personalizationSavedMessage.value = "Tersimpan: $cleanAgent siap memanggilmu '$cleanUser'."
        }
    }

    private val _firebaseConfigRevision = MutableStateFlow(0)
    val firebaseConfigRevision: StateFlow<Int> = _firebaseConfigRevision

    fun clearAuthError() {
        AndeeRuntime.googleAuthManager.clearError()
    }

    fun importGoogleServicesJsonFromUri(uri: Uri, onResult: (Result<String>) -> Unit) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val resolver = getApplication<Application>().contentResolver
                    val rawJson = resolver.openInputStream(uri)?.use { input ->
                        input.bufferedReader(Charsets.UTF_8).readText()
                    } ?: throw IllegalStateException("Tidak dapat membaca file yang dipilih.")
                    com.example.core.importGoogleServicesJson(getApplication(), rawJson).getOrThrow()
                }
            }
            if (res.isSuccess) {
                AndeeRuntime.googleAuthManager.clearError()
                AndeeRuntime.googleAuthManager.refreshCurrentUser()
                _firebaseConfigRevision.value = _firebaseConfigRevision.value + 1
            }
            onResult(res)
        }
    }

    fun refreshAuthUser() {
        AndeeRuntime.googleAuthManager.refreshCurrentUser()
    }

    private var autoSignInJob: Job? = null

    fun attemptAutoSignIn(activityContext: Context) {
        autoSignInJob?.cancel()
        autoSignInJob = viewModelScope.launch {
            val res = AndeeRuntime.googleAuthManager.attemptAutoSignIn(activityContext)
            res.getOrNull()?.let { user ->
                AndeeRuntime.startCloudSyncForUser(user.uid)
            }
        }
    }

    fun signInWithGoogle(
        activityContext: Context,
        onLaunchLegacySignInIntent: ((android.content.Intent) -> Unit)? = null
    ) {
        autoSignInJob?.cancel()
        viewModelScope.launch {
            val res = AndeeRuntime.googleAuthManager.signInWithGoogle(
                activityContext = activityContext,
                onLaunchLegacySignInIntent = onLaunchLegacySignInIntent
            )
            res.getOrNull()?.let { user ->
                AndeeRuntime.startCloudSyncForUser(user.uid)
                if (settings.value.gpsAutoLocationEnabled) {
                    launch(Dispatchers.IO + bgExceptionHandler) {
                        AndeeRuntime.syncGpsLocationIfAvailable()
                    }
                }
            }
        }
    }

    fun handleLegacyGoogleSignInResult(resultCode: Int, data: android.content.Intent?) {
        viewModelScope.launch {
            val res = AndeeRuntime.googleAuthManager.handleLegacyGoogleSignInResult(resultCode, data)
            res.getOrNull()?.let { user ->
                AndeeRuntime.startCloudSyncForUser(user.uid)
                if (settings.value.gpsAutoLocationEnabled) {
                    launch(Dispatchers.IO + bgExceptionHandler) {
                        AndeeRuntime.syncGpsLocationIfAvailable()
                    }
                }
            }
        }
    }

    fun signOut() {
        viewModelScope.launch {
            AndeeRuntime.googleAuthManager.signOut {
                AndeeRuntime.stopCloudSync()
            }
        }
    }

    fun finishFirstSetup(agentName: String, userCallName: String) {
        viewModelScope.launch {
            val current = settings.value
            settingsRepo.setPersonalization(
                agentCallName = agentName,
                userCallName = userCallName,
                languageStyle = current.languageStyle,
                behaviorPersonality = current.behaviorPersonality
            )
            settingsRepo.setFirstSetupCompleted(true)
            val uid = runCatching { Firebase.auth.currentUser?.uid }.getOrNull()
            if (uid != null) {
                AndeeRuntime.startCloudSyncForUser(uid)
                AndeeRuntime.cloudSyncRepository.pushPreferencesNow()
            }
            if (current.gpsAutoLocationEnabled && DeviceLocationSyncHelper.hasLocationPermission(getApplication())) {
                launch(Dispatchers.IO + bgExceptionHandler) {
                    AndeeRuntime.syncGpsLocationIfAvailable()
                }
            }
        }
    }

    fun triggerCloudSyncNow() {
        AndeeRuntime.cloudSyncRepository.triggerManualSync()
    }

    fun syncGpsLocationNow() {
        viewModelScope.launch(Dispatchers.IO + bgExceptionHandler) {
            permissionsController.refresh()
            AndeeRuntime.syncGpsLocationIfAvailable()
        }
    }

    fun setBankingSafeModeEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepo.setBankingSafeModeEnabled(enabled)
            if (!enabled) {
                SensitiveAppGuard.setManualSafePaused(false)
                FloatingOrbService.setTemporarilyHiddenForSensitiveApp(false)
            }
        }
    }

    fun setGpsAutoLocationEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepo.setGpsAutoLocationEnabled(enabled)
            if (enabled && DeviceLocationSyncHelper.hasLocationPermission(getApplication())) {
                launch(Dispatchers.IO + bgExceptionHandler) {
                    AndeeRuntime.syncGpsLocationIfAvailable()
                }
            }
        }
    }

    fun setCustomSensitivePackages(raw: String) {
        viewModelScope.launch {
            settingsRepo.setCustomSensitivePackages(raw)
        }
    }

    fun pauseAccessibilityForBanking() {
        AndeeAccessibilityService.pauseAndDisableForBankingSafeMode()
        permissionsController.refresh()
    }

    fun resumeFromBankingPause() {
        SensitiveAppGuard.setManualSafePaused(false)
        FloatingOrbService.setTemporarilyHiddenForSensitiveApp(false)
        if (!permissionsController.isAccessibilityEnabled()) {
            permissionsController.openAccessibilitySetupActivity()
        }
        permissionsController.refresh()
    }

    fun setVolumeShortcutEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setVolumeShortcutEnabled(enabled) }
    }

    fun setScreenControlOverlayEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setScreenControlOverlayEnabled(enabled) }
    }

    fun setPreferBluetoothMic(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setPreferBluetoothMic(enabled) }
    }

    fun setContinuousFollowUpConfirmEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setContinuousFollowUpConfirmEnabled(enabled) }
    }

    fun setFollowUpMicTimeoutSeconds(seconds: Int) {
        viewModelScope.launch { settingsRepo.setFollowUpMicTimeoutSeconds(seconds) }
    }

    fun refreshSystemRingerProfile() {
        voiceEngine.refreshSystemRingerProfile()
    }

    fun setSleepModeEnabled(enabled: Boolean) {
        if (enabled) {
            AndeeRuntime.geminiLiveEngine.stopSession()
        }
        viewModelScope.launch { settingsRepo.setSleepModeEnabled(enabled) }
    }

    fun setSilentModeEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setSilentModeEnabled(enabled) }
    }

    fun setFollowSystemSilentProfile(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setFollowSystemSilentProfile(enabled) }
    }

    fun refreshBluetoothMicStatus() {
        voiceEngine.bluetoothRouter.refreshStatus()
        AndeeRuntime.headsetAndButtonManager.refreshAndSync()
    }

    fun toggleHeadsetMode(enable: Boolean) {
        AndeeRuntime.headsetAndButtonManager.setHeadsetModeManual(
            enable = enable,
            enableActiveSensingToo = if (enable) null else null,
            speakFeedback = false
        )
    }

    fun setHeadsetActiveSensingEnabled(enabled: Boolean) {
        AndeeRuntime.headsetAndButtonManager.setActiveSensingEnabled(enabled)
    }

    fun startButtonRecording() {
        AndeeRuntime.headsetAndButtonManager.startButtonRecording()
    }

    fun stopButtonRecording() {
        AndeeRuntime.headsetAndButtonManager.stopButtonRecording()
    }

    fun saveRecordedButtonRemap(candidate: RecordedButtonCandidate) {
        AndeeRuntime.headsetAndButtonManager.saveCandidateAsRemap(candidate)
    }

    fun applyPresetButtonRemap(
        keyCode: Int,
        keyLabel: String,
        pressType: ButtonPressType,
        tapCount: Int
    ) {
        AndeeRuntime.headsetAndButtonManager.saveManualPresetRemap(keyCode, keyLabel, pressType, tapCount)
    }

    fun resetButtonRemapToDefault() {
        AndeeRuntime.headsetAndButtonManager.resetRemapToDefault()
    }

    fun finishTaskConfirmation() {
        orchestrator.finishTaskConfirmation(announce = false)
    }

    fun continueTaskWithVoice() {
        orchestrator.triggerOverlayVoiceFollowUp()
    }

    fun submitTaskFollowUpText(instruction: String) {
        orchestrator.resolveOverlayConfirmation(OverlayDecision.FollowUpInstruction(instruction))
    }

    fun triggerVolumeShortcutTest() {
        val activeTrigger = settings.value.remappedButton.formatSummary()
        orchestrator.triggerVolumeShortcutVoiceCapture(sourceLabel = activeTrigger)
    }

    fun autoCheckGitHubUpdateIfConfigured(force: Boolean = false) {
        val currentState = _githubUpdateState.value
        if (currentState is GitHubUpdateUiState.Checking ||
            currentState is GitHubUpdateUiState.DiscoveringRepos ||
            currentState is GitHubUpdateUiState.RepoListReady ||
            currentState is GitHubUpdateUiState.Downloading ||
            currentState is GitHubUpdateUiState.NeedsUnknownSourcePermission ||
            currentState is GitHubUpdateUiState.SignatureMismatch ||
            currentState is GitHubUpdateUiState.InstallerOpened
        ) {
            return
        }

        val currentSettings = settings.value
        val parsedRepo = GitHubAppUpdater.parseGitHubRepoInput(currentSettings.githubRepoOrUser) ?: return
        val (owner, repo) = parsedRepo
        val repoKey = "$owner/$repo"
        val now = System.currentTimeMillis()
        if (!force &&
            repoKey.equals(lastAutoCheckedRepo, ignoreCase = true) &&
            now - lastAutoUpdateCheckMs < 60_000L
        ) {
            return
        }

        lastAutoCheckedRepo = repoKey
        lastAutoUpdateCheckMs = now
        autoUpdateCheckJob?.cancel()
        autoUpdateCheckJob = viewModelScope.launch {
            GitHubAppUpdater.fetchLatestRelease(
                owner = owner,
                repo = repo,
                localVersionName = BuildConfig.VERSION_NAME,
                localVersionCode = BuildConfig.VERSION_CODE.toLong(),
                token = currentSettings.githubAccessToken.trim()
            ).onSuccess { release ->
                val active = _githubUpdateState.value
                if (active is GitHubUpdateUiState.Idle ||
                    active is GitHubUpdateUiState.ReleaseReady ||
                    active is GitHubUpdateUiState.Error
                ) {
                    if (release.isUpdateAvailable) {
                        _githubUpdateState.value = GitHubUpdateUiState.ReleaseReady(release)
                    } else if (active is GitHubUpdateUiState.ReleaseReady) {
                        _githubUpdateState.value = GitHubUpdateUiState.Idle
                    }
                }
            }
        }
    }

    fun dismissGitHubUpdateBanner() {
        if (_githubUpdateState.value is GitHubUpdateUiState.ReleaseReady ||
            _githubUpdateState.value is GitHubUpdateUiState.SignatureMismatch ||
            _githubUpdateState.value is GitHubUpdateUiState.InstallerOpened
        ) {
            _githubUpdateState.value = GitHubUpdateUiState.Idle
        }
    }

    fun checkGitHubUpdate(repoOrUserInput: String, tokenInput: String) {
        val cleanInput = repoOrUserInput.trim()
        val cleanToken = tokenInput.trim()
        if (cleanInput.isEmpty()) {
            _githubUpdateState.value = GitHubUpdateUiState.Error(
                "Masukkan akun GitHub (contoh: username atau username/repo)."
            )
            return
        }

        viewModelScope.launch {
            settingsRepo.setGitHubConfig(cleanInput, cleanToken)
            val parsedRepo = GitHubAppUpdater.parseGitHubRepoInput(cleanInput)
            if (parsedRepo != null) {
                val (owner, repo) = parsedRepo
                _githubUpdateState.value = GitHubUpdateUiState.Checking("Memeriksa rilis $owner/$repo...")
                GitHubAppUpdater.fetchLatestRelease(
                    owner = owner,
                    repo = repo,
                    localVersionName = BuildConfig.VERSION_NAME,
                    localVersionCode = BuildConfig.VERSION_CODE.toLong(),
                    token = cleanToken
                ).fold(
                    onSuccess = { release ->
                        _githubUpdateState.value = GitHubUpdateUiState.ReleaseReady(release)
                    },
                    onFailure = { err ->
                        _githubUpdateState.value = GitHubUpdateUiState.Error(
                            err.localizedMessage ?: "Gagal mengecek rilis GitHub."
                        )
                    }
                )
            } else {
                val username = GitHubAppUpdater.parseGitHubUsernameOnly(cleanInput)
                if (username == null) {
                    _githubUpdateState.value = GitHubUpdateUiState.Error(
                        "Format GitHub tidak dikenali. Gunakan username atau owner/repo."
                    )
                    return@launch
                }
                _githubUpdateState.value = GitHubUpdateUiState.DiscoveringRepos("Mencari repositori akun $username...")
                GitHubAppUpdater.discoverRepositoriesForUser(username, cleanToken).fold(
                    onSuccess = { repos ->
                        if (repos.isEmpty()) {
                            _githubUpdateState.value = GitHubUpdateUiState.Error(
                                "Tidak ada repositori publik ditemukan di akun $username."
                            )
                        } else {
                            _githubUpdateState.value = GitHubUpdateUiState.RepoListReady(username, repos)
                        }
                    },
                    onFailure = { err ->
                        _githubUpdateState.value = GitHubUpdateUiState.Error(
                            err.localizedMessage ?: "Gagal mengambil daftar repositori GitHub."
                        )
                    }
                )
            }
        }
    }

    fun selectGitHubRepoAndCheck(fullName: String, tokenInput: String) {
        checkGitHubUpdate(fullName, tokenInput)
    }

    fun downloadAndInstallGitHubUpdate(release: GitHubReleaseInfo, tokenInput: String) {
        viewModelScope.launch {
            _githubUpdateState.value = GitHubUpdateUiState.Downloading(release, 0)
            val res = GitHubAppUpdater.downloadAndInstallApk(
                context = getApplication(),
                release = release,
                token = tokenInput.trim(),
                onProgress = { pct ->
                    _githubUpdateState.value = GitHubUpdateUiState.Downloading(release, pct)
                }
            )
            res.fold(
                onSuccess = { outcome ->
                    when (outcome) {
                        ApkInstallOutcome.InstallerLaunched -> {
                            _githubUpdateState.value = GitHubUpdateUiState.InstallerOpened(release)
                        }
                        is ApkInstallOutcome.NeedsUnknownSourcePermission -> {
                            pendingDownloadedApk = outcome.apkFile
                            _githubUpdateState.value = GitHubUpdateUiState.NeedsUnknownSourcePermission(release)
                        }
                        is ApkInstallOutcome.SignatureMismatch -> {
                            pendingDownloadedApk = outcome.apkFile
                            _githubUpdateState.value = GitHubUpdateUiState.SignatureMismatch(
                                release = release,
                                installedSha256 = outcome.installedSha256,
                                downloadedSha256 = outcome.downloadedSha256
                            )
                        }
                    }
                },
                onFailure = { err ->
                    _githubUpdateState.value = GitHubUpdateUiState.Error(
                        err.localizedMessage ?: "Gagal mengunduh APK pembaruan."
                    )
                }
            )
        }
    }

    fun retryPendingApkInstall(release: GitHubReleaseInfo, ignoreSignatureCheck: Boolean = false) {
        val file = pendingDownloadedApk ?: return
        if (!file.exists()) {
            _githubUpdateState.value = GitHubUpdateUiState.Error("File APK sementara sudah tidak ada, silakan unduh ulang.")
            return
        }
        val outcome = GitHubAppUpdater.launchApkInstaller(
            context = getApplication(),
            apkFile = file,
            ignoreSignatureCheck = ignoreSignatureCheck
        )
        _githubUpdateState.value = when (outcome) {
            ApkInstallOutcome.InstallerLaunched -> GitHubUpdateUiState.InstallerOpened(release)
            is ApkInstallOutcome.NeedsUnknownSourcePermission -> {
                permissionsController.openUnknownAppSourcesSettings()
                GitHubUpdateUiState.NeedsUnknownSourcePermission(release)
            }
            is ApkInstallOutcome.SignatureMismatch -> GitHubUpdateUiState.SignatureMismatch(
                release = release,
                installedSha256 = outcome.installedSha256,
                downloadedSha256 = outcome.downloadedSha256
            )
        }
    }

    fun openAppDetailsForUninstall() {
        GitHubAppUpdater.openAppDetailsSettings(getApplication())
    }

    fun openGitHubReleaseInBrowser(url: String) {
        GitHubAppUpdater.openReleaseInBrowser(getApplication(), url)
    }

    fun speakMessageText(text: String) {
        if (text.isBlank()) return
        if (isSpeaking.value) {
            voiceEngine.stopSpeaking()
            return
        }
        val s = settings.value
        val ringer = voiceEngine.refreshSystemRingerProfile()
        val silentState = SettingsRepository.evaluateEffectiveSilentState(s, ringer)
        if (s.sleepModeEnabled) {
            voiceEngine.reportVoiceError("Mode Tidur sedang aktif sehingga suara dinonaktifkan.")
            return
        }
        if (silentState.isEffectiveSilent) {
            val reason = if (silentState.isSilentBySystemProfile) {
                "Profil dering HP sedang ${ringer.displayName} (mengikuti profil sistem). Nonaktifkan 'Ikuti Profil Hening/Getar HP' untuk tetap bersuara."
            } else {
                "Mode Senyap aktif. Matikan Mode Senyap agar ASU dapat membacakan pesan."
            }
            voiceEngine.reportVoiceError(reason)
            return
        }
        voiceEngine.reportVoiceError(null)
        voiceEngine.speak(
            text = text,
            localeTag = s.voiceLocaleTag,
            rate = s.speechRate,
            pitch = s.speechPitch,
            voicePreset = s.voicePreset,
            customVoiceName = s.customTtsVoiceName
        )
    }

    fun testTtsVoice() {
        val s = settings.value
        val ringer = voiceEngine.refreshSystemRingerProfile()
        val silentState = SettingsRepository.evaluateEffectiveSilentState(s, ringer)
        if (s.sleepModeEnabled) {
            voiceEngine.reportVoiceError("Mode Tidur aktif — matikan Mode Tidur terlebih dahulu untuk uji suara.")
            return
        }
        if (silentState.isEffectiveSilent) {
            val reason = if (silentState.isSilentBySystemProfile) {
                "HP berada di mode ${ringer.displayName} dan pengaturan mengikuti profil senyap HP sedang aktif."
            } else {
                "Mode Senyap sedang aktif — matikan Mode Senyap untuk menguji suara."
            }
            voiceEngine.reportVoiceError(reason)
            return
        }
        voiceEngine.reportVoiceError(null)
        val sample = if (s.voiceLocaleTag == "id-ID") {
            "Halo ${s.userCallName}! Aku ${s.agentCallName} dengan suara ${s.voicePreset.displayName}. Aku siap mengendalikan layar dan membantumu."
        } else {
            "Hello ${s.userCallName}! I am ${s.agentCallName} using the ${s.voicePreset.displayName} voice profile."
        }
        voiceEngine.speak(
            text = sample,
            localeTag = s.voiceLocaleTag,
            rate = s.speechRate,
            pitch = s.speechPitch,
            voicePreset = s.voicePreset,
            customVoiceName = s.customTtsVoiceName
        )
    }

    fun setBrainMode(mode: BrainMode) {
        viewModelScope.launch { settingsRepo.setBrainMode(mode) }
    }

    fun setGeminiModelName(model: String) {
        viewModelScope.launch { settingsRepo.setGeminiModelName(model) }
    }

    fun clearGeminiTestFeedback() {
        _geminiTestStatus.value = CustomEndpointUiStatus.Idle
    }

    fun testGeminiConnection(modelName: String) {
        viewModelScope.launch {
            _geminiTestStatus.value = CustomEndpointUiStatus.Testing
            com.example.core.ensureAppCheckConfiguredIfUnset(getApplication())
            val result = com.example.core.AgentBrain().testGeminiModel(modelName)
            result.fold(
                onSuccess = { msg ->
                    _geminiTestStatus.value = CustomEndpointUiStatus.Success(msg)
                },
                onFailure = { err ->
                    _geminiTestStatus.value = CustomEndpointUiStatus.Error(
                        err.localizedMessage ?: "Gagal terhubung ke Gemini AI Logic."
                    )
                }
            )
        }
    }

    fun detectModelsFromUrl(
        url: String,
        apiKey: String,
        onAutoSelectModel: ((String) -> Unit)? = null
    ) {
        val suggested = SettingsRepository.suggestModelsForUrl(url)
        _detectedModels.value = suggested
        if (url.isBlank()) {
            _modelsDetectionNote.value = null
            return
        }

        detectModelsJob?.cancel()
        detectModelsJob = viewModelScope.launch {
            _isDetectingModels.value = true
            _modelsDetectionNote.value = "Mendeteksi daftar model dari URL..."
            val res = com.example.core.AgentBrain().fetchCustomEndpointModels(url, apiKey)
            _isDetectingModels.value = false
            res.fold(
                onSuccess = { liveModels ->
                    val merged = (liveModels + suggested).distinct()
                    _detectedModels.value = merged
                    _modelsDetectionNote.value = "Terdeteksi ${liveModels.size} model langsung dari server"
                    liveModels.firstOrNull()?.let { first -> onAutoSelectModel?.invoke(first) }
                },
                onFailure = {
                    _detectedModels.value = suggested
                    _modelsDetectionNote.value = "Saran model otomatis dari URL (${suggested.size} opsi)"
                    suggested.firstOrNull()?.let { first -> onAutoSelectModel?.invoke(first) }
                }
            )
        }
    }

    fun clearCustomEndpointFeedback() {
        _customEndpointStatus.value = CustomEndpointUiStatus.Idle
    }

    fun saveCustomEndpoint(url: String, model: String, apiKey: String) {
        viewModelScope.launch {
            val normalized = SettingsRepository.normalizeEndpointUrl(url)
            val httpEquiv = SettingsRepository.toHttpEquivUrl(normalized)
            if (normalized.isBlank() || okhttp3.HttpUrl.Companion.run {
                    httpEquiv.toHttpUrlOrNull()
                } == null
            ) {
                _customEndpointStatus.value = CustomEndpointUiStatus.Error(
                    "URL endpoint tidak valid. Contoh: https://api.openai.com/v1/chat/completions atau wss://api.openai.com/v1/realtime"
                )
                return@launch
            }
            val savedUrl = settingsRepo.setCustomEndpointConfig(
                url = normalized,
                model = model,
                apiKey = apiKey,
                activateCustomMode = true
            )
            val modeTag = if (SettingsRepository.isWebSocketLiveEndpoint(savedUrl)) " (Live WS)" else " (Live Voice HTTP)"
            _customEndpointStatus.value = CustomEndpointUiStatus.Saved(
                "Tersimpan & aktif$modeTag: $savedUrl"
            )
        }
    }

    fun testCustomEndpoint(url: String, model: String, apiKey: String) {
        viewModelScope.launch {
            _customEndpointStatus.value = CustomEndpointUiStatus.Testing
            val normalized = SettingsRepository.normalizeEndpointUrl(url)
            val result = com.example.core.AgentBrain().testCustomEndpoint(normalized, model, apiKey)
            result.fold(
                onSuccess = { msg ->
                    settingsRepo.setCustomEndpointConfig(
                        url = normalized,
                        model = model,
                        apiKey = apiKey,
                        activateCustomMode = true
                    )
                    _customEndpointStatus.value = CustomEndpointUiStatus.Success(msg)
                },
                onFailure = { err ->
                    _customEndpointStatus.value = CustomEndpointUiStatus.Error(
                        err.localizedMessage ?: "Gagal menghubungi endpoint."
                    )
                }
            )
        }
    }

    fun setStripPrivateTools(strip: Boolean) {
        viewModelScope.launch { settingsRepo.setStripPrivateToolsForCustomEndpoint(strip) }
    }

    fun setHeartbeatEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setHeartbeatEnabled(enabled) }
    }

    fun setAutoLearnToNotebook(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setAutoLearnToNotebook(enabled) }
    }

    fun saveMemory(title: String, content: String, category: String) {
        viewModelScope.launch { repository.saveMemory(title, content, category) }
    }

    fun updateMemory(id: Long, title: String, content: String, category: String) {
        viewModelScope.launch { repository.updateMemory(id, title, content, category) }
    }

    fun toggleMemoryPin(id: Long, currentlyPinned: Boolean) {
        viewModelScope.launch { repository.toggleMemoryPin(id, !currentlyPinned) }
    }

    fun deleteMemory(id: Long) {
        viewModelScope.launch {
            val title = memories.value.firstOrNull { it.id == id }?.title
                ?: repository.getAllMemoriesSnapshot().firstOrNull { it.id == id }?.title
            repository.deleteMemory(id)
            if (!title.isNullOrBlank()) {
                AndeeRuntime.cloudSyncRepository.deleteMemoryByTitle(title)
            }
        }
    }

    fun saveVaultSecret(label: String, accountHint: String, secret: String) {
        viewModelScope.launch { repository.saveVaultSecret(label, accountHint, secret) }
    }

    fun deleteVaultSecret(id: Long) {
        viewModelScope.launch { repository.deleteVaultSecret(id) }
    }

    fun addScheduledTask(title: String, instruction: String, intervalMinutes: Int) {
        viewModelScope.launch { repository.addScheduledTask(title, instruction, intervalMinutes) }
    }

    fun toggleScheduledTask(id: Long, enabled: Boolean) {
        viewModelScope.launch { repository.setScheduledTaskEnabled(id, enabled) }
    }

    fun deleteScheduledTask(id: Long) {
        viewModelScope.launch {
            val title = scheduledTasks.value.firstOrNull { it.id == id }?.title
                ?: repository.getAllScheduledTasksSnapshot().firstOrNull { it.id == id }?.title
            repository.deleteScheduledTask(id)
            if (!title.isNullOrBlank()) {
                AndeeRuntime.cloudSyncRepository.deleteScheduledTaskByTitle(title)
            }
        }
    }

    fun setExecutionSafetyMode(mode: ExecutionSafetyMode) {
        viewModelScope.launch { settingsRepo.setExecutionSafetyMode(mode) }
    }

    fun setVisionPerceptionEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setVisionPerceptionEnabled(enabled) }
    }

    fun setAutoLearnSkills(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setAutoLearnSkills(enabled) }
    }

    fun saveManualSkill(
        name: String,
        triggerPhrase: String,
        targetPackage: String,
        stepsSummary: String
    ) {
        viewModelScope.launch {
            repository.upsertSkill(
                name = name,
                triggerPhrase = triggerPhrase,
                targetPackage = targetPackage,
                stepsSummary = stepsSummary,
                isAutoLearned = false
            )
        }
    }

    fun updateSkill(
        id: Long,
        name: String,
        triggerPhrase: String,
        targetPackage: String,
        stepsSummary: String
    ) {
        viewModelScope.launch {
            repository.updateSkill(
                id = id,
                name = name,
                triggerPhrase = triggerPhrase,
                targetPackage = targetPackage,
                stepsSummary = stepsSummary
            )
        }
    }

    fun toggleSkillEnabled(id: Long, enabled: Boolean) {
        viewModelScope.launch { repository.setSkillEnabled(id, enabled) }
    }

    fun deleteSkill(id: Long) {
        viewModelScope.launch {
            val name = skills.value.firstOrNull { it.id == id }?.name
                ?: repository.getAllSkillsSnapshot().firstOrNull { it.id == id }?.name
            repository.deleteSkill(id)
            if (!name.isNullOrBlank()) {
                AndeeRuntime.cloudSyncRepository.deleteSkillByName(name)
            }
        }
    }

    fun runSkill(skill: AgentSkillEntity) {
        orchestrator.runSkill(skill)
    }

    fun launchTargetApp(packageOrName: String): AppLaunchResult {
        val ctx = AndeeAccessibilityService.instance ?: getApplication<Application>()
        return AppLauncherHelper.launchApp(ctx, packageOrName)
    }

    fun clearSettingsBackupStatus() {
        _settingsBackupStatus.value = SettingsBackupUiStatus.Idle
    }

    fun setSettingsBackupError(message: String) {
        _settingsBackupStatus.value = SettingsBackupUiStatus.Error(message)
    }

    fun exportSettingsToUri(uri: Uri, includeSensitiveTokens: Boolean) {
        viewModelScope.launch {
            _settingsBackupStatus.value = SettingsBackupUiStatus.Working("Mengekspor pengaturan ke JSON...")
            val snapshot = settings.value
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val json = SettingsBackupCodec.encodeToJson(
                        settings = snapshot,
                        includeSensitiveTokens = includeSensitiveTokens,
                        appVersion = BuildConfig.VERSION_NAME
                    )
                    val resolver = getApplication<Application>().contentResolver
                    val stream = runCatching { resolver.openOutputStream(uri, "wt") }
                        .getOrNull()
                        ?: resolver.openOutputStream(uri)
                        ?: throw IllegalStateException("Tidak dapat membuka file tujuan untuk menulis.")
                    stream.use { out ->
                        out.write(json.toByteArray(Charsets.UTF_8))
                        out.flush()
                    }
                }
            }
            result.fold(
                onSuccess = {
                    val tokenInfo = if (includeSensitiveTokens) {
                        "termasuk API Key & Token GitHub"
                    } else {
                        "tanpa API Key & Token GitHub"
                    }
                    repository.logTimeline(
                        source = "SETTINGS",
                        summary = "Pengaturan Diekspor",
                        detail = "Backup JSON berhasil disimpan ($tokenInfo)."
                    )
                    _settingsBackupStatus.value = SettingsBackupUiStatus.Success(
                        "Pengaturan berhasil diekspor ($tokenInfo)."
                    )
                },
                onFailure = { err ->
                    _settingsBackupStatus.value = SettingsBackupUiStatus.Error(
                        err.localizedMessage ?: "Gagal mengekspor pengaturan."
                    )
                }
            )
        }
    }

    fun importSettingsFromUri(uri: Uri) {
        viewModelScope.launch {
            _settingsBackupStatus.value = SettingsBackupUiStatus.Working("Membaca & menerapkan pengaturan...")
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val resolver = getApplication<Application>().contentResolver
                    val rawJson = resolver.openInputStream(uri)?.use { input ->
                        val buffer = ByteArray(8192)
                        val out = ByteArrayOutputStream()
                        var total = 0
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            total += read
                            if (total > SettingsBackupCodec.MAX_BACKUP_BYTES) {
                                throw IllegalArgumentException("Ukuran file melebihi batas 512 KB.")
                            }
                            out.write(buffer, 0, read)
                        }
                        out.toString(Charsets.UTF_8.name())
                    } ?: throw IllegalStateException("Tidak dapat membuka file backup yang dipilih.")

                    val decoded = SettingsBackupCodec.decodeFromJson(rawJson).getOrThrow()
                    settingsRepo.importSettings(
                        imported = decoded.settings,
                        importedIncludesSensitiveTokens = decoded.includesSensitiveTokens
                    )
                    decoded
                }
            }
            result.fold(
                onSuccess = { decoded ->
                    _settingsImportRevision.value = _settingsImportRevision.value + 1
                    val tokenNote = if (decoded.includesSensitiveTokens) {
                        "API Key & Token GitHub ikut dipulihkan."
                    } else {
                        "API Key & Token GitHub di perangkat tetap dipertahankan."
                    }
                    val verNote = decoded.appVersion.takeIf { it.isNotBlank() }?.let { " (dari v$it)" }.orEmpty()
                    repository.logTimeline(
                        source = "SETTINGS",
                        summary = "Pengaturan Diimpor",
                        detail = "Pengaturan berhasil dipulihkan$verNote. $tokenNote"
                    )
                    _settingsBackupStatus.value = SettingsBackupUiStatus.Success(
                        "Pengaturan berhasil diimpor$verNote. $tokenNote"
                    )
                },
                onFailure = { err ->
                    _settingsBackupStatus.value = SettingsBackupUiStatus.Error(
                        err.localizedMessage ?: "Gagal mengimpor file pengaturan."
                    )
                }
            )
        }
    }

    fun clearTimeline() {
        viewModelScope.launch { repository.clearTimeline() }
    }
}

sealed interface SettingsBackupUiStatus {
    data object Idle : SettingsBackupUiStatus
    data class Working(val message: String) : SettingsBackupUiStatus
    data class Success(val message: String) : SettingsBackupUiStatus
    data class Error(val message: String) : SettingsBackupUiStatus
}

sealed interface CustomEndpointUiStatus {
    data object Idle : CustomEndpointUiStatus
    data object Testing : CustomEndpointUiStatus
    data class Saved(val message: String) : CustomEndpointUiStatus
    data class Success(val message: String) : CustomEndpointUiStatus
    data class Error(val message: String) : CustomEndpointUiStatus
}

sealed interface GitHubUpdateUiState {
    data object Idle : GitHubUpdateUiState
    data class DiscoveringRepos(val message: String) : GitHubUpdateUiState
    data class RepoListReady(val username: String, val repos: List<GitHubRepoSummary>) : GitHubUpdateUiState
    data class Checking(val message: String) : GitHubUpdateUiState
    data class ReleaseReady(val release: GitHubReleaseInfo) : GitHubUpdateUiState
    data class Downloading(val release: GitHubReleaseInfo, val progressPct: Int) : GitHubUpdateUiState
    data class NeedsUnknownSourcePermission(val release: GitHubReleaseInfo) : GitHubUpdateUiState
    data class SignatureMismatch(
        val release: GitHubReleaseInfo,
        val installedSha256: String,
        val downloadedSha256: String
    ) : GitHubUpdateUiState
    data class InstallerOpened(val release: GitHubReleaseInfo) : GitHubUpdateUiState
    data class Error(val message: String) : GitHubUpdateUiState
}
