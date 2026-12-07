package com.example

import android.content.Context
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.core.AndeeRuntime
import com.example.core.FloatingOrbMenuLayout
import com.example.core.OrbCharacter
import com.example.core.OrbMood
import com.example.data.SettingsBackupCodec
import com.example.device.FloatingOrbService
import com.example.ui.components.AndeeOrbAvatar
import com.example.ui.theme.AndeeTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StabilityAndCrashPreventionTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `floating orb window geometry never throws coerceIn on tiny or zero screens`() {
        val screenSizes = listOf(
            0 to 0,
            200 to 400,
            420 to 640,
            1080 to 2400
        )
        val layouts = listOf(FloatingOrbMenuLayout.RADIAL, FloatingOrbMenuLayout.VERTICAL)

        for ((w, h) in screenSizes) {
            for (layout in layouts) {
                for (expanded in listOf(false, true)) {
                    for (showPill in listOf(false, true)) {
                        val placement = FloatingOrbService.computeOrbMenuPlacement(
                            itemCount = 9,
                            layout = layout,
                            orbCenterX = (w / 2f),
                            orbCenterY = (h / 2f),
                            screenWidth = w,
                            screenHeight = h,
                            orbDiameterPx = 220f,
                            itemSizePx = 144f,
                            radialRadiusPx = 300f,
                            verticalGapPx = 12f,
                            edgePaddingPx = 24f
                        )
                        val box = FloatingOrbService.computeOrbWindowBox(
                            orbCenter = IntOffset(w / 2, h / 2),
                            expanded = expanded,
                            layout = layout,
                            placement = placement,
                            showStatusPill = showPill,
                            pillPlacedAbove = true,
                            orbPx = 220,
                            radialItemPx = 144,
                            verticalPanelWidthPx = 480,
                            verticalPanelHeightPx = 600,
                            pillWidthPx = 768,
                            pillHeightPx = 204,
                            pillGapPx = 18,
                            glowPadPx = 42,
                            edgePaddingPx = 30,
                            screenWidthPx = w,
                            screenHeightPx = h
                        )
                        assertTrue("Width must be positive for ${w}x$h", box.width >= 220)
                        assertTrue("Height must be positive for ${w}x$h", box.height >= 220)
                    }
                }
            }
        }
    }

    @Test
    fun `orb avatar renders safely at zero dp and standard size across active moods`() {
        composeRule.setContent {
            AndeeTheme(darkTheme = true) {
                AndeeOrbAvatar(
                    character = OrbCharacter.CLASSIC_CYAN,
                    mood = OrbMood.EXECUTING,
                    isListening = true,
                    isSpeaking = true,
                    voiceRms = 0.8f,
                    size = 0.dp
                )
                AndeeOrbAvatar(
                    character = OrbCharacter.FROST_CORE,
                    mood = OrbMood.THINKING,
                    isListening = false,
                    isSpeaking = false,
                    voiceRms = 0f,
                    size = 48.dp
                )
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun `runtime initialization and settings backup codec handle invalid input without crashing`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        AndeeRuntime.ensureInitialized(context)

        val badJsonResult = SettingsBackupCodec.decodeFromJson("{not valid json")
        assertTrue(badJsonResult.isFailure)
    }
}
