package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import com.example.data.AndeeSettings
import com.example.data.AuthUiState
import com.example.device.PermissionStatusSnapshot
import com.example.ui.screens.FirstSetupAndAuthScreen
import com.example.ui.theme.AndeeTheme
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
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
    fun `main activity enforces google auth gate and setup activity launches cleanly`() {
        val uncaughtErrors = CopyOnWriteArrayList<Throwable>()
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, throwable ->
            uncaughtErrors.add(throwable)
        }
        try {
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("btn_google_sign_in").performScrollTo().assertIsDisplayed()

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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FirstSetupAndAuthUiTest {

    @get:Rule
    val composeRule = androidx.compose.ui.test.junit4.createComposeRule()

    @Test
    fun `first setup screen shows step 2 controls when signed in and invokes finish callback`() {
        var finishedAgent = ""
        var finishedUser = ""
        composeRule.setContent {
            AndeeTheme(darkTheme = true) {
                FirstSetupAndAuthScreen(
                    authState = AuthUiState.SignedIn("uid-123", "user@example.com", "User"),
                    settings = AndeeSettings(agentCallName = "A.S.U", userCallName = "Bos"),
                    permissionStatus = PermissionStatusSnapshot(),
                    signedInEmail = "user@example.com",
                    onGoogleSignInClick = {},
                    onRequestLocationPermission = {},
                    onRequestMicPermission = {},
                    onOpenOverlaySettings = {},
                    onOpenAccessibilitySetup = {},
                    onToggleBankingSafeMode = {},
                    onToggleGpsAutoSync = {},
                    onFinishFirstSetup = { agent, user ->
                        finishedAgent = agent
                        finishedUser = user
                    }
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("setup_input_agent_name").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("switch_setup_banking_safe").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("switch_setup_gps_sync").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("btn_finish_first_setup").performScrollTo().performClick()
        assertEquals("A.S.U", finishedAgent)
        assertEquals("Bos", finishedUser)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ColdLaunchWithoutFirebaseTest {

    @Test
    fun `google auth manager and cloud sync do not crash when firebase resources are missing`() {
        val realCtx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val existingApps = com.google.firebase.FirebaseApp.getApps(realCtx).toList()
        existingApps.forEach { runCatching { it.delete() } }
        try {
            val emptyRes = object : android.content.res.Resources(
                realCtx.resources.assets,
                realCtx.resources.displayMetrics,
                realCtx.resources.configuration
            ) {
                @Deprecated("Deprecated in Java")
                override fun getIdentifier(name: String?, defType: String?, defPackage: String?): Int {
                    if (defType == "string" && name in setOf(
                            "google_app_id",
                            "google_api_key",
                            "project_id",
                            "gcm_defaultSenderId",
                            "google_storage_bucket",
                            "default_web_client_id",
                            "firestore_database_id"
                        )
                    ) {
                        return 0
                    }
                    return super.getIdentifier(name, defType, defPackage)
                }
            }
            val fakeCtx = object : android.content.ContextWrapper(realCtx) {
                override fun getApplicationContext(): android.content.Context = this
                override fun getPackageName(): String = "com.test.no_firebase"
                override fun getResources(): android.content.res.Resources = emptyRes
            }

            val authManager = com.example.data.GoogleAuthManager(fakeCtx)
            assertEquals(AuthUiState.Idle, authManager.authState.value)
            assertEquals(null, authManager.refreshCurrentUser())

            val db = com.example.data.AndeeDatabase.getInstance(realCtx)
            val repo = com.example.data.AndeeRepository(db)
            val settingsRepo = com.example.data.SettingsRepository(realCtx)
            val settingsState = kotlinx.coroutines.flow.MutableStateFlow(AndeeSettings())
            val cloudSync = com.example.data.CloudSyncRepository(
                context = fakeCtx,
                repository = repo,
                settingsRepository = settingsRepo,
                settingsState = settingsState
            )
            cloudSync.startSyncForUser("test-uid")
            assertEquals(com.example.data.CloudSyncStatus.Disconnected, cloudSync.status.value)
        } finally {
            com.example.core.ensureFirebaseAppInitialized(realCtx)
        }
    }
}


