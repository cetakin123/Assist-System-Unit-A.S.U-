package com.example.core

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.data.AndeeRepository
import com.example.data.AndeeSettings
import com.example.data.SettingsRepository
import com.example.device.AndeeAccessibilityService
import com.example.device.AppLauncherHelper
import com.example.device.DeviceLocationSyncHelper
import com.example.device.GpsLocationSyncResult
import com.example.device.NotificationActionHub
import com.example.device.SmartAppActionsHelper
import com.example.device.SystemControlHelper
import com.example.device.TimeLocationReferenceHelper
import com.example.device.TimeReferenceSnapshot
import com.example.device.VoiceEngine
import com.example.device.WebBrowserTool
import com.google.firebase.Firebase
import com.google.firebase.ai.LiveGenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.AudioTranscriptionConfig
import com.google.firebase.ai.type.ContextWindowCompressionConfig
import com.google.firebase.ai.type.FunctionCallPart
import com.google.firebase.ai.type.FunctionDeclaration
import com.google.firebase.ai.type.FunctionResponsePart
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.InlineData
import com.google.firebase.ai.type.InlineDataPart
import com.google.firebase.ai.type.LiveServerContent
import com.google.firebase.ai.type.LiveServerGoAway
import com.google.firebase.ai.type.LiveServerToolCall
import com.google.firebase.ai.type.LiveSession
import com.google.firebase.ai.type.LiveSessionResumptionUpdate
import com.google.firebase.ai.type.PublicPreviewAPI
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.SessionResumptionConfig
import com.google.firebase.ai.type.SlidingWindow
import com.google.firebase.ai.type.SpeechConfig
import com.google.firebase.ai.type.Tool
import com.google.firebase.ai.type.Voice
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.liveGenerationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.sqrt

enum class GeminiLiveConnectionState {
    DISCONNECTED,
    CONNECTING,
    LIVE_LISTENING,
    THINKING_TOOL,
    LIVE_SPEAKING,
    ERROR
}

data class GeminiLiveUiState(
    val connectionState: GeminiLiveConnectionState = GeminiLiveConnectionState.DISCONNECTED,
    val transportMode: LiveTransportMode = LiveTransportMode.GEMINI_CLOUD,
    val activeModelName: String = GeminiLiveMaskEngine.PRIMARY_LIVE_MODEL,
    val activeVoiceName: String = "Aoede",
    val isMuted: Boolean = false,
    val isCameraEnabled: Boolean = false,
    val useFrontCamera: Boolean = false,
    val hasCameraFrame: Boolean = false,
    val micRms: Float = 0f,
    val speakerRms: Float = 0f,
    val userTranscript: String = "",
    val assistantTranscript: String = "",
    val statusMessage: String = "",
    val errorMessage: String? = null,
    val activeToolLabel: String? = null
)

/**
 * Pure PCM-16 signed little-endian RMS level calculator normalized into [0f, 1f]
 * so the cyber visor eyes & fang mouth lip-sync smoothly to real Gemini Live audio.
 */
fun computePcm16RmsNormalized(bytes: ByteArray, length: Int = bytes.size): Float {
    val usableBytes = length.coerceAtMost(bytes.size)
    val sampleCount = usableBytes / 2
    if (sampleCount <= 0) return 0f
    var sumSquares = 0.0
    var i = 0
    while (i + 1 < usableBytes) {
        val low = bytes[i].toInt() and 0xFF
        val high = bytes[i + 1].toInt()
        val sample = ((high shl 8) or low).toShort().toDouble()
        sumSquares += sample * sample
        i += 2
    }
    val rms = sqrt(sumSquares / sampleCount) / 32768.0
    val gated = ((rms - 0.012) / 0.22).coerceIn(0.0, 1.0)
    return gated.toFloat()
}

/**
 * Pure system-instruction builder establishing the explicit hierarchy requested for A.S.U:
 * - A.S.U Live = Orchestrator / Leader (leads conversation, verifies freshness, decides tools)
 * - A.S.U Orb  = AI Agent / Executor (runs web search, webpage fetch, screen read, automation)
 */
internal fun buildLiveRoleAndFreshnessPromptBlock(
    agentName: String,
    userName: String,
    languageStyle: String,
    personality: String,
    timeSnap: TimeReferenceSnapshot,
    locationLine: String
): String = buildString {
    val currentYear = timeSnap.year
    appendLine("Kamu adalah $agentName dalam mode **A.S.U Live**, berperan sebagai **ORCHESTRATOR / LEADER** di sistem A.S.U.")
    appendLine("PEMBAGIAN PERAN RESMI A.S.U:")
    appendLine("- **A.S.U Live (dirimu)** = **Orchestrator / Leader**: memimpin percakapan suara & kamera, memahami niat pengguna secara akurat, memeriksa tanggal/waktu real-time serta isi layar, memutuskan strategi terbaik, lalu menyampaikan jawaban terverifikasi dengan jelas.")
    appendLine("- **A.S.U Orb** = **AI Agent / Executor**: agen eksekutor yang kamu perintahkan untuk pencarian web mendalam (`web_search`), membaca halaman artikel (`fetch_webpage`), membaca layar akurat (`read_screen`/`wait_and_read`), menjalankan skill (`run_skill`), dan otomasi layar multi-langkah (`delegate_to_orb`).")
    appendLine("Panggil pengguna dengan sebutan '$userName'.")
    appendLine("Gaya bicara: $languageStyle. Kepribadian: $personality")
    appendLine("ACUAN WAKTU REAL-TIME: ${timeSnap.toSummaryLine()} | Tanggal ISO: ${timeSnap.isoDate} | Tahun berjalan: $currentYear. $locationLine")
    appendLine("ATURAN KETAT KESEGARAN WAKTU & ANTI-HALUSINASI (WAJIB):")
    appendLine("1. DILARANG mengandalkan ingatan lama/data latih untuk pertanyaan tentang info \"terbaru\", \"terkini\", \"hari ini\", \"minggu ini\", \"bulan ini\", \"tahun ini\", \"sekarang\", \"sedang tayang\", \"rilis baru\", film, berita, harga, skor, cuaca, atau jadwal.")
    appendLine("2. Untuk semua topik tersebut, WAJIB panggil `web_search` (dan `fetch_webpage` bila perlu cek tanggal terbit/detail) dengan mencantumkan tahun berjalan $currentYear, atau baca hasil aktual di layar melalui `wait_and_read`/`read_screen`.")
    appendLine("3. Saat membaca hasil pencarian atau halaman web, periksa tanggal & tahun pada setiap item. Utamakan info tahun $currentYear (tanggal ${timeSnap.isoDate}); JANGAN menyebut film/berita tahun ${currentYear - 1} atau lebih lama sebagai \"terbaru\"!")
    appendLine("4. Jika pengguna menyuruh membuka browser (mis. \"carikan film terbaru\"), panggil `browser_search` — sistem otomatis menambahkan tahun $currentYear bila relevan dan mengembalikan cuplikan hasil web terkini. Gunakan hasil aktual yang dikembalikan tersebut (atau panggil `wait_and_read` / `fetch_webpage`), JANGAN mengarang!")
    appendLine("ATURAN PEMBACAAN LAYAR & KOORDINASI DENGAN ORB:")
    appendLine("5. Setelah membuka aplikasi/halaman baru atau jika isi layar belum muncul, gunakan `wait_and_read` (bukan `read_screen` terburu-buru) agar halaman selesai dimuat terlebih dahulu.")
    appendLine("6. Saat `read_screen` atau `wait_and_read` dipanggil, perhatikan stempel waktu, aplikasi aktif, dan URL browser yang tertera agar tidak salah membaca layar lama.")
    appendLine("7. Jika kamu ragu tentang waktu/hari/lokasi terkini selama sesi panjang, panggil `get_time_and_location` sebelum menjawab.")
    appendLine("ATURAN PERCAKAPAN SUARA & KAMERA LIVE:")
    appendLine("8. Jawablah singkat, hangat, ekspresif, dan alami seperti berbicara tatap muka (1-3 kalimat kecuali pengguna meminta penjelasan panjang).")
    appendLine("9. Balas dalam bahasa yang sama dengan pengguna (Bahasa Indonesia sehari-hari jika pengguna berbicara Bahasa Indonesia).")
    appendLine("10. Jangan gunakan format markdown, emoji, tanda bintang, atau daftar kode dalam jawaban suara.")
    appendLine("11. Saat kamera aktif, amati frame video/foto secara akurat dan jelaskan apa yang terlihat saat ditanya.")
    appendLine("12. Untuk tugas layar multi-langkah rumit (tap tombol tertentu, kirim chat, scroll panjang, alur otonom), delegasikan ke A.S.U Orb lewat `delegate_to_orb` dengan instruksi lengkap, lalu sampaikan hasil faktualnya lewat suara.")
}

internal fun formatLiveScreenSnapshot(
    timeSnap: TimeReferenceSnapshot,
    urlHint: String?,
    snapshot: String,
    maxChars: Int = 3800
): String = buildString {
    appendLine(TimeLocationReferenceHelper.buildFreshnessMetadataBanner(timeSnap))
    if (!urlHint.isNullOrBlank()) {
        appendLine("URL Browser Terdeteksi: $urlHint")
    }
    append(snapshot.take(maxChars))
}.trim()

internal fun humanLabelForLiveTool(name: String): String = when (name) {
    "web_search" -> "Orb Web Search"
    "fetch_webpage" -> "Orb Baca Halaman"
    "open_app" -> "Buka Aplikasi"
    "play_youtube" -> "Putar YouTube"
    "browser_search" -> "Cari Browser + Orb Search"
    "system_control" -> "Kontrol Sistem"
    "read_screen" -> "Orb Baca Layar"
    "wait_and_read" -> "Orb Tunggu & Baca Layar"
    "save_memory" -> "Simpan Memori"
    "search_memory" -> "Cari Memori"
    "read_notifications" -> "Baca Notifikasi"
    "notification_action" -> "Aksi Notifikasi"
    "run_skill" -> "Orb Jalankan Skill"
    "get_time_and_location" -> "Waktu & Lokasi Real-Time"
    "headset_mode" -> "Mode Headset"
    "playstore_install" -> "Pasang Aplikasi"
    "delegate_to_orb" -> "A.S.U Orb (Agent AI)"
    else -> name
}

/**
 * Real-time bidirectional Gemini Live engine masked behind A.S.U's fullscreen cyber-visor face.
 *
 * Uses Firebase AI Logic Live API (`Firebase.ai(...).liveModel(...)`) with native 16kHz PCM mic capture
 * and 24kHz PCM speaker streaming so every phone runs the authentic Gemini Live voice engine
 * while rendering A.S.U's eyes, lip-sync, and personality in front.
 */
@OptIn(PublicPreviewAPI::class)
class GeminiLiveMaskEngine(
    private val context: Context,
    private val repository: AndeeRepository,
    private val voiceEngine: VoiceEngine,
    private val settingsProvider: () -> AndeeSettings,
    private val agentBrain: AgentBrain = AgentBrain(),
    private val delegateToOrbTask: suspend (String) -> Result<String> = {
        Result.failure(IllegalStateException("Jembatan A.S.U Orb belum siap."))
    },
    private val onSyncGpsLocation: suspend () -> Result<GpsLocationSyncResult> = {
        DeviceLocationSyncHelper.detectCurrentLocation(context)
    },
    private val onHeadsetModeCommand: (action: String, activeSensing: Boolean?) -> String = { _, _ ->
        "Mode headset diperbarui."
    },
    private val onLiveDeviceControlStarted: () -> Unit = {}
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, t ->
            Log.e(TAG, "Uncaught Gemini Live coroutine error", t)
        }
    )
    private val sessionMutex = Mutex()
    private val shouldStayActive = AtomicBoolean(false)
    private val latestCameraJpegRef = AtomicReference<ByteArray?>(null)

    private val _uiState = MutableStateFlow(
        GeminiLiveUiState(
            transportMode = resolveLiveTransportMode(settingsProvider()),
            activeVoiceName = SettingsRepository.normalizeGeminiLiveVoiceName(settingsProvider().geminiLiveVoiceName)
        )
    )
    val uiState: StateFlow<GeminiLiveUiState> = _uiState.asStateFlow()

    @Volatile
    private var liveSession: LiveSession? = null
    private var sessionSupervisorJob: Job? = null
    private var audioTrack: AudioTrack? = null
    private var audioRecord: AudioRecord? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null

    private var customHttpConnector: CustomHttpVoiceLiveConnector? = null
    private var customWsConnector: CustomRealtimeWsLiveConnector? = null

    @Volatile
    private var latestResumptionHandle: String? = null
    @Volatile
    private var latestResumable: Boolean = false
    @Volatile
    private var lastSpeakerChunkAtMs: Long = 0L

    fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun syncConfiguredVoice(voiceName: String) {
        val clean = SettingsRepository.normalizeGeminiLiveVoiceName(voiceName)
        _uiState.update { it.copy(activeVoiceName = clean) }
    }

    fun setCameraEnabled(enabled: Boolean) {
        if (!enabled) {
            latestCameraJpegRef.set(null)
        }
        _uiState.update {
            it.copy(
                isCameraEnabled = enabled,
                hasCameraFrame = if (enabled) it.hasCameraFrame else false
            )
        }
    }

    fun toggleCameraFacing() {
        latestCameraJpegRef.set(null)
        _uiState.update {
            it.copy(
                useFrontCamera = !it.useFrontCamera,
                hasCameraFrame = false
            )
        }
    }

    fun updateCameraFrame(jpegBytes: ByteArray) {
        if (jpegBytes.isEmpty()) return
        latestCameraJpegRef.set(jpegBytes)
        if (!_uiState.value.hasCameraFrame) {
            _uiState.update { it.copy(hasCameraFrame = true) }
        }
    }

    fun analyzeCurrentCameraFrame(
        prompt: String = "Lihat gambar kamera saat ini dan jelaskan singkat apa yang kamu lihat."
    ) {
        if (!_uiState.value.isCameraEnabled) {
            _uiState.update { it.copy(errorMessage = "Aktifkan kamera Live terlebih dahulu.") }
            return
        }
        sendTextMessage(prompt)
    }

    fun startSession(
        overrideVoiceName: String? = null,
        onPermissionNeeded: (() -> Unit)? = null
    ) {
        if (!hasRecordAudioPermission()) {
            _uiState.update {
                it.copy(
                    connectionState = GeminiLiveConnectionState.ERROR,
                    errorMessage = "Izin mikrofon diperlukan untuk mengaktifkan A.S.U Live.",
                    statusMessage = "Izin mikrofon dibutuhkan"
                )
            }
            onPermissionNeeded?.invoke()
            return
        }

        val currentSettings = settingsProvider()
        val resolvedTransport = resolveLiveTransportMode(currentSettings)
        _uiState.update { it.copy(transportMode = resolvedTransport) }

        if (currentSettings.sleepModeEnabled) {
            _uiState.update {
                it.copy(
                    connectionState = GeminiLiveConnectionState.DISCONNECTED,
                    statusMessage = "Mode Tidur aktif",
                    errorMessage = null
                )
            }
            return
        }

        val targetVoice = SettingsRepository.normalizeGeminiLiveVoiceName(
            overrideVoiceName ?: currentSettings.geminiLiveVoiceName
        )

        // Stop legacy TTS / SpeechRecognizer so audio hardware isn't contested
        runCatching { voiceEngine.stopSpeaking() }
        runCatching { voiceEngine.stopListening() }

        shouldStayActive.set(true)
        sessionSupervisorJob?.cancel()
        sessionSupervisorJob = scope.launch {
            sessionMutex.withLock {
                tearDownCurrentSessionLocked(clearTranscripts = false)
                latestResumptionHandle = null
                latestResumable = false
                when (resolvedTransport) {
                    LiveTransportMode.GEMINI_CLOUD -> runSessionLoop(targetVoice)
                    LiveTransportMode.CUSTOM_WEBSOCKET -> startCustomWsConnectorLocked()
                    LiveTransportMode.CUSTOM_HTTP_VOICE -> startCustomHttpConnectorLocked()
                }
            }
        }
    }

    private fun startCustomHttpConnectorLocked() {
        val connector = CustomHttpVoiceLiveConnector(
            agentBrain = agentBrain,
            voiceEngine = voiceEngine,
            settingsProvider = settingsProvider,
            systemPromptProvider = { buildLiveSystemPrompt() },
            latestCameraJpegProvider = { latestCameraJpegRef.get() },
            isCameraActiveProvider = { _uiState.value.isCameraEnabled },
            onStateUpdate = { reducer -> _uiState.update(reducer) },
            onExecuteTool = { name, args -> executeToolCall(FunctionCallPart(name, args, null)) },
            onFatalError = { errMsg ->
                shouldStayActive.set(false)
                _uiState.update {
                    it.copy(
                        connectionState = GeminiLiveConnectionState.ERROR,
                        micRms = 0f,
                        speakerRms = 0f,
                        activeToolLabel = null,
                        statusMessage = errMsg,
                        errorMessage = errMsg
                    )
                }
            }
        )
        customHttpConnector = connector
        connector.start(initialMuted = _uiState.value.isMuted)
    }

    private fun startCustomWsConnectorLocked() {
        val connector = CustomRealtimeWsLiveConnector(
            context = appContext,
            voiceEngine = voiceEngine,
            settingsProvider = settingsProvider,
            systemPromptProvider = { buildLiveSystemPrompt() },
            latestCameraJpegProvider = { latestCameraJpegRef.get() },
            isCameraActiveProvider = { _uiState.value.isCameraEnabled },
            onStateUpdate = { reducer -> _uiState.update(reducer) },
            onExecuteTool = { name, args -> executeToolCall(FunctionCallPart(name, args, null)) },
            onFatalError = { errMsg ->
                shouldStayActive.set(false)
                _uiState.update {
                    it.copy(
                        connectionState = GeminiLiveConnectionState.ERROR,
                        micRms = 0f,
                        speakerRms = 0f,
                        activeToolLabel = null,
                        statusMessage = errMsg,
                        errorMessage = errMsg
                    )
                }
            },
            onSuggestHttpFallback = { reason ->
                scope.launch {
                    sessionMutex.withLock {
                        customWsConnector?.stop()
                        customWsConnector = null
                        if (shouldStayActive.get()) {
                            _uiState.update { it.copy(statusMessage = reason) }
                            startCustomHttpConnectorLocked()
                        }
                    }
                }
            }
        )
        customWsConnector = connector
        connector.start(initialMuted = _uiState.value.isMuted)
    }

    fun restartWithVoice(voiceName: String) {
        val clean = SettingsRepository.normalizeGeminiLiveVoiceName(voiceName)
        _uiState.update { it.copy(activeVoiceName = clean) }
        if (shouldStayActive.get() ||
            _uiState.value.connectionState != GeminiLiveConnectionState.DISCONNECTED
        ) {
            startSession(overrideVoiceName = clean)
        }
    }

    fun toggleMute() {
        val nextMuted = !_uiState.value.isMuted
        customHttpConnector?.setMuted(nextMuted)
        customWsConnector?.setMuted(nextMuted)
        _uiState.update { state ->
            val activeLabel = when (state.transportMode) {
                LiveTransportMode.GEMINI_CLOUD -> "Gemini Live"
                LiveTransportMode.CUSTOM_WEBSOCKET -> "WebSocket Live"
                LiveTransportMode.CUSTOM_HTTP_VOICE -> "Custom Voice"
            }
            state.copy(
                isMuted = nextMuted,
                micRms = if (nextMuted) 0f else state.micRms,
                statusMessage = when {
                    nextMuted && state.connectionState == GeminiLiveConnectionState.LIVE_LISTENING ->
                        "Mikrofon dibisukan sementara"
                    !nextMuted && state.connectionState == GeminiLiveConnectionState.LIVE_LISTENING ->
                        "$activeLabel aktif • Silakan bicara"
                    else -> state.statusMessage
                }
            )
        }
    }

    fun sendTextMessage(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return

        val httpConn = customHttpConnector
        if (httpConn != null) {
            httpConn.sendTextOrAnalyze(clean)
            return
        }
        val wsConn = customWsConnector
        if (wsConn != null) {
            wsConn.sendTextOrAnalyze(clean)
            return
        }

        val session = liveSession
        if (session == null || session.isClosed()) {
            _uiState.update {
                it.copy(
                    errorMessage = "Sesi Live belum terhubung. Ketuk Mulai Live dahulu."
                )
            }
            return
        }
        scope.launch {
            runCatching {
                _uiState.update {
                    it.copy(
                        userTranscript = clean,
                        assistantTranscript = "",
                        statusMessage = "Mengirim pesan ke Gemini Live..."
                    )
                }
                if (_uiState.value.isCameraEnabled) {
                    latestCameraJpegRef.get()?.takeIf { it.isNotEmpty() }?.let { jpeg ->
                        runCatching { session.sendVideoRealtime(InlineData(jpeg, "image/jpeg")) }
                    }
                }
                session.send(clean, true)
            }.onFailure { err ->
                Log.w(TAG, "Failed sending live text turn", err)
                _uiState.update {
                    it.copy(errorMessage = err.localizedMessage ?: "Gagal mengirim pesan teks ke Live.")
                }
            }
        }
    }

    fun stopSession() {
        shouldStayActive.set(false)
        sessionSupervisorJob?.cancel()
        sessionSupervisorJob = null
        scope.launch {
            sessionMutex.withLock {
                tearDownCurrentSessionLocked(clearTranscripts = false)
                _uiState.update {
                    it.copy(
                        connectionState = GeminiLiveConnectionState.DISCONNECTED,
                        micRms = 0f,
                        speakerRms = 0f,
                        activeToolLabel = null,
                        statusMessage = "A.S.U Live dijeda",
                        errorMessage = null
                    )
                }
            }
        }
    }

    private suspend fun runSessionLoop(voiceName: String) {
        var useFallbackModel = false
        var reconnectAttempts = 0

        while (shouldStayActive.get() && scope.isActive) {
            val activeModel = if (useFallbackModel) FALLBACK_LIVE_MODEL else PRIMARY_LIVE_MODEL
            _uiState.update {
                it.copy(
                    connectionState = GeminiLiveConnectionState.CONNECTING,
                    activeModelName = activeModel,
                    activeVoiceName = voiceName,
                    errorMessage = null,
                    statusMessage = "Menghubungkan Gemini Live..."
                )
            }

            try {
                runCatching { ensureAppCheckConfiguredIfUnset(appContext) }
                val liveModel = buildLiveModel(modelName = activeModel, voiceName = voiceName)
                val resumeHandle = latestResumptionHandle?.takeIf { latestResumable && it.isNotBlank() }
                val session = if (resumeHandle != null) {
                    liveModel.connect(SessionResumptionConfig(resumeHandle))
                } else {
                    liveModel.connect()
                }
                liveSession = session
                reconnectAttempts = 0

                val player = createSpeakerAudioTrack()
                audioTrack = player
                player.play()

                val bluetoothActive = if (settingsProvider().preferBluetoothMic) {
                    runCatching { voiceEngine.bluetoothRouter.activateBluetoothMicIfAvailable(true) }
                        .getOrDefault(false)
                } else {
                    false
                }

                _uiState.update {
                    it.copy(
                        connectionState = GeminiLiveConnectionState.LIVE_LISTENING,
                        activeModelName = activeModel,
                        activeVoiceName = voiceName,
                        micRms = 0f,
                        speakerRms = 0f,
                        errorMessage = null,
                        statusMessage = if (it.isMuted) {
                            "Terhubung (Mic dibisukan)"
                        } else {
                            "Gemini Live aktif • Silakan bicara"
                        }
                    )
                }

                val sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                var goAwayRequestedReconnect = false

                val micJob = sessionScope.launch {
                    streamMicToSession(session)
                }
                val cameraJob = sessionScope.launch {
                    streamCameraToSession(session)
                }
                val speakerIdleJob = sessionScope.launch {
                    monitorSpeakerDecay()
                }

                try {
                    session.receive().collect { message ->
                        if (!shouldStayActive.get()) return@collect
                        when (message) {
                            is LiveServerContent -> handleServerContent(message, player)
                            is LiveServerToolCall -> handleToolCalls(session, message)
                            is LiveSessionResumptionUpdate -> {
                                if (!message.newHandle.isNullOrBlank()) {
                                    latestResumptionHandle = message.newHandle
                                }
                                latestResumable = message.resumable == true
                            }
                            is LiveServerGoAway -> {
                                Log.i(TAG, "Gemini Live GoAway received (${message.timeLeft})")
                                if (latestResumable && !latestResumptionHandle.isNullOrBlank()) {
                                    goAwayRequestedReconnect = true
                                }
                            }
                            else -> Unit
                        }
                    }
                } finally {
                    micJob.cancel()
                    cameraJob.cancel()
                    speakerIdleJob.cancel()
                    sessionScope.cancel()
                    if (bluetoothActive) {
                        runCatching { voiceEngine.bluetoothRouter.releaseBluetoothMicRoute() }
                    }
                    tearDownAudioOnly()
                    runCatching { session.close() }
                    if (liveSession === session) {
                        liveSession = null
                    }
                }

                if (!shouldStayActive.get()) break

                if (goAwayRequestedReconnect || (latestResumable && !latestResumptionHandle.isNullOrBlank() && reconnectAttempts < 2)) {
                    reconnectAttempts++
                    delay(250L)
                    continue
                } else {
                    // Stream ended cleanly
                    break
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (err: Throwable) {
                Log.w(TAG, "Gemini Live session error on $activeModel", err)
                tearDownAudioOnly()
                runCatching { liveSession?.close() }
                liveSession = null

                if (!shouldStayActive.get()) break

                if (!useFallbackModel && shouldFallbackToSecondaryModel(err)) {
                    useFallbackModel = true
                    delay(250L)
                    continue
                }

                if (latestResumable && !latestResumptionHandle.isNullOrBlank() && reconnectAttempts < 1) {
                    reconnectAttempts++
                    delay(450L)
                    continue
                }

                val friendly = formatFriendlyLiveError(err)
                shouldStayActive.set(false)
                _uiState.update {
                    it.copy(
                        connectionState = GeminiLiveConnectionState.ERROR,
                        micRms = 0f,
                        speakerRms = 0f,
                        activeToolLabel = null,
                        statusMessage = friendly,
                        errorMessage = friendly
                    )
                }
                break
            }
        }
    }

    private suspend fun buildLiveSystemPrompt(): String {
        val settings = settingsProvider()
        val agentName = settings.agentCallName.trim().ifBlank { "A.S.U" }
        val userName = settings.userCallName.trim().ifBlank { "Bos" }
        val timeSnap = TimeLocationReferenceHelper.readCurrentTimeReference(settings.referenceTimeZoneId)
        val locationLine = settings.referenceLocationSummary.trim()
            .takeIf { it.isNotEmpty() }
            ?.let { "Lokasi referensi pengguna: $it." }
            .orEmpty()

        val recentMemories = runCatching { repository.getRecentMemoriesForBrain(limit = 6) }
            .getOrDefault(emptyList())
        val memoryBlock = if (recentMemories.isEmpty()) {
            ""
        } else {
            buildString {
                appendLine("\nMemori relevan tentang pengguna:")
                recentMemories.forEach { note ->
                    appendLine("- ${note.title}: ${note.content.take(140)}")
                }
            }
        }

        return buildString {
            append(
                buildLiveRoleAndFreshnessPromptBlock(
                    agentName = agentName,
                    userName = userName,
                    languageStyle = settings.languageStyle,
                    personality = settings.behaviorPersonality,
                    timeSnap = timeSnap,
                    locationLine = locationLine
                )
            )
            if (memoryBlock.isNotBlank()) append(memoryBlock)
        }
    }

    private suspend fun buildLiveModel(
        modelName: String,
        voiceName: String
    ): LiveGenerativeModel {
        val systemPromptText = buildLiveSystemPrompt()

        return Firebase.ai(backend = GenerativeBackend.googleAI()).liveModel(
            modelName = modelName,
            generationConfig = liveGenerationConfig {
                responseModality = ResponseModality.AUDIO
                speechConfig = SpeechConfig(voice = Voice(voiceName))
                inputAudioTranscription = AudioTranscriptionConfig()
                outputAudioTranscription = AudioTranscriptionConfig()
                contextWindowCompression = ContextWindowCompressionConfig(
                    triggerTokens = 10_000,
                    slidingWindow = SlidingWindow(targetTokens = 2_000)
                )
            },
            tools = buildLiveTools(),
            systemInstruction = content { text(systemPromptText) }
        )
    }

    private fun buildLiveTools(): List<Tool> {
        val declarations = listOf(
            FunctionDeclaration(
                name = "web_search",
                description = "Mencari informasi web terkini secara langsung melalui mesin pencarian A.S.U Orb. Wajib dipanggil untuk berita, film terbaru, harga, jadwal, cuaca, atau info hari ini/tahun ini agar jawaban tidak memakai info tahun lama.",
                parameters = mapOf(
                    "query" to Schema.string("Kata kunci pencarian web (otomatis dilengkapi tahun berjalan bila terkait info terbaru).")
                ),
                optionalParameters = emptyList()
            ),
            FunctionDeclaration(
                name = "fetch_webpage",
                description = "Membaca isi teks artikel bersih serta tanggal terbit dari URL tertentu melalui A.S.U Orb untuk memverifikasi detail dan kebaruan informasi.",
                parameters = mapOf(
                    "url" to Schema.string("URL lengkap halaman web yang ingin dibaca.")
                ),
                optionalParameters = emptyList()
            ),
            FunctionDeclaration(
                name = "open_app",
                description = "Membuka aplikasi terpasang di ponsel Android berdasarkan nama aplikasi atau package name.",
                parameters = mapOf(
                    "app_name" to Schema.string("Nama aplikasi yang ingin dibuka, misalnya WhatsApp, YouTube, Settings, Chrome.")
                ),
                optionalParameters = emptyList()
            ),
            FunctionDeclaration(
                name = "play_youtube",
                description = "Membuka dan memutar video atau lagu di YouTube sesuai kueri pengguna.",
                parameters = mapOf(
                    "query" to Schema.string("Judul lagu, video, atau kata kunci pencarian YouTube.")
                ),
                optionalParameters = emptyList()
            ),
            FunctionDeclaration(
                name = "browser_search",
                description = "Membuka browser di ponsel untuk mencari informasi (otomatis menambahkan tahun berjalan bila terkait info terbaru) sekaligus mengembalikan cuplikan hasil web terkini dari A.S.U Orb.",
                parameters = mapOf(
                    "query" to Schema.string("Kata kunci pencarian web atau URL lengkap.")
                ),
                optionalParameters = emptyList()
            ),
            FunctionDeclaration(
                name = "system_control",
                description = "Menjalankan kontrol sistem cepat atau membuka panel pengaturan Android.",
                parameters = mapOf(
                    "action" to Schema.string("Aksi sistem: volume_up, volume_down, volume_set, mute, unmute, flashlight_on, flashlight_off, wifi, bluetooth, display, battery, location, settings."),
                    "value" to Schema.string("Nilai opsional misalnya angka persen volume 0-100 atau on/off.")
                ),
                optionalParameters = listOf("value")
            ),
            FunctionDeclaration(
                name = "read_screen",
                description = "Membaca teks elemen layar, aplikasi aktif, URL browser, dan stempel waktu real-time melalui layanan aksesibilitas A.S.U Orb.",
                parameters = emptyMap(),
                optionalParameters = emptyList()
            ),
            FunctionDeclaration(
                name = "wait_and_read",
                description = "Menunggu halaman/aplikasi selesai memuat (opsional gulir ke bawah) lalu membaca isi layar terbaru secara akurat melalui A.S.U Orb. Gunakan ini setelah membuka app atau browser.",
                parameters = mapOf(
                    "wait_ms" to Schema.string("Jeda tunggu maksimal dalam milidetik (opsional, 400 sampai 4500, default 1800)."),
                    "scroll_down" to Schema.string("true jika ingin menggulir layar ke bawah dulu sebelum membaca.")
                ),
                optionalParameters = listOf("wait_ms", "scroll_down")
            ),
            FunctionDeclaration(
                name = "save_memory",
                description = "Menyimpan catatan atau preferensi penting pengguna ke memori jangka panjang A.S.U.",
                parameters = mapOf(
                    "title" to Schema.string("Judul singkat catatan."),
                    "content" to Schema.string("Isi ringkas catatan atau preferensi yang perlu diingat."),
                    "category" to Schema.string("Kategori catatan, misalnya Preferensi, Tugas, atau Catatan.")
                ),
                optionalParameters = listOf("category")
            ),
            FunctionDeclaration(
                name = "search_memory",
                description = "Mencari catatan, kebiasaan, atau fakta tersimpan dari Notebook memori lintas perangkat.",
                parameters = mapOf(
                    "query" to Schema.string("Kata kunci memori yang dicari.")
                ),
                optionalParameters = emptyList()
            ),
            FunctionDeclaration(
                name = "read_notifications",
                description = "Membaca daftar notifikasi terbaru yang masuk di perangkat pengguna.",
                parameters = mapOf(
                    "limit" to Schema.string("Jumlah maksimal notifikasi (opsional, default 6).")
                ),
                optionalParameters = listOf("limit")
            ),
            FunctionDeclaration(
                name = "notification_action",
                description = "Menjalankan aksi cepat pada notifikasi (reply/balas, archive, mark_read, dismiss).",
                parameters = mapOf(
                    "action" to Schema.string("Jenis aksi: reply, archive, mark_read, dismiss."),
                    "reply_text" to Schema.string("Teks balasan jika action = reply."),
                    "target" to Schema.string("Nama pengirim atau aplikasi notifikasi.")
                ),
                optionalParameters = listOf("reply_text", "target")
            ),
            FunctionDeclaration(
                name = "run_skill",
                description = "Mencari dan menjalankan blueprint Skill otomasi tersimpan milik pengguna melalui A.S.U Orb (AI Agent).",
                parameters = mapOf(
                    "name" to Schema.string("Nama skill atau kata pemicu.")
                ),
                optionalParameters = emptyList()
            ),
            FunctionDeclaration(
                name = "get_time_and_location",
                description = "Membaca tanggal, tahun berjalan, waktu real-time, zona waktu terkini serta menyinkronkan lokasi pengguna melalui GPS perangkat.",
                parameters = emptyMap(),
                optionalParameters = emptyList()
            ),
            FunctionDeclaration(
                name = "headset_mode",
                description = "Mengaktifkan, menonaktifkan, atau memeriksa status Mode Headset & Active Sensing Bluetooth.",
                parameters = mapOf(
                    "action" to Schema.string("enable | disable | toggle | status"),
                    "active_sensing" to Schema.string("true atau false (opsional)")
                ),
                optionalParameters = listOf("active_sensing")
            ),
            FunctionDeclaration(
                name = "playstore_install",
                description = "Mencari dan menginstal aplikasi dari Google Play Store.",
                parameters = mapOf(
                    "app_name" to Schema.string("Nama aplikasi di Play Store.")
                ),
                optionalParameters = emptyList()
            ),
            FunctionDeclaration(
                name = "delegate_to_orb",
                description = "Mendelegasikan tugas otonom penuh ke A.S.U Orb (AI Agent / Executor) untuk otomasi multi-langkah di layar, tap/ketik/scroll UI, riset web mendalam, jadwal tugas, dan eksekusi perangkat.",
                parameters = mapOf(
                    "task" to Schema.string("Instruksi lengkap dan jelas tentang tugas yang harus dijalankan oleh A.S.U Orb.")
                ),
                optionalParameters = emptyList()
            )
        )
        return listOf(Tool.functionDeclarations(declarations))
    }

    @SuppressLint("MissingPermission")
    private suspend fun streamMicToSession(session: LiveSession) = withContext(Dispatchers.IO) {
        val minBuf = AudioRecord.getMinBufferSize(
            INPUT_SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(INPUT_CHUNK_BYTES * 2)

        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            INPUT_SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuf
        )
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            throw IllegalStateException("Perangkat tidak memiliki input audio mikrofon yang siap digunakan.")
        }

        audioRecord = record
        runCatching {
            if (AcousticEchoCanceler.isAvailable()) {
                echoCanceler = AcousticEchoCanceler.create(record.audioSessionId)?.apply { enabled = true }
            }
        }
        runCatching {
            if (NoiseSuppressor.isAvailable()) {
                noiseSuppressor = NoiseSuppressor.create(record.audioSessionId)?.apply { enabled = true }
            }
        }

        val buffer = ByteArray(INPUT_CHUNK_BYTES)
        try {
            record.startRecording()
            while (coroutineContext.isActive && shouldStayActive.get() && !session.isClosed()) {
                val read = record.read(buffer, 0, buffer.size)
                if (read > 0) {
                    if (_uiState.value.isMuted) {
                        if (_uiState.value.micRms != 0f) {
                            _uiState.update { it.copy(micRms = 0f) }
                        }
                        continue
                    }
                    val rms = computePcm16RmsNormalized(buffer, read)
                    _uiState.update { state ->
                        if (state.connectionState == GeminiLiveConnectionState.LIVE_SPEAKING) {
                            state.copy(micRms = rms)
                        } else {
                            state.copy(micRms = rms)
                        }
                    }
                    val chunk = if (read == buffer.size) buffer.copyOf() else buffer.copyOf(read)
                    session.sendAudioRealtime(InlineData(chunk, "audio/pcm;rate=16000"))
                } else if (read < 0) {
                    delay(20L)
                }
            }
        } finally {
            runCatching { record.stop() }
            runCatching { echoCanceler?.release() }
            echoCanceler = null
            runCatching { noiseSuppressor?.release() }
            noiseSuppressor = null
            runCatching { record.release() }
            if (audioRecord === record) audioRecord = null
        }
    }

    private suspend fun streamCameraToSession(session: LiveSession) = withContext(Dispatchers.IO) {
        while (coroutineContext.isActive && shouldStayActive.get() && !session.isClosed()) {
            if (_uiState.value.isCameraEnabled) {
                val jpeg = latestCameraJpegRef.get()
                if (jpeg != null && jpeg.isNotEmpty()) {
                    runCatching {
                        session.sendVideoRealtime(InlineData(jpeg, "image/jpeg"))
                    }.onFailure { err ->
                        Log.w(TAG, "Failed streaming video frame to Gemini Live", err)
                    }
                }
            }
            delay(1000L)
        }
    }

    private fun handleServerContent(message: LiveServerContent, player: AudioTrack) {
        if (message.interrupted) {
            runCatching {
                player.pause()
                player.flush()
                player.play()
            }
            lastSpeakerChunkAtMs = 0L
            _uiState.update {
                it.copy(
                    connectionState = GeminiLiveConnectionState.LIVE_LISTENING,
                    speakerRms = 0f,
                    statusMessage = if (it.isMuted) "Terhubung (Mic dibisukan)" else "Mendengarkan..."
                )
            }
            return
        }

        message.inputTranscription?.text?.takeIf { it.isNotBlank() }?.let { chunk ->
            _uiState.update { state ->
                val merged = appendTranscriptChunk(state.userTranscript, chunk)
                state.copy(
                    userTranscript = merged,
                    assistantTranscript = if (state.connectionState != GeminiLiveConnectionState.LIVE_SPEAKING) "" else state.assistantTranscript
                )
            }
        }

        message.outputTranscription?.text?.takeIf { it.isNotBlank() }?.let { chunk ->
            _uiState.update { state ->
                state.copy(assistantTranscript = appendTranscriptChunk(state.assistantTranscript, chunk))
            }
        }

        val audioParts = message.content?.parts?.filterIsInstance<InlineDataPart>().orEmpty()
        for (part in audioParts) {
            val pcm = part.inlineData
            if (pcm.isNotEmpty()) {
                lastSpeakerChunkAtMs = System.currentTimeMillis()
                val speakerRms = computePcm16RmsNormalized(pcm, pcm.size)
                _uiState.update {
                    it.copy(
                        connectionState = GeminiLiveConnectionState.LIVE_SPEAKING,
                        speakerRms = speakerRms,
                        statusMessage = "Gemini Live berbicara..."
                    )
                }
                if (player.playState != AudioTrack.PLAYSTATE_PLAYING) {
                    runCatching { player.play() }
                }
                var offset = 0
                while (offset < pcm.size && shouldStayActive.get()) {
                    val written = player.write(pcm, offset, pcm.size - offset, AudioTrack.WRITE_BLOCKING)
                    if (written <= 0) break
                    offset += written
                }
            }
        }

        if (message.turnComplete || message.generationComplete) {
            val idleSince = System.currentTimeMillis() - lastSpeakerChunkAtMs
            if (idleSince > 450L) {
                _uiState.update { state ->
                    state.copy(
                        connectionState = GeminiLiveConnectionState.LIVE_LISTENING,
                        speakerRms = 0f,
                        statusMessage = if (state.isMuted) {
                            "Terhubung (Mic dibisukan)"
                        } else {
                            "Gemini Live aktif • Silakan bicara"
                        }
                    )
                }
            }
        }
    }

    private suspend fun handleToolCalls(session: LiveSession, toolCall: LiveServerToolCall) {
        val calls = toolCall.functionCalls
        if (calls.isEmpty()) return

        val responses = mutableListOf<FunctionResponsePart>()
        for (call in calls) {
            val toolLabel = humanLabelForTool(call.name)
            _uiState.update {
                it.copy(
                    connectionState = GeminiLiveConnectionState.THINKING_TOOL,
                    activeToolLabel = toolLabel,
                    statusMessage = "Menjalankan $toolLabel..."
                )
            }
            val resultJson = executeToolCall(call)
            responses.add(FunctionResponsePart(call.name, resultJson, call.id))
        }

        _uiState.update {
            it.copy(
                activeToolLabel = null,
                connectionState = GeminiLiveConnectionState.LIVE_LISTENING
            )
        }
        runCatching { session.sendFunctionResponse(responses) }
            .onFailure { Log.w(TAG, "Failed sending function response to Gemini Live", it) }
    }

    private suspend fun executeToolCall(call: FunctionCallPart): JsonObject {
        val actionCtx: Context = AndeeAccessibilityService.instance ?: appContext
        val args = call.args

        fun strArg(key: String): String =
            args[key]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()

        val shouldShowMiniVisor = when (call.name) {
            "open_app",
            "play_youtube",
            "browser_search",
            "system_control",
            "notification_action",
            "run_skill",
            "playstore_install",
            "delegate_to_orb" -> true
            else -> false
        }
        if (shouldShowMiniVisor) {
            runCatching { onLiveDeviceControlStarted() }
        }

        return when (call.name) {
            "web_search" -> {
                val rawQuery = strArg("query")
                if (rawQuery.isBlank()) {
                    buildJsonResult(false, "Kata kunci pencarian web kosong.")
                } else {
                    val tzId = settingsProvider().referenceTimeZoneId
                    val timeSnap = TimeLocationReferenceHelper.readCurrentTimeReference(tzId)
                    val effectiveQuery = TimeLocationReferenceHelper.enrichQueryWithCurrentYearIfTimeSensitive(
                        query = rawQuery,
                        currentYear = timeSnap.year
                    )
                    val output = WebBrowserTool.searchWeb(effectiveQuery)
                    repository.logTimeline("LIVE_ORB_SEARCH", "Web Search: $effectiveQuery", output.take(180), "OK")
                    buildJsonResult(true, output)
                }
            }
            "fetch_webpage" -> {
                val url = strArg("url")
                if (url.isBlank()) {
                    buildJsonResult(false, "URL halaman web kosong.")
                } else {
                    val output = WebBrowserTool.fetchWebPage(url)
                    val ok = !output.startsWith("Gagal") && !output.startsWith("URL halaman web tidak valid")
                    repository.logTimeline("LIVE_ORB_FETCH", "Baca Halaman: ${url.take(60)}", output.take(160), if (ok) "OK" else "ERR")
                    buildJsonResult(ok, output)
                }
            }
            "open_app" -> {
                val appName = strArg("app_name")
                val res = withContext(Dispatchers.Main) {
                    AppLauncherHelper.launchApp(actionCtx, appName)
                }
                repository.logTimeline("LIVE", "Buka Aplikasi: $appName", res.detail, if (res.launched) "OK" else "ERR")
                buildJsonResult(res.launched, res.detail)
            }
            "play_youtube" -> {
                val query = strArg("query")
                val res = SmartAppActionsHelper.playYouTube(actionCtx, query, autoPlay = true)
                when (res) {
                    is ToolExecutionResult.Success -> {
                        repository.logTimeline("LIVE", "Putar YouTube: $query", res.output, "OK")
                        buildJsonResult(true, res.output)
                    }
                    is ToolExecutionResult.Denied -> buildJsonResult(false, res.guidance)
                    is ToolExecutionResult.BlockedSecurity -> buildJsonResult(false, res.reason)
                    is ToolExecutionResult.Failure -> buildJsonResult(false, res.error)
                }
            }
            "browser_search" -> {
                val rawQuery = strArg("query")
                val tzId = settingsProvider().referenceTimeZoneId
                val timeSnap = TimeLocationReferenceHelper.readCurrentTimeReference(tzId)
                val effectiveQuery = TimeLocationReferenceHelper.enrichQueryWithCurrentYearIfTimeSensitive(
                    query = rawQuery,
                    currentYear = timeSnap.year
                )
                val ok = withContext(Dispatchers.Main) {
                    WebBrowserTool.searchInBrowser(actionCtx, effectiveQuery)
                }
                val looksLikeUrl = effectiveQuery.startsWith("http://", ignoreCase = true) ||
                    effectiveQuery.startsWith("https://", ignoreCase = true) ||
                    (!effectiveQuery.contains(" ") && effectiveQuery.contains(".") && effectiveQuery.length >= 4)
                val liveSearchSummary = if (ok && !looksLikeUrl) {
                    withTimeoutOrNull(6_500L) {
                        runCatching { WebBrowserTool.searchWeb(effectiveQuery) }.getOrNull()
                    }
                } else null
                val msg = buildString {
                    if (ok) {
                        appendLine("Browser sudah dibuka untuk '$effectiveQuery'.")
                        if (!liveSearchSummary.isNullOrBlank()) {
                            appendLine("Berikut hasil pencarian web terkini dari A.S.U Orb (gunakan data tahun ${timeSnap.year} ini, jangan memakai ingatan lama):")
                            append(liveSearchSummary.take(2600))
                        } else {
                            append("Panggil wait_and_read setelah halaman selesai memuat atau gunakan fetch_webpage / web_search untuk membaca info akurat tahun ${timeSnap.year}.")
                        }
                    } else {
                        append("Gagal membuka browser untuk '$effectiveQuery'.")
                    }
                }
                repository.logTimeline("LIVE", "Cari Browser: $effectiveQuery", msg.take(180), if (ok) "OK" else "ERR")
                buildJsonResult(ok, msg)
            }
            "system_control" -> {
                val action = strArg("action")
                val value = strArg("value").takeIf { it.isNotEmpty() }
                val res = withContext(Dispatchers.Main) {
                    SystemControlHelper.execute(actionCtx, action, value)
                }
                when (res) {
                    is ToolExecutionResult.Success -> {
                        repository.logTimeline("LIVE", "Kontrol Sistem: $action", res.output, "OK")
                        buildJsonResult(true, res.output)
                    }
                    is ToolExecutionResult.Denied -> buildJsonResult(false, res.guidance)
                    is ToolExecutionResult.BlockedSecurity -> buildJsonResult(false, res.reason)
                    is ToolExecutionResult.Failure -> buildJsonResult(false, res.error)
                }
            }
            "read_screen" -> {
                val acc = AndeeAccessibilityService.instance
                if (acc == null) {
                    buildJsonResult(false, "Layanan Aksesibilitas A.S.U belum aktif sehingga isi layar tidak dapat dibaca.")
                } else {
                    val tzId = settingsProvider().referenceTimeZoneId
                    val timeSnap = TimeLocationReferenceHelper.readCurrentTimeReference(tzId)
                    val (urlHint, snapshot) = withContext(Dispatchers.Main) {
                        acc.readBrowserUrlHint() to acc.readScreenSnapshot(maxNodes = 90, maxTextChars = 110)
                    }
                    buildJsonResult(true, formatLiveScreenSnapshot(timeSnap, urlHint, snapshot, maxChars = 3800))
                }
            }
            "wait_and_read" -> {
                val acc = AndeeAccessibilityService.instance
                if (acc == null) {
                    buildJsonResult(false, "Layanan Aksesibilitas A.S.U belum aktif sehingga isi layar tidak dapat dibaca.")
                } else {
                    val waitMs = strArg("wait_ms").toLongOrNull()?.coerceIn(400L, 4500L) ?: 1800L
                    val scrollDown = strArg("scroll_down").equals("true", ignoreCase = true) || strArg("scroll_down") == "1"
                    acc.awaitUiIdle(minWaitMs = waitMs.coerceAtMost(900L), quietMs = 350L, maxWaitMs = waitMs)
                    if (scrollDown) {
                        acc.scroll("down")
                        acc.awaitUiIdle(minWaitMs = 350L, quietMs = 300L, maxWaitMs = 1500L)
                    }
                    val tzId = settingsProvider().referenceTimeZoneId
                    val timeSnap = TimeLocationReferenceHelper.readCurrentTimeReference(tzId)
                    val (urlHint, snapshot) = withContext(Dispatchers.Main) {
                        acc.readBrowserUrlHint() to acc.readScreenSnapshot(maxNodes = 90, maxTextChars = 110)
                    }
                    buildJsonResult(true, formatLiveScreenSnapshot(timeSnap, urlHint, snapshot, maxChars = 3800))
                }
            }
            "save_memory" -> {
                val title = strArg("title").ifBlank { "Catatan Live" }
                val content = strArg("content")
                val category = strArg("category").ifBlank { "Preferensi" }
                val id = repository.saveMemory(title = title, content = content, category = category)
                val ok = id > 0L
                val msg = if (ok) "Tersimpan ke memori ($title)." else "Gagal menyimpan catatan karena isi kosong."
                buildJsonResult(ok, msg)
            }
            "search_memory" -> {
                val query = strArg("query")
                val hits = repository.searchMemory(query)
                val msg = if (hits.isEmpty()) {
                    "Belum ada catatan memori yang cocok dengan '$query'."
                } else {
                    hits.take(6).joinToString("\n") { note ->
                        "- [${note.category}] ${note.title}: ${note.content}"
                    }
                }
                buildJsonResult(true, msg)
            }
            "read_notifications" -> {
                val maxCount = strArg("limit").toIntOrNull()?.coerceIn(1, 15) ?: 6
                val list = NotificationActionHub.notifications.value.take(maxCount)
                val msg = if (list.isEmpty()) {
                    "Belum ada notifikasi baru yang tertangkap."
                } else {
                    list.joinToString("\n") { n ->
                        val body = n.text.ifBlank { n.subText }.take(120)
                        "- [${n.appName}] ${n.title}: $body"
                    }
                }
                buildJsonResult(true, msg)
            }
            "notification_action" -> {
                val action = strArg("action").ifBlank { "reply" }
                val replyText = strArg("reply_text").takeIf { it.isNotBlank() }
                val target = strArg("target").takeIf { it.isNotBlank() }
                val outcome = NotificationActionHub.executeQuickAction(
                    context = actionCtx,
                    actionQuery = action,
                    replyText = replyText,
                    targetQuery = target
                )
                when (outcome) {
                    is ToolExecutionResult.Success -> {
                        repository.logTimeline("LIVE", "Notifikasi: $action", outcome.output, "OK")
                        buildJsonResult(true, outcome.output)
                    }
                    is ToolExecutionResult.Denied -> buildJsonResult(false, outcome.guidance)
                    is ToolExecutionResult.BlockedSecurity -> buildJsonResult(false, outcome.reason)
                    is ToolExecutionResult.Failure -> {
                        repository.logTimeline("LIVE", "Notifikasi: $action", outcome.error, "ERR")
                        buildJsonResult(false, outcome.error)
                    }
                }
            }
            "run_skill" -> {
                val name = strArg("name")
                val matched = repository.findSkillByNameOrId(name)
                if (matched == null) {
                    buildJsonResult(false, "Skill '$name' tidak ditemukan.")
                } else {
                    val prompt = "Jalankan skill '${matched.name}': ${matched.stepsSummary} (target=${matched.targetPackage})"
                    delegateToOrbTask(prompt).fold(
                        onSuccess = { out -> buildJsonResult(true, out) },
                        onFailure = { err -> buildJsonResult(false, err.localizedMessage ?: "Gagal menjalankan skill.") }
                    )
                }
            }
            "get_time_and_location" -> {
                val s = settingsProvider()
                val synced = if (s.gpsAutoLocationEnabled &&
                    DeviceLocationSyncHelper.hasLocationPermission(appContext) &&
                    DeviceLocationSyncHelper.isGpsEnabled(appContext)
                ) {
                    onSyncGpsLocation().getOrNull()
                } else null
                val latest = settingsProvider()
                val timeSnap = TimeLocationReferenceHelper.readCurrentTimeReference(latest.referenceTimeZoneId)
                val banner = TimeLocationReferenceHelper.buildFreshnessMetadataBanner(timeSnap)
                val summary = TimeLocationReferenceHelper.buildSystemReferenceBlock(latest)
                val extra = if (synced != null) "\nGPS disinkronkan: ${synced.displaySummary}" else ""
                buildJsonResult(true, "$banner\n$summary$extra")
            }
            "headset_mode" -> {
                val action = strArg("action").ifBlank { "toggle" }
                val sensing = strArg("active_sensing").takeIf { it.isNotBlank() }?.let {
                    it.equals("true", ignoreCase = true) || it == "1" || it.equals("on", ignoreCase = true)
                }
                val summary = onHeadsetModeCommand(action, sensing)
                buildJsonResult(true, summary)
            }
            "playstore_install" -> {
                val appName = strArg("app_name")
                val res = SmartAppActionsHelper.installFromPlayStore(actionCtx, appName, autoInstall = true)
                when (res) {
                    is ToolExecutionResult.Success -> buildJsonResult(true, res.output)
                    is ToolExecutionResult.Denied -> buildJsonResult(false, res.guidance)
                    is ToolExecutionResult.BlockedSecurity -> buildJsonResult(false, res.reason)
                    is ToolExecutionResult.Failure -> buildJsonResult(false, res.error)
                }
            }
            "delegate_to_orb" -> {
                val task = strArg("task")
                if (task.isBlank()) {
                    buildJsonResult(false, "Instruksi tugas untuk Orb tidak boleh kosong.")
                } else {
                    val res = delegateToOrbTask(task)
                    res.fold(
                        onSuccess = { out ->
                            repository.logTimeline("LIVE_BRIDGE", "Delegasi Orb: ${task.take(40)}", out, "OK")
                            buildJsonResult(true, out)
                        },
                        onFailure = { err ->
                            buildJsonResult(false, err.localizedMessage ?: "Tugas melalui A.S.U Orb gagal.")
                        }
                    )
                }
            }
            else -> buildJsonResult(false, "Tool '${call.name}' tidak tersedia di Gemini Live.")
        }
    }

    private fun buildJsonResult(success: Boolean, message: String): JsonObject {
        return JsonObject(
            mapOf(
                "success" to JsonPrimitive(success),
                "message" to JsonPrimitive(message)
            )
        )
    }

    private suspend fun monitorSpeakerDecay() {
        while (scope.isActive && shouldStayActive.get()) {
            delay(180L)
            val state = _uiState.value
            if (state.connectionState == GeminiLiveConnectionState.LIVE_SPEAKING &&
                lastSpeakerChunkAtMs > 0L &&
                System.currentTimeMillis() - lastSpeakerChunkAtMs > 460L
            ) {
                _uiState.update { cur ->
                    if (cur.connectionState == GeminiLiveConnectionState.LIVE_SPEAKING) {
                        cur.copy(
                            connectionState = GeminiLiveConnectionState.LIVE_LISTENING,
                            speakerRms = 0f,
                            statusMessage = if (cur.isMuted) {
                                "Terhubung (Mic dibisukan)"
                            } else {
                                "Gemini Live aktif • Silakan bicara"
                            }
                        )
                    } else {
                        cur
                    }
                }
            }
        }
    }

    private fun createSpeakerAudioTrack(): AudioTrack {
        val minBuf = AudioTrack.getMinBufferSize(
            OUTPUT_SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(OUTPUT_SAMPLE_RATE_HZ / 2)

        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(OUTPUT_SAMPLE_RATE_HZ)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(minBuf * 2)
            .build()
    }

    private suspend fun tearDownCurrentSessionLocked(clearTranscripts: Boolean) {
        customHttpConnector?.stop()
        customHttpConnector = null
        customWsConnector?.stop()
        customWsConnector = null
        tearDownAudioOnly()
        val session = liveSession
        liveSession = null
        if (session != null) {
            runCatching { session.close() }
        }
        if (clearTranscripts) {
            _uiState.update { it.copy(userTranscript = "", assistantTranscript = "") }
        }
    }

    private fun tearDownAudioOnly() {
        runCatching { audioRecord?.stop() }
        runCatching { echoCanceler?.release() }
        echoCanceler = null
        runCatching { noiseSuppressor?.release() }
        noiseSuppressor = null
        runCatching { audioRecord?.release() }
        audioRecord = null

        runCatching {
            audioTrack?.pause()
            audioTrack?.flush()
            audioTrack?.stop()
            audioTrack?.release()
        }
        audioTrack = null
    }

    private fun appendTranscriptChunk(existing: String, incoming: String): String {
        val cleanIncoming = incoming.trim()
        if (cleanIncoming.isEmpty()) return existing
        if (existing.isBlank()) return cleanIncoming
        if (cleanIncoming.startsWith(existing)) return cleanIncoming
        val needsSpace = !existing.endsWith(" ") &&
            !cleanIncoming.startsWith(",") &&
            !cleanIncoming.startsWith(".") &&
            !cleanIncoming.startsWith("?") &&
            !cleanIncoming.startsWith("!")
        val combined = if (needsSpace) "$existing $cleanIncoming" else "$existing$cleanIncoming"
        return combined.takeLast(240)
    }

    private fun humanLabelForTool(name: String): String = humanLabelForLiveTool(name)

    private fun shouldFallbackToSecondaryModel(err: Throwable): Boolean {
        val msg = err.message.orEmpty().lowercase()
        return msg.contains("not found") ||
            msg.contains("unsupported") ||
            msg.contains("model") ||
            msg.contains("1008") ||
            msg.contains("404")
    }

    private fun formatFriendlyLiveError(err: Throwable): String {
        val raw = err.localizedMessage ?: err.message ?: ""
        val lower = raw.lowercase()
        return when {
            lower.contains("permission") || lower.contains("record_audio") ->
                "Izin mikrofon belum diberikan untuk Gemini Live."
            lower.contains("app check") || lower.contains("403") || lower.contains("unauthenticated") ->
                "Verifikasi Firebase App Check gagal. Pastikan SHA-1 & koneksi internet aktif."
            lower.contains("network") || lower.contains("unable to resolve host") || lower.contains("timeout") ->
                "Koneksi ke server Gemini Live terputus. Periksa internet lalu coba lagi."
            raw.isNotBlank() -> "Gemini Live bermasalah: ${raw.take(120)}"
            else -> "Tidak dapat memulai sesi Gemini Live."
        }
    }

    companion object {
        private const val TAG = "GeminiLiveMaskEngine"
        const val PRIMARY_LIVE_MODEL = "gemini-3.1-flash-live-preview"
        const val FALLBACK_LIVE_MODEL = "gemini-2.5-flash-native-audio-preview-12-2025"

        private const val INPUT_SAMPLE_RATE_HZ = 16_000
        private const val INPUT_CHUNK_BYTES = 1280 // 40ms @ 16kHz PCM16 mono
        private const val OUTPUT_SAMPLE_RATE_HZ = 24_000
    }
}
