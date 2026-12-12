package com.example.device

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import androidx.core.content.ContextCompat
import com.example.core.SystemRingerProfile
import com.example.core.VoicePreset
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class TtsVoiceInfo(
    val name: String,
    val displayName: String,
    val localeTag: String,
    val isNetworkRequired: Boolean
)

/**
 * Unified Speech-to-Text (SpeechRecognizer) and multi-voice Text-to-Speech (TTS) engine
 * with real-time RMS audio level stream for Orb waveform animation.
 */
class VoiceEngine(private val context: Context) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _isListening = MutableStateFlow(false)
    val isListening: StateFlow<Boolean> = _isListening.asStateFlow()

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    private val _partialTranscript = MutableStateFlow("")
    val partialTranscript: StateFlow<String> = _partialTranscript.asStateFlow()

    private val _voiceRmsNormalized = MutableStateFlow(0f)
    val voiceRmsNormalized: StateFlow<Float> = _voiceRmsNormalized.asStateFlow()

    private val _ttsReady = MutableStateFlow(false)
    val ttsReady: StateFlow<Boolean> = _ttsReady.asStateFlow()

    private val _voiceError = MutableStateFlow<String?>(null)
    val voiceError: StateFlow<String?> = _voiceError.asStateFlow()

    private val _availableVoices = MutableStateFlow<List<TtsVoiceInfo>>(emptyList())
    val availableVoices: StateFlow<List<TtsVoiceInfo>> = _availableVoices.asStateFlow()

    val bluetoothRouter = BluetoothAudioRouter(appContext)
    val bluetoothMicStatus: StateFlow<BluetoothMicStatus> = bluetoothRouter.status

    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val notificationManager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager

    private val _systemRingerProfile = MutableStateFlow(readCurrentRingerProfile())
    val systemRingerProfile: StateFlow<SystemRingerProfile> = _systemRingerProfile.asStateFlow()

    private var ringerReceiverRegistered = false
    private val ringerModeReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            refreshSystemRingerProfile()
        }
    }

    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsInitializing = false
    private var currentLocaleTag: String = "id-ID"
    private val triedEnginePackages = LinkedHashSet<String>()

    private data class PendingSpeechRequest(
        val execute: () -> Unit,
        val onAborted: (() -> Unit)? = null,
        val initTimeoutRunnable: Runnable? = null
    )

    private var pendingSpeechRequest: PendingSpeechRequest? = null
    private var activeFinalUtteranceId: String? = null
    private val intermediateChunkIds = ConcurrentHashMap.newKeySet<String>()
    private val pendingDoneCallbacks = ConcurrentHashMap<String, () -> Unit>()
    private val pendingTimeoutRunnables = ConcurrentHashMap<String, Runnable>()

    private var activeAudioFocusRequest: AudioFocusRequest? = null
    @Suppress("DEPRECATION")
    private val legacyAudioFocusListener = AudioManager.OnAudioFocusChangeListener { }

    companion object {
        const val MAX_TTS_CHUNK_CHARS = 2800
        private const val GOOGLE_TTS_PACKAGE = "com.google.android.tts"

        private val ttsAudioAttributes: AudioAttributes by lazy {
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        }

        fun estimateSpeechTimeoutMs(text: String, effectiveRate: Float): Long {
            val safeRate = effectiveRate.coerceIn(0.55f, 2.0f)
            val charCount = text.trim().length
            val estimatedMs = ((charCount * 95f) / safeRate).toLong() + 3800L
            return estimatedMs.coerceIn(4500L, 180_000L)
        }

        fun sanitizeForSpeech(raw: String): String {
            if (raw.isBlank()) return ""
            return raw
                .replace(Regex("```[\\s\\S]*?```"), " ")
                .replace(Regex("`([^`]*)`"), "$1")
                .replace(Regex("\\*\\*|__"), "")
                .replace(Regex("(?m)^\\s{0,3}#{1,6}\\s+"), "")
                .replace(Regex("(?m)^\\s*[-*•]\\s+"), ", ")
                .replace(Regex("https?://\\S+"), "tautan web")
                .replace(Regex("[ \\t]+"), " ")
                .replace(Regex("\\n{2,}"), ".\n")
                .trim()
        }

        fun splitTextForTts(rawText: String, maxChunkChars: Int = MAX_TTS_CHUNK_CHARS): List<String> {
            val cleaned = sanitizeForSpeech(rawText)
            if (cleaned.isBlank()) return emptyList()
            val safeLimit = maxChunkChars.coerceIn(200, 3600)
            if (cleaned.length <= safeLimit) return listOf(cleaned)

            val chunks = mutableListOf<String>()
            var cursor = 0
            while (cursor < cleaned.length) {
                val remaining = cleaned.length - cursor
                if (remaining <= safeLimit) {
                    val tail = cleaned.substring(cursor).trim()
                    if (tail.isNotEmpty()) chunks.add(tail)
                    break
                }

                val windowEnd = cursor + safeLimit
                val window = cleaned.substring(cursor, windowEnd)
                val minSplitOffset = (safeLimit * 0.45f).toInt()

                val sentenceBreak = maxOf(
                    window.lastIndexOf(". "),
                    window.lastIndexOf("! "),
                    window.lastIndexOf("? "),
                    window.lastIndexOf(".\n"),
                    window.lastIndexOf('\n')
                )
                val splitOffset = when {
                    sentenceBreak >= minSplitOffset -> sentenceBreak + 1
                    else -> {
                        val spaceBreak = window.lastIndexOf(' ')
                        if (spaceBreak >= minSplitOffset) spaceBreak else safeLimit
                    }
                }

                val slice = cleaned.substring(cursor, cursor + splitOffset).trim()
                if (slice.isNotEmpty()) {
                    chunks.add(slice)
                }
                cursor += splitOffset
                while (cursor < cleaned.length && cleaned[cursor].isWhitespace()) {
                    cursor++
                }
            }
            return chunks
        }
    }

    init {
        registerRingerReceiver()
        mainHandler.post {
            initTtsEngine(enginePackage = null)
        }
    }

    fun reportVoiceError(message: String?) {
        _voiceError.value = message
    }

    private fun discoverFallbackTtsPackages(): List<String> {
        val candidates = LinkedHashSet<String>()
        candidates.add(GOOGLE_TTS_PACKAGE)
        runCatching {
            tts?.engines?.forEach { info ->
                if (!info.name.isNullOrBlank()) {
                    candidates.add(info.name)
                }
            }
        }
        runCatching {
            val intent = Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE)
            @Suppress("DEPRECATION")
            val resolved = appContext.packageManager.queryIntentServices(intent, 0)
            resolved.forEach { info ->
                val pkg = info.serviceInfo?.packageName
                if (!pkg.isNullOrBlank()) candidates.add(pkg)
            }
        }
        return candidates.toList()
    }

    private fun initTtsEngine(enginePackage: String?) {
        val engineKey = enginePackage.orEmpty()
        triedEnginePackages.add(engineKey)
        ttsInitializing = true
        _ttsReady.value = false

        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null

        val initListener = TextToSpeech.OnInitListener { status ->
            mainHandler.post {
                if (status == TextToSpeech.SUCCESS && tts != null) {
                    ttsInitializing = false
                    runCatching {
                        tts?.setAudioAttributes(ttsAudioAttributes)
                        configureUtteranceListener(tts)
                        applyTtsLocale(currentLocaleTag)
                        refreshAvailableVoices(currentLocaleTag)
                    }
                    _ttsReady.value = true
                    _voiceError.value = null

                    val pending = pendingSpeechRequest
                    pendingSpeechRequest = null
                    pending?.initTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
                    pending?.execute?.invoke()
                } else {
                    _ttsReady.value = false
                    val nextFallback = discoverFallbackTtsPackages().firstOrNull { pkg ->
                        pkg !in triedEnginePackages
                    }
                    if (nextFallback != null) {
                        initTtsEngine(nextFallback)
                    } else {
                        ttsInitializing = false
                        _voiceError.value =
                            "Mesin suara (TTS) tidak siap. Pastikan Google Speech/TTS aktif di Pengaturan HP."
                        val pending = pendingSpeechRequest
                        pendingSpeechRequest = null
                        pending?.initTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
                        pending?.onAborted?.invoke()
                    }
                }
            }
        }

        val created = runCatching {
            if (enginePackage.isNullOrBlank()) {
                TextToSpeech(appContext, initListener)
            } else {
                TextToSpeech(appContext, initListener, enginePackage)
            }
        }.getOrNull()

        tts = created
        if (created == null) {
            val nextFallback = discoverFallbackTtsPackages().firstOrNull { it !in triedEnginePackages }
            if (nextFallback != null) {
                initTtsEngine(nextFallback)
            } else {
                ttsInitializing = false
                _voiceError.value = "Gagal membuka layanan Text-to-Speech di perangkat."
                val pending = pendingSpeechRequest
                pendingSpeechRequest = null
                pending?.initTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
                pending?.onAborted?.invoke()
            }
        }
    }

    private fun configureUtteranceListener(engine: TextToSpeech?) {
        engine?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                _isSpeaking.value = true
            }

            override fun onDone(utteranceId: String?) {
                if (utteranceId != null && intermediateChunkIds.remove(utteranceId)) {
                    return
                }
                if (utteranceId == null || utteranceId == activeFinalUtteranceId || intermediateChunkIds.isEmpty()) {
                    _isSpeaking.value = false
                    abandonSpeechAudioFocus()
                }
                utteranceId?.let { id ->
                    pendingTimeoutRunnables.remove(id)?.let { mainHandler.removeCallbacks(it) }
                    pendingDoneCallbacks.remove(id)?.let { cb ->
                        mainHandler.post(cb)
                    }
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                handleUtteranceFailure(utteranceId, errorCode = TextToSpeech.ERROR)
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                handleUtteranceFailure(utteranceId, errorCode = errorCode)
            }
        })
    }

    private fun handleUtteranceFailure(utteranceId: String?, errorCode: Int) {
        if (utteranceId != null && intermediateChunkIds.remove(utteranceId)) {
            if (activeFinalUtteranceId == null && intermediateChunkIds.isEmpty()) {
                _isSpeaking.value = false
                abandonSpeechAudioFocus()
            }
            return
        }
        _isSpeaking.value = false
        abandonSpeechAudioFocus()
        if (errorCode != TextToSpeech.STOPPED) {
            _voiceError.value = "Suara TTS gagal diputar (kode $errorCode). Cek volume Media atau data bahasa TTS."
        }
        utteranceId?.let { id ->
            pendingTimeoutRunnables.remove(id)?.let { mainHandler.removeCallbacks(it) }
            pendingDoneCallbacks.remove(id)?.let { cb ->
                mainHandler.post(cb)
            }
        }
    }

    private fun requestSpeechAudioFocus() {
        val am = audioManager ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val focusReq = activeAudioFocusRequest ?: AudioFocusRequest.Builder(
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                )
                    .setAudioAttributes(ttsAudioAttributes)
                    .setAcceptsDelayedFocusGain(false)
                    .setOnAudioFocusChangeListener { }
                    .build()
                    .also { activeAudioFocusRequest = it }
                am.requestAudioFocus(focusReq)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(
                    legacyAudioFocusListener,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                )
            }
        }
    }

    private fun abandonSpeechAudioFocus() {
        val am = audioManager ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                activeAudioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(legacyAudioFocusListener)
            }
        }
    }

    private fun readCurrentRingerProfile(): SystemRingerProfile {
        val ringer = runCatching { audioManager?.ringerMode }.getOrNull()
        val dndFilter = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            runCatching { notificationManager?.currentInterruptionFilter }.getOrNull()
        } else {
            null
        }
        return when {
            ringer == AudioManager.RINGER_MODE_SILENT -> SystemRingerProfile.SILENT
            dndFilter == NotificationManager.INTERRUPTION_FILTER_NONE -> SystemRingerProfile.SILENT
            ringer == AudioManager.RINGER_MODE_VIBRATE -> SystemRingerProfile.VIBRATE
            else -> SystemRingerProfile.NORMAL
        }
    }

    fun refreshSystemRingerProfile(): SystemRingerProfile {
        val profile = readCurrentRingerProfile()
        if (_systemRingerProfile.value != profile) {
            _systemRingerProfile.value = profile
        }
        return profile
    }

    private fun registerRingerReceiver() {
        if (ringerReceiverRegistered) return
        val filter = IntentFilter(AudioManager.RINGER_MODE_CHANGED_ACTION).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
            }
        }
        runCatching {
            ContextCompat.registerReceiver(
                appContext,
                ringerModeReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            ringerReceiverRegistered = true
        }
    }

    private fun isVoiceInstalled(voice: Voice): Boolean {
        val features = voice.features ?: return true
        if (features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)) return false
        if (features.any { it.equals("notInstalled", ignoreCase = true) }) return false
        return true
    }

    private fun applyTtsLocale(localeTag: String) {
        currentLocaleTag = localeTag
        val engine = tts ?: return
        val locale = Locale.forLanguageTag(localeTag)
        val result = runCatching { engine.setLanguage(locale) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            val idFallback = if (!locale.language.equals("id", ignoreCase = true)) {
                TextToSpeech.LANG_NOT_SUPPORTED
            } else {
                runCatching { engine.setLanguage(Locale("id", "ID")) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
            }
            if (idFallback == TextToSpeech.LANG_MISSING_DATA || idFallback == TextToSpeech.LANG_NOT_SUPPORTED) {
                val usRes = runCatching { engine.setLanguage(Locale.US) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
                if (usRes == TextToSpeech.LANG_MISSING_DATA || usRes == TextToSpeech.LANG_NOT_SUPPORTED) {
                    runCatching { engine.setLanguage(Locale.getDefault()) }
                }
            }
        }
    }

    fun refreshAvailableVoices(localeTag: String = currentLocaleTag) {
        val engine = tts ?: return
        val voices = runCatching { engine.voices?.toList().orEmpty() }
            .getOrDefault(emptyList())
            .filter { isVoiceInstalled(it) }
        if (voices.isEmpty()) {
            _availableVoices.value = emptyList()
            return
        }
        val targetLang = Locale.forLanguageTag(localeTag).language.lowercase()
        val matching = voices.filter { v ->
            val lang = v.locale?.language?.lowercase().orEmpty()
            lang == targetLang || lang == "id" || lang == "en"
        }.sortedWith(
            compareByDescending<Voice> { it.locale?.language?.equals(targetLang, ignoreCase = true) == true }
                .thenBy { it.isNetworkConnectionRequired }
                .thenBy { it.name }
        )

        val counters = mutableMapOf<String, Int>()
        _availableVoices.value = matching.take(18).map { v ->
            val tag = v.locale?.toLanguageTag() ?: "default"
            val idx = (counters[tag] ?: 0) + 1
            counters[tag] = idx
            val langLabel = when (v.locale?.language?.lowercase()) {
                "id" -> "Indonesia"
                "en" -> "English (${v.locale.country.ifBlank { "US" }})"
                else -> v.locale?.displayLanguage?.ifBlank { tag } ?: tag
            }
            val modeLabel = if (v.isNetworkConnectionRequired) "HD/Online" else "Lokal"
            val shortCode = v.name.substringAfter("-x-", v.name).take(8)
            TtsVoiceInfo(
                name = v.name,
                displayName = "$langLabel #$idx • $modeLabel ($shortCode)",
                localeTag = tag,
                isNetworkRequired = v.isNetworkConnectionRequired
            )
        }
    }

    private fun applyVoiceSelection(
        localeTag: String,
        voicePreset: VoicePreset,
        customVoiceName: String
    ) {
        val engine = tts ?: return
        val installedVoices = runCatching { engine.voices?.toList().orEmpty() }
            .getOrDefault(emptyList())
            .filter { isVoiceInstalled(it) }
        if (installedVoices.isEmpty()) {
            applyTtsLocale(localeTag)
            return
        }

        if (voicePreset == VoicePreset.SYSTEM_CUSTOM && customVoiceName.isNotBlank()) {
            val exact = installedVoices.firstOrNull { it.name == customVoiceName }
            if (exact != null) {
                val res = runCatching { engine.setVoice(exact) }.getOrDefault(TextToSpeech.ERROR)
                if (res == TextToSpeech.SUCCESS) return
            }
        }

        val targetLang = Locale.forLanguageTag(localeTag).language.lowercase()
        val langVoices = installedVoices
            .filter { it.locale?.language?.equals(targetLang, ignoreCase = true) == true }
            .sortedWith(compareBy<Voice> { it.isNetworkConnectionRequired }.thenBy { it.name })

        if (langVoices.isEmpty()) {
            applyTtsLocale(localeTag)
            return
        }

        val chosen = when (voicePreset.voiceVariantHint) {
            1 -> langVoices.getOrElse(1) { langVoices.first() }
            2 -> langVoices.last()
            else -> engine.defaultVoice?.takeIf {
                isVoiceInstalled(it) && it.locale?.language?.equals(targetLang, ignoreCase = true) == true
            } ?: langVoices.first()
        }
        val setRes = runCatching { engine.setVoice(chosen) }.getOrDefault(TextToSpeech.ERROR)
        if (setRes != TextToSpeech.SUCCESS) {
            applyTtsLocale(localeTag)
        }
    }

    fun updateExternalListeningState(
        listening: Boolean,
        partial: String? = null,
        rms: Float? = null,
        error: String? = null
    ) {
        _isListening.value = listening
        if (partial != null) _partialTranscript.value = partial
        if (rms != null) _voiceRmsNormalized.value = rms
        if (error != null) _voiceError.value = error
    }

    fun startListening(
        localeTag: String,
        preferBluetoothMic: Boolean = true,
        onFinalResult: (String) -> Unit,
        onErrorMessage: (String) -> Unit
    ) {
        mainHandler.post {
            _voiceError.value = null
            if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
                val msg = "Layanan pengenalan suara tidak tersedia di perangkat ini."
                _voiceError.value = msg
                onErrorMessage(msg)
                return@post
            }

            stopSpeaking()
            val btRouted = bluetoothRouter.activateBluetoothMicIfAvailable(preferBluetoothMic)

            runCatching { speechRecognizer?.destroy() }
            val createdRecognizer = runCatching {
                SpeechRecognizer.createSpeechRecognizer(appContext).apply {
                    setRecognitionListener(object : RecognitionListener {
                        override fun onReadyForSpeech(params: Bundle?) {
                            _isListening.value = true
                            _partialTranscript.value = ""
                        }

                        override fun onBeginningOfSpeech() {
                            _isListening.value = true
                        }

                        override fun onRmsChanged(rmsdB: Float) {
                            val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                            _voiceRmsNormalized.value = normalized
                        }

                        override fun onBufferReceived(buffer: ByteArray?) {}

                        override fun onEndOfSpeech() {
                            _voiceRmsNormalized.value = 0f
                        }

                        override fun onError(error: Int) {
                            _isListening.value = false
                            _voiceRmsNormalized.value = 0f
                            bluetoothRouter.releaseBluetoothMicRoute()
                            val message = when (error) {
                                SpeechRecognizer.ERROR_AUDIO -> "Gagal merekam audio mikrofon."
                                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Izin mikrofon belum diberikan."
                                SpeechRecognizer.ERROR_NETWORK,
                                SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Koneksi jaringan untuk suara bermasalah."
                                SpeechRecognizer.ERROR_NO_MATCH -> "Suara tidak terdengar jelas, coba lagi."
                                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Waktu bicara habis tanpa suara."
                                else -> "Pengenalan suara terhenti (kode $error)."
                            }
                            _voiceError.value = message
                            onErrorMessage(message)
                        }

                        override fun onResults(results: Bundle?) {
                            _isListening.value = false
                            _voiceRmsNormalized.value = 0f
                            bluetoothRouter.releaseBluetoothMicRoute()
                            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            val text = matches?.firstOrNull()?.trim().orEmpty()
                            _partialTranscript.value = ""
                            if (text.isNotEmpty()) {
                                onFinalResult(text)
                            } else {
                                onErrorMessage("Suara kosong, coba lagi.")
                            }
                        }

                        override fun onPartialResults(partialResults: Bundle?) {
                            val partial = partialResults
                                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                ?.firstOrNull()
                                .orEmpty()
                            if (partial.isNotBlank()) {
                                _partialTranscript.value = partial
                            }
                        }

                        override fun onEvent(eventType: Int, params: Bundle?) {}
                    })
                }
            }.getOrElse { err ->
                bluetoothRouter.releaseBluetoothMicRoute()
                val msg = "Gagal memulai layanan suara (${err.javaClass.simpleName})."
                _voiceError.value = msg
                onErrorMessage(msg)
                return@post
            }
            speechRecognizer = createdRecognizer

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                )
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, localeTag)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, localeTag)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            if (btRouted) {
                mainHandler.postDelayed({
                    runCatching { speechRecognizer?.startListening(intent) }.onFailure { err ->
                        bluetoothRouter.releaseBluetoothMicRoute()
                        _isListening.value = false
                        val msg = "Gagal menjalankan mikrofon suara (${err.javaClass.simpleName})."
                        _voiceError.value = msg
                        onErrorMessage(msg)
                    }
                }, 180L)
            } else {
                runCatching { speechRecognizer?.startListening(intent) }.onFailure { err ->
                    bluetoothRouter.releaseBluetoothMicRoute()
                    _isListening.value = false
                    val msg = "Gagal menjalankan mikrofon suara (${err.javaClass.simpleName})."
                    _voiceError.value = msg
                    onErrorMessage(msg)
                }
            }
        }
    }

    fun stopListening() {
        mainHandler.post {
            _isListening.value = false
            _voiceRmsNormalized.value = 0f
            runCatching { speechRecognizer?.stopListening() }
            bluetoothRouter.releaseBluetoothMicRoute()
        }
    }

    fun speak(
        text: String,
        localeTag: String,
        rate: Float = 1.05f,
        pitch: Float = 1.0f,
        voicePreset: VoicePreset = VoicePreset.STANDARD,
        customVoiceName: String = ""
    ) {
        if (text.isBlank()) return
        mainHandler.post {
            val action = {
                enqueueChunksAndSpeak(
                    text = text,
                    localeTag = localeTag,
                    rate = rate,
                    pitch = pitch,
                    voicePreset = voicePreset,
                    customVoiceName = customVoiceName,
                    timeoutFallbackMs = null,
                    postSpeakSettleMs = 0L,
                    onFinished = null
                )
            }
            if (_ttsReady.value && tts != null) {
                action()
            } else {
                replacePendingSpeechRequest(PendingSpeechRequest(execute = action))
                if (!ttsInitializing) {
                    triedEnginePackages.clear()
                    initTtsEngine(enginePackage = null)
                }
            }
        }
    }

    /**
     * Speaks a prompt completely (including multi-chunk long text) and invokes [onFinished]
     * only after TTS completes (plus [postSpeakSettleMs] for audio routing settle),
     * or after a dynamic safety timeout.
     */
    fun speakAndThen(
        text: String,
        localeTag: String,
        rate: Float = 1.05f,
        pitch: Float = 1.0f,
        voicePreset: VoicePreset = VoicePreset.STANDARD,
        customVoiceName: String = "",
        timeoutFallbackMs: Long? = null,
        postSpeakSettleMs: Long = 320L,
        onFinished: () -> Unit
    ) {
        mainHandler.post {
            if (text.isBlank()) {
                onFinished()
                return@post
            }
            val executeNow = {
                enqueueChunksAndSpeak(
                    text = text,
                    localeTag = localeTag,
                    rate = rate,
                    pitch = pitch,
                    voicePreset = voicePreset,
                    customVoiceName = customVoiceName,
                    timeoutFallbackMs = timeoutFallbackMs,
                    postSpeakSettleMs = postSpeakSettleMs,
                    onFinished = onFinished
                )
            }
            if (_ttsReady.value && tts != null) {
                executeNow()
            } else {
                var finishedOnce = false
                val safeFinish = {
                    if (!finishedOnce) {
                        finishedOnce = true
                        onFinished()
                    }
                }
                val timeoutRunnable = Runnable {
                    pendingSpeechRequest = null
                    safeFinish()
                }
                replacePendingSpeechRequest(
                    PendingSpeechRequest(
                        execute = {
                            if (!finishedOnce) {
                                finishedOnce = true
                                executeNow()
                            }
                        },
                        onAborted = safeFinish,
                        initTimeoutRunnable = timeoutRunnable
                    )
                )
                mainHandler.postDelayed(timeoutRunnable, 4500L)
                if (!ttsInitializing) {
                    triedEnginePackages.clear()
                    initTtsEngine(enginePackage = null)
                }
            }
        }
    }

    private fun replacePendingSpeechRequest(next: PendingSpeechRequest?) {
        val prev = pendingSpeechRequest
        pendingSpeechRequest = next
        prev?.initTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        prev?.onAborted?.invoke()
    }

    private fun safeMaxChunkLength(): Int {
        val engineLimit = runCatching { TextToSpeech.getMaxSpeechInputLength() }.getOrDefault(4000)
        return minOf(MAX_TTS_CHUNK_CHARS, (engineLimit - 256).coerceAtLeast(800))
    }

    private fun enqueueChunksAndSpeak(
        text: String,
        localeTag: String,
        rate: Float,
        pitch: Float,
        voicePreset: VoicePreset,
        customVoiceName: String,
        timeoutFallbackMs: Long?,
        postSpeakSettleMs: Long,
        onFinished: (() -> Unit)?
    ) {
        val engine = tts
        val chunks = splitTextForTts(text, safeMaxChunkLength())
        if (engine == null || chunks.isEmpty()) {
            onFinished?.invoke()
            return
        }

        clearActiveUtteranceTracking()

        if (!_isListening.value && bluetoothRouter.status.value.isRoutedToBluetooth) {
            bluetoothRouter.releaseBluetoothMicRoute()
        }
        requestSpeechAudioFocus()
        runCatching { engine.setAudioAttributes(ttsAudioAttributes) }

        if (currentLocaleTag != localeTag) {
            applyTtsLocale(localeTag)
            refreshAvailableVoices(localeTag)
        }
        applyVoiceSelection(localeTag, voicePreset, customVoiceName)

        val effectiveRate = (rate * voicePreset.rateMultiplier).coerceIn(0.55f, 2.0f)
        val effectivePitch = (pitch * voicePreset.pitchMultiplier).coerceIn(0.55f, 1.85f)
        runCatching {
            engine.setSpeechRate(effectiveRate)
            engine.setPitch(effectivePitch)
        }

        val finalUtteranceId = UUID.randomUUID().toString()
        activeFinalUtteranceId = finalUtteranceId

        var invoked = false
        val invokeNow = {
            if (!invoked) {
                invoked = true
                _isSpeaking.value = false
                abandonSpeechAudioFocus()
                onFinished?.invoke()
            }
        }
        val settleAndInvoke = {
            if (!invoked) {
                _isSpeaking.value = false
                abandonSpeechAudioFocus()
                if (onFinished != null && postSpeakSettleMs > 0L) {
                    mainHandler.postDelayed({ invokeNow() }, postSpeakSettleMs)
                } else {
                    invokeNow()
                }
            }
        }

        if (onFinished != null) {
            val dynamicTimeoutMs = estimateSpeechTimeoutMs(chunks.joinToString(" "), effectiveRate)
            val effectiveTimeoutMs = timeoutFallbackMs?.let { maxOf(it, dynamicTimeoutMs) } ?: dynamicTimeoutMs
            val timeoutRunnable = Runnable {
                pendingDoneCallbacks.remove(finalUtteranceId)
                pendingTimeoutRunnables.remove(finalUtteranceId)
                intermediateChunkIds.clear()
                activeFinalUtteranceId = null
                invokeNow()
            }
            pendingDoneCallbacks[finalUtteranceId] = settleAndInvoke
            pendingTimeoutRunnables[finalUtteranceId] = timeoutRunnable
            mainHandler.postDelayed(timeoutRunnable, effectiveTimeoutMs)
        }

        val speechParams = Bundle().apply {
            putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC)
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
        }

        var enqueueSuccess = true
        for (i in chunks.indices) {
            val isFirst = i == 0
            val isLast = i == chunks.lastIndex
            val uid = if (isLast) finalUtteranceId else UUID.randomUUID().toString().also {
                intermediateChunkIds.add(it)
            }
            val queueMode = if (isFirst) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            val res = runCatching { engine.speak(chunks[i], queueMode, speechParams, uid) }.getOrDefault(TextToSpeech.ERROR)
            if (res != TextToSpeech.SUCCESS) {
                enqueueSuccess = false
                break
            }
        }

        // If custom/preset voice caused TTS speak error, reset to plain locale and retry chunk 0 once
        if (!enqueueSuccess) {
            intermediateChunkIds.clear()
            applyTtsLocale(localeTag)
            runCatching {
                engine.setSpeechRate(effectiveRate)
                engine.setPitch(effectivePitch)
            }
            enqueueSuccess = true
            for (i in chunks.indices) {
                val isFirst = i == 0
                val isLast = i == chunks.lastIndex
                val uid = if (isLast) finalUtteranceId else UUID.randomUUID().toString().also {
                    intermediateChunkIds.add(it)
                }
                val queueMode = if (isFirst) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                val res = runCatching { engine.speak(chunks[i], queueMode, speechParams, uid) }.getOrDefault(TextToSpeech.ERROR)
                if (res != TextToSpeech.SUCCESS) {
                    enqueueSuccess = false
                    break
                }
            }
        }

        if (enqueueSuccess) {
            _isSpeaking.value = true
            _voiceError.value = null
        } else {
            intermediateChunkIds.clear()
            activeFinalUtteranceId = null
            pendingDoneCallbacks.remove(finalUtteranceId)
            pendingTimeoutRunnables.remove(finalUtteranceId)?.let { mainHandler.removeCallbacks(it) }
            _voiceError.value = "Suara TTS gagal dijalankan. Pastikan data bahasa Google TTS terpasang."
            invokeNow()
        }
    }

    private fun clearActiveUtteranceTracking() {
        pendingTimeoutRunnables.values.forEach { mainHandler.removeCallbacks(it) }
        pendingTimeoutRunnables.clear()
        pendingDoneCallbacks.clear()
        intermediateChunkIds.clear()
        activeFinalUtteranceId = null
    }

    fun openInstallTtsDataSettings() {
        runCatching {
            val intent = Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.onFailure {
            runCatching {
                val fallback = Intent("com.android.settings.TTS_SETTINGS").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(fallback)
            }
        }
    }

    fun stopSpeaking() {
        mainHandler.post {
            replacePendingSpeechRequest(null)
            clearActiveUtteranceTracking()
            runCatching { tts?.stop() }
            abandonSpeechAudioFocus()
            _isSpeaking.value = false
        }
    }

    fun release() {
        if (ringerReceiverRegistered) {
            runCatching { appContext.unregisterReceiver(ringerModeReceiver) }
            ringerReceiverRegistered = false
        }
        mainHandler.post {
            replacePendingSpeechRequest(null)
            clearActiveUtteranceTracking()
            abandonSpeechAudioFocus()
            bluetoothRouter.release()
            runCatching { speechRecognizer?.destroy() }
            speechRecognizer = null
            runCatching { tts?.stop() }
            runCatching { tts?.shutdown() }
            tts = null
        }
    }
}
