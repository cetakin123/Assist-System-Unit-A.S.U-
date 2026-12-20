package com.example

import com.example.core.AgentBrain
import com.example.core.AgentOrchestrator
import com.example.core.AgentToolCall
import com.example.core.ExecutionSafetyMode
import com.example.core.FloatingOrbMenuLayout
import com.example.core.ExecutedStepRecord
import com.example.core.OrbCharacter
import com.example.core.OrbMood
import com.example.core.ScreenAdDetector
import com.example.core.ScreenAwarenessTracker
import com.example.core.ScreenPerceptionHelper
import com.example.core.SensitiveActionGuard
import com.example.core.SkillLearningRecorder
import com.example.core.ToolSchemas
import com.example.core.TurnTrigger
import com.example.core.VoicePreset
import com.example.data.AgentSkillEntity
import com.example.data.AndeeRepository
import com.example.data.AndeeSettings
import com.example.data.CloudSyncRepository
import com.example.data.SettingsBackupCodec
import com.example.data.SettingsRepository
import com.example.device.FloatingOrbService
import com.example.device.GitHubAppUpdater
import com.example.device.SensitiveAppGuard
import com.example.device.TimeLocationReferenceHelper
import com.example.device.VoiceEngine
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExampleUnitTest {
    private val mapAdapter = Moshi.Builder().build().adapter<Map<String, Any?>>(
        Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java)
    )

    private fun parseJsonMap(raw: String): Map<String, Any?> =
        mapAdapter.fromJson(raw) ?: error("Invalid JSON: $raw")

    @Suppress("UNCHECKED_CAST")
    private fun Map<*, *>.obj(key: String): Map<String, Any?> =
        (this[key] as? Map<String, Any?>) ?: error("Missing object '$key' in $this")

    private fun Map<*, *>.arr(key: String): List<*> =
        (this[key] as? List<*>) ?: error("Missing array '$key' in $this")

    @Test
    fun toolSchemas_stripPrivateToolsForExternalHub() {
        val hubTools = ToolSchemas.forExternalHub().map { it.name }
        assertFalse(hubTools.contains("fill_secret"))
        assertFalse(hubTools.contains("save_vault_secret"))
        assertFalse(hubTools.contains("save_memory"))
        assertFalse(hubTools.contains("search_memory"))
        assertFalse(hubTools.contains("save_skill"))
        assertFalse(hubTools.contains("run_skill"))
        assertFalse(hubTools.contains("schedule_task"))
        assertFalse(hubTools.contains("set_location_postal_code"))
        assertFalse(hubTools.contains("switch_screen"))
        assertTrue(hubTools.contains("tap_node"))
        assertTrue(hubTools.contains("long_press"))
        assertTrue(hubTools.contains("drag_drop"))
        assertTrue(hubTools.contains("drag_node"))
        assertTrue(hubTools.contains("swipe"))
        assertTrue(hubTools.contains("system_control"))
        assertTrue(hubTools.contains("read_notifications"))
        assertTrue(hubTools.contains("summarize_notifications"))
        assertTrue(hubTools.contains("notification_action"))
        assertTrue(hubTools.contains("read_screen"))
        assertTrue(hubTools.contains("web_search"))
        assertTrue(hubTools.contains("fetch_webpage"))
        assertTrue(hubTools.contains("open_url"))
        assertTrue(hubTools.contains("play_youtube"))
        assertTrue(hubTools.contains("playstore_install"))
        assertTrue(hubTools.contains("browser_search"))
        assertTrue(hubTools.contains("scroll_and_tap"))
        assertTrue(hubTools.contains("tap_first_result"))
        assertTrue(hubTools.contains("wait_and_read"))
        assertTrue(hubTools.contains("ask_user_confirmation"))
        assertTrue(hubTools.contains("headset_mode"))
        assertTrue(hubTools.contains("get_time_and_location"))

        val typeTextSpec = ToolSchemas.allTools.first { it.name == "type_text" }
        assertTrue(typeTextSpec.parameters.containsKey("submit"))
    }

    @Test
    fun asu_defaultPersonalizationAndShortcutSettings() {
        val defaults = AndeeSettings()
        assertEquals("A.S.U", defaults.agentCallName)
        assertEquals("Bos", defaults.userCallName)
        assertTrue(defaults.volumeShortcutEnabled)
        assertTrue(defaults.screenControlOverlayEnabled)
        assertTrue(defaults.preferBluetoothMic)
        assertTrue(defaults.continuousFollowUpConfirmEnabled)
        assertEquals(12, defaults.followUpMicTimeoutSeconds)
        assertFalse(defaults.headsetModeEnabled)
        assertTrue(defaults.headsetActiveSensingEnabled)
        assertTrue(defaults.autoLearnToNotebook)
        assertFalse(defaults.remappedButton.enabled)
        assertTrue(SettingsRepository.suggestedUserCallNames.isNotEmpty())
        assertTrue(SettingsRepository.suggestedLanguageStyles.isNotEmpty())
        assertTrue(SettingsRepository.suggestedBehaviorPersonalities.isNotEmpty())
        assertTrue(SettingsRepository.followUpMicTimeoutOptionsSeconds.contains(12))
    }

    @Test
    fun orchestrator_parsesHeadsetVoiceCommandsAccurately() {
        val enable = AgentOrchestrator.parseHeadsetVoiceCommand("Aktifkan mode headset")
        assertEquals("enable", enable?.action)

        val enableSensing = AgentOrchestrator.parseHeadsetVoiceCommand("Nyalakan mode headset active sensing")
        assertEquals("enable", enableSensing?.action)
        assertEquals(true, enableSensing?.activeSensing)

        val disable = AgentOrchestrator.parseHeadsetVoiceCommand("Matikan mode headset")
        assertEquals("disable", disable?.action)

        val status = AgentOrchestrator.parseHeadsetVoiceCommand("Cek status mode headset")
        assertEquals("status", status?.action)

        // Composite commands with app actions should go to Brain instead of fast-path
        assertNull(AgentOrchestrator.parseHeadsetVoiceCommand("Aktifkan mode headset lalu putar lagu di YouTube"))
        assertNull(AgentOrchestrator.parseHeadsetVoiceCommand("Buka browser dan cari berita"))
    }

    @Test
    fun buttonGestureProcessor_recordsShortMultiAndLongPresses() {
        val processor = com.example.device.ButtonGestureProcessor()
        val keyCode = android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE

        // 1st short tap
        assertNull(processor.onRecordKeyDown(keyCode, nowMs = 1000L))
        val tap1 = processor.onRecordKeyUp(keyCode, nowMs = 1080L)
        assertEquals(com.example.core.ButtonPressType.SHORT_PRESS, tap1?.pressType)
        assertEquals(1, tap1?.tapCount)

        // 2nd rapid tap -> MULTI_PRESS (2x)
        assertNull(processor.onRecordKeyDown(keyCode, nowMs = 1300L))
        val tap2 = processor.onRecordKeyUp(keyCode, nowMs = 1370L)
        assertEquals(com.example.core.ButtonPressType.MULTI_PRESS, tap2?.pressType)
        assertEquals(2, tap2?.tapCount)

        // 3rd rapid tap -> MULTI_PRESS (3x)
        assertNull(processor.onRecordKeyDown(keyCode, nowMs = 1600L))
        val tap3 = processor.onRecordKeyUp(keyCode, nowMs = 1660L)
        assertEquals(com.example.core.ButtonPressType.MULTI_PRESS, tap3?.pressType)
        assertEquals(3, tap3?.tapCount)

        // Long press (>= 550ms)
        processor.resetRecording()
        assertNull(processor.onRecordKeyDown(android.view.KeyEvent.KEYCODE_HEADSETHOOK, nowMs = 3000L))
        val longCandidate = processor.onRecordKeyUp(android.view.KeyEvent.KEYCODE_HEADSETHOOK, nowMs = 3700L)
        assertEquals(com.example.core.ButtonPressType.LONG_PRESS, longCandidate?.pressType)
        assertTrue((longCandidate?.holdDurationMs ?: 0L) >= 700L)
    }

    @Test
    fun buttonGestureProcessor_customRemapReplacesDefaultVolumeTrigger() {
        val processor = com.example.device.ButtonGestureProcessor()
        val customSettings = AndeeSettings(
            volumeShortcutEnabled = true,
            remappedButton = com.example.core.RemappedButtonConfig(
                enabled = true,
                keyCode = android.view.KeyEvent.KEYCODE_MEDIA_NEXT,
                keyLabel = "Headset Next",
                pressType = com.example.core.ButtonPressType.MULTI_PRESS,
                tapCount = 2
            )
        )

        // Default Volume Up 3x must NOT trigger when custom remap is active!
        for (t in listOf(1000L, 1200L, 1400L)) {
            val res = processor.evaluateKeyEvent(
                keyCode = android.view.KeyEvent.KEYCODE_VOLUME_UP,
                action = android.view.KeyEvent.ACTION_DOWN,
                repeatCount = 0,
                isLongPressFlag = false,
                nowMs = t,
                settings = customSettings
            )
            assertFalse(res.triggered)
        }

        // Custom remapped 2x Headset Next triggers and consumes media event
        processor.evaluateKeyEvent(android.view.KeyEvent.KEYCODE_MEDIA_NEXT, android.view.KeyEvent.ACTION_DOWN, 0, false, 3000L, customSettings)
        val firstUp = processor.evaluateKeyEvent(android.view.KeyEvent.KEYCODE_MEDIA_NEXT, android.view.KeyEvent.ACTION_UP, 0, false, 3050L, customSettings)
        assertFalse(firstUp.triggered)
        assertTrue(firstUp.shouldConsumeEvent)

        processor.evaluateKeyEvent(android.view.KeyEvent.KEYCODE_MEDIA_NEXT, android.view.KeyEvent.ACTION_DOWN, 0, false, 3250L, customSettings)
        val secondUp = processor.evaluateKeyEvent(android.view.KeyEvent.KEYCODE_MEDIA_NEXT, android.view.KeyEvent.ACTION_UP, 0, false, 3300L, customSettings)
        assertTrue(secondUp.triggered)
        assertTrue(secondUp.shouldConsumeEvent)
    }

    @Test
    fun gitHubUpdater_parsesRepoAndComparesVersions() {
        assertEquals(
            "octocat" to "asu-agent",
            GitHubAppUpdater.parseGitHubRepoInput("https://github.com/octocat/asu-agent")
        )
        assertEquals(
            "octocat" to "asu-agent",
            GitHubAppUpdater.parseGitHubRepoInput("octocat/asu-agent")
        )
        assertNull(GitHubAppUpdater.parseGitHubRepoInput("octocat"))
        assertEquals("octocat", GitHubAppUpdater.parseGitHubUsernameOnly("https://github.com/octocat"))

        assertTrue(GitHubAppUpdater.isRemoteVersionNewer("v1.2.0", "1.0"))
        assertTrue(GitHubAppUpdater.isRemoteVersionNewer("1.0.1", "1.0"))
        assertFalse(GitHubAppUpdater.isRemoteVersionNewer("v1.0.0", "1.0"))
        assertFalse(GitHubAppUpdater.isRemoteVersionNewer("v0.9.5", "1.0"))

        assertFalse(GitHubAppUpdater.hasSignatureConflict(setOf("AA:BB"), setOf("AA:BB")))
        assertTrue(GitHubAppUpdater.hasSignatureConflict(setOf("AA:BB"), setOf("CC:DD")))
        assertFalse(GitHubAppUpdater.hasSignatureConflict(emptySet(), setOf("CC:DD")))

        assertFalse(GitHubAppUpdater.isVersionDowngrade(1003001L, 1003002L))
        assertFalse(GitHubAppUpdater.isVersionDowngrade(1003001L, 1003001L))
        assertTrue(GitHubAppUpdater.isVersionDowngrade(1003001L, 1003000L))

        assertTrue(
            GitHubAppUpdater.isRemoteVersionNewer(
                remoteTag = "v1.3.1",
                localVersionName = "1.3.1",
                remoteVersionCode = 1004001L,
                localVersionCode = 1003001L
            )
        )
        assertFalse(
            GitHubAppUpdater.isRemoteVersionNewer(
                remoteTag = "v1.4.0",
                localVersionName = "1.4.0",
                remoteVersionCode = 1003001L,
                localVersionCode = 1004000L
            )
        )
        assertTrue(GitHubAppUpdater.compareVersionTags("v1.10.0", "v1.3.1") > 0)
        assertEquals(
            1004001L,
            GitHubAppUpdater.parseVersionCodeFromNotes("Automated release build.\nversionCode: 1004001")
        )
    }

    @Test
    fun orchestrator_detectsFinishVoiceCommandsAccurately() {
        assertTrue(AgentOrchestrator.isFinishCommand("Selesai"))
        assertTrue(AgentOrchestrator.isFinishCommand("sudah selesai bos"))
        assertTrue(AgentOrchestrator.isFinishCommand("Cukup, tidak ada lagi"))
        assertTrue(AgentOrchestrator.isFinishCommand("tidak ada lagi"))
        assertTrue(AgentOrchestrator.isFinishCommand("nggak ada lagi"))
        assertTrue(AgentOrchestrator.isFinishCommand("udah cukup"))
        assertTrue(AgentOrchestrator.isFinishCommand("Finish"))
        assertTrue(AgentOrchestrator.isFinishCommand("nothing else"))
        assertFalse(AgentOrchestrator.isFinishCommand("Putar lagu berikutnya di YouTube"))
        assertFalse(AgentOrchestrator.isFinishCommand("Buka WhatsApp dan balas pesan Budi"))
    }

    @Test
    fun voiceEngine_estimatesDynamicSpeechTimeoutForLongResults() {
        val shortTimeout = com.example.device.VoiceEngine.estimateSpeechTimeoutMs("Oke.", effectiveRate = 1.0f)
        val longText = "Ini adalah hasil pembacaan layar yang sangat panjang dan mendetail agar tidak terpotong di tengah kalimat saat dibacakan oleh mesin text to speech perangkat."
        val longTimeout = com.example.device.VoiceEngine.estimateSpeechTimeoutMs(longText, effectiveRate = 1.0f)
        val slowTimeout = com.example.device.VoiceEngine.estimateSpeechTimeoutMs(longText, effectiveRate = 0.7f)

        assertTrue(shortTimeout >= 4500L)
        assertTrue(longTimeout > shortTimeout)
        assertTrue(slowTimeout > longTimeout)
    }

    @Test
    fun orchestrator_buildsPostTaskSpeechScriptWithResultFirstAndMicTiming() {
        val scriptId = AgentOrchestrator.buildPostTaskSpeechScript(
            spokenSummary = "Lagu sudah diputar di YouTube",
            userName = "Bos",
            micTimeoutSeconds = 15,
            localeTag = "id-ID"
        )
        assertTrue(scriptId.startsWith("Lagu sudah diputar di YouTube."))
        assertTrue(scriptId.contains("Masih ada lagi yang bisa saya bantu"))
        assertTrue(scriptId.contains("15 detik"))
        assertTrue(scriptId.contains("selesai"))

        val scriptEn = AgentOrchestrator.buildPostTaskSpeechScript(
            spokenSummary = "Opened settings.",
            userName = "Boss",
            micTimeoutSeconds = 10,
            localeTag = "en-US"
        )
        assertTrue(scriptEn.startsWith("Opened settings."))
        assertTrue(scriptEn.contains("anything else I can help you with"))
        assertTrue(scriptEn.contains("10 seconds"))
    }

    @Test
    fun voicePresets_supportMultipleVoices() {
        assertEquals(6, VoicePreset.entries.size)
        assertEquals(6, VoicePreset.entries.map { it.displayName }.distinct().size)
        assertEquals(VoicePreset.CYBER_BOT, VoicePreset.fromString("cyber_bot"))
        assertEquals(VoicePreset.STANDARD, VoicePreset.fromString("unknown"))
    }

    @Test
    fun notificationActionHub_normalizesAndMatchesReplyAndArchiveSynonyms() {
        assertEquals(
            "reply",
            com.example.device.NotificationActionHub.normalizeNotificationActionType("Balas pesan")
        )
        assertEquals(
            "archive",
            com.example.device.NotificationActionHub.normalizeNotificationActionType("Arsipkan")
        )
        assertEquals(
            "mark_read",
            com.example.device.NotificationActionHub.normalizeNotificationActionType("Tandai sudah dibaca")
        )
        assertTrue(com.example.device.NotificationActionHub.matchesActionLabel("Reply", "reply"))
        assertTrue(com.example.device.NotificationActionHub.matchesActionLabel("Arsipkan", "archive"))
        assertTrue(com.example.device.NotificationActionHub.matchesActionLabel("Mark as read", "mark_read"))
    }

    @Test
    fun notificationTrigger_blocksVaultTools() {
        val promptNotif = ToolSchemas.describeForPrompt(
            trigger = TurnTrigger.NOTIFICATION_EVENT,
            allowExternalOnly = false
        )
        assertFalse(promptNotif.contains("fill_secret"))
        assertFalse(promptNotif.contains("save_vault_secret"))

        val promptHeartbeat = ToolSchemas.describeForPrompt(
            trigger = TurnTrigger.HEARTBEAT_TASK,
            allowExternalOnly = false
        )
        assertFalse(promptHeartbeat.contains("fill_secret"))
        assertFalse(promptHeartbeat.contains("save_vault_secret"))
    }

    @Test
    fun andee_supportsSixCharactersAndNineteenMoods() {
        assertEquals(6, OrbCharacter.entries.size)
        assertEquals(19, OrbMood.entries.size)
    }

    @Test
    fun normalizeEndpointUrl_handlesBaseLocalAndFullUrls() {
        assertEquals(
            "https://api.openai.com/v1/chat/completions",
            SettingsRepository.normalizeEndpointUrl("https://api.openai.com/v1/")
        )
        assertEquals(
            "https://openrouter.ai/api/v1/chat/completions",
            SettingsRepository.normalizeEndpointUrl("https://openrouter.ai/api/v1")
        )
        assertEquals(
            "http://localhost:11434/v1/chat/completions",
            SettingsRepository.normalizeEndpointUrl("localhost:11434")
        )
        assertEquals(
            "http://192.168.1.50:1234/v1/chat/completions",
            SettingsRepository.normalizeEndpointUrl("192.168.1.50:1234/v1")
        )
        assertEquals(
            "https://api.deepseek.com/chat/completions",
            SettingsRepository.normalizeEndpointUrl("https://api.deepseek.com/chat/completions")
        )
        assertEquals(
            "",
            SettingsRepository.normalizeEndpointUrl("   ")
        )
    }

    @Test
    fun deriveModelsUrl_and_suggestModelsForUrl_matchProviders() {
        assertEquals(
            "https://api.openai.com/v1/models",
            SettingsRepository.deriveModelsUrl("https://api.openai.com/v1/chat/completions")
        )
        assertEquals(
            "https://openrouter.ai/api/v1/models",
            SettingsRepository.deriveModelsUrl("https://openrouter.ai/api/v1")
        )
        assertEquals(
            "http://10.0.2.2:11434/v1/models",
            SettingsRepository.deriveModelsUrl("http://10.0.2.2:11434/v1/chat/completions")
        )
        assertTrue(
            SettingsRepository.suggestModelsForUrl("https://api.deepseek.com").contains("deepseek-chat")
        )
        assertTrue(
            SettingsRepository.suggestModelsForUrl("http://localhost:11434").contains("llama3.2")
        )
    }

    @Test
    fun repository_selectsRelevantMemoriesAndMergesNoteContent() {
        val now = 10_000L
        val notes = listOf(
            com.example.data.MemoryNoteEntity(
                id = 1,
                title = "Belanja Harian",
                content = "Suka kopi tubruk tanpa gula",
                category = "Preferensi",
                isPinned = false,
                createdAt = now - 5000,
                updatedAt = now - 5000,
                usageCount = 1
            ),
            com.example.data.MemoryNoteEntity(
                id = 2,
                title = "Identitas Utama",
                content = "Bekerja sebagai developer Android",
                category = "Fakta",
                isPinned = true,
                createdAt = now - 4000,
                updatedAt = now - 4000,
                usageCount = 2
            ),
            com.example.data.MemoryNoteEntity(
                id = 3,
                title = "Referensi Login: shopee",
                content = "Gunakan fill_secret dengan label Vault 'shopee_utama'",
                category = "Referensi",
                isPinned = false,
                createdAt = now - 9000,
                updatedAt = now - 9000,
                usageCount = 3
            )
        )

        val selection = com.example.data.AndeeRepository.selectRelevantMemories(
            allMemories = notes,
            userGoal = "Tolong buka shopee dan bantu login",
            limit = 2
        )
        assertEquals(2, selection.memories.size)
        // Pinned note + keyword-matched shopee note should both be prioritized over unrelated newer note
        assertTrue(selection.memories.any { it.id == 2L })
        assertTrue(selection.memories.any { it.id == 3L })
        assertEquals(listOf(3L), selection.keywordMatchedIds)

        val merged = com.example.data.AndeeRepository.mergeNoteContent(
            existing = "Suka musik lo-fi saat kerja",
            incoming = "Juga suka jazz malam hari"
        )
        assertEquals("Suka musik lo-fi saat kerja | Juga suka jazz malam hari", merged)
        assertEquals(
            "Suka musik lo-fi saat kerja",
            com.example.data.AndeeRepository.mergeNoteContent("Suka musik lo-fi saat kerja", "musik lo-fi")
        )
    }

    @Test
    fun agentBrain_autoLearningHeuristicsAndSecretLeakGuard() {
        assertFalse(com.example.core.AgentBrain.shouldAttemptAutoLearning("nyalakan senter", emptyList()))
        assertFalse(com.example.core.AgentBrain.shouldAttemptAutoLearning("oke", emptyList()))
        assertTrue(com.example.core.AgentBrain.shouldAttemptAutoLearning("Ingat ya aku lebih suka musik jazz", emptyList()))
        assertTrue(com.example.core.AgentBrain.shouldAttemptAutoLearning("Buka youtube", listOf("play_youtube: Berhasil")))

        assertTrue(com.example.core.AgentBrain.containsPotentialSecretLeak("password: rahasia123"))
        assertTrue(com.example.core.AgentBrain.containsPotentialSecretLeak("PIN = 123456"))
        assertFalse(com.example.core.AgentBrain.containsPotentialSecretLeak("Gunakan fill_secret label='gmail_utama'"))
    }

    @Test
    fun agentBrain_formatsConversationHistoryForNaturalContinuity() {
        val history = listOf(
            com.example.core.ChatBubbleItem(id = "welcome", isUser = false, text = "Sambutan awal"),
            com.example.core.ChatBubbleItem(id = "u1", isUser = true, text = "Halo, lagi capek banget nih"),
            com.example.core.ChatBubbleItem(id = "a1", isUser = false, text = "Semangat ya Bos, mau cerita atau aku puterin musik?")
        )
        val formatted = com.example.core.AgentBrain.formatConversationHistory(
            conversationHistory = history,
            agentName = "A.S.U",
            userName = "Bos"
        )
        assertFalse(formatted.contains("Sambutan awal"))
        assertTrue(formatted.contains("Bos: Halo, lagi capek banget nih"))
        assertTrue(formatted.contains("A.S.U: Semangat ya Bos, mau cerita atau aku puterin musik?"))
    }

    @Test
    fun screenScanAnalyzer_detectsBrowsersAndExtractsArticleUrls() {
        assertTrue(com.example.core.ScreenScanAnalyzer.isBrowserPackage("com.android.chrome"))
        assertTrue(com.example.core.ScreenScanAnalyzer.isBrowserPackage("com.sec.android.app.sbrowser"))
        assertTrue(com.example.core.ScreenScanAnalyzer.isBrowserPackage("org.mozilla.firefox"))
        assertFalse(com.example.core.ScreenScanAnalyzer.isBrowserPackage("com.whatsapp"))

        assertEquals(
            "https://kompas.com/tren/read/2026/11/artikel-ai",
            com.example.core.ScreenScanAnalyzer.normalizeCandidateUrl("kompas.com/tren/read/2026/11/artikel-ai")
        )
        assertNull(com.example.core.ScreenScanAnalyzer.normalizeCandidateUrl("Telusuri atau ketik alamat web"))
        assertNull(com.example.core.ScreenScanAnalyzer.normalizeCandidateUrl("chrome://settings"))
        assertNull(com.example.core.ScreenScanAnalyzer.normalizeCandidateUrl("cara membuat nasi goreng"))

        val chromeSnapshot = """
            Package aktif: com.android.chrome | Layar: 1080x2400 px
            - [EditText] text="id.wikipedia.org/wiki/Kecerdasan_buatan" id=url_bar pos=(450,120) [click,edit]
            - [WebView] text="Kecerdasan buatan adalah..." pos=(540,800)
        """.trimIndent()
        assertEquals(
            "https://id.wikipedia.org/wiki/Kecerdasan_buatan",
            com.example.core.ScreenScanAnalyzer.extractUrlFromScreenSnapshot(chromeSnapshot, isBrowser = true)
        )

        val inlineUrlSnapshot = """
            Package aktif: com.whatsapp | Layar: 1080x2400 px
            - [TextView] text="Baca berita ini: https://example.org/news/123" pos=(500,600)
        """.trimIndent()
        assertEquals(
            "https://example.org/news/123",
            com.example.core.ScreenScanAnalyzer.extractUrlFromScreenSnapshot(inlineUrlSnapshot, isBrowser = false)
        )
    }

    @Test
    fun webBrowserTool_extractsArticleContentAndStripsNoise() {
        val sampleHtml = """
            <html>
              <head><title>Perkembangan Teknologi AI 2026</title></head>
              <body>
                <nav>Menu Utama | Login | Daftar</nav>
                <article>
                  <h1>Perkembangan Teknologi AI 2026</h1>
                  <p>${"Teknologi kecerdasan buatan kini semakin membantu produktivitas harian pengguna ponsel di seluruh dunia dengan pemrosesan kontekstual yang cepat dan akurat. ".repeat(4)}</p>
                </article>
                <footer>Hak Cipta 2026</footer>
              </body>
            </html>
        """.trimIndent()

        val extracted = com.example.device.WebBrowserTool.extractArticleFromHtml(
            normalizedUrl = "https://example.com/ai-2026",
            html = sampleHtml
        )
        assertTrue(extracted.isSuccess)
        assertEquals("Perkembangan Teknologi AI 2026", extracted.title)
        assertTrue(extracted.bodyText.contains("Teknologi kecerdasan buatan kini semakin membantu"))
        assertFalse(extracted.bodyText.contains("Menu Utama"))
        assertFalse(extracted.bodyText.contains("Hak Cipta 2026"))
    }

    @Test
    fun settingsBackupCodec_roundTripsAllFieldsAndProtectsTokensByDefault() {
        val original = AndeeSettings(
            character = OrbCharacter.SOLAR_AMBER,
            autoSpeakReplies = false,
            voiceLocaleTag = "en-US",
            speechRate = 1.25f,
            speechPitch = 0.9f,
            voicePreset = VoicePreset.CYBER_BOT,
            customTtsVoiceName = "id-id-x-idc-local",
            brainMode = com.example.core.BrainMode.CUSTOM_OPENAI,
            geminiModelName = "gemini-4-argon",
            customEndpointUrl = "https://openrouter.ai/api/v1/chat/completions",
            customModelName = "openai/gpt-4o-mini",
            customApiKey = "sk-secret-key-999",
            heartbeatEnabled = true,
            stripPrivateToolsForCustomEndpoint = false,
            orbScale = 1.2f,
            autoSummarizeNotifications = false,
            autoSpeakNotificationSummaries = false,
            agentCallName = "Jarvis",
            userCallName = "Komandan",
            languageStyle = "Tegas & Ringkas",
            behaviorPersonality = "Cepat dan akurat.",
            volumeShortcutEnabled = false,
            screenControlOverlayEnabled = false,
            preferBluetoothMic = false,
            continuousFollowUpConfirmEnabled = false,
            followUpMicTimeoutSeconds = 20,
            githubRepoOrUser = "octocat/asu-agent",
            githubAccessToken = "ghp_super_secret_token",
            headsetModeEnabled = true,
            headsetActiveSensingEnabled = false,
            autoLearnToNotebook = false,
            sleepModeEnabled = true,
            silentModeEnabled = true,
            followSystemSilentProfile = false,
            executionSafetyMode = ExecutionSafetyMode.AUTONOMOUS,
            visionPerceptionEnabled = false,
            autoLearnSkills = false,
            floatingOrbMenuLayout = FloatingOrbMenuLayout.VERTICAL,
            autoShowOrbWhenAppHidden = false,
            remappedButton = com.example.core.RemappedButtonConfig(
                enabled = true,
                keyCode = 85,
                keyLabel = "Play/Pause",
                pressType = com.example.core.ButtonPressType.MULTI_PRESS,
                tapCount = 3,
                longPressThresholdMs = 700L
            )
        )

        // Default export strips sensitive tokens
        val safeJson = com.example.data.SettingsBackupCodec.encodeToJson(
            settings = original,
            includeSensitiveTokens = false,
            appVersion = "1.6.2",
            exportedAtMs = 123456789L
        )
        assertFalse(safeJson.contains("sk-secret-key-999"))
        assertFalse(safeJson.contains("ghp_super_secret_token"))

        val safeDecoded = com.example.data.SettingsBackupCodec.decodeFromJson(safeJson).getOrThrow()
        assertFalse(safeDecoded.includesSensitiveTokens)
        assertEquals("", safeDecoded.settings.customApiKey)
        assertEquals("", safeDecoded.settings.githubAccessToken)
        assertEquals(original.character, safeDecoded.settings.character)
        assertEquals(original.brainMode, safeDecoded.settings.brainMode)
        assertEquals(original.agentCallName, safeDecoded.settings.agentCallName)
        assertEquals(original.followUpMicTimeoutSeconds, safeDecoded.settings.followUpMicTimeoutSeconds)
        assertEquals(original.sleepModeEnabled, safeDecoded.settings.sleepModeEnabled)
        assertEquals(original.silentModeEnabled, safeDecoded.settings.silentModeEnabled)
        assertEquals(original.followSystemSilentProfile, safeDecoded.settings.followSystemSilentProfile)
        assertEquals(original.executionSafetyMode, safeDecoded.settings.executionSafetyMode)
        assertEquals(original.visionPerceptionEnabled, safeDecoded.settings.visionPerceptionEnabled)
        assertEquals(original.autoLearnSkills, safeDecoded.settings.autoLearnSkills)
        assertEquals(original.floatingOrbMenuLayout, safeDecoded.settings.floatingOrbMenuLayout)
        assertEquals(original.autoShowOrbWhenAppHidden, safeDecoded.settings.autoShowOrbWhenAppHidden)
        assertEquals(original.remappedButton, safeDecoded.settings.remappedButton)
        assertEquals("1.6.2", safeDecoded.appVersion)

        // Opt-in export preserves tokens
        val fullJson = com.example.data.SettingsBackupCodec.encodeToJson(
            settings = original,
            includeSensitiveTokens = true,
            appVersion = "1.6.2"
        )
        val fullDecoded = com.example.data.SettingsBackupCodec.decodeFromJson(fullJson).getOrThrow()
        assertTrue(fullDecoded.includesSensitiveTokens)
        assertEquals(original, fullDecoded.settings)

        // Legacy backup containing deprecated MCP/WakeWord/VScreen fields must still decode cleanly
        val legacyJson = """
            {
              "format": "asu_settings_backup",
              "schemaVersion": 1,
              "settings": {
                "agentCallName": "Andee",
                "headsetVoiceWakeEnabled": true,
                "wakeWordEnabled": true,
                "wakeWordPhrase": "Hai A.S.U",
                "mcpServerEnabled": true,
                "mcpServerPort": 8765,
                "remoteMcpServersJson": "[]"
              }
            }
        """.trimIndent()
        val legacyDecoded = com.example.data.SettingsBackupCodec.decodeFromJson(legacyJson).getOrThrow()
        assertEquals("Andee", legacyDecoded.settings.agentCallName)
    }

    @Test
    fun settingsBackupCodec_rejectsInvalidJsonAndFallsBackOnUnknownEnums() {
        assertTrue(com.example.data.SettingsBackupCodec.decodeFromJson("").isFailure)
        assertTrue(com.example.data.SettingsBackupCodec.decodeFromJson("{not-json").isFailure)
        assertTrue(
            com.example.data.SettingsBackupCodec.decodeFromJson(
                """{"format":"other_app","settings":{"agentCallName":"Test"}}"""
            ).isFailure
        )

        val partialJson = """
            {
              "format": "asu_settings_backup",
              "schemaVersion": 1,
              "settings": {
                "character": "NON_EXISTENT_CHARACTER",
                "brainMode": "FUTURE_MODE",
                "agentCallName": "Nova",
                "speechRate": 9.9,
                "followUpMicTimeoutSeconds": 999
              }
            }
        """.trimIndent()
        val decoded = com.example.data.SettingsBackupCodec.decodeFromJson(partialJson).getOrThrow()
        assertEquals(OrbCharacter.CLASSIC_CYAN, decoded.settings.character)
        assertEquals(com.example.core.BrainMode.GEMINI_CLOUD, decoded.settings.brainMode)
        assertEquals("Nova", decoded.settings.agentCallName)
        assertEquals(1.8f, decoded.settings.speechRate, 0.001f)
        assertEquals(45, decoded.settings.followUpMicTimeoutSeconds)
    }

    @Test
    fun sleepAndSilentModes_followSystemSilentProfileAndMuteSpeech() {
        val base = AndeeSettings(
            autoSpeakReplies = true,
            autoSpeakNotificationSummaries = true,
            sleepModeEnabled = false,
            silentModeEnabled = false,
            followSystemSilentProfile = true
        )

        // Normal ringer profile -> speech allowed
        val normalState = SettingsRepository.evaluateEffectiveSilentState(base, com.example.core.SystemRingerProfile.NORMAL)
        assertFalse(normalState.isEffectiveSilent)
        assertFalse(normalState.isSilentBySystemProfile)
        assertTrue(SettingsRepository.shouldSpeakReplies(base, com.example.core.SystemRingerProfile.NORMAL))
        assertTrue(SettingsRepository.shouldSpeakNotificationSummary(base, com.example.core.SystemRingerProfile.NORMAL))

        // Phone Silent / Vibrate profile -> automatically muted when followSystemSilentProfile = true
        val silentPhone = SettingsRepository.evaluateEffectiveSilentState(base, com.example.core.SystemRingerProfile.SILENT)
        assertTrue(silentPhone.isEffectiveSilent)
        assertTrue(silentPhone.isSilentBySystemProfile)
        assertFalse(SettingsRepository.shouldSpeakReplies(base, com.example.core.SystemRingerProfile.SILENT))
        assertFalse(SettingsRepository.shouldSpeakNotificationSummary(base, com.example.core.SystemRingerProfile.VIBRATE))

        // When followSystemSilentProfile = false, phone silent profile does not mute manually enabled speech
        val ignorePhoneProfile = base.copy(followSystemSilentProfile = false)
        assertFalse(SettingsRepository.evaluateEffectiveSilentState(ignorePhoneProfile, com.example.core.SystemRingerProfile.SILENT).isEffectiveSilent)
        assertTrue(SettingsRepository.shouldSpeakReplies(ignorePhoneProfile, com.example.core.SystemRingerProfile.SILENT))

        // Manual silentModeEnabled mutes speech regardless of phone profile
        val manualSilent = base.copy(silentModeEnabled = true, followSystemSilentProfile = false)
        assertTrue(SettingsRepository.evaluateEffectiveSilentState(manualSilent, com.example.core.SystemRingerProfile.NORMAL).isEffectiveSilent)
        assertFalse(SettingsRepository.shouldSpeakReplies(manualSilent, com.example.core.SystemRingerProfile.NORMAL))

        // Sleep mode always suppresses speech
        val sleeping = base.copy(sleepModeEnabled = true)
        assertFalse(SettingsRepository.shouldSpeakReplies(sleeping, com.example.core.SystemRingerProfile.NORMAL))
        assertFalse(SettingsRepository.shouldSpeakNotificationSummary(sleeping, com.example.core.SystemRingerProfile.NORMAL))
    }

    @Test
    fun sensitiveActionGuard_enforcesAskModeRules() {
        val payCall = AgentToolCall("tap_node", mapOf("query" to "Bayar Sekarang"))
        val deleteCall = AgentToolCall("tap_node", mapOf("query" to "Hapus Akun"))
        val safeCall = AgentToolCall("tap_node", mapOf("query" to "Cari Lagu"))

        // Ask Mode intercepts financial and destructive clicks
        val payAsk = SensitiveActionGuard.inspectToolCall(payCall, "", ExecutionSafetyMode.ASK_MODE, TurnTrigger.USER_TEXT)
        assertTrue(payAsk.requiresConfirmation)
        assertTrue(payAsk.blocksRemoteApproval)
        assertEquals("FINANCIAL", payAsk.category)

        val delAsk = SensitiveActionGuard.inspectToolCall(deleteCall, "", ExecutionSafetyMode.ASK_MODE, TurnTrigger.USER_TEXT)
        assertTrue(delAsk.requiresConfirmation)
        assertEquals("DESTRUCTIVE", delAsk.category)

        assertFalse(SensitiveActionGuard.inspectToolCall(safeCall, "", ExecutionSafetyMode.ASK_MODE, TurnTrigger.USER_TEXT).requiresConfirmation)

        // Autonomous mode skips confirmation locally
        assertFalse(SensitiveActionGuard.inspectToolCall(payCall, "", ExecutionSafetyMode.AUTONOMOUS, TurnTrigger.USER_TEXT).requiresConfirmation)
    }

    @Test
    fun screenPerceptionHelper_triggersVisionFallbackForSparseOrFailedSteps() {
        val richScreen = (1..8).joinToString("\n") { "- [Button] text=\"Tombol $it\" pos=(100,$it)" }
        val sparseWebView = "Package aktif: com.android.chrome\n- [WebView] desc=\"page\" pos=(540,900)"

        assertFalse(ScreenPerceptionHelper.shouldUseVisionFallback(richScreen, step = 1, lastStepFailed = false, visionEnabled = true))
        assertTrue(ScreenPerceptionHelper.shouldUseVisionFallback(richScreen, step = 2, lastStepFailed = true, visionEnabled = true))
        assertTrue(ScreenPerceptionHelper.shouldUseVisionFallback(sparseWebView, step = 1, lastStepFailed = false, visionEnabled = true))
        assertFalse(ScreenPerceptionHelper.shouldUseVisionFallback(sparseWebView, step = 1, lastStepFailed = true, visionEnabled = false))
    }

    @Test
    fun skillsEngine_selectsRelevantSkillsAndSynthesizesSafeCandidate() {
        val skills = listOf(
            AgentSkillEntity(
                id = 1,
                name = "Putar Musik Pagi",
                triggerPhrase = "putar musik jazz pagi",
                targetPackage = "com.google.android.youtube",
                stepsSummary = "1. play_youtube(jazz pagi)",
                isEnabled = true,
                successCount = 4
            ),
            AgentSkillEntity(
                id = 2,
                name = "Skill Nonaktif",
                triggerPhrase = "transfer bank",
                targetPackage = "com.bank",
                stepsSummary = "1. open_app(bank)",
                isEnabled = false,
                successCount = 10
            ),
            AgentSkillEntity(
                id = 3,
                name = "Buka Pengaturan Wifi",
                triggerPhrase = "pengaturan wifi cepat",
                targetPackage = "com.android.settings",
                stepsSummary = "1. system_control(wifi)",
                isEnabled = true,
                successCount = 1
            )
        )

        val matched = AndeeRepository.selectRelevantSkills(skills, "tolong putar musik jazz", limit = 4)
        assertEquals(2, matched.size)
        assertEquals(1L, matched.first().id)
        assertFalse(matched.any { it.id == 2L })

        val calls = listOf(
            AgentToolCall("open_app", mapOf("app_name" to "YouTube")),
            AgentToolCall("fill_secret", mapOf("label" to "yt_pin")),
            AgentToolCall("tap_node", mapOf("query" to "Cari"))
        )
        val candidate = AgentBrain.buildDeterministicSkillCandidate("Buka YouTube dan cari lagu", calls, "com.google.android.youtube")
        assertFalse(candidate.toolSequenceJson.contains("fill_secret"))
        assertTrue(candidate.stepsSummary.contains("open_app"))
        assertTrue(candidate.stepsSummary.contains("tap_node"))
    }

    @Test
    fun skillLearningRecorder_recordsCoalescesRedactsAndBuildsSkill() {
        val recorder = SkillLearningRecorder()
        recorder.startRecording(
            initialPackage = "com.example.shop",
            initialAppLabel = "Toko",
            screenContextHint = "Beranda Toko"
        )
        assertTrue(recorder.state.value.isRecording)
        assertEquals(1, recorder.state.value.steps.size)

        // Rapid double-tap at same button should debounce
        recorder.recordTap("com.example.shop", "Cari Barang", "btn_search", 400, 220, nowMs = 1000L)
        recorder.recordTap("com.example.shop", "Cari Barang", "btn_search", 404, 224, nowMs = 1150L)
        assertEquals(2, recorder.state.value.steps.size)

        // Typing keystroke updates in same field within 2.5s should coalesce to final text
        recorder.recordTextInput("com.example.shop", "Cari Barang", "et_search", "kop", false, nowMs = 2000L)
        recorder.recordTextInput("com.example.shop", "Cari Barang", "et_search", "kopi arabika", false, nowMs = 2700L)
        assertEquals(3, recorder.state.value.steps.size)
        assertEquals("kopi arabika", recorder.state.value.steps.last().textEntered)

        // Password/sensitive field MUST be redacted and converted to ask_user_confirmation instead of raw secret
        recorder.recordTextInput("com.example.shop", "Kata Sandi", "et_pin", "rahasia999", isSensitiveField = true, nowMs = 4000L)
        val secretStep = recorder.state.value.steps.last()
        assertTrue(secretStep.isSensitive)
        assertEquals("", secretStep.textEntered)

        // Continuous scroll bursts in same direction within 1.2s should coalesce
        recorder.recordScroll("com.example.shop", "down", nowMs = 5000L)
        recorder.recordScroll("com.example.shop", "down", nowMs = 5600L)
        assertEquals(5, recorder.state.value.steps.size)

        val steps = recorder.stopAndTakeSteps()
        assertFalse(recorder.state.value.isRecording)
        val toolCalls = SkillLearningRecorder.toAgentToolCalls(steps)
        assertFalse(toolCalls.any { it.arguments["text"] == "rahasia999" })
        assertTrue(toolCalls.any { it.toolName == "ask_user_confirmation" })
        assertTrue(toolCalls.any { it.toolName == "scroll" && it.arguments["direction"] == "down" })

        val candidate = SkillLearningRecorder.buildFallbackSkillCandidate(steps)
        assertTrue(candidate.name.contains("Toko"))
        assertFalse(candidate.toolSequenceJson.contains("rahasia999"))
        assertFalse(candidate.stepsSummary.contains("rahasia999"))
    }

    @Test
    fun floatingOrbService_computesBoundedRadialAndVerticalMenus() {
        val screenW = 1080
        val screenH = 2400

        // Centered orb in RADIAL mode spreads 8 items all within screen bounds
        val centerRadial = FloatingOrbService.computeOrbMenuPlacement(
            itemCount = 8,
            layout = FloatingOrbMenuLayout.RADIAL,
            orbCenterX = 540f,
            orbCenterY = 1200f,
            screenWidth = screenW,
            screenHeight = screenH,
            orbDiameterPx = 200f,
            itemSizePx = 140f,
            radialRadiusPx = 280f,
            verticalGapPx = 12f,
            edgePaddingPx = 24f
        )
        assertEquals(8, centerRadial.offsets.size)
        centerRadial.offsets.forEach { off ->
            val absX = 540f + off.xPx
            val absY = 1200f + off.yPx
            assertTrue("X out of bounds: $absX", absX in 24f..(screenW - 24f))
            assertTrue("Y out of bounds: $absY", absY in 24f..(screenH - 24f))
        }

        // Left-edge docked orb fans inward cleanly (>= 0)
        val leftRadial = FloatingOrbService.computeOrbMenuPlacement(
            itemCount = 8,
            layout = FloatingOrbMenuLayout.RADIAL,
            orbCenterX = 110f,
            orbCenterY = 1100f,
            screenWidth = screenW,
            screenHeight = screenH,
            orbDiameterPx = 200f,
            itemSizePx = 140f,
            radialRadiusPx = 280f,
            verticalGapPx = 12f,
            edgePaddingPx = 24f
        )
        assertEquals(8, leftRadial.offsets.size)
        assertTrue(leftRadial.offsets.all { 110f + it.xPx >= 24f })
        assertTrue(leftRadial.offsets.any { it.xPx > 120f })

        // Vertical layout places items above when orb is in lower half, below when in upper half
        val bottomVertical = FloatingOrbService.computeOrbMenuPlacement(
            itemCount = 6,
            layout = FloatingOrbMenuLayout.VERTICAL,
            orbCenterX = 540f,
            orbCenterY = 1900f,
            screenWidth = screenW,
            screenHeight = screenH,
            orbDiameterPx = 200f,
            itemSizePx = 120f,
            radialRadiusPx = 280f,
            verticalGapPx = 12f,
            edgePaddingPx = 24f
        )
        assertTrue(bottomVertical.placedAbove)
        assertTrue(bottomVertical.offsets.all { it.yPx < 0f })

        val topVertical = FloatingOrbService.computeOrbMenuPlacement(
            itemCount = 6,
            layout = FloatingOrbMenuLayout.VERTICAL,
            orbCenterX = 540f,
            orbCenterY = 400f,
            screenWidth = screenW,
            screenHeight = screenH,
            orbDiameterPx = 200f,
            itemSizePx = 120f,
            radialRadiusPx = 280f,
            verticalGapPx = 12f,
            edgePaddingPx = 24f
        )
        assertFalse(topVertical.placedAbove)
        assertTrue(topVertical.offsets.all { it.yPx > 0f })
    }

    @Test
    fun settingsRepository_normalizesDeprecatedGeminiModels() {
        assertEquals("gemini-3.8-flash", SettingsRepository.normalizeGeminiModelName(""))
        assertEquals("gemini-3.8-flash", SettingsRepository.normalizeGeminiModelName("gemini-1.5-flash"))
        assertEquals("gemini-3.8-flash", SettingsRepository.normalizeGeminiModelName("gemini-2.0-flash-exp"))
        assertEquals("gemini-3.8-flash", SettingsRepository.normalizeGeminiModelName("models/gemini-2.5-pro"))
        assertEquals("gemini-3.8-flash", SettingsRepository.normalizeGeminiModelName("gemini-pro"))
        assertEquals("gemini-3.5-flash-lite", SettingsRepository.normalizeGeminiModelName("models/gemini-3.5-flash-lite"))
        assertEquals("gemini-4-argon", SettingsRepository.normalizeGeminiModelName("gemini-4-argon"))
    }

    @Test
    fun screenAdDetector_detectsSponsoredSkipAndCountdown() {
        assertTrue(ScreenAdDetector.containsSponsoredIndicator("Bersponsor • Beli Sekarang", ""))
        assertTrue(ScreenAdDetector.containsSponsoredIndicator("Promo Aplikasi", "ad_badge"))
        assertFalse(ScreenAdDetector.containsSponsoredIndicator("Tutorial Kotlin Jetpack Compose", "video_title"))

        val skipSnapshot = """
            Package aktif: com.google.android.youtube | Layar: 1080x2400 px
            - [TextView] text="Iklan · 0:12" id=ad_badge pos=(140,620)
            - [Button] text="Lewati Iklan" id=skip_ad_button pos=(920,580) [click]
            - [ViewGroup] text="Video Tutorial Resmi Kotlin" id=video_card pos=(540,1200) [click]
        """.trimIndent()
        val skipReport = ScreenAdDetector.analyzeSnapshot(skipSnapshot)
        assertTrue(skipReport.hasAnyAdSignals)
        assertTrue(skipReport.hasFullScreenOrBlockingAd)
        assertFalse(skipReport.isCountdownLocked)
        assertTrue(skipReport.skipOrCloseCandidates.isNotEmpty())
        assertEquals(920f, skipReport.skipOrCloseCandidates.first().x)
        assertEquals(580f, skipReport.skipOrCloseCandidates.first().y)

        val lockedSnapshot = """
            Package aktif: com.example.game | Layar: 1080x2400 px
            - [FrameLayout] id=applovin_ad_container pos=(540,1200)
            - [TextView] text="Reward in 8s" pos=(940,120)
        """.trimIndent()
        val lockedReport = ScreenAdDetector.analyzeSnapshot(lockedSnapshot)
        assertTrue(lockedReport.hasFullScreenOrBlockingAd)
        assertTrue(lockedReport.isCountdownLocked)
        assertTrue(lockedReport.adNetworkHints.contains("applovin"))
        assertTrue(lockedReport.skipOrCloseCandidates.isEmpty())
    }

    @Test
    fun screenAwarenessTracker_blocksRedundantCallsAndStopsWhenSingleGoalDone() {
        val snapA = """
            Package aktif: com.google.android.youtube | Layar: 1080x2400 px
            - [TextView] text="12:34" pos=(90,40)
            - [Button] text="Putar" pos=(540,800) [click]
        """.trimIndent()
        val snapASameLayoutNewClock = """
            Package aktif: com.google.android.youtube | Layar: 1080x2400 px
            - [TextView] text="12:35" pos=(90,40)
            - [Button] text="Putar" pos=(540,800) [click]
        """.trimIndent()
        val fp1 = ScreenAwarenessTracker.computeScreenFingerprint(snapA)
        val fp2 = ScreenAwarenessTracker.computeScreenFingerprint(snapASameLayoutNewClock)
        assertEquals(fp1, fp2)

        val playCall = AgentToolCall("play_youtube", mapOf("query" to "lofi beats"))
        val records = listOf(
            ExecutedStepRecord(
                step = 1,
                toolName = "play_youtube",
                signature = ScreenAwarenessTracker.normalizeCallSignature(playCall),
                screenFingerprint = fp1,
                succeeded = true
            )
        )
        val duplicateDecision = ScreenAwarenessTracker.shouldBlockRedundantCall(playCall, fp1, records)
        assertTrue(duplicateDecision.shouldBlock)

        val cleanReport = ScreenAdDetector.analyzeSnapshot(snapA)
        val completed = ScreenAwarenessTracker.detectCompletedGoalReply(
            userGoal = "Putar lagu lofi beats di YouTube",
            executedSuccessCalls = listOf(playCall),
            lastSuccessfulOutput = "Memutar 'lofi beats' langsung di YouTube.",
            currentPackage = "com.google.android.youtube",
            adReport = cleanReport
        )
        assertEquals("Memutar 'lofi beats' langsung di YouTube.", completed)

        // Multi-step goal should NOT short-circuit early after only opening the app
        val multiStepCompleted = ScreenAwarenessTracker.detectCompletedGoalReply(
            userGoal = "Buka YouTube lalu cari tutorial Android",
            executedSuccessCalls = listOf(AgentToolCall("open_app", mapOf("app_name" to "YouTube"))),
            lastSuccessfulOutput = "Berhasil membuka YouTube.",
            currentPackage = "com.google.android.youtube",
            adReport = cleanReport
        )
        assertNull(multiStepCompleted)
    }

    @Test
    fun skillLearningRecorder_filtersTypingAutoScrollsJitterAndBounceBack() {
        val recorder = SkillLearningRecorder()
        recorder.startRecording(
            initialPackage = "com.example.chat",
            initialAppLabel = "Obrolan",
            screenContextHint = "Ruang Chat"
        )

        // Tap editable input field, then system keyboard opens & triggers container auto-scroll
        recorder.recordTap(
            packageName = "com.example.chat",
            label = "Tulis pesan",
            viewId = "et_message",
            x = 420,
            y = 1950,
            isEditableTarget = true,
            nowMs = 1000L
        )
        // Zero-delta & micro-jitter & IME auto-scroll right after editable tap should all be ignored
        recorder.recordScroll("com.example.chat", "down", deltaPx = 0, itemDelta = 0, minScrollDeltaPx = 96, isImeVisible = true, nowMs = 1150L)
        recorder.recordScroll("com.example.chat", "down", deltaPx = 28, itemDelta = 0, minScrollDeltaPx = 96, isImeVisible = true, nowMs = 1250L)
        recorder.recordScroll("com.example.chat", "down", deltaPx = 240, itemDelta = 0, minScrollDeltaPx = 96, isImeVisible = true, nowMs = 1400L)
        assertEquals(2, recorder.state.value.steps.size) // only open_app + tap_node so far

        // Typing into the same editable field should absorb the redundant pre-typing focus tap into one type_text step
        recorder.recordTextInput("com.example.chat", "Tulis pesan", "et_message", "Halo", false, nowMs = 1700L)
        assertEquals(2, recorder.state.value.steps.size)
        assertEquals("type_text", recorder.state.value.steps.last().actionType)

        // Editable TextView internal wrapping scroll & small container adjustment while typing with IME visible must be dropped
        recorder.recordScroll("com.example.chat", "down", deltaPx = 260, minScrollDeltaPx = 96, isEditableSource = true, isImeVisible = true, nowMs = 1900L)
        recorder.recordScroll("com.example.chat", "down", deltaPx = 180, minScrollDeltaPx = 96, isEditableSource = false, isImeVisible = true, nowMs = 2100L)
        assertEquals(2, recorder.state.value.steps.size)

        // Genuine deliberate swipe later should be recorded, and bounce-back within 300ms should be ignored
        recorder.recordScroll("com.example.chat", "down", deltaPx = 420, minScrollDeltaPx = 96, isImeVisible = false, nowMs = 5000L)
        assertEquals(3, recorder.state.value.steps.size)
        assertEquals("scroll", recorder.state.value.steps.last().actionType)
        assertEquals("down", recorder.state.value.steps.last().direction)

        // Small opposite bounce-back within 450ms should be suppressed
        recorder.recordScroll("com.example.chat", "up", deltaPx = 120, minScrollDeltaPx = 96, isImeVisible = false, nowMs = 5280L)
        assertEquals(3, recorder.state.value.steps.size)
        assertEquals("down", recorder.state.value.steps.last().direction)

        // Continuous fling burst in same direction within 1.8s should coalesce
        recorder.recordScroll("com.example.chat", "down", deltaPx = 260, minScrollDeltaPx = 96, isImeVisible = false, nowMs = 6400L)
        assertEquals(3, recorder.state.value.steps.size)
    }

    @Test
    fun voiceEngine_sanitizesSplitsAndScalesTimeoutForLongSpeech() {
        val raw = """
            ### Ringkasan Berita Hari Ini
            **Judul Penting** dapat dibaca di https://contoh.example.com/berita-terbaru untuk detail.
            - Poin pertama `kode_internal` sangat jelas.
            ```kotlin
            val ignored = 123
            ```
            - Poin kedua juga penting.
        """.trimIndent()
        val sanitized = VoiceEngine.sanitizeForSpeech(raw)
        assertFalse(sanitized.contains("###"))
        assertFalse(sanitized.contains("**"))
        assertFalse(sanitized.contains("https://"))
        assertFalse(sanitized.contains("val ignored"))
        assertTrue(sanitized.contains("tautan web"))
        assertTrue(sanitized.contains("Judul Penting"))
        assertTrue(sanitized.contains("kode_internal"))

        val sentence = "Ini adalah kalimat pengujian suara ASU agar pembacaan artikel panjang tetap lancar tanpa terpotong. "
        val longText = sentence.repeat(75) // > 7000 chars
        val chunks = VoiceEngine.splitTextForTts(longText, maxChunkChars = 2800)
        assertTrue(chunks.size >= 3)
        assertTrue(chunks.all { it.isNotBlank() && it.length <= 2800 })
        assertTrue(chunks.first().endsWith("."))

        val shortTimeout = VoiceEngine.estimateSpeechTimeoutMs("Halo bos", effectiveRate = 1.0f)
        val longTimeout = VoiceEngine.estimateSpeechTimeoutMs(longText, effectiveRate = 1.0f)
        assertTrue(shortTimeout >= 4500L)
        assertTrue(longTimeout > shortTimeout)
        assertTrue(longTimeout <= 180_000L)
    }

    @Test
    fun activeReferences_contextMatchingFuzzyVaultAndBrainPromptFormatting() {
        val now = 20_000L
        val notes = listOf(
            com.example.data.MemoryNoteEntity(
                id = 10,
                title = "Catatan Umum",
                content = "Pengguna suka warna biru",
                category = "Preferensi",
                isPinned = false,
                createdAt = now,
                updatedAt = now,
                usageCount = 1
            ),
            com.example.data.MemoryNoteEntity(
                id = 11,
                title = "Referensi Login: pln123",
                content = "Gunakan fill_secret label 'pln_mobile' untuk cek token listrik",
                category = "Referensi",
                isPinned = false,
                createdAt = now - 5000,
                updatedAt = now - 5000,
                usageCount = 2
            )
        )
        // Even with a generic userGoal, activePackage surfaces the matching app memory
        val memSel = AndeeRepository.selectRelevantMemories(
            allMemories = notes,
            userGoal = "lanjutkan login",
            limit = 1,
            activePackage = "com.icon.pln123"
        )
        assertEquals(1, memSel.memories.size)
        assertEquals(11L, memSel.memories.first().id)
        assertTrue(memSel.keywordMatchedIds.contains(11L))

        val skills = listOf(
            AgentSkillEntity(
                id = 20,
                name = "Kirim Laporan Harian",
                triggerPhrase = "kirim laporan harian",
                targetPackage = "com.slack",
                stepsSummary = "1. Buka channel -> 2. Kirim",
                isEnabled = true,
                successCount = 5
            ),
            AgentSkillEntity(
                id = 21,
                name = "Cek Tagihan Listrik",
                triggerPhrase = "cek token bulanan",
                targetPackage = "com.icon.pln123",
                stepsSummary = "1. Pilih Kelistrikan -> 2. Bacakan tagihan",
                toolSequenceJson = """[{"toolName":"tap_node","arguments":{"query":"Kelistrikan"}}]""",
                isEnabled = true,
                successCount = 1
            )
        )
        // Active package boosts Skill 21 above higher-count Skill 20 when user asks generically
        val matchedSkills = AndeeRepository.selectRelevantSkills(
            skills = skills,
            userGoal = "lanjutkan cek",
            limit = 2,
            activePackage = "com.icon.pln123"
        )
        assertEquals(21L, matchedSkills.first().id)

        val formattedSkill = AgentBrain.formatSkillPromptEntry(skills[1])
        assertTrue(formattedSkill.contains("target_app=com.icon.pln123"))
        assertTrue(formattedSkill.contains("urutan_tool:"))
        assertTrue(formattedSkill.contains("Kelistrikan"))

        val secrets = listOf(
            com.example.data.VaultSecretEntity(
                id = 1,
                label = "gmail_kantor",
                accountHint = "budi@kantor.co.id",
                cipherBase64 = "enc1",
                ivBase64 = "iv1",
                usageCount = 3
            ),
            com.example.data.VaultSecretEntity(
                id = 2,
                label = "pln_mobile",
                accountHint = "08123456789",
                cipherBase64 = "enc2",
                ivBase64 = "iv2",
                usageCount = 1
            )
        )
        assertEquals(
            "gmail_kantor",
            AndeeRepository.findBestVaultMatch(secrets, "Gmail Kantor")?.label
        )
        assertEquals(
            "gmail_kantor",
            AndeeRepository.findBestVaultMatch(secrets, "budi@kantor.co.id")?.label
        )
        assertEquals(
            "pln_mobile",
            AndeeRepository.findBestVaultMatch(secrets, "pln", activePackage = "com.icon.pln123")?.label
        )

        assertTrue(AgentBrain.detectPasswordOrLoginContext("Package: app\n- [1] [EditText] hint=\"Kata Sandi\" [password]"))
        assertFalse(AgentBrain.detectPasswordOrLoginContext("Package: app\n- [1] [TextView] text=\"Beranda\""))
    }

    @Test
    fun personaDirective_reflectsCharacterStyleTraitAndGeminiLiveGuidance() {
        val gaulSettings = AndeeSettings(
            agentCallName = "Nadia",
            userCallName = "Bro",
            languageStyle = "Gaul & Humor",
            behaviorPersonality = "Tsundere manis tapi sigap",
            character = OrbCharacter.ROSE_AURA
        )
        val gaulDirective = AgentBrain.buildPersonaToneDirective(gaulSettings)
        assertTrue(gaulDirective.contains("Nadia"))
        assertTrue(gaulDirective.contains("Bro"))
        assertTrue(gaulDirective.contains(OrbCharacter.ROSE_AURA.displayName))
        assertTrue(gaulDirective.contains("Gemini Live"))
        assertTrue(gaulDirective.contains("kasual sehari-hari"))
        assertTrue(gaulDirective.contains("gengsi/menggerutu ringan"))

        val formalSettings = AndeeSettings(
            agentCallName = "Jarvis",
            userCallName = "Pak",
            languageStyle = "Sopan & Formal",
            behaviorPersonality = "Tenang, teliti, dan profesional",
            character = OrbCharacter.OBSIDIAN_VIOLET
        )
        val formalDirective = AgentBrain.buildPersonaToneDirective(formalSettings)
        assertTrue(formalDirective.contains("Jarvis"))
        assertTrue(formalDirective.contains("Pak"))
        assertTrue(formalDirective.contains("halus, sopan, dan menghormati pengguna"))
        assertTrue(formalDirective.contains("Tenang, teliti, dan profesional"))

        val tegasSettings = AndeeSettings(
            languageStyle = "Tegas & Ringkas",
            character = OrbCharacter.FROST_CORE
        )
        val tegasDirective = AgentBrain.buildPersonaToneDirective(tegasSettings)
        assertTrue(tegasDirective.contains("kalimat singkat, lugas, padat"))
    }

    @Test
    fun humanizeToolOutcomeFallback_stripsTechnicalPackageAndAdaptsToStyle() {
        val santai = AndeeSettings(userCallName = "Raka", languageStyle = "Santai & Ramah")
        val openAppSantai = AgentBrain.humanizeToolOutcomeFallback(
            "Membuka aplikasi 'WhatsApp' (com.whatsapp).",
            santai
        )
        assertFalse(openAppSantai.contains("com.whatsapp"))
        assertTrue(openAppSantai.contains("WhatsApp"))
        assertTrue(openAppSantai.contains("Raka"))

        val sopan = AndeeSettings(userCallName = "Bu Sari", languageStyle = "Sopan & Formal")
        val openAppSopan = AgentBrain.humanizeToolOutcomeFallback(
            "Membuka aplikasi 'Calendar' (com.google.android.calendar).",
            sopan
        )
        assertFalse(openAppSopan.contains("com.google.android.calendar"))
        assertTrue(openAppSopan.contains("Baik Bu Sari"))
        assertTrue(openAppSopan.contains("Calendar"))

        val blankTegas = AndeeSettings(languageStyle = "Tegas & Ringkas")
        assertEquals("Sudah beres.", AgentBrain.humanizeToolOutcomeFallback("   ", blankTegas))
    }

    @Test
    fun orchestrator_naturalPostTaskSpeechAndInterimDetection() {
        val gaulSettings = AndeeSettings(
            userCallName = "Bro",
            languageStyle = "Gaul & Humor",
            voiceLocaleTag = "id-ID"
        )
        val alreadyQuestion = "WhatsApp-nya udah kebuka nih, mau chat siapa Bro?"
        assertEquals(
            alreadyQuestion,
            AgentOrchestrator.buildNaturalPostTaskSpeechScript(alreadyQuestion, gaulSettings)
        )

        val gaulClosed = AgentOrchestrator.buildNaturalPostTaskSpeechScript("Alarm jam 6 udah kupasang ya", gaulSettings)
        assertTrue(gaulClosed.contains("Alarm jam 6 udah kupasang ya."))
        assertTrue(gaulClosed.contains("Ada lagi nggak nih, Bro?"))
        assertFalse(gaulClosed.contains("12 detik"))

        val formalSettings = AndeeSettings(
            userCallName = "Pak",
            languageStyle = "Sopan & Formal",
            voiceLocaleTag = "id-ID"
        )
        val formalClosed = AgentOrchestrator.buildNaturalPostTaskSpeechScript("Pesan telah terkirim.", formalSettings)
        assertTrue(formalClosed.contains("Apakah ada lagi yang perlu saya bantu, Pak?"))

        val englishSettings = AndeeSettings(
            userCallName = "Alex",
            languageStyle = "Santai & Ramah",
            voiceLocaleTag = "en-US"
        )
        val englishClosed = AgentOrchestrator.buildNaturalPostTaskSpeechScript("Opened Spotify", englishSettings)
        assertTrue(englishClosed.contains("Anything else you want to do, Alex?"))

        assertTrue(AgentOrchestrator.looksLikeInterimReply(""))
        assertTrue(AgentOrchestrator.looksLikeInterimReply("Sebentar ya, aku buka dulu YouTube-nya."))
        assertTrue(AgentOrchestrator.looksLikeInterimReply("Tunggu sebentar, sedang membuka Pengaturan."))
        assertFalse(AgentOrchestrator.looksLikeInterimReply("Sip, YouTube-nya udah kebuka nih!"))
    }

    @Test
    fun startupFgsGuards_preventBackgroundFgsExceptionsOnModernAndroid() {
        // Android 12+ (API 31+) disallows background PendingIntent.getForegroundService via AlarmManager
        assertTrue(FloatingOrbService.canScheduleBackgroundFgsRestart(sdkInt = android.os.Build.VERSION_CODES.R))
        assertFalse(FloatingOrbService.canScheduleBackgroundFgsRestart(sdkInt = android.os.Build.VERSION_CODES.S))
        assertFalse(FloatingOrbService.canScheduleBackgroundFgsRestart(sdkInt = 36))
    }

    @Test
    fun timeLocationReference_readsIndonesianTimePartsAndZones() {
        val cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("Asia/Jakarta")).apply {
            set(2026, java.util.Calendar.NOVEMBER, 30, 9, 15, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val pagi = TimeLocationReferenceHelper.readCurrentTimeReference("Asia/Jakarta", cal.timeInMillis)
        assertEquals("2026-11-30", pagi.isoDate)
        assertEquals("09:15", pagi.formattedTime)
        assertEquals("WIB", pagi.zoneShortLabel)
        assertEquals("Pagi", pagi.partOfDay)
        assertEquals("Senin", pagi.dayOfWeekName)

        val wita = TimeLocationReferenceHelper.readCurrentTimeReference("Asia/Makassar", cal.timeInMillis)
        assertEquals("10:15", wita.formattedTime)
        assertEquals("WITA", wita.zoneShortLabel)

        val wit = TimeLocationReferenceHelper.readCurrentTimeReference("Asia/Jayapura", cal.timeInMillis)
        assertEquals("11:15", wit.formattedTime)
        assertEquals("WIT", wit.zoneShortLabel)
    }

    @Test
    fun timeLocationReference_resolvesOfflinePostalCodesAndExtractsNaturalInput() {
        val bandung = TimeLocationReferenceHelper.resolveOfflineIndonesianPostalPrefix("40115")
        assertNotNull(bandung)
        assertEquals("Jawa Barat", bandung?.provinceOrState)
        assertEquals("Asia/Jakarta", bandung?.inferredTimeZoneId)
        assertTrue(bandung?.isApproximateOffline == true)

        val bali = TimeLocationReferenceHelper.resolveOfflineIndonesianPostalPrefix("80361")
        assertEquals("Bali", bali?.provinceOrState)
        assertEquals("Asia/Makassar", bali?.inferredTimeZoneId)

        val papua = TimeLocationReferenceHelper.resolveOfflineIndonesianPostalPrefix("99111")
        assertEquals("Asia/Jayapura", papua?.inferredTimeZoneId)

        assertEquals(
            "40115",
            TimeLocationReferenceHelper.extractPostalCodeFromText("Kode pos saya 40115 ya")
        )
        assertEquals(
            "12950",
            TimeLocationReferenceHelper.extractPostalCodeFromText(
                userText = "12950",
                lastAssistantMessage = "Boleh tahu kode pos daerahmu sekarang?"
            )
        )
        assertNull(
            TimeLocationReferenceHelper.extractPostalCodeFromText(
                userText = "Kode OTP saya 12345",
                lastAssistantMessage = "Mau buka aplikasi apa?"
            )
        )
    }

    @Test
    fun timeLocationReference_systemBlockAndAntiRepeatAutoLearningWorkTogether() {
        val withLocation = AndeeSettings(
            referencePostalCode = "40115",
            referenceCountryCode = "ID",
            referenceLocationSummary = "Coblong, Bandung, Jawa Barat, Indonesia",
            referenceTimeZoneId = "Asia/Jakarta",
            referenceLatitude = -6.8915,
            referenceLongitude = 107.6107,
            referenceLocationSource = "GPS Otomatis (Fused)"
        )
        val block = TimeLocationReferenceHelper.buildSystemReferenceBlock(withLocation)
        assertTrue(block.contains("Lokasi Pengguna Saat Ini"))
        assertTrue(block.contains("Coblong, Bandung"))
        assertTrue(block.contains("GPS Otomatis"))

        val emptyBlock = TimeLocationReferenceHelper.buildSystemReferenceBlock(AndeeSettings())
        assertTrue(emptyBlock.contains("Belum terdeteksi"))

        val backupJson = SettingsBackupCodec.encodeToJson(withLocation)
        val decoded = SettingsBackupCodec.decodeFromJson(backupJson).getOrThrow()
        assertEquals("40115", decoded.settings.referencePostalCode)
        assertEquals("Coblong, Bandung, Jawa Barat, Indonesia", decoded.settings.referenceLocationSummary)
        assertEquals("Asia/Jakarta", decoded.settings.referenceTimeZoneId)

        // Short user answer right after assistant asks a question MUST trigger memory extraction!
        assertTrue(
            AgentBrain.shouldAttemptAutoLearning(
                userGoal = "Bandung",
                toolLogs = emptyList(),
                lastAssistantMessage = "Kamu sekarang tinggal di kota mana?"
            )
        )
        assertFalse(
            AgentBrain.shouldAttemptAutoLearning(
                userGoal = "Oke",
                toolLogs = emptyList(),
                lastAssistantMessage = "Apakah ada lagi yang perlu dibantu?"
            )
        )
    }

    @Test
    fun buttonGestureProcessor_unifiesBluetoothPlayPauseAndSensitiveTiming() {
        val processor = com.example.device.ButtonGestureProcessor()

        // Alternating PLAY -> PAUSE -> PLAY on TWS earbuds must accumulate to 3x MULTI_PRESS
        assertNull(processor.onRecordKeyDown(android.view.KeyEvent.KEYCODE_MEDIA_PLAY, nowMs = 1000L))
        val c1 = processor.onRecordKeyUp(android.view.KeyEvent.KEYCODE_MEDIA_PLAY, nowMs = 1040L)
        assertEquals(android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, c1?.keyCode)
        assertEquals(1, c1?.tapCount)

        assertNull(processor.onRecordKeyDown(android.view.KeyEvent.KEYCODE_MEDIA_PAUSE, nowMs = 1750L))
        val c2 = processor.onRecordKeyUp(android.view.KeyEvent.KEYCODE_MEDIA_PAUSE, nowMs = 1790L)
        assertEquals(android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, c2?.keyCode)
        assertEquals(2, c2?.tapCount)

        assertNull(processor.onRecordKeyDown(android.view.KeyEvent.KEYCODE_MEDIA_PLAY, nowMs = 2600L))
        val c3 = processor.onRecordKeyUp(android.view.KeyEvent.KEYCODE_MEDIA_PLAY, nowMs = 2640L)
        assertEquals(android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, c3?.keyCode)
        assertEquals(com.example.core.ButtonPressType.MULTI_PRESS, c3?.pressType)
        assertEquals(3, c3?.tapCount)

        // Custom remap configured as KEYCODE_MEDIA_PLAY_PAUSE (2x) triggers even if Bluetooth alternates PLAY & PAUSE
        val settings = AndeeSettings(
            remappedButton = com.example.core.RemappedButtonConfig(
                enabled = true,
                keyCode = android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                keyLabel = "Headset Play / Pause",
                pressType = com.example.core.ButtonPressType.MULTI_PRESS,
                tapCount = 2
            )
        )
        processor.evaluateKeyEvent(android.view.KeyEvent.KEYCODE_MEDIA_PLAY, android.view.KeyEvent.ACTION_DOWN, 0, false, 5000L, settings)
        val up1 = processor.evaluateKeyEvent(android.view.KeyEvent.KEYCODE_MEDIA_PLAY, android.view.KeyEvent.ACTION_UP, 0, false, 5060L, settings)
        assertFalse(up1.triggered)

        processor.evaluateKeyEvent(android.view.KeyEvent.KEYCODE_MEDIA_PAUSE, android.view.KeyEvent.ACTION_DOWN, 0, false, 5950L, settings)
        val up2 = processor.evaluateKeyEvent(android.view.KeyEvent.KEYCODE_MEDIA_PAUSE, android.view.KeyEvent.ACTION_UP, 0, false, 6010L, settings)
        assertTrue(up2.triggered)
        assertTrue(up2.shouldConsumeEvent)

        // ACTION_MULTIPLE bursts also trigger cleanly
        val mult = processor.evaluateKeyEvent(android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, android.view.KeyEvent.ACTION_MULTIPLE, 2, false, 9000L, settings)
        assertTrue(mult.triggered)
    }

    @Test
    fun floatingOrbService_autoShowDecisionRespectsSleepDismissAndOverlay() {
        assertTrue(
            FloatingOrbService.shouldAutoShowOrbOnAppHidden(
                autoShowOrbWhenAppHidden = true,
                sleepModeEnabled = false,
                canDrawOverlays = true,
                isOrbAlreadyRunning = false,
                dismissedWhileHidden = false
            )
        )
        assertFalse(
            FloatingOrbService.shouldAutoShowOrbOnAppHidden(
                autoShowOrbWhenAppHidden = false,
                sleepModeEnabled = false,
                canDrawOverlays = true,
                isOrbAlreadyRunning = false,
                dismissedWhileHidden = false
            )
        )
        assertFalse(
            FloatingOrbService.shouldAutoShowOrbOnAppHidden(
                autoShowOrbWhenAppHidden = true,
                sleepModeEnabled = true,
                canDrawOverlays = true,
                isOrbAlreadyRunning = false,
                dismissedWhileHidden = false
            )
        )
        assertFalse(
            FloatingOrbService.shouldAutoShowOrbOnAppHidden(
                autoShowOrbWhenAppHidden = true,
                sleepModeEnabled = false,
                canDrawOverlays = false,
                isOrbAlreadyRunning = false,
                dismissedWhileHidden = false
            )
        )
        assertFalse(
            FloatingOrbService.shouldAutoShowOrbOnAppHidden(
                autoShowOrbWhenAppHidden = true,
                sleepModeEnabled = false,
                canDrawOverlays = true,
                isOrbAlreadyRunning = true,
                dismissedWhileHidden = false
            )
        )
        assertFalse(
            FloatingOrbService.shouldAutoShowOrbOnAppHidden(
                autoShowOrbWhenAppHidden = true,
                sleepModeEnabled = false,
                canDrawOverlays = true,
                isOrbAlreadyRunning = false,
                dismissedWhileHidden = true
            )
        )
    }

    @Test
    fun customEndpoint_normalizesUrlsPreservesQueriesAndFiltersChatModels() {
        assertEquals(
            "https://api.openai.com/v1/chat/completions",
            SettingsRepository.normalizeEndpointUrl("api.openai.com/v1")
        )
        assertEquals(
            "https://myres.openai.azure.com/openai/deployments/gpt4o/chat/completions?api-version=2024-06-01",
            SettingsRepository.normalizeEndpointUrl("https://myres.openai.azure.com/openai/deployments/gpt4o/chat/completions?api-version=2024-06-01")
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
            SettingsRepository.normalizeEndpointUrl("https://generativelanguage.googleapis.com/v1beta/openai/")
        )
        assertEquals(
            "http://172.16.0.5:11434/api/chat",
            SettingsRepository.normalizeEndpointUrl("172.16.0.5:11434/api/chat")
        )
        assertEquals(
            "https://api.openai.com/v1/responses",
            SettingsRepository.normalizeEndpointUrl("https://api.openai.com/v1/responses")
        )
        assertEquals(
            "https://myres.openai.azure.com/openai/deployments/gpt4o/models?api-version=2024-06-01",
            SettingsRepository.deriveModelsUrl("https://myres.openai.azure.com/openai/deployments/gpt4o/chat/completions?api-version=2024-06-01")
        )
        assertEquals(
            "http://10.0.2.2:11434/api/tags",
            SettingsRepository.deriveModelsUrl("http://10.0.2.2:11434/api/chat")
        )

        assertTrue(SettingsRepository.isLikelyChatModel("gpt-4o-mini"))
        assertTrue(SettingsRepository.isLikelyChatModel("deepseek-reasoner"))
        assertFalse(SettingsRepository.isLikelyChatModel("whisper-1"))
        assertFalse(SettingsRepository.isLikelyChatModel("text-embedding-3-small"))
        assertFalse(SettingsRepository.isLikelyChatModel("dall-e-3"))
        assertFalse(SettingsRepository.isLikelyChatModel("babbage-002"))
    }

    @Test
    fun sensitiveAppGuard_detectsBankingEwalletCustomPackagesAndSafeModeToggle() {
        SensitiveAppGuard.setManualSafePaused(false)
        assertTrue(SensitiveAppGuard.isSensitivePackage("com.bca.mybca"))
        assertTrue(SensitiveAppGuard.isSensitivePackage("id.bmri.livin"))
        assertTrue(SensitiveAppGuard.isSensitivePackage("id.co.bri.brimo"))
        assertTrue(SensitiveAppGuard.isSensitivePackage("id.dana"))
        assertFalse(SensitiveAppGuard.isSensitivePackage("com.whatsapp"))
        assertFalse(SensitiveAppGuard.isSensitivePackage("com.andee.uslkje"))

        assertTrue(
            SensitiveAppGuard.isSensitivePackage(
                packageName = "com.example.custombank",
                customSensitivePackages = "com.example.custombank, id.custom.wallet"
            )
        )

        val enabledSettings = AndeeSettings(bankingSafeModeEnabled = true)
        assertTrue(SensitiveAppGuard.updateForegroundPackage("com.bca.mybca", enabledSettings))
        assertEquals("com.bca.mybca", SensitiveAppGuard.activeProtectedPackage.value)
        assertTrue(SensitiveAppGuard.isProtectionCurrentlyActive(enabledSettings))

        val disabledSettings = AndeeSettings(bankingSafeModeEnabled = false)
        assertFalse(SensitiveAppGuard.updateForegroundPackage("com.bca.mybca", disabledSettings))
        assertNull(SensitiveAppGuard.activeProtectedPackage.value)
    }

    @Test
    fun cloudSync_deterministicDocIdIsStableAndFirestoreSafe() {
        val id1 = CloudSyncRepository.makeDeterministicDocId("mem", "  Kebiasaan Kopi Pagi  ")
        val id2 = CloudSyncRepository.makeDeterministicDocId("mem", "kebiasaan kopi pagi")
        assertEquals(id1, id2)
        assertTrue(id1.length in 1..128)
        assertTrue(id1.matches(Regex("^[a-zA-Z0-9_.-]+$")))
    }

    @Test
    fun settingsBackupCodec_roundTripsBankingSafeGpsAndSetupFlags() {
        val original = AndeeSettings(
            firstSetupCompleted = true,
            bankingSafeModeEnabled = false,
            gpsAutoLocationEnabled = true,
            customSensitivePackages = "com.custom.bank,id.finance.app"
        )
        val json = SettingsBackupCodec.encodeToJson(original)
        val decoded = SettingsBackupCodec.decodeFromJson(json).getOrThrow()
        assertTrue(decoded.settings.firstSetupCompleted)
        assertFalse(decoded.settings.bankingSafeModeEnabled)
        assertTrue(decoded.settings.gpsAutoLocationEnabled)
        assertEquals("com.custom.bank,id.finance.app", decoded.settings.customSensitivePackages)
    }

    @Test
    fun customLiveEndpoint_normalizesWebSocketUrlsAndRoutesTransportAutomatically() {
        assertEquals(
            "wss://api.openai.com/v1/realtime?model=gpt-4o-realtime-preview",
            SettingsRepository.normalizeEndpointUrl("wss://api.openai.com/v1/realtime?model=gpt-4o-realtime-preview")
        )
        assertEquals(
            "ws://192.168.1.25:8080/ws",
            SettingsRepository.normalizeEndpointUrl("ws://192.168.1.25:8080/ws")
        )
        assertEquals(
            "https://myproxy.example.com/v1/realtime",
            SettingsRepository.normalizeEndpointUrl("https://myproxy.example.com/v1/realtime")
        )

        assertTrue(SettingsRepository.isWebSocketLiveEndpoint("wss://api.openai.com/v1/realtime"))
        assertTrue(SettingsRepository.isWebSocketLiveEndpoint("https://myproxy.example.com/v1/realtime"))
        assertTrue(SettingsRepository.isWebSocketLiveEndpoint("http://localhost:8765/live"))
        assertFalse(SettingsRepository.isWebSocketLiveEndpoint("https://api.openai.com/v1/chat/completions"))

        assertEquals(
            "wss://myproxy.example.com/v1/realtime",
            SettingsRepository.toWebSocketUrl("https://myproxy.example.com/v1/realtime")
        )
        assertEquals(
            "https://api.openai.com/v1/models",
            SettingsRepository.deriveModelsUrl("wss://api.openai.com/v1/realtime?model=gpt-4o-realtime-preview")
        )

        assertEquals(
            com.example.core.LiveTransportMode.GEMINI_CLOUD,
            com.example.core.resolveLiveTransportMode(
                AndeeSettings(
                    brainMode = com.example.core.BrainMode.GEMINI_CLOUD,
                    customEndpointUrl = "wss://api.openai.com/v1/realtime"
                )
            )
        )
        assertEquals(
            com.example.core.LiveTransportMode.CUSTOM_HTTP_VOICE,
            com.example.core.resolveLiveTransportMode(
                AndeeSettings(
                    brainMode = com.example.core.BrainMode.CUSTOM_OPENAI,
                    customEndpointUrl = "https://openrouter.ai/api/v1/chat/completions"
                )
            )
        )
        assertEquals(
            com.example.core.LiveTransportMode.CUSTOM_WEBSOCKET,
            com.example.core.resolveLiveTransportMode(
                AndeeSettings(
                    brainMode = com.example.core.BrainMode.CUSTOM_OPENAI,
                    customEndpointUrl = "wss://api.openai.com/v1/realtime?model=gpt-4o-realtime-preview"
                )
            )
        )
    }

    @Test
    fun upgradeFromV1610_allowsV1611AndMapsRealtimeHelpers() {
        assertTrue(
            GitHubAppUpdater.isRemoteVersionNewer(
                remoteTag = "v1.6.11",
                localVersionName = "1.6.10",
                remoteVersionCode = 1006110L,
                localVersionCode = 1006028L
            )
        )
        assertFalse(
            GitHubAppUpdater.isVersionDowngrade(
                installedVersionCode = 1006028L,
                archiveVersionCode = 1006110L
            )
        )
        assertEquals(
            "wss://api.openai.com/v1/realtime?model=gpt-4o-realtime-preview",
            com.example.core.buildRealtimeWebSocketUrl(
                rawUrl = "https://api.openai.com/v1/realtime",
                model = "gpt-4o-realtime-preview"
            )
        )
        assertEquals("shimmer", com.example.core.mapGeminiVoiceToOpenAiVoice("Aoede"))
        assertEquals("echo", com.example.core.mapGeminiVoiceToOpenAiVoice("Puck"))
    }

    @Test
    fun miniVisor_liveAutoShowAndRectangularBoundsAndTouchIndicatorLabels() {
        assertTrue(FloatingOrbService.VISOR_BASE_WIDTH_DP > FloatingOrbService.VISOR_BASE_HEIGHT_DP)
        assertTrue(
            com.example.device.LiveMiniVisorService.shouldShowLiveMiniVisor(
                isLiveActive = true,
                isFullscreenLiveVisible = false,
                canDrawOverlays = true,
                isSensitivePaused = false
            )
        )
        assertFalse(
            com.example.device.LiveMiniVisorService.shouldShowLiveMiniVisor(
                isLiveActive = true,
                isFullscreenLiveVisible = true,
                canDrawOverlays = true,
                isSensitivePaused = false
            )
        )
        assertFalse(
            com.example.device.LiveMiniVisorService.shouldShowLiveMiniVisor(
                isLiveActive = true,
                isFullscreenLiveVisible = false,
                canDrawOverlays = true,
                isSensitivePaused = true
            )
        )
        assertFalse(
            com.example.device.LiveMiniVisorService.shouldShowLiveMiniVisor(
                isLiveActive = false,
                isFullscreenLiveVisible = false,
                canDrawOverlays = true,
                isSensitivePaused = false
            )
        )
        // Regular Orb/Visor MUST NOT auto-show while Live mode is active
        assertFalse(
            FloatingOrbService.shouldAutoShowOrbOnAppHidden(
                autoShowOrbWhenAppHidden = true,
                sleepModeEnabled = false,
                canDrawOverlays = true,
                isOrbAlreadyRunning = false,
                dismissedWhileHidden = false,
                isLiveModeActive = true
            )
        )
        assertTrue(
            FloatingOrbService.shouldAutoShowOrbOnAppHidden(
                autoShowOrbWhenAppHidden = true,
                sleepModeEnabled = false,
                canDrawOverlays = true,
                isOrbAlreadyRunning = false,
                dismissedWhileHidden = false,
                isLiveModeActive = false
            )
        )
        assertTrue(com.example.device.LiveMiniVisorService.isLiveStateActive(com.example.core.GeminiLiveConnectionState.LIVE_SPEAKING))
        assertTrue(com.example.device.LiveMiniVisorService.isLiveStateActive(com.example.core.GeminiLiveConnectionState.THINKING_TOOL))
        assertFalse(com.example.device.LiveMiniVisorService.isLiveStateActive(com.example.core.GeminiLiveConnectionState.DISCONNECTED))

        val placement = FloatingOrbService.computeOrbMenuPlacement(
            itemCount = 4,
            layout = FloatingOrbMenuLayout.RADIAL,
            orbCenterX = 540f,
            orbCenterY = 900f,
            screenWidth = 1080,
            screenHeight = 2400,
            orbDiameterPx = 300f,
            itemSizePx = 140f,
            radialRadiusPx = 280f,
            verticalGapPx = 12f,
            edgePaddingPx = 24f
        )
        val visorBox = FloatingOrbService.computeOrbWindowBox(
            orbCenter = androidx.compose.ui.unit.IntOffset(540, 900),
            expanded = false,
            layout = FloatingOrbMenuLayout.RADIAL,
            placement = placement,
            showStatusPill = false,
            pillPlacedAbove = false,
            orbPx = 300,
            orbHeightPx = 170,
            radialItemPx = 140,
            verticalPanelWidthPx = 420,
            verticalPanelHeightPx = 500,
            pillWidthPx = 560,
            pillHeightPx = 240,
            pillGapPx = 16,
            glowPadPx = 20,
            edgePaddingPx = 24,
            screenWidthPx = 1080,
            screenHeightPx = 2400
        )
        assertEquals(340, visorBox.width)
        assertEquals(210, visorBox.height)

        assertEquals("Geser bawah", com.example.core.ScreenTouchIndicator.formatDirectionLabel("down"))
        assertEquals("Geser atas", com.example.core.ScreenTouchIndicator.formatDirectionLabel("up"))
        assertEquals("Geser kiri", com.example.core.ScreenTouchIndicator.formatDirectionLabel("left"))
        assertEquals("Geser kanan", com.example.core.ScreenTouchIndicator.formatDirectionLabel("right"))
        assertEquals(
            "Geser bawah",
            com.example.core.ScreenTouchIndicator.inferSwipeLabel(540f, 1600f, 540f, 600f)
        )
        assertEquals(
            "Geser kanan",
            com.example.core.ScreenTouchIndicator.inferSwipeLabel(900f, 1000f, 200f, 1000f)
        )
    }

    @Test
    fun liveLeaderAndOrbAgent_freshnessGroundingAndScreenFormatting() {
        // 1. Freshness query enrichment appends current year only for time-sensitive non-URL queries without explicit year
        assertEquals(
            "film terbaru 2026",
            TimeLocationReferenceHelper.enrichQueryWithCurrentYearIfTimeSensitive("film terbaru", 2026)
        )
        assertEquals(
            "berita hari ini Indonesia 2026",
            TimeLocationReferenceHelper.enrichQueryWithCurrentYearIfTimeSensitive("berita hari ini Indonesia", 2026)
        )
        assertEquals(
            "latest sci-fi movies 2026",
            TimeLocationReferenceHelper.enrichQueryWithCurrentYearIfTimeSensitive("latest sci-fi movies", 2026)
        )
        assertEquals(
            "film terbaik 2024",
            TimeLocationReferenceHelper.enrichQueryWithCurrentYearIfTimeSensitive("film terbaik 2024", 2026)
        )
        assertEquals(
            "pengertian fotosintesis",
            TimeLocationReferenceHelper.enrichQueryWithCurrentYearIfTimeSensitive("pengertian fotosintesis", 2026)
        )
        assertEquals(
            "https://example.com/latest",
            TimeLocationReferenceHelper.enrichQueryWithCurrentYearIfTimeSensitive("https://example.com/latest", 2026)
        )

        // 2. TimeReferenceSnapshot year and freshness banner
        val snap = TimeLocationReferenceHelper.readCurrentTimeReference("Asia/Jakarta", nowMillis = 1_797_700_000_000L)
        val banner = TimeLocationReferenceHelper.buildFreshnessMetadataBanner(snap)
        assertTrue(banner.contains("ACUAN WAKTU REAL-TIME"))
        assertTrue(banner.contains(snap.isoDate))
        assertTrue(banner.contains("Tahun berjalan: ${snap.year}"))

        // 3. Published date extraction from HTML meta/json-ld/time tags
        val metaHtml = """<html><head><meta property="article:published_time" content="2026-12-18T09:30:00+07:00" /></head><body>Artikel</body></html>"""
        assertEquals("2026-12-18T09:30:00+07:00", com.example.device.WebBrowserTool.extractPublishedDateFromHtml(metaHtml))
        val ldHtml = """<html><head><script type="application/ld+json">{"datePublished":"2026-11-22"}</script></head></html>"""
        assertEquals("2026-11-22", com.example.device.WebBrowserTool.extractPublishedDateFromHtml(ldHtml))
        val noDateHtml = """<html><body><p>Halaman tanpa tanggal</p></body></html>"""
        assertNull(com.example.device.WebBrowserTool.extractPublishedDateFromHtml(noDateHtml))

        // 4. Explicit role hierarchy & freshness rules in Live system prompt
        val prompt = com.example.core.buildLiveRoleAndFreshnessPromptBlock(
            agentName = "A.S.U",
            userName = "Bos",
            languageStyle = "Santai",
            personality = "Sigap",
            timeSnap = snap,
            locationLine = "Lokasi referensi pengguna: Bandung."
        )
        assertTrue(prompt.contains("ORCHESTRATOR / LEADER"))
        assertTrue(prompt.contains("AI Agent / Executor"))
        assertTrue(prompt.contains("web_search"))
        assertTrue(prompt.contains("fetch_webpage"))
        assertTrue(prompt.contains("wait_and_read"))
        assertTrue(prompt.contains("Tahun berjalan: ${snap.year}"))
        assertTrue(prompt.contains("tahun ${snap.year - 1}"))

        // 5. Screen snapshot formatting includes real-time banner & URL hint
        val formattedScreen = com.example.core.formatLiveScreenSnapshot(
            timeSnap = snap,
            urlHint = "https://www.google.com/search?q=film+terbaru+${snap.year}",
            snapshot = "Package aktif: com.android.chrome\n- [1] Film A (${snap.year})"
        )
        assertTrue(formattedScreen.contains("ACUAN WAKTU REAL-TIME"))
        assertTrue(formattedScreen.contains("URL Browser Terdeteksi: https://www.google.com/search?q=film+terbaru+${snap.year}"))
        assertTrue(formattedScreen.contains("Film A (${snap.year})"))

        // 6. Human labels reflect Orb Agent AI execution tools
        assertEquals("Orb Web Search", com.example.core.humanLabelForLiveTool("web_search"))
        assertEquals("Orb Baca Halaman", com.example.core.humanLabelForLiveTool("fetch_webpage"))
        assertEquals("Orb Tunggu & Baca Layar", com.example.core.humanLabelForLiveTool("wait_and_read"))
        assertEquals("Orb Baca Layar", com.example.core.humanLabelForLiveTool("read_screen"))
        assertEquals("A.S.U Orb (Agent AI)", com.example.core.humanLabelForLiveTool("delegate_to_orb"))

        // 7. CustomLiveConnectors tool specs include the new Orb access tools
        val customToolNames = com.example.core.liveToolSpecsList().map { it.first }
        assertTrue(customToolNames.contains("web_search"))
        assertTrue(customToolNames.contains("fetch_webpage"))
        assertTrue(customToolNames.contains("wait_and_read"))
        assertTrue(customToolNames.contains("delegate_to_orb"))
    }
}



