package com.example.core

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.util.Base64
import android.util.Log
import com.example.data.AndeeSettings
import com.example.data.SettingsRepository
import com.example.device.VoiceEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.sin

private const val TAG = "CustomLiveConnectors"

enum class LiveTransportMode {
    GEMINI_CLOUD,
    CUSTOM_HTTP_VOICE,
    CUSTOM_WEBSOCKET
}

fun resolveLiveTransportMode(settings: AndeeSettings): LiveTransportMode {
    if (settings.brainMode != BrainMode.CUSTOM_OPENAI) {
        return LiveTransportMode.GEMINI_CLOUD
    }
    return if (SettingsRepository.isWebSocketLiveEndpoint(settings.customEndpointUrl)) {
        LiveTransportMode.CUSTOM_WEBSOCKET
    } else {
        LiveTransportMode.CUSTOM_HTTP_VOICE
    }
}

internal fun buildRealtimeWebSocketUrl(rawUrl: String, model: String): String {
    val wsBase = SettingsRepository.toWebSocketUrl(rawUrl)
    if (wsBase.isBlank()) return ""
    val cleanModel = model.trim()
    val httpEquiv = SettingsRepository.toHttpEquivUrl(wsBase).toHttpUrlOrNull() ?: return wsBase
    val pathLower = httpEquiv.encodedPath.lowercase()
    val isBidiGemini = pathLower.contains("bidigeneratecontent")
    if (!isBidiGemini &&
        pathLower.contains("/realtime") &&
        httpEquiv.queryParameter("model").isNullOrBlank() &&
        cleanModel.isNotBlank()
    ) {
        val withModelHttp = httpEquiv.newBuilder()
            .addQueryParameter("model", cleanModel)
            .build()
            .toString()
        return when {
            wsBase.startsWith("wss://", ignoreCase = true) ->
                "wss://" + withModelHttp.substringAfter("://")
            wsBase.startsWith("ws://", ignoreCase = true) ->
                "ws://" + withModelHttp.substringAfter("://")
            else -> wsBase
        }
    }
    return wsBase
}

internal fun mapGeminiVoiceToOpenAiVoice(geminiVoice: String): String =
    when (geminiVoice.trim().lowercase()) {
        "aoede" -> "shimmer"
        "puck" -> "echo"
        "kore" -> "sage"
        "fenrir" -> "ash"
        "zephyr" -> "coral"
        "charon" -> "verse"
        "sulafat" -> "ballad"
        else -> "alloy"
    }

suspend fun testRealtimeWebSocketHandshake(
    rawUrl: String,
    model: String,
    apiKey: String,
    httpClient: OkHttpClient
): Result<String> = withContext(Dispatchers.IO) {
    runCatching {
        val wsUrl = buildRealtimeWebSocketUrl(rawUrl, model)
        val httpEquiv = SettingsRepository.toHttpEquivUrl(wsUrl).toHttpUrlOrNull()
            ?: throw IllegalArgumentException("Format URL WebSocket tidak valid: $rawUrl")

        val reqBuilder = Request.Builder().url(wsUrl)
        val cleanKey = apiKey.trim()
        if (cleanKey.isNotBlank()) {
            reqBuilder.addHeader("Authorization", "Bearer $cleanKey")
            if (httpEquiv.host.lowercase().contains("openai.azure.com") ||
                httpEquiv.queryParameter("api-version") != null
            ) {
                reqBuilder.addHeader("api-key", cleanKey)
            }
        }
        if (wsUrl.contains("/realtime", ignoreCase = true)) {
            reqBuilder.addHeader("OpenAI-Beta", "realtime=v1")
        }

        val outcome = CompletableDeferred<String>()
        val ws = httpClient.newWebSocket(reqBuilder.build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!outcome.isCompleted) {
                    outcome.complete("WebSocket Live terhubung ke ${httpEquiv.host}")
                }
                webSocket.close(1000, "test_done")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val httpInfo = response?.let { "HTTP ${it.code}: ${it.message}" }.orEmpty()
                val detail = listOf(httpInfo, t.localizedMessage.orEmpty())
                    .filter { it.isNotBlank() }
                    .joinToString(" - ")
                if (!outcome.isCompleted) {
                    outcome.completeExceptionally(
                        IllegalStateException(detail.ifBlank { "Handshake WebSocket gagal." }, t)
                    )
                }
            }
        })

        try {
            withTimeout(12_000L) {
                outcome.await()
            }
        } catch (e: Throwable) {
            runCatching { ws.cancel() }
            throw e
        }
    }
}

internal fun liveToolSpecsList(): List<Triple<String, String, List<Pair<String, String>>>> = listOf(
    Triple("web_search", "Mencari informasi web terkini melalui mesin pencarian A.S.U Orb (otomatis menambatkan tahun berjalan untuk topik terbaru/hari ini).", listOf("query" to "Kata kunci pencarian web")),
    Triple("fetch_webpage", "Membaca isi artikel bersih dan tanggal terbit dari URL melalui A.S.U Orb.", listOf("url" to "URL lengkap halaman web")),
    Triple("open_app", "Membuka aplikasi Android terpasang.", listOf("app_name" to "Nama aplikasi, mis. WhatsApp, Chrome")),
    Triple("play_youtube", "Memutar video/musik di YouTube.", listOf("query" to "Judul lagu atau video")),
    Triple("browser_search", "Membuka browser dengan query yang otomatis memakai tahun berjalan bila terkait info terbaru, sekaligus mengembalikan cuplikan hasil web terkini.", listOf("query" to "Kata kunci atau URL")),
    Triple("system_control", "Mengubah volume, senter, wifi, bluetooth, display, settings.", listOf("action" to "volume_up|volume_down|volume_set|mute|unmute|flashlight_on|flashlight_off|wifi|bluetooth|display|battery|location|settings", "value" to "Nilai opsional")),
    Triple("read_screen", "Membaca teks elemen, URL browser, aplikasi aktif, dan stempel waktu layar melalui A.S.U Orb.", emptyList()),
    Triple("wait_and_read", "Menunggu halaman/aplikasi selesai memuat lalu membaca layar akurat melalui A.S.U Orb.", listOf("wait_ms" to "Jeda tunggu ms opsional (400-4500)", "scroll_down" to "true/false untuk gulir ke bawah dulu")),
    Triple("save_memory", "Menyimpan catatan ke Notebook A.S.U.", listOf("title" to "Judul", "content" to "Isi", "category" to "Kategori")),
    Triple("search_memory", "Mencari catatan di Notebook A.S.U.", listOf("query" to "Kata kunci")),
    Triple("read_notifications", "Membaca notifikasi terbaru.", listOf("limit" to "Jumlah maks")),
    Triple("notification_action", "Aksi cepat notifikasi (reply/archive/mark_read/dismiss).", listOf("action" to "Aksi", "reply_text" to "Teks balasan", "target" to "Pengirim/app")),
    Triple("run_skill", "Menjalankan Skill otomasi tersimpan melalui A.S.U Orb.", listOf("name" to "Nama skill")),
    Triple("get_time_and_location", "Membaca tanggal, tahun berjalan, waktu real-time, zona waktu, dan lokasi GPS terkini.", emptyList()),
    Triple("headset_mode", "Kontrol Mode Headset Bluetooth.", listOf("action" to "enable|disable|toggle|status", "active_sensing" to "true|false")),
    Triple("playstore_install", "Mencari dan menginstal aplikasi di Play Store.", listOf("app_name" to "Nama aplikasi")),
    Triple("delegate_to_orb", "Mendelegasikan tugas otonom multi-langkah ke A.S.U Orb (AI Agent / Executor) untuk kontrol UI, riset web mendalam, atau alur rumit.", listOf("task" to "Instruksi lengkap tugas"))
)

internal class CustomHttpVoiceLiveConnector(
    private val agentBrain: AgentBrain,
    private val voiceEngine: VoiceEngine,
    private val settingsProvider: () -> AndeeSettings,
    private val systemPromptProvider: suspend () -> String,
    private val latestCameraJpegProvider: () -> ByteArray?,
    private val isCameraActiveProvider: () -> Boolean,
    private val onStateUpdate: ((GeminiLiveUiState) -> GeminiLiveUiState) -> Unit,
    private val onExecuteTool: suspend (name: String, args: JsonObject) -> JsonObject,
    private val onFatalError: (String) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val active = AtomicBoolean(false)
    private val muted = AtomicBoolean(false)
    private val processingTurn = AtomicBoolean(false)
    private val turnMutex = Mutex()
    private val history = ArrayList<AgentBrain.LiveHistoryMessage>()
    @Volatile
    private var activeSpeechDeferred: CompletableDeferred<Unit>? = null
    private var mainLoopJob: Job? = null
    private var rmsJob: Job? = null

    fun start(initialMuted: Boolean) {
        stop()
        active.set(true)
        muted.set(initialMuted)
        synchronized(history) {
            history.clear()
        }

        val settings = settingsProvider()
        val modelLabel = settings.customModelName.trim().ifBlank { "custom-model" }
        onStateUpdate {
            it.copy(
                connectionState = GeminiLiveConnectionState.LIVE_LISTENING,
                transportMode = LiveTransportMode.CUSTOM_HTTP_VOICE,
                activeModelName = modelLabel,
                micRms = 0f,
                speakerRms = 0f,
                errorMessage = null,
                statusMessage = if (initialMuted) {
                    "Custom Voice aktif (Mic bisu)"
                } else {
                    "Custom Voice aktif ($modelLabel) • Bicara langsung"
                }
            )
        }

        rmsJob = scope.launch {
            launch {
                voiceEngine.voiceRmsNormalized.collectLatest { micLevel ->
                    if (!active.get()) return@collectLatest
                    if (voiceEngine.isListening.value && !muted.get()) {
                        onStateUpdate { state -> state.copy(micRms = micLevel) }
                    }
                }
            }
            launch {
                var phase = 0.0
                while (isActive && active.get()) {
                    if (voiceEngine.isSpeaking.value) {
                        phase += 0.42
                        val pulse = (0.45 + 0.35 * sin(phase) + 0.14 * sin(phase * 2.7))
                            .toFloat()
                            .coerceIn(0.18f, 0.95f)
                        onStateUpdate { state ->
                            if (state.connectionState == GeminiLiveConnectionState.LIVE_SPEAKING) {
                                state.copy(speakerRms = pulse, micRms = 0f)
                            } else {
                                state
                            }
                        }
                        delay(65L)
                    } else {
                        delay(110L)
                    }
                }
            }
        }

        mainLoopJob = scope.launch {
            runLoop()
        }
    }

    fun setMuted(isMuted: Boolean) {
        muted.set(isMuted)
        if (isMuted) {
            runCatching { voiceEngine.stopListening() }
            onStateUpdate { it.copy(micRms = 0f) }
        }
    }

    fun sendTextOrAnalyze(text: String) {
        val clean = text.trim()
        if (clean.isEmpty() || !active.get()) return
        scope.launch {
            activeSpeechDeferred?.complete(Unit)
            runCatching { voiceEngine.stopListening() }
            runCatching { voiceEngine.stopSpeaking() }
            processUserTurn(clean)
        }
    }

    fun stop() {
        active.set(false)
        activeSpeechDeferred?.complete(Unit)
        activeSpeechDeferred = null
        mainLoopJob?.cancel()
        mainLoopJob = null
        rmsJob?.cancel()
        rmsJob = null
        runCatching { voiceEngine.stopListening() }
        runCatching { voiceEngine.stopSpeaking() }
    }

    private suspend fun runLoop() {
        while (active.get() && scope.isActive) {
            if (muted.get() || processingTurn.get()) {
                delay(180L)
                continue
            }

            onStateUpdate { state ->
                if (state.connectionState != GeminiLiveConnectionState.THINKING_TOOL &&
                    state.connectionState != GeminiLiveConnectionState.LIVE_SPEAKING
                ) {
                    state.copy(
                        connectionState = GeminiLiveConnectionState.LIVE_LISTENING,
                        speakerRms = 0f,
                        statusMessage = if (isCameraActiveProvider()) {
                            "Custom Voice + Kamera aktif • Silakan bicara"
                        } else {
                            "Custom Voice aktif • Silakan bicara"
                        }
                    )
                } else state
            }

            val recognized = listenOnceSuspending(settingsProvider().voiceLocaleTag)
            if (!active.get()) break

            when (recognized) {
                is ListenOutcome.Text -> {
                    val utterance = recognized.value.trim()
                    if (utterance.isNotEmpty()) {
                        processUserTurn(utterance)
                    }
                }
                is ListenOutcome.Recoverable -> {
                    delay(320L)
                }
                is ListenOutcome.Fatal -> {
                    onFatalError(recognized.message)
                    break
                }
            }
        }
    }

    private sealed interface ListenOutcome {
        data class Text(val value: String) : ListenOutcome
        data object Recoverable : ListenOutcome
        data class Fatal(val message: String) : ListenOutcome
    }

    private suspend fun listenOnceSuspending(localeTag: String): ListenOutcome =
        suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation {
                runCatching { voiceEngine.stopListening() }
            }
            val preferBt = settingsProvider().preferBluetoothMic
            voiceEngine.startListening(
                localeTag = localeTag,
                preferBluetoothMic = preferBt,
                onFinalResult = { finalText ->
                    if (cont.isActive) cont.resume(ListenOutcome.Text(finalText))
                },
                onErrorMessage = { errMsg ->
                    if (!cont.isActive) return@startListening
                    val lower = errMsg.lowercase()
                    val isFatal = lower.contains("tidak tersedia") ||
                        lower.contains("izin mikrofon")
                    if (isFatal) {
                        cont.resume(ListenOutcome.Fatal(errMsg))
                    } else {
                        cont.resume(ListenOutcome.Recoverable)
                    }
                }
            )
        }

    private suspend fun processUserTurn(userInput: String) = turnMutex.withLock {
        if (!active.get()) return@withLock
        processingTurn.set(true)
        try {
            val settings = settingsProvider()
            onStateUpdate {
                it.copy(
                    connectionState = GeminiLiveConnectionState.THINKING_TOOL,
                    userTranscript = userInput.takeLast(240),
                    assistantTranscript = "",
                    micRms = 0f,
                    statusMessage = if (isCameraActiveProvider()) {
                        "Menganalisa suara & kamera..."
                    } else {
                        "Memproses di Custom Endpoint..."
                    }
                )
            }

            val baseSysPrompt = systemPromptProvider()
            val toolsDoc = buildString {
                appendLine(baseSysPrompt)
                appendLine()
                appendLine("ATURAN CUSTOM LIVE HTTP BRIDGE:")
                appendLine("- Kamu bisa langsung menjawab singkat dengan teks biasa (1-3 kalimat alami tanpa markdown), ATAU jika perlu memanggil tool perangkat balas HANYA 1 JSON valid:")
                appendLine("{\"reply\":\"pesan singkat sementara atau kosong\",\"toolCalls\":[{\"name\":\"nama_tool\",\"args\":{\"param\":\"nilai\"}}]}")
                appendLine("- Daftar tool tersedia:")
                liveToolSpecsList().forEach { (name, desc, params) ->
                    val pStr = if (params.isEmpty()) "(tanpa argumen)" else params.joinToString(", ") { "${it.first}: ${it.second}" }
                    appendLine("  • $name: $desc [$pStr]")
                }
                if (isCameraActiveProvider()) {
                    appendLine("- Kamera Live sedang AKTIF dan foto terbaru dari kamera terlampir pada pesan ini. Analisa objek/teks/adegan secara akurat dan ringkas.")
                }
            }

            val jpegBytes = if (isCameraActiveProvider()) latestCameraJpegProvider() else null
            val base64Jpeg = jpegBytes?.takeIf { it.isNotEmpty() }?.let {
                Base64.encodeToString(it, Base64.NO_WRAP)
            }

            val turnHistory = synchronized(history) { history.toMutableList() }
            var currentPrompt = userInput
            var currentImage = base64Jpeg
            var spokenReply = ""

            for (hop in 0 until 3) {
                if (!active.get()) return@withLock
                val rawReply = agentBrain.executeCustomLiveChatTurn(
                    settings = settings,
                    systemPrompt = toolsDoc,
                    history = turnHistory.toList(),
                    userPrompt = currentPrompt,
                    base64Jpeg = currentImage,
                    temperature = 0.72,
                    timeoutMs = 45_000L
                )
                currentImage = null // attach image only on first hop

                val parsed = parseCustomHttpLiveResponse(rawReply)
                if (parsed.toolCalls.isEmpty()) {
                    spokenReply = parsed.reply.ifBlank { rawReply.trim() }
                    break
                }

                val toolOutputs = StringBuilder()
                for (tc in parsed.toolCalls) {
                    if (!active.get()) return@withLock
                    onStateUpdate {
                        it.copy(
                            connectionState = GeminiLiveConnectionState.THINKING_TOOL,
                            activeToolLabel = tc.name,
                            statusMessage = "Menjalankan ${tc.name}..."
                        )
                    }
                    val result = onExecuteTool(tc.name, tc.args)
                    toolOutputs.appendLine("- ${tc.name}: ${result["message"]?.jsonPrimitive?.contentOrNull ?: result.toString()}")
                }
                onStateUpdate { it.copy(activeToolLabel = null) }

                turnHistory.add(AgentBrain.LiveHistoryMessage("user", currentPrompt))
                turnHistory.add(AgentBrain.LiveHistoryMessage("assistant", rawReply.take(400)))
                currentPrompt = "Hasil eksekusi tool:\n$toolOutputs\nSampaikan hasilnya ke ${settings.userCallName.ifBlank { "Bos" }} dalam 1-3 kalimat lisan alami tanpa markdown atau JSON."
            }

            if (spokenReply.isBlank()) {
                spokenReply = "Oke, sudah kuproses ya."
            }

            synchronized(history) {
                history.add(AgentBrain.LiveHistoryMessage("user", userInput))
                history.add(AgentBrain.LiveHistoryMessage("assistant", spokenReply))
                while (history.size > 16) {
                    history.removeAt(0)
                }
            }

            val cleanSpeech = VoiceEngine.sanitizeForSpeech(spokenReply).ifBlank { spokenReply }
            onStateUpdate {
                it.copy(
                    connectionState = GeminiLiveConnectionState.LIVE_SPEAKING,
                    assistantTranscript = cleanSpeech.takeLast(240),
                    activeToolLabel = null,
                    statusMessage = "A.S.U berbicara..."
                )
            }

            speakSynchronously(cleanSpeech, settings)

            if (active.get()) {
                onStateUpdate {
                    it.copy(
                        connectionState = GeminiLiveConnectionState.LIVE_LISTENING,
                        speakerRms = 0f,
                        statusMessage = if (muted.get()) "Custom Voice aktif (Mic bisu)" else "Custom Voice aktif • Silakan bicara"
                    )
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (err: Throwable) {
            Log.w(TAG, "Custom HTTP Live turn error", err)
            if (active.get()) {
                onStateUpdate {
                    it.copy(
                        connectionState = GeminiLiveConnectionState.LIVE_LISTENING,
                        speakerRms = 0f,
                        activeToolLabel = null,
                        errorMessage = err.localizedMessage ?: "Gagal menghubungi Custom Endpoint."
                    )
                }
            }
        } finally {
            processingTurn.set(false)
        }
    }

    private suspend fun speakSynchronously(text: String, settings: AndeeSettings) {
        val ringer = voiceEngine.refreshSystemRingerProfile()
        val silentState = SettingsRepository.evaluateEffectiveSilentState(settings, ringer)
        if (settings.sleepModeEnabled || silentState.isEffectiveSilent) {
            delay(900L)
            return
        }
        val done = CompletableDeferred<Unit>()
        activeSpeechDeferred = done
        try {
            voiceEngine.speakAndThen(
                text = text,
                localeTag = settings.voiceLocaleTag,
                rate = settings.speechRate,
                pitch = settings.speechPitch,
                voicePreset = settings.voicePreset,
                customVoiceName = settings.customTtsVoiceName,
                postSpeakSettleMs = 260L,
                onFinished = {
                    done.complete(Unit)
                }
            )
            val maxWaitMs = VoiceEngine.estimateSpeechTimeoutMs(text, settings.speechRate) + 2_000L
            withTimeoutOrNull(maxWaitMs) {
                done.await()
            }
        } finally {
            if (activeSpeechDeferred === done) {
                activeSpeechDeferred = null
            }
            if (!done.isCompleted) {
                runCatching { voiceEngine.stopSpeaking() }
            }
        }
    }

    private data class ParsedHttpToolCall(val name: String, val args: JsonObject)
    private data class ParsedHttpLiveReply(val reply: String, val toolCalls: List<ParsedHttpToolCall>)

    private fun parseCustomHttpLiveResponse(raw: String): ParsedHttpLiveReply {
        val cleaned = raw
            .replace(Regex("<think>[\\s\\S]*?</think>", RegexOption.IGNORE_CASE), "")
            .replace(Regex("```json", RegexOption.IGNORE_CASE), "")
            .replace("```", "")
            .trim()
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start < 0 || end <= start) {
            return ParsedHttpLiveReply(reply = cleaned, toolCalls = emptyList())
        }
        val jsonSlice = cleaned.substring(start, end + 1)
        return runCatching {
            val root = JSONObject(jsonSlice)
            val reply = root.optString("reply").trim()
                .ifBlank { root.optString("spokenReply").trim() }
            val callsArr = root.optJSONArray("toolCalls")
            val calls = buildList {
                if (callsArr != null) {
                    for (i in 0 until callsArr.length()) {
                        val item = callsArr.optJSONObject(i) ?: continue
                        val name = item.optString("name").trim()
                            .ifBlank { item.optString("toolName").trim() }
                        if (name.isBlank()) continue
                        val argsObj = item.optJSONObject("args")
                        val map = linkedMapOf<String, JsonPrimitive>()
                        if (argsObj != null) {
                            val keys = argsObj.keys()
                            while (keys.hasNext()) {
                                val k = keys.next()
                                map[k] = JsonPrimitive(argsObj.opt(k)?.toString().orEmpty())
                            }
                        }
                        add(ParsedHttpToolCall(name = name, args = JsonObject(map)))
                    }
                }
            }
            if (calls.isEmpty() && reply.isBlank()) {
                ParsedHttpLiveReply(reply = cleaned, toolCalls = emptyList())
            } else {
                ParsedHttpLiveReply(reply = reply, toolCalls = calls)
            }
        }.getOrElse {
            ParsedHttpLiveReply(reply = cleaned, toolCalls = emptyList())
        }
    }
}

internal class CustomRealtimeWsLiveConnector(
    private val context: Context,
    private val voiceEngine: VoiceEngine,
    private val settingsProvider: () -> AndeeSettings,
    private val systemPromptProvider: suspend () -> String,
    private val latestCameraJpegProvider: () -> ByteArray?,
    private val isCameraActiveProvider: () -> Boolean,
    private val onStateUpdate: ((GeminiLiveUiState) -> GeminiLiveUiState) -> Unit,
    private val onExecuteTool: suspend (name: String, args: JsonObject) -> JsonObject,
    private val onFatalError: (String) -> Unit,
    private val onSuggestHttpFallback: (String) -> Unit
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val active = AtomicBoolean(false)
    private val muted = AtomicBoolean(false)
    private val wsSupportsImageInput = AtomicBoolean(true)
    private val sessionGeneration = AtomicLong(0L)
    private val playbackChannel = Channel<ByteArray>(
        capacity = 128,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    private val okHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .build()
    }

    @Volatile
    private var webSocket: WebSocket? = null
    @Volatile
    private var isGeminiBidiProtocol: Boolean = false
    @Volatile
    private var lastSpeakerChunkAtMs: Long = 0L
    @Volatile
    private var lastCameraFrameSentAtMs: Long = 0L
    @Volatile
    private var lastCameraFrameSizeBytes: Int = -1

    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var micJob: Job? = null
    private var playbackJob: Job? = null
    private var cameraLoopJob: Job? = null
    private var decayJob: Job? = null
    private var bluetoothActive: Boolean = false

    fun start(initialMuted: Boolean) {
        stop()
        val myGen = sessionGeneration.incrementAndGet()
        active.set(true)
        muted.set(initialMuted)
        wsSupportsImageInput.set(true)
        lastCameraFrameSentAtMs = 0L
        lastCameraFrameSizeBytes = -1

        val settings = settingsProvider()
        val wsUrl = buildRealtimeWebSocketUrl(settings.customEndpointUrl, settings.customModelName)
        if (wsUrl.isBlank()) {
            active.set(false)
            onFatalError("URL WebSocket Custom Endpoint belum diisi.")
            return
        }
        val httpEquiv = SettingsRepository.toHttpEquivUrl(wsUrl).toHttpUrlOrNull()
        if (httpEquiv == null) {
            active.set(false)
            onFatalError("Format URL WebSocket tidak valid: ${settings.customEndpointUrl}")
            return
        }
        isGeminiBidiProtocol = wsUrl.contains("bidigeneratecontent", ignoreCase = true)

        onStateUpdate {
            it.copy(
                connectionState = GeminiLiveConnectionState.CONNECTING,
                transportMode = LiveTransportMode.CUSTOM_WEBSOCKET,
                activeModelName = settings.customModelName.trim().ifBlank { "realtime" },
                errorMessage = null,
                statusMessage = "Menghubungkan WebSocket Realtime..."
            )
        }

        scope.launch {
            val sysPrompt = systemPromptProvider()
            if (!active.get() || sessionGeneration.get() != myGen) return@launch

            val reqBuilder = Request.Builder().url(wsUrl)
            val cleanKey = settings.customApiKey.trim()
            if (cleanKey.isNotBlank()) {
                reqBuilder.addHeader("Authorization", "Bearer $cleanKey")
                if (httpEquiv.host.lowercase().contains("openai.azure.com") ||
                    httpEquiv.queryParameter("api-version") != null
                ) {
                    reqBuilder.addHeader("api-key", cleanKey)
                }
            }
            if (!isGeminiBidiProtocol) {
                reqBuilder.addHeader("OpenAI-Beta", "realtime=v1")
            }

            webSocket = okHttpClient.newWebSocket(reqBuilder.build(), object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (sessionGeneration.get() != myGen || !active.get()) {
                        webSocket.close(1000, "stopped")
                        return
                    }
                    runCatching {
                        sendInitialSetup(webSocket, settings, sysPrompt)
                        startAudioAndCameraPipelines(webSocket, settings)
                    }.onFailure { err ->
                        Log.e(TAG, "Gagal inisialisasi sesi WebSocket Realtime", err)
                        if (sessionGeneration.get() == myGen) {
                            active.set(false)
                            this@CustomRealtimeWsLiveConnector.webSocket = null
                            tearDownHardware()
                            runCatching { webSocket.close(1000, "init_error") }
                            onFatalError(err.localizedMessage ?: "Gagal memulai sesi audio WebSocket Live.")
                        }
                    }
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (sessionGeneration.get() != myGen || !active.get()) return
                    handleIncomingJson(webSocket, text)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (sessionGeneration.get() != myGen) return
                    if (active.get() && code != 1000) {
                        active.set(false)
                        this@CustomRealtimeWsLiveConnector.webSocket = null
                        tearDownHardware()
                        onFatalError("Koneksi WebSocket ditutup ($code: ${reason.ifBlank { "selesai" }}).")
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (sessionGeneration.get() != myGen || !active.get()) return
                    active.set(false)
                    this@CustomRealtimeWsLiveConnector.webSocket = null
                    tearDownHardware()
                    val code = response?.code
                    val rawWasHttpScheme = !settings.customEndpointUrl.trim().startsWith("ws://", ignoreCase = true) &&
                        !settings.customEndpointUrl.trim().startsWith("wss://", ignoreCase = true)
                    if (rawWasHttpScheme && (code == 400 || code == 404 || code == 405 || code == 426 || code == 501)) {
                        onSuggestHttpFallback("Server menolak upgrade WebSocket (HTTP $code), beralih ke Voice HTTP.")
                        return
                    }
                    val detail = buildString {
                        if (code != null) append("HTTP $code ")
                        append(t.localizedMessage ?: "Koneksi WebSocket gagal.")
                    }.trim()
                    onFatalError(detail)
                }
            })
        }
    }

    fun setMuted(isMuted: Boolean) {
        muted.set(isMuted)
        if (isMuted) {
            onStateUpdate { it.copy(micRms = 0f) }
        }
    }

    fun sendTextOrAnalyze(text: String) {
        val clean = text.trim()
        val ws = webSocket ?: return
        if (clean.isEmpty() || !active.get()) return
        scope.launch {
            onStateUpdate {
                it.copy(
                    userTranscript = clean.takeLast(240),
                    assistantTranscript = "",
                    statusMessage = "Mengirim ke WebSocket Live..."
                )
            }
            if (isCameraActiveProvider()) {
                sendCameraFrameInternal(ws, force = true)
            }
            if (isGeminiBidiProtocol) {
                val payload = JSONObject().put(
                    "clientContent",
                    JSONObject()
                        .put("turns", JSONArray().put(
                            JSONObject()
                                .put("role", "user")
                                .put("parts", JSONArray().put(JSONObject().put("text", clean)))
                        ))
                        .put("turnComplete", true)
                )
                ws.send(payload.toString())
            } else {
                val createItem = JSONObject()
                    .put("type", "conversation.item.create")
                    .put(
                        "item",
                        JSONObject()
                            .put("type", "message")
                            .put("role", "user")
                            .put(
                                "content",
                                JSONArray().put(
                                    JSONObject()
                                        .put("type", "input_text")
                                        .put("text", clean)
                                )
                            )
                    )
                ws.send(createItem.toString())
                ws.send(JSONObject().put("type", "response.create").toString())
            }
        }
    }

    fun stop() {
        sessionGeneration.incrementAndGet()
        active.set(false)
        micJob?.cancel()
        micJob = null
        playbackJob?.cancel()
        playbackJob = null
        cameraLoopJob?.cancel()
        cameraLoopJob = null
        decayJob?.cancel()
        decayJob = null
        runCatching { webSocket?.close(1000, "user_stop") }
        webSocket = null
        tearDownHardware()
    }

    private fun sendInitialSetup(ws: WebSocket, settings: AndeeSettings, systemPrompt: String) {
        if (isGeminiBidiProtocol) {
            val cleanModel = settings.customModelName.trim()
                .removePrefix("models/")
                .ifBlank { GeminiLiveMaskEngine.PRIMARY_LIVE_MODEL }
            val setup = JSONObject().put(
                "setup",
                JSONObject()
                    .put("model", "models/$cleanModel")
                    .put(
                        "generationConfig",
                        JSONObject().put("responseModalities", JSONArray().put("AUDIO"))
                    )
                    .put(
                        "systemInstruction",
                        JSONObject().put(
                            "parts",
                            JSONArray().put(JSONObject().put("text", systemPrompt))
                        )
                    )
            )
            ws.send(setup.toString())
            return
        }

        val toolsArr = JSONArray()
        liveToolSpecsList().forEach { (name, desc, params) ->
            val props = JSONObject()
            val req = JSONArray()
            params.forEach { (pName, pDesc) ->
                props.put(pName, JSONObject().put("type", "string").put("description", pDesc))
            }
            params.firstOrNull()?.let { req.put(it.first) }
            toolsArr.put(
                JSONObject()
                    .put("type", "function")
                    .put("name", name)
                    .put("description", desc)
                    .put(
                        "parameters",
                        JSONObject()
                            .put("type", "object")
                            .put("properties", props)
                            .put("required", req)
                    )
            )
        }

        val sessionUpdate = JSONObject()
            .put("type", "session.update")
            .put(
                "session",
                JSONObject()
                    .put("modalities", JSONArray().put("audio").put("text"))
                    .put("instructions", systemPrompt)
                    .put("voice", mapGeminiVoiceToOpenAiVoice(settings.geminiLiveVoiceName))
                    .put("input_audio_format", "pcm16")
                    .put("output_audio_format", "pcm16")
                    .put("input_audio_transcription", JSONObject().put("model", "whisper-1"))
                    .put(
                        "turn_detection",
                        JSONObject()
                            .put("type", "server_vad")
                            .put("threshold", 0.5)
                            .put("prefix_padding_ms", 300)
                            .put("silence_duration_ms", 550)
                    )
                    .put("tools", toolsArr)
                    .put("tool_choice", "auto")
            )
        ws.send(sessionUpdate.toString())
    }

    private fun startAudioAndCameraPipelines(ws: WebSocket, settings: AndeeSettings) {
        val player = createSpeakerAudioTrack()
        audioTrack = player
        runCatching { player.play() }

        if (settings.preferBluetoothMic) {
            bluetoothActive = runCatching {
                voiceEngine.bluetoothRouter.activateBluetoothMicIfAvailable(true)
            }.getOrDefault(false)
        }

        onStateUpdate {
            it.copy(
                connectionState = GeminiLiveConnectionState.LIVE_LISTENING,
                micRms = 0f,
                speakerRms = 0f,
                errorMessage = null,
                statusMessage = if (muted.get()) {
                    "WebSocket Live (Mic bisu)"
                } else {
                    "WebSocket Live aktif • Silakan bicara"
                }
            )
        }

        micJob = scope.launch {
            streamMic(ws)
        }
        playbackJob = scope.launch {
            for (pcm in playbackChannel) {
                if (!isActive || !active.get()) break
                val speaker = audioTrack ?: continue
                if (speaker.playState != AudioTrack.PLAYSTATE_PLAYING) {
                    runCatching { speaker.play() }
                }
                var offset = 0
                while (offset < pcm.size && active.get()) {
                    val written = runCatching {
                        speaker.write(pcm, offset, pcm.size - offset, AudioTrack.WRITE_BLOCKING)
                    }.getOrDefault(-1)
                    if (written <= 0) break
                    offset += written
                }
            }
        }
        cameraLoopJob = scope.launch {
            while (isActive && active.get()) {
                if (isCameraActiveProvider()) {
                    sendCameraFrameInternal(ws, force = false)
                }
                delay(if (isGeminiBidiProtocol) 1000L else 3000L)
            }
        }
        decayJob = scope.launch {
            while (isActive && active.get()) {
                delay(180L)
                if (lastSpeakerChunkAtMs > 0L && System.currentTimeMillis() - lastSpeakerChunkAtMs > 460L) {
                    onStateUpdate { cur ->
                        if (cur.connectionState == GeminiLiveConnectionState.LIVE_SPEAKING) {
                            cur.copy(
                                connectionState = GeminiLiveConnectionState.LIVE_LISTENING,
                                speakerRms = 0f,
                                statusMessage = if (muted.get()) "WebSocket Live (Mic bisu)" else "WebSocket Live aktif • Silakan bicara"
                            )
                        } else cur
                    }
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun streamMic(ws: WebSocket) = withContext(Dispatchers.IO) {
        val sampleRate = if (isGeminiBidiProtocol) 16_000 else 24_000
        val chunkBytes = (sampleRate / 25) * 2 // 40ms PCM16 mono
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(chunkBytes * 2)

        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuf
        )
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            onFatalError("Mikrofon perangkat tidak siap untuk streaming WebSocket.")
            return@withContext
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

        val buffer = ByteArray(chunkBytes)
        try {
            record.startRecording()
            while (coroutineContext.isActive && active.get()) {
                val read = record.read(buffer, 0, buffer.size)
                if (read > 0) {
                    if (muted.get()) {
                        onStateUpdate { if (it.micRms != 0f) it.copy(micRms = 0f) else it }
                        continue
                    }
                    val rms = computePcm16RmsNormalized(buffer, read)
                    onStateUpdate { it.copy(micRms = rms) }
                    val b64 = Base64.encodeToString(buffer, 0, read, Base64.NO_WRAP)
                    val msgJson = if (isGeminiBidiProtocol) {
                        JSONObject().put(
                            "realtimeInput",
                            JSONObject().put(
                                "mediaChunks",
                                JSONArray().put(
                                    JSONObject()
                                        .put("mimeType", "audio/pcm;rate=16000")
                                        .put("data", b64)
                                )
                            )
                        )
                    } else {
                        JSONObject()
                            .put("type", "input_audio_buffer.append")
                            .put("audio", b64)
                    }
                    ws.send(msgJson.toString())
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

    private fun sendCameraFrameInternal(ws: WebSocket, force: Boolean) {
        if (!isGeminiBidiProtocol && !wsSupportsImageInput.get()) return
        val jpeg = latestCameraJpegProvider() ?: return
        if (jpeg.isEmpty()) return
        val now = System.currentTimeMillis()
        if (!force && !isGeminiBidiProtocol) {
            val elapsed = now - lastCameraFrameSentAtMs
            val sizeDelta = abs(jpeg.size - lastCameraFrameSizeBytes)
            if (elapsed < 3500L || (sizeDelta < 1200 && elapsed < 7500L)) {
                return
            }
        }
        lastCameraFrameSentAtMs = now
        lastCameraFrameSizeBytes = jpeg.size
        val b64 = Base64.encodeToString(jpeg, Base64.NO_WRAP)
        val payload = if (isGeminiBidiProtocol) {
            JSONObject().put(
                "realtimeInput",
                JSONObject().put(
                    "mediaChunks",
                    JSONArray().put(
                        JSONObject()
                            .put("mimeType", "image/jpeg")
                            .put("data", b64)
                    )
                )
            )
        } else {
            JSONObject()
                .put("type", "conversation.item.create")
                .put(
                    "item",
                    JSONObject()
                        .put("type", "message")
                        .put("role", "user")
                        .put(
                            "content",
                            JSONArray().put(
                                JSONObject()
                                    .put("type", "input_image")
                                    .put("image_url", "data:image/jpeg;base64,$b64")
                            )
                        )
                )
        }
        runCatching { ws.send(payload.toString()) }
    }

    private fun handleIncomingJson(ws: WebSocket, raw: String) {
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return

        // 1. Gemini Bidi protocol messages
        if (json.has("serverContent") || json.has("toolCall")) {
            val sc = json.optJSONObject("serverContent")
            if (sc != null) {
                if (sc.optBoolean("interrupted", false)) {
                    flushSpeakerBuffer()
                }
                val modelTurn = sc.optJSONObject("modelTurn")
                val parts = modelTurn?.optJSONArray("parts")
                if (parts != null) {
                    for (i in 0 until parts.length()) {
                        val p = parts.optJSONObject(i) ?: continue
                        val txt = p.optString("text").trim()
                        if (txt.isNotEmpty()) {
                            onStateUpdate { it.copy(assistantTranscript = (it.assistantTranscript + " " + txt).trim().takeLast(240)) }
                        }
                        val inline = p.optJSONObject("inlineData")
                        val b64 = inline?.optString("data").orEmpty()
                        if (b64.isNotBlank()) {
                            playPcm24kBase64(b64)
                        }
                    }
                }
            }
            val toolCall = json.optJSONObject("toolCall")
            val fCalls = toolCall?.optJSONArray("functionCalls")
            if (fCalls != null && fCalls.length() > 0) {
                scope.launch {
                    val responsesArr = JSONArray()
                    for (i in 0 until fCalls.length()) {
                        val fc = fCalls.optJSONObject(i) ?: continue
                        val name = fc.optString("name")
                        val id = fc.optString("id")
                        val args = jsonObjectToKotlinx(fc.optJSONObject("args"))
                        onStateUpdate {
                            it.copy(
                                connectionState = GeminiLiveConnectionState.THINKING_TOOL,
                                activeToolLabel = name,
                                statusMessage = "Menjalankan $name..."
                            )
                        }
                        val out = onExecuteTool(name, args)
                        responsesArr.put(
                            JSONObject()
                                .put("id", id)
                                .put("name", name)
                                .put("response", JSONObject(out.toString()))
                        )
                    }
                    onStateUpdate { it.copy(activeToolLabel = null, connectionState = GeminiLiveConnectionState.LIVE_LISTENING) }
                    ws.send(JSONObject().put("toolResponse", JSONObject().put("functionResponses", responsesArr)).toString())
                }
            }
            return
        }

        // 2. OpenAI Realtime protocol messages
        when (val type = json.optString("type")) {
            "error" -> {
                val msg = json.optJSONObject("error")?.optString("message").orEmpty()
                if (msg.isNotBlank()) {
                    val lower = msg.lowercase()
                    val isUnsupportedImageErr = (lower.contains("image") || lower.contains("input_image") || lower.contains("image_url")) &&
                        (lower.contains("not support") || lower.contains("unsupported") || lower.contains("invalid") || lower.contains("unknown"))
                    if (isUnsupportedImageErr) {
                        wsSupportsImageInput.set(false)
                        onStateUpdate {
                            it.copy(
                                statusMessage = "Model WS ini khusus audio (kamera belum didukung endpoint)",
                                errorMessage = null
                            )
                        }
                    } else {
                        onStateUpdate { it.copy(errorMessage = msg) }
                    }
                }
            }
            "input_audio_buffer.speech_started" -> {
                flushSpeakerBuffer()
                if (isCameraActiveProvider()) {
                    scope.launch { sendCameraFrameInternal(ws, force = false) }
                }
            }
            "conversation.item.input_audio_transcription.completed" -> {
                val transcript = json.optString("transcript").trim()
                if (transcript.isNotBlank()) {
                    onStateUpdate { it.copy(userTranscript = transcript.takeLast(240), assistantTranscript = "") }
                }
            }
            "response.audio.delta", "response.output_audio.delta" -> {
                val deltaB64 = json.optString("delta")
                if (deltaB64.isNotBlank()) {
                    playPcm24kBase64(deltaB64)
                }
            }
            "response.audio_transcript.delta", "response.output_audio_transcript.delta" -> {
                val delta = json.optString("delta")
                if (delta.isNotEmpty()) {
                    onStateUpdate {
                        it.copy(assistantTranscript = (it.assistantTranscript + delta).takeLast(240))
                    }
                }
            }
            "response.function_call_arguments.done" -> {
                val name = json.optString("name").trim()
                val callId = json.optString("call_id").trim()
                val argsJson = runCatching { JSONObject(json.optString("arguments", "{}")) }.getOrNull()
                if (name.isNotBlank()) {
                    scope.launch {
                        onStateUpdate {
                            it.copy(
                                connectionState = GeminiLiveConnectionState.THINKING_TOOL,
                                activeToolLabel = name,
                                statusMessage = "Menjalankan $name..."
                            )
                        }
                        val res = onExecuteTool(name, jsonObjectToKotlinx(argsJson))
                        onStateUpdate { it.copy(activeToolLabel = null, connectionState = GeminiLiveConnectionState.LIVE_LISTENING) }
                        val item = JSONObject()
                            .put("type", "conversation.item.create")
                            .put(
                                "item",
                                JSONObject()
                                    .put("type", "function_call_output")
                                    .put("call_id", callId)
                                    .put("output", res.toString())
                            )
                        ws.send(item.toString())
                        ws.send(JSONObject().put("type", "response.create").toString())
                    }
                }
            }
            "response.done" -> {
                if (System.currentTimeMillis() - lastSpeakerChunkAtMs > 300L) {
                    onStateUpdate {
                        it.copy(
                            connectionState = GeminiLiveConnectionState.LIVE_LISTENING,
                            speakerRms = 0f,
                            statusMessage = if (muted.get()) "WebSocket Live (Mic bisu)" else "WebSocket Live aktif • Silakan bicara"
                        )
                    }
                }
            }
            else -> if (type.isNotBlank()) {
                Log.v(TAG, "Realtime WS event: $type")
            }
        }
    }

    private fun playPcm24kBase64(b64: String) {
        val pcm = runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull() ?: return
        if (pcm.isEmpty() || audioTrack == null || !active.get()) return
        lastSpeakerChunkAtMs = System.currentTimeMillis()
        val rms = computePcm16RmsNormalized(pcm, pcm.size)
        onStateUpdate {
            it.copy(
                connectionState = GeminiLiveConnectionState.LIVE_SPEAKING,
                speakerRms = rms,
                statusMessage = "WebSocket Live berbicara..."
            )
        }
        playbackChannel.trySend(pcm)
    }

    private fun flushSpeakerBuffer() {
        while (playbackChannel.tryReceive().isSuccess) {
            // Drain queued chunks immediately on barge-in / interruption
        }
        val player = audioTrack
        if (player != null) {
            runCatching {
                player.pause()
                player.flush()
                player.play()
            }
        }
        lastSpeakerChunkAtMs = 0L
        onStateUpdate {
            it.copy(
                connectionState = GeminiLiveConnectionState.LIVE_LISTENING,
                speakerRms = 0f,
                statusMessage = if (muted.get()) "WebSocket Live (Mic bisu)" else "Mendengarkan..."
            )
        }
    }

    private fun createSpeakerAudioTrack(): AudioTrack {
        val minBuf = AudioTrack.getMinBufferSize(
            24_000,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(12_000)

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
                    .setSampleRate(24_000)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(minBuf * 2)
            .build()
    }

    private fun tearDownHardware() {
        while (playbackChannel.tryReceive().isSuccess) {
            // Drain pending audio chunks
        }
        if (bluetoothActive) {
            runCatching { voiceEngine.bluetoothRouter.releaseBluetoothMicRoute() }
            bluetoothActive = false
        }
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

    private fun jsonObjectToKotlinx(obj: JSONObject?): JsonObject {
        if (obj == null) return JsonObject(emptyMap())
        val map = linkedMapOf<String, JsonPrimitive>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            map[k] = JsonPrimitive(obj.opt(k)?.toString().orEmpty())
        }
        return JsonObject(map)
    }
}
