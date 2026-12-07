package com.example

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MainActivityLaunchTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun `main activity and setup activity launch cleanly with zero uncaught thread exceptions`() {
        val uncaughtErrors = CopyOnWriteArrayList<Throwable>()
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, throwable ->
            uncaughtErrors.add(throwable)
        }
        try {
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("tab_persona").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("tab_memory").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("tab_activity").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("tab_agent").performClick()
            composeRule.waitForIdle()

            // Give Dispatchers.IO ViewModel initialization coroutines time to settle
            Thread.sleep(250L)
            composeRule.waitForIdle()

            ActivityScenario.launch(AccessibilitySetupActivity::class.java).use {
                // Verify setup activity launches and resumes cleanly
            }

            assertTrue(
                "Uncaught background thread exceptions detected: ${uncaughtErrors.joinToString { it.stackTraceToString() }}",
                uncaughtErrors.isEmpty()
            )
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previousHandler)
        }
    }
}
