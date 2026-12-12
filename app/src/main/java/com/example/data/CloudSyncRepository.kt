package com.example.data

import android.content.Context
import android.util.Log
import com.example.R
import com.example.core.BrainMode
import com.example.core.ExecutionSafetyMode
import com.example.core.FloatingOrbMenuLayout
import com.example.core.OrbCharacter
import com.example.core.VoicePreset
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentChange
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

sealed interface CloudSyncStatus {
    data object Disconnected : CloudSyncStatus
    data object Syncing : CloudSyncStatus
    data class Synced(
        val email: String?,
        val lastSyncedAtMs: Long,
        val memoryCount: Int,
        val skillCount: Int,
        val taskCount: Int
    ) : CloudSyncStatus
    data class Error(val message: String) : CloudSyncStatus
}

class CloudSyncRepository(
    private val context: Context,
    private val repository: AndeeRepository,
    private val settingsRepository: SettingsRepository,
    private val settingsState: StateFlow<AndeeSettings>
) {
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, t ->
            Log.e(TAG, "Uncaught CloudSync error", t)
        }
    )

    private fun getFirestoreOrNull(): FirebaseFirestore? {
        if (!com.example.core.ensureFirebaseAppInitialized(context)) return null
        return runCatching {
            val dbId = context.getString(R.string.firestore_database_id)
            FirebaseFirestore.getInstance(dbId)
        }.getOrNull()
    }

    private val syncMutex = Mutex()

    private val _status = MutableStateFlow<CloudSyncStatus>(CloudSyncStatus.Disconnected)
    val status: StateFlow<CloudSyncStatus> = _status.asStateFlow()

    @Volatile
    private var activeUid: String? = null

    @Volatile
    private var applyingRemoteUntilMs: Long = 0L

    private var prefsListener: ListenerRegistration? = null
    private var memoriesListener: ListenerRegistration? = null
    private var skillsListener: ListenerRegistration? = null
    private var tasksListener: ListenerRegistration? = null
    private var localObserversJob: Job? = null

    private val knownMemoryFingerprints = HashMap<String, String>()
    private val knownSkillFingerprints = HashMap<String, String>()
    private val knownTaskFingerprints = HashMap<String, String>()
    private var lastSyncedPrefsFingerprint: String = ""
    private var lastSyncedCounts = Triple(0, 0, 0)

    fun startSyncForUser(uid: String) {
        val currentUser = runCatching { Firebase.auth.currentUser }.getOrNull()
        if (currentUser == null || currentUser.uid != uid) {
            return
        }
        val firestore = getFirestoreOrNull()
        if (firestore == null) {
            _status.value = CloudSyncStatus.Error("Firestore belum aktif di build ini.")
            return
        }
        if (activeUid == uid && prefsListener != null) {
            return
        }
        stopSyncSyncOnly()
        activeUid = uid
        _status.value = CloudSyncStatus.Syncing

        runCatching {
            attachListeners(uid, firestore)
            startLocalObservers(uid)
        }.onFailure { err ->
            Log.e(TAG, "Failed starting cloud sync listeners", err)
            _status.value = CloudSyncStatus.Error("Gagal memulai sinkronisasi cloud: ${err.localizedMessage ?: "error"}")
            return
        }

        scope.launch {
            delay(500L)
            syncLocalToCloudOnce(uid)
        }
    }

    suspend fun stopSync() {
        withContext(NonCancellable) {
            stopSyncSyncOnly()
            _status.value = CloudSyncStatus.Disconnected
        }
    }

    private fun stopSyncSyncOnly() {
        activeUid = null
        localObserversJob?.cancel()
        localObserversJob = null
        runCatching { prefsListener?.remove() }
        runCatching { memoriesListener?.remove() }
        runCatching { skillsListener?.remove() }
        runCatching { tasksListener?.remove() }
        prefsListener = null
        memoriesListener = null
        skillsListener = null
        tasksListener = null
        knownMemoryFingerprints.clear()
        knownSkillFingerprints.clear()
        knownTaskFingerprints.clear()
        lastSyncedPrefsFingerprint = ""
    }

    fun triggerManualSync() {
        val uid = activeUid ?: runCatching { Firebase.auth.currentUser?.uid }.getOrNull() ?: return
        scope.launch {
            syncLocalToCloudOnce(uid)
        }
    }

    suspend fun pushPreferencesNow(settings: AndeeSettings = settingsState.value) {
        val currentUser = runCatching { Firebase.auth.currentUser }.getOrNull() ?: return
        val uid = currentUser.uid
        if (activeUid != uid) return
        val fp = buildPrefsFingerprint(settings)
        if (fp == lastSyncedPrefsFingerprint) return
        pushPreferencesToFirestore(uid, settings, fp)
    }

    suspend fun deleteMemoryByTitle(title: String) {
        val uid = activeUid ?: return
        val currentUser = runCatching { Firebase.auth.currentUser }.getOrNull() ?: return
        if (currentUser.uid != uid) return
        val firestore = getFirestoreOrNull() ?: return
        val docId = makeDeterministicDocId("mem", title)
        val path = "users/$uid/memories/$docId"
        knownMemoryFingerprints.remove(docId)
        try {
            firestore.document(path).delete().awaitTask()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
        }
    }

    suspend fun deleteSkillByName(name: String) {
        val uid = activeUid ?: return
        val currentUser = runCatching { Firebase.auth.currentUser }.getOrNull() ?: return
        if (currentUser.uid != uid) return
        val firestore = getFirestoreOrNull() ?: return
        val docId = makeDeterministicDocId("skl", name)
        val path = "users/$uid/skills/$docId"
        knownSkillFingerprints.remove(docId)
        try {
            firestore.document(path).delete().awaitTask()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
        }
    }

    suspend fun deleteScheduledTaskByTitle(title: String) {
        val uid = activeUid ?: return
        val currentUser = runCatching { Firebase.auth.currentUser }.getOrNull() ?: return
        if (currentUser.uid != uid) return
        val firestore = getFirestoreOrNull() ?: return
        val docId = makeDeterministicDocId("tsk", title)
        val path = "users/$uid/scheduled_tasks/$docId"
        knownTaskFingerprints.remove(docId)
        try {
            firestore.document(path).delete().awaitTask()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
        }
    }

    private fun attachListeners(uid: String, firestore: FirebaseFirestore) {
        val prefsPath = "users/$uid/profile/preferences"
        prefsListener = firestore.document(prefsPath).addSnapshotListener { snapshot, error ->
            if (error != null) {
                handleFirestoreError(error, OperationType.GET, prefsPath)
                _status.value = CloudSyncStatus.Error("Sinkronisasi preferensi gagal: ${error.localizedMessage ?: "cek koneksi"}")
                return@addSnapshotListener
            }
            if (snapshot != null && snapshot.exists() && activeUid == uid) {
                scope.launch {
                    applyRemotePreferences(uid, snapshot)
                }
            }
        }

        val memoriesPath = "users/$uid/memories"
        memoriesListener = firestore.collection(memoriesPath).addSnapshotListener { snapshot, error ->
            if (error != null) {
                handleFirestoreError(error, OperationType.LIST, memoriesPath)
                _status.value = CloudSyncStatus.Error("Sinkronisasi memori gagal: ${error.localizedMessage ?: "izin ditolak"}")
                return@addSnapshotListener
            }
            if (snapshot != null && activeUid == uid) {
                scope.launch {
                    applyRemoteMemories(uid, snapshot.documents, snapshot.documentChanges)
                }
            }
        }

        val skillsPath = "users/$uid/skills"
        skillsListener = firestore.collection(skillsPath).addSnapshotListener { snapshot, error ->
            if (error != null) {
                handleFirestoreError(error, OperationType.LIST, skillsPath)
                _status.value = CloudSyncStatus.Error("Sinkronisasi skill gagal: ${error.localizedMessage ?: "izin ditolak"}")
                return@addSnapshotListener
            }
            if (snapshot != null && activeUid == uid) {
                scope.launch {
                    applyRemoteSkills(uid, snapshot.documents, snapshot.documentChanges)
                }
            }
        }

        val tasksPath = "users/$uid/scheduled_tasks"
        tasksListener = firestore.collection(tasksPath).addSnapshotListener { snapshot, error ->
            if (error != null) {
                handleFirestoreError(error, OperationType.LIST, tasksPath)
                _status.value = CloudSyncStatus.Error("Sinkronisasi rutinitas gagal: ${error.localizedMessage ?: "izin ditolak"}")
                return@addSnapshotListener
            }
            if (snapshot != null && activeUid == uid) {
                scope.launch {
                    applyRemoteTasks(uid, snapshot.documents, snapshot.documentChanges)
                }
            }
        }
    }

    @Suppress("OPT_IN_USAGE")
    private fun startLocalObservers(uid: String) {
        localObserversJob?.cancel()
        localObserversJob = scope.launch {
            launch {
                settingsState
                    .debounce(700L)
                    .collect { settings ->
                        if (activeUid == uid && System.currentTimeMillis() > applyingRemoteUntilMs) {
                            val fp = buildPrefsFingerprint(settings)
                            if (fp != lastSyncedPrefsFingerprint) {
                                pushPreferencesToFirestore(uid, settings, fp)
                            }
                        }
                    }
            }
            launch {
                repository.memories
                    .distinctUntilChanged()
                    .debounce(700L)
                    .collect { list ->
                        if (activeUid == uid && System.currentTimeMillis() > applyingRemoteUntilMs) {
                            pushMemoriesToFirestore(uid, list)
                        }
                    }
            }
            launch {
                repository.skills
                    .distinctUntilChanged()
                    .debounce(700L)
                    .collect { list ->
                        if (activeUid == uid && System.currentTimeMillis() > applyingRemoteUntilMs) {
                            pushSkillsToFirestore(uid, list)
                        }
                    }
            }
            launch {
                repository.scheduledTasks
                    .distinctUntilChanged()
                    .debounce(700L)
                    .collect { list ->
                        if (activeUid == uid && System.currentTimeMillis() > applyingRemoteUntilMs) {
                            pushTasksToFirestore(uid, list)
                        }
                    }
            }
        }
    }

    private suspend fun syncLocalToCloudOnce(uid: String) {
        val currentUser = runCatching { Firebase.auth.currentUser }.getOrNull() ?: return
        if (currentUser.uid != uid || activeUid != uid) return
        _status.value = CloudSyncStatus.Syncing
        val settings = settingsState.value
        pushPreferencesToFirestore(uid, settings, buildPrefsFingerprint(settings))
        val memories = repository.getAllMemoriesSnapshot()
        pushMemoriesToFirestore(uid, memories)
        val skills = repository.getAllSkillsSnapshot()
        pushSkillsToFirestore(uid, skills)
        val tasks = repository.getAllScheduledTasksSnapshot()
        pushTasksToFirestore(uid, tasks)
        lastSyncedCounts = Triple(memories.size, skills.size, tasks.size)
        _status.value = CloudSyncStatus.Synced(
            email = currentUser.email,
            lastSyncedAtMs = System.currentTimeMillis(),
            memoryCount = memories.size,
            skillCount = skills.size,
            taskCount = tasks.size
        )
    }

    private suspend fun applyRemotePreferences(uid: String, snapshot: DocumentSnapshot) {
        if (activeUid != uid) return
        val data = snapshot.getData(DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) ?: return
        syncMutex.withLock {
            val current = settingsState.value
            val character = (data["characterName"] as? String)?.let { name ->
                OrbCharacter.entries.firstOrNull { it.name == name }
            } ?: current.character
            val brainMode = (data["brainModeName"] as? String)?.let { name ->
                BrainMode.entries.firstOrNull { it.name == name }
            } ?: current.brainMode
            val safetyMode = ExecutionSafetyMode.fromString(data["executionSafetyModeName"] as? String)
            val voicePreset = VoicePreset.fromString(data["voicePresetName"] as? String)
            val orbMenuLayout = FloatingOrbMenuLayout.fromString(data["floatingOrbMenuLayoutName"] as? String)

            val merged = current.copy(
                character = character,
                agentCallName = (data["agentCallName"] as? String)?.takeIf { it.isNotBlank() } ?: current.agentCallName,
                userCallName = (data["userCallName"] as? String)?.takeIf { it.isNotBlank() } ?: current.userCallName,
                languageStyle = (data["languageStyle"] as? String)?.takeIf { it.isNotBlank() } ?: current.languageStyle,
                behaviorPersonality = (data["behaviorPersonality"] as? String)?.takeIf { it.isNotBlank() } ?: current.behaviorPersonality,
                geminiLiveVoiceName = SettingsRepository.normalizeGeminiLiveVoiceName(data["geminiLiveVoiceName"] as? String),
                geminiModelName = SettingsRepository.normalizeGeminiModelName(data["geminiModelName"] as? String),
                brainMode = brainMode,
                speechRate = ((data["speechRate"] as? Number)?.toFloat() ?: current.speechRate).coerceIn(0.6f, 1.8f),
                speechPitch = ((data["speechPitch"] as? Number)?.toFloat() ?: current.speechPitch).coerceIn(0.6f, 1.6f),
                voicePreset = voicePreset,
                voiceLocaleTag = (data["voiceLocaleTag"] as? String)?.takeIf { it.isNotBlank() } ?: current.voiceLocaleTag,
                orbScale = ((data["orbScale"] as? Number)?.toFloat() ?: current.orbScale).coerceIn(0.75f, 1.4f),
                floatingOrbMenuLayout = orbMenuLayout,
                autoShowOrbWhenAppHidden = (data["autoShowOrbWhenAppHidden"] as? Boolean) ?: current.autoShowOrbWhenAppHidden,
                autoSpeakReplies = (data["autoSpeakReplies"] as? Boolean) ?: current.autoSpeakReplies,
                autoSummarizeNotifications = (data["autoSummarizeNotifications"] as? Boolean) ?: current.autoSummarizeNotifications,
                autoSpeakNotificationSummaries = (data["autoSpeakNotificationSummaries"] as? Boolean) ?: current.autoSpeakNotificationSummaries,
                heartbeatEnabled = (data["heartbeatEnabled"] as? Boolean) ?: current.heartbeatEnabled,
                autoLearnToNotebook = (data["autoLearnToNotebook"] as? Boolean) ?: current.autoLearnToNotebook,
                autoLearnSkills = (data["autoLearnSkills"] as? Boolean) ?: current.autoLearnSkills,
                visionPerceptionEnabled = (data["visionPerceptionEnabled"] as? Boolean) ?: current.visionPerceptionEnabled,
                executionSafetyMode = safetyMode,
                volumeShortcutEnabled = (data["volumeShortcutEnabled"] as? Boolean) ?: current.volumeShortcutEnabled,
                screenControlOverlayEnabled = (data["screenControlOverlayEnabled"] as? Boolean) ?: current.screenControlOverlayEnabled,
                preferBluetoothMic = (data["preferBluetoothMic"] as? Boolean) ?: current.preferBluetoothMic,
                continuousFollowUpConfirmEnabled = (data["continuousFollowUpConfirmEnabled"] as? Boolean) ?: current.continuousFollowUpConfirmEnabled,
                followUpMicTimeoutSeconds = ((data["followUpMicTimeoutSeconds"] as? Number)?.toInt() ?: current.followUpMicTimeoutSeconds).coerceIn(5, 45),
                headsetModeEnabled = (data["headsetModeEnabled"] as? Boolean) ?: current.headsetModeEnabled,
                headsetActiveSensingEnabled = (data["headsetActiveSensingEnabled"] as? Boolean) ?: current.headsetActiveSensingEnabled,
                bankingSafeModeEnabled = (data["bankingSafeModeEnabled"] as? Boolean) ?: current.bankingSafeModeEnabled,
                gpsAutoLocationEnabled = (data["gpsAutoLocationEnabled"] as? Boolean) ?: current.gpsAutoLocationEnabled,
                customSensitivePackages = (data["customSensitivePackages"] as? String) ?: current.customSensitivePackages,
                referenceLocationSummary = (data["referenceLocationSummary"] as? String)?.takeIf { it.isNotBlank() } ?: current.referenceLocationSummary,
                referenceCountryCode = (data["referenceCountryCode"] as? String)?.takeIf { it.isNotBlank() } ?: current.referenceCountryCode,
                referenceTimeZoneId = (data["referenceTimeZoneId"] as? String)?.takeIf { it.isNotBlank() } ?: current.referenceTimeZoneId,
                referenceLocationSource = (data["referenceLocationSource"] as? String)?.takeIf { it.isNotBlank() } ?: current.referenceLocationSource,
                referenceLocationUpdatedAtMs = maxOf(
                    (data["referenceLocationUpdatedAtMs"] as? Number)?.toLong() ?: 0L,
                    current.referenceLocationUpdatedAtMs
                )
            )
            val newFp = buildPrefsFingerprint(merged)
            if (newFp != buildPrefsFingerprint(current)) {
                applyingRemoteUntilMs = System.currentTimeMillis() + 1400L
                lastSyncedPrefsFingerprint = newFp
                settingsRepository.importSettings(merged, importedIncludesSensitiveTokens = true)
            } else {
                lastSyncedPrefsFingerprint = newFp
            }
        }
    }

    private suspend fun applyRemoteMemories(
        uid: String,
        docs: List<DocumentSnapshot>,
        changes: List<DocumentChange>
    ) {
        if (activeUid != uid) return
        syncMutex.withLock {
            applyingRemoteUntilMs = System.currentTimeMillis() + 1400L
            for (change in changes) {
                if (change.type == DocumentChange.Type.REMOVED) {
                    val removedTitle = change.document.getString("title")?.trim().orEmpty()
                    knownMemoryFingerprints.remove(change.document.id)
                    if (removedTitle.isNotBlank()) {
                        val existing = repository.getAllMemoriesSnapshot()
                            .firstOrNull { it.title.trim().equals(removedTitle, ignoreCase = true) }
                        if (existing != null) {
                            repository.deleteMemory(existing.id)
                        }
                    }
                }
            }
            for (doc in docs) {
                val data = doc.getData(DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) ?: continue
                val title = (data["title"] as? String)?.trim().orEmpty()
                val content = (data["content"] as? String)?.trim().orEmpty()
                if (title.isBlank()) continue
                val category = (data["category"] as? String)?.trim().orEmpty().ifBlank { "Preferensi" }
                val pinned = (data["pinned"] as? Boolean) ?: false
                val usageCount = ((data["usageCount"] as? Number)?.toInt() ?: 1).coerceAtLeast(1)
                val updatedAtMs = (data["updatedAtMs"] as? Number)?.toLong() ?: 0L
                knownMemoryFingerprints[doc.id] = "$title|$content|$category|$pinned|$usageCount"
                repository.reconcileMemoryFromCloud(
                    title = title,
                    content = content,
                    category = category,
                    isPinned = pinned,
                    usageCount = usageCount,
                    updatedAtMs = updatedAtMs
                )
            }
            val email = runCatching { Firebase.auth.currentUser?.email }.getOrNull()
            lastSyncedCounts = Triple(docs.size, lastSyncedCounts.second, lastSyncedCounts.third)
            _status.value = CloudSyncStatus.Synced(
                email = email,
                lastSyncedAtMs = System.currentTimeMillis(),
                memoryCount = lastSyncedCounts.first,
                skillCount = lastSyncedCounts.second,
                taskCount = lastSyncedCounts.third
            )
        }
    }

    private suspend fun applyRemoteSkills(
        uid: String,
        docs: List<DocumentSnapshot>,
        changes: List<DocumentChange>
    ) {
        if (activeUid != uid) return
        syncMutex.withLock {
            applyingRemoteUntilMs = System.currentTimeMillis() + 1400L
            for (change in changes) {
                if (change.type == DocumentChange.Type.REMOVED) {
                    val removedName = change.document.getString("name")?.trim().orEmpty()
                    knownSkillFingerprints.remove(change.document.id)
                    if (removedName.isNotBlank()) {
                        val existing = repository.getAllSkillsSnapshot()
                            .firstOrNull { it.name.trim().equals(removedName, ignoreCase = true) }
                        if (existing != null) {
                            repository.deleteSkill(existing.id)
                        }
                    }
                }
            }
            for (doc in docs) {
                val data = doc.getData(DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) ?: continue
                val name = (data["name"] as? String)?.trim().orEmpty()
                if (name.isBlank()) continue
                val triggerPhrase = (data["triggerPhrase"] as? String)?.trim().orEmpty()
                val targetPackage = (data["targetPackage"] as? String)?.trim().orEmpty()
                val stepsSummary = (data["stepsSummary"] as? String)?.trim().orEmpty()
                val toolSequenceJson = (data["toolSequenceJson"] as? String).orEmpty().ifBlank { "[]" }
                val usageCount = ((data["usageCount"] as? Number)?.toInt() ?: 0).coerceAtLeast(0)
                val successCount = ((data["successCount"] as? Number)?.toInt() ?: 0).coerceAtLeast(0)
                val enabled = (data["enabled"] as? Boolean) ?: true
                val autoLearned = (data["autoLearned"] as? Boolean) ?: false
                val updatedAtMs = (data["updatedAtMs"] as? Number)?.toLong() ?: 0L
                knownSkillFingerprints[doc.id] = "$name|$triggerPhrase|$targetPackage|$stepsSummary|$enabled|$successCount"
                repository.reconcileSkillFromCloud(
                    name = name,
                    triggerPhrase = triggerPhrase,
                    targetPackage = targetPackage,
                    stepsSummary = stepsSummary,
                    toolSequenceJson = toolSequenceJson,
                    usageCount = usageCount,
                    successCount = successCount,
                    isEnabled = enabled,
                    isAutoLearned = autoLearned,
                    updatedAtMs = updatedAtMs
                )
            }
            val email = runCatching { Firebase.auth.currentUser?.email }.getOrNull()
            lastSyncedCounts = Triple(lastSyncedCounts.first, docs.size, lastSyncedCounts.third)
            _status.value = CloudSyncStatus.Synced(
                email = email,
                lastSyncedAtMs = System.currentTimeMillis(),
                memoryCount = lastSyncedCounts.first,
                skillCount = lastSyncedCounts.second,
                taskCount = lastSyncedCounts.third
            )
        }
    }

    private suspend fun applyRemoteTasks(
        uid: String,
        docs: List<DocumentSnapshot>,
        changes: List<DocumentChange>
    ) {
        if (activeUid != uid) return
        syncMutex.withLock {
            applyingRemoteUntilMs = System.currentTimeMillis() + 1400L
            for (change in changes) {
                if (change.type == DocumentChange.Type.REMOVED) {
                    val removedTitle = change.document.getString("title")?.trim().orEmpty()
                    knownTaskFingerprints.remove(change.document.id)
                    if (removedTitle.isNotBlank()) {
                        val existing = repository.getAllScheduledTasksSnapshot()
                            .firstOrNull { it.title.trim().equals(removedTitle, ignoreCase = true) }
                        if (existing != null) {
                            repository.deleteScheduledTask(existing.id)
                        }
                    }
                }
            }
            for (doc in docs) {
                val data = doc.getData(DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) ?: continue
                val title = (data["title"] as? String)?.trim().orEmpty()
                val instruction = (data["instruction"] as? String)?.trim().orEmpty()
                if (title.isBlank() || instruction.isBlank()) continue
                val intervalMinutes = ((data["intervalMinutes"] as? Number)?.toInt() ?: 30).coerceIn(1, 10080)
                val enabled = (data["enabled"] as? Boolean) ?: true
                val lastRunAtMs = ((data["lastRunAtMs"] as? Number)?.toLong() ?: 0L).coerceAtLeast(0L)
                knownTaskFingerprints[doc.id] = "$title|$instruction|$intervalMinutes|$enabled"
                repository.reconcileScheduledTaskFromCloud(
                    title = title,
                    instruction = instruction,
                    intervalMinutes = intervalMinutes,
                    isEnabled = enabled,
                    lastRunAtMs = lastRunAtMs
                )
            }
            val email = runCatching { Firebase.auth.currentUser?.email }.getOrNull()
            lastSyncedCounts = Triple(lastSyncedCounts.first, lastSyncedCounts.second, docs.size)
            _status.value = CloudSyncStatus.Synced(
                email = email,
                lastSyncedAtMs = System.currentTimeMillis(),
                memoryCount = lastSyncedCounts.first,
                skillCount = lastSyncedCounts.second,
                taskCount = lastSyncedCounts.third
            )
        }
    }

    private suspend fun pushPreferencesToFirestore(uid: String, s: AndeeSettings, fp: String) {
        val currentUser = runCatching { Firebase.auth.currentUser }.getOrNull() ?: return
        if (currentUser.uid != uid || activeUid != uid) return
        val path = "users/$uid/profile/preferences"
        val nowMs = System.currentTimeMillis()
        val basePayload = mutableMapOf<String, Any?>(
            "uid" to uid,
            "characterName" to s.character.name.take(40),
            "agentCallName" to s.agentCallName.trim().ifBlank { "A.S.U" }.take(40),
            "userCallName" to s.userCallName.trim().ifBlank { "Bos" }.take(40),
            "languageStyle" to s.languageStyle.trim().take(80),
            "behaviorPersonality" to s.behaviorPersonality.trim().take(300),
            "geminiLiveVoiceName" to SettingsRepository.normalizeGeminiLiveVoiceName(s.geminiLiveVoiceName).take(40),
            "geminiModelName" to SettingsRepository.normalizeGeminiModelName(s.geminiModelName).take(60),
            "brainModeName" to s.brainMode.name.take(32),
            "speechRate" to s.speechRate.toDouble().coerceIn(0.4, 2.2),
            "speechPitch" to s.speechPitch.toDouble().coerceIn(0.4, 2.2),
            "voicePresetName" to s.voicePreset.name.take(40),
            "voiceLocaleTag" to s.voiceLocaleTag.trim().take(20),
            "orbScale" to s.orbScale.toDouble().coerceIn(0.5, 2.0),
            "floatingOrbMenuLayoutName" to s.floatingOrbMenuLayout.name.take(32),
            "autoShowOrbWhenAppHidden" to s.autoShowOrbWhenAppHidden,
            "autoSpeakReplies" to s.autoSpeakReplies,
            "autoSummarizeNotifications" to s.autoSummarizeNotifications,
            "autoSpeakNotificationSummaries" to s.autoSpeakNotificationSummaries,
            "heartbeatEnabled" to s.heartbeatEnabled,
            "autoLearnToNotebook" to s.autoLearnToNotebook,
            "autoLearnSkills" to s.autoLearnSkills,
            "visionPerceptionEnabled" to s.visionPerceptionEnabled,
            "executionSafetyModeName" to s.executionSafetyMode.name.take(32),
            "volumeShortcutEnabled" to s.volumeShortcutEnabled,
            "screenControlOverlayEnabled" to s.screenControlOverlayEnabled,
            "preferBluetoothMic" to s.preferBluetoothMic,
            "continuousFollowUpConfirmEnabled" to s.continuousFollowUpConfirmEnabled,
            "followUpMicTimeoutSeconds" to s.followUpMicTimeoutSeconds.coerceIn(5, 60).toLong(),
            "headsetModeEnabled" to s.headsetModeEnabled,
            "headsetActiveSensingEnabled" to s.headsetActiveSensingEnabled,
            "bankingSafeModeEnabled" to s.bankingSafeModeEnabled,
            "gpsAutoLocationEnabled" to s.gpsAutoLocationEnabled,
            "customSensitivePackages" to s.customSensitivePackages.trim().take(1500),
            "firstSetupCompleted" to s.firstSetupCompleted,
            "referenceLocationSummary" to s.referenceLocationSummary.trim().take(200),
            "referenceCountryCode" to s.referenceCountryCode.trim().take(10),
            "referenceTimeZoneId" to s.referenceTimeZoneId.trim().take(64),
            "referenceLocationSource" to s.referenceLocationSource.trim().take(60),
            "referenceLocationUpdatedAtMs" to s.referenceLocationUpdatedAtMs.coerceAtLeast(0L),
            "updatedAtMs" to nowMs,
            "updatedAt" to FieldValue.serverTimestamp()
        ).filterValues { it != null }.toMutableMap()

        val firestore = getFirestoreOrNull() ?: return
        try {
            val docRef = firestore.document(path)
            val snap = docRef.get().awaitTask()
            if (snap.exists()) {
                docRef.update(basePayload).awaitTask()
            } else {
                basePayload["createdAt"] = FieldValue.serverTimestamp()
                docRef.set(basePayload).awaitTask()
            }
            lastSyncedPrefsFingerprint = fp
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            _status.value = CloudSyncStatus.Error("Gagal sinkron preferensi: ${e.localizedMessage ?: "error"}")
        }
    }

    private suspend fun pushMemoriesToFirestore(uid: String, items: List<MemoryNoteEntity>) {
        val currentUser = runCatching { Firebase.auth.currentUser }.getOrNull() ?: return
        if (currentUser.uid != uid || activeUid != uid) return
        for (item in items) {
            val title = item.title.trim().take(160)
            if (title.isBlank()) continue
            val content = item.content.trim().take(4000)
            val category = item.category.trim().ifBlank { "Preferensi" }.take(60)
            val docId = makeDeterministicDocId("mem", title)
            val fp = "$title|$content|$category|${item.isPinned}|${item.usageCount}"
            if (knownMemoryFingerprints[docId] == fp) continue

            val path = "users/$uid/memories/$docId"
            val payload = mutableMapOf<String, Any?>(
                "uid" to uid,
                "title" to title,
                "content" to content,
                "category" to category,
                "pinned" to item.isPinned,
                "usageCount" to item.usageCount.coerceIn(0, 1_000_000).toLong(),
                "updatedAtMs" to item.updatedAt.coerceAtLeast(0L),
                "updatedAt" to FieldValue.serverTimestamp()
            ).filterValues { it != null }.toMutableMap()

            val firestore = getFirestoreOrNull() ?: return
            try {
                val docRef = firestore.document(path)
                val snap = docRef.get().awaitTask()
                if (snap.exists()) {
                    docRef.update(payload).awaitTask()
                } else {
                    payload["createdAt"] = FieldValue.serverTimestamp()
                    docRef.set(payload).awaitTask()
                }
                knownMemoryFingerprints[docId] = fp
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleFirestoreError(e, OperationType.WRITE, path)
            }
        }
    }

    private suspend fun pushSkillsToFirestore(uid: String, items: List<AgentSkillEntity>) {
        val currentUser = runCatching { Firebase.auth.currentUser }.getOrNull() ?: return
        if (currentUser.uid != uid || activeUid != uid) return
        for (item in items) {
            val name = item.name.trim().take(160)
            if (name.isBlank()) continue
            val trigger = item.triggerPhrase.trim().take(300)
            val pkg = item.targetPackage.trim().take(180)
            val steps = item.stepsSummary.trim().take(2000)
            val seq = item.toolSequenceJson.trim().take(16000).ifBlank { "[]" }
            val docId = makeDeterministicDocId("skl", name)
            val fp = "$name|$trigger|$pkg|$steps|${item.isEnabled}|${item.successCount}"
            if (knownSkillFingerprints[docId] == fp) continue

            val path = "users/$uid/skills/$docId"
            val payload = mutableMapOf<String, Any?>(
                "uid" to uid,
                "name" to name,
                "triggerPhrase" to trigger,
                "targetPackage" to pkg,
                "stepsSummary" to steps,
                "toolSequenceJson" to seq,
                "usageCount" to item.usageCount.coerceIn(0, 1_000_000).toLong(),
                "successCount" to item.successCount.coerceIn(0, 1_000_000).toLong(),
                "enabled" to item.isEnabled,
                "autoLearned" to item.isAutoLearned,
                "updatedAtMs" to item.updatedAt.coerceAtLeast(0L),
                "updatedAt" to FieldValue.serverTimestamp()
            ).filterValues { it != null }.toMutableMap()

            val firestore = getFirestoreOrNull() ?: return
            try {
                val docRef = firestore.document(path)
                val snap = docRef.get().awaitTask()
                if (snap.exists()) {
                    docRef.update(payload).awaitTask()
                } else {
                    payload["createdAt"] = FieldValue.serverTimestamp()
                    docRef.set(payload).awaitTask()
                }
                knownSkillFingerprints[docId] = fp
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleFirestoreError(e, OperationType.WRITE, path)
            }
        }
    }

    private suspend fun pushTasksToFirestore(uid: String, items: List<ScheduledTaskEntity>) {
        val currentUser = runCatching { Firebase.auth.currentUser }.getOrNull() ?: return
        if (currentUser.uid != uid || activeUid != uid) return
        for (item in items) {
            val title = item.title.trim().take(160)
            val instruction = item.instruction.trim().take(2000)
            if (title.isBlank() || instruction.isBlank()) continue
            val docId = makeDeterministicDocId("tsk", title)
            val fp = "$title|$instruction|${item.intervalMinutes}|${item.isEnabled}"
            if (knownTaskFingerprints[docId] == fp) continue

            val path = "users/$uid/scheduled_tasks/$docId"
            val payload = mutableMapOf<String, Any?>(
                "uid" to uid,
                "title" to title,
                "instruction" to instruction,
                "intervalMinutes" to item.intervalMinutes.coerceIn(1, 10080).toLong(),
                "enabled" to item.isEnabled,
                "lastRunAtMs" to (item.lastRunAt ?: 0L).coerceAtLeast(0L),
                "updatedAtMs" to item.createdAt.coerceAtLeast(0L),
                "updatedAt" to FieldValue.serverTimestamp()
            ).filterValues { it != null }.toMutableMap()

            val firestore = getFirestoreOrNull() ?: return
            try {
                val docRef = firestore.document(path)
                val snap = docRef.get().awaitTask()
                if (snap.exists()) {
                    docRef.update(payload).awaitTask()
                } else {
                    payload["createdAt"] = FieldValue.serverTimestamp()
                    docRef.set(payload).awaitTask()
                }
                knownTaskFingerprints[docId] = fp
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleFirestoreError(e, OperationType.WRITE, path)
            }
        }
    }

    private fun buildPrefsFingerprint(s: AndeeSettings): String = listOf(
        s.character.name,
        s.agentCallName,
        s.userCallName,
        s.languageStyle,
        s.behaviorPersonality,
        s.geminiLiveVoiceName,
        s.geminiModelName,
        s.brainMode.name,
        "%.2f".format(s.speechRate),
        "%.2f".format(s.speechPitch),
        s.voicePreset.name,
        s.voiceLocaleTag,
        "%.2f".format(s.orbScale),
        s.floatingOrbMenuLayout.name,
        s.autoShowOrbWhenAppHidden,
        s.autoSpeakReplies,
        s.autoSummarizeNotifications,
        s.autoSpeakNotificationSummaries,
        s.heartbeatEnabled,
        s.autoLearnToNotebook,
        s.autoLearnSkills,
        s.visionPerceptionEnabled,
        s.executionSafetyMode.name,
        s.volumeShortcutEnabled,
        s.screenControlOverlayEnabled,
        s.preferBluetoothMic,
        s.continuousFollowUpConfirmEnabled,
        s.followUpMicTimeoutSeconds,
        s.headsetModeEnabled,
        s.headsetActiveSensingEnabled,
        s.bankingSafeModeEnabled,
        s.gpsAutoLocationEnabled,
        s.customSensitivePackages,
        s.referenceLocationSummary,
        s.referenceCountryCode,
        s.referenceTimeZoneId,
        s.referenceLocationSource,
        s.referenceLocationUpdatedAtMs
    ).joinToString("|")

    companion object {
        private const val TAG = "CloudSyncRepository"

        fun makeDeterministicDocId(prefix: String, naturalKey: String): String {
            val normalized = naturalKey.trim().lowercase()
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(normalized.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
                .take(16)
            val slug = normalized
                .replace(Regex("[^a-z0-9_.-]+"), "_")
                .trim('_')
                .take(40)
                .ifBlank { "item" }
            return "${prefix}_${slug}_$digest".take(120)
        }
    }
}
