package com.example

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.example.core.OrbCharacter
import com.example.core.OrbMood
import com.example.core.computePcm16RmsNormalized
import com.example.data.AndeeSettings
import com.example.data.SettingsBackupCodec
import com.example.data.SettingsRepository
import com.example.ui.components.GazeTarget
import com.example.ui.components.LiveCyberEyesCanvas
import com.example.ui.components.LiveEyePaletteMode
import com.example.ui.components.normalizeTouchToGaze
import com.example.ui.theme.AndeeTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

class LiveFaceGazeLogicTest {

    @Test
    fun `normalizeTouchToGaze maps center corners and zero bounds safely`() {
        val center = normalizeTouchToGaze(500f, 250f, 1000f, 500f)
        assertEquals(0f, center.x, 0.001f)
        assertEquals(0f, center.y, 0.001f)

        val topLeft = normalizeTouchToGaze(0f, 0f, 1920f, 1080f)
        assertEquals(-1f, topLeft.x, 0.001f)
        assertEquals(-1f, topLeft.y, 0.001f)

        val bottomRight = normalizeTouchToGaze(1920f, 1080f, 1920f, 1080f)
        assertEquals(1f, bottomRight.x, 0.001f)
        assertEquals(1f, bottomRight.y, 0.001f)

        val zeroBounds = normalizeTouchToGaze(10f, -10f, 0f, 0f)
        assertTrue(zeroBounds.x in -1f..1f)
        assertTrue(zeroBounds.y in -1f..1f)
    }

    @Test
    fun `computePcm16RmsNormalized handles silence loud audio and short buffers`() {
        assertEquals(0f, computePcm16RmsNormalized(ByteArray(0)), 0.0001f)
        assertEquals(0f, computePcm16RmsNormalized(ByteArray(128)), 0.0001f)

        // Loud 16-bit PCM alternating amplitude +/- 16000
        val loudPcm = ByteArray(160)
        val amp: Short = 16_000
        var i = 0
        while (i + 1 < loudPcm.size) {
            val v = if ((i / 2) % 2 == 0) amp.toInt() else -amp.toInt()
            loudPcm[i] = (v and 0xFF).toByte()
            loudPcm[i + 1] = ((v ushr 8) and 0xFF).toByte()
            i += 2
        }
        val rms = computePcm16RmsNormalized(loudPcm)
        assertTrue("Expected elevated RMS for loud PCM, got $rms", rms in 0.8f..1.0f)
    }

    @Test
    fun `gemini live voice setting normalizes and round-trips through backup codec`() {
        assertEquals("Aoede", SettingsRepository.normalizeGeminiLiveVoiceName(""))
        assertEquals("Aoede", SettingsRepository.normalizeGeminiLiveVoiceName("UnknownVoice"))
        assertEquals("Fenrir", SettingsRepository.normalizeGeminiLiveVoiceName("fenrir"))

        val original = AndeeSettings(geminiLiveVoiceName = "Puck")
        val json = SettingsBackupCodec.encodeToJson(original)
        val decoded = SettingsBackupCodec.decodeFromJson(json).getOrThrow()
        assertEquals("Puck", decoded.settings.geminiLiveVoiceName)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LiveFaceModeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `live cyber eyes canvas renders safely across all moods directions and sizes`() {
        val gazeTargets = listOf(
            null,
            GazeTarget(0f, 0f),
            GazeTarget(-1f, 0f),
            GazeTarget(1f, 0f),
            GazeTarget(0f, -1f),
            GazeTarget(0f, 1f),
            GazeTarget(-1f, -1f),
            GazeTarget(1f, 1f)
        )

        composeRule.setContent {
            AndeeTheme(darkTheme = true) {
                Box(modifier = Modifier.size(0.dp)) {
                    LiveCyberEyesCanvas(
                        character = OrbCharacter.OBSIDIAN_VIOLET,
                        mood = OrbMood.IDLE,
                        isListening = false,
                        isSpeaking = false,
                        voiceRms = 0f,
                        manualGazeTarget = GazeTarget(0f, 0f)
                    )
                }

                OrbMood.entries.forEachIndexed { idx, mood ->
                    val gaze = gazeTargets[idx % gazeTargets.size]
                    val palette = if (idx % 2 == 0) {
                        LiveEyePaletteMode.SIGNATURE_VISOR
                    } else {
                        LiveEyePaletteMode.CHARACTER_THEME
                    }
                    Box(modifier = Modifier.size(width = 720.dp, height = 360.dp)) {
                        LiveCyberEyesCanvas(
                            character = OrbCharacter.CLASSIC_CYAN,
                            mood = mood,
                            isListening = mood == OrbMood.LISTENING,
                            isSpeaking = mood == OrbMood.SPEAKING,
                            voiceRms = if (mood == OrbMood.SPEAKING) 0.85f else 0.2f,
                            manualGazeTarget = gaze,
                            paletteMode = palette,
                            autoGazeEnabled = true,
                            isDemoSpeaking = mood == OrbMood.SPEAKING,
                            blinkTriggerNonce = idx
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w800dp-h400dp-land")
class LiveFaceNavigationTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `live face screen renders controls toggles hud and switches to orb or exits`() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        com.google.firebase.FirebaseApp.initializeApp(app)
        val viewModel = com.example.ui.AndeeViewModel(app)
        var switchedToOrb = false
        var exited = false

        composeRule.setContent {
            AndeeTheme(darkTheme = true) {
                com.example.ui.screens.LiveFaceScreen(
                    viewModel = viewModel,
                    onRequestMicPermission = {},
                    onExit = { exited = true },
                    onSwitchToOrbMode = { switchedToOrb = true }
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("live_face_root").assertIsDisplayed()
        composeRule.onNodeWithTag("live_cyber_eyes_canvas").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_live_voice").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_live_camera").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_live_mic").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_live_mute").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_live_switch_to_orb").assertIsDisplayed()

        // Enable Live camera -> bottom mini aiming window and controls appear
        viewModel.setLiveCameraEnabled(true)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("live_camera_mini_window").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_live_camera_flip").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_live_camera_analyze").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_live_camera_swap").assertIsDisplayed()

        // Swap layout -> fullscreen camera + bottom mini cyber eyes visor
        composeRule.onNodeWithTag("btn_live_camera_swap").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("live_camera_fullscreen").assertIsDisplayed()
        composeRule.onNodeWithTag("live_cyber_eyes_canvas").assertIsDisplayed()

        // Swap back and turn off camera cleanly
        composeRule.onNodeWithTag("btn_live_camera_swap").performClick()
        viewModel.setLiveCameraEnabled(false)
        composeRule.waitForIdle()

        // Toggle mute, palette & open text composer
        composeRule.onNodeWithTag("btn_live_mute").performClick()
        composeRule.onNodeWithTag("btn_live_palette").performClick()
        composeRule.onNodeWithTag("btn_live_keyboard").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("live_text_input").assertIsDisplayed()

        // Hide HUD -> verify minimal restore button appears -> restore HUD
        composeRule.onNodeWithTag("btn_live_toggle_hud").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("btn_live_show_hud").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_live_show_hud").performClick()
        composeRule.waitForIdle()

        // Quick switch to Orb & exit callbacks
        composeRule.onNodeWithTag("btn_live_switch_to_orb").performClick()
        composeRule.onNodeWithTag("btn_exit_live_face").performClick()
        assertTrue(switchedToOrb)
        assertTrue(exited)
    }

    @Test
    fun `rotateAndCompressBitmapToJpeg downscales and outputs valid jpeg`() {
        val src = android.graphics.Bitmap.createBitmap(1280, 720, android.graphics.Bitmap.Config.ARGB_8888)
        val jpeg = com.example.ui.components.rotateAndCompressBitmapToJpeg(
            source = src,
            rotationDegrees = 90,
            maxEdgePx = 640,
            jpegQuality = 70
        )
        assertTrue(jpeg.size > 100)
        assertEquals(0xFF.toByte(), jpeg[0])
        assertEquals(0xD8.toByte(), jpeg[1])
        val decoded = android.graphics.BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        assertTrue(decoded.width <= 640 && decoded.height <= 640)
        src.recycle()
        decoded.recycle()
    }
}

