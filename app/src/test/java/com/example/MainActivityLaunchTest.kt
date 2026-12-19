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

    @Test
    fun `first setup screen renders single clean google sign in button when signed out`() {
        var primaryClicked = false
        composeRule.setContent {
            AndeeTheme(darkTheme = true) {
                FirstSetupAndAuthScreen(
                    authState = AuthUiState.Error("Pemilihan akun Google dibatalkan atau terputus. Ketuk Masuk dengan Google untuk mencoba lagi."),
                    settings = AndeeSettings(agentCallName = "A.S.U", userCallName = "Bos"),
                    permissionStatus = PermissionStatusSnapshot(),
                    signedInEmail = null,
                    onGoogleSignInClick = { primaryClicked = true },
                    onRequestLocationPermission = {},
                    onRequestMicPermission = {},
                    onOpenOverlaySettings = {},
                    onOpenAccessibilitySetup = {},
                    onToggleBankingSafeMode = {},
                    onToggleGpsAutoSync = {},
                    onFinishFirstSetup = { _, _ -> }
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("btn_google_sign_in").performScrollTo().performClick()
        assertTrue(primaryClicked)
        composeRule.onNodeWithTag("btn_google_sign_in_browser").assertDoesNotExist()
    }

    @Test
    fun `legacy google sign in cancellation resets auth state to idle`() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val authManager = com.example.data.GoogleAuthManager(ctx)
        kotlinx.coroutines.runBlocking {
            val result = authManager.handleLegacyGoogleSignInResult(
                resultCode = android.app.Activity.RESULT_CANCELED,
                data = null
            )
            assertTrue(result.isSuccess)
        }
        assertEquals(AuthUiState.Idle, authManager.authState.value)
    }

    @Test
    fun `credential manager internal cancellation error triggers classic fallback`() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val authManager = com.example.data.GoogleAuthManager(ctx)
        org.junit.Assert.assertFalse(
            authManager.shouldFallbackToClassicAfterCredManCancel(
                errorMessage = "activity is cancelled by the user.",
                hasLegacyLauncher = true
            )
        )
        assertTrue(
            authManager.shouldFallbackToClassicAfterCredManCancel(
                errorMessage = "Caller has been temporarily blocked due to too many canceled sign-in prompts.",
                hasLegacyLauncher = true
            )
        )
        org.junit.Assert.assertFalse(
            authManager.shouldFallbackToClassicAfterCredManCancel(
                errorMessage = "Caller has been temporarily blocked.",
                hasLegacyLauncher = false
            )
        )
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

    @Test
    fun `runtime google services json import parses config and enables firebase init and web client id`() {
        val realCtx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        com.google.firebase.FirebaseApp.getApps(realCtx).toList().forEach { runCatching { it.delete() } }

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

        val sampleJson = """
            {
              "project_info": {
                "project_number": "1234567890",
                "project_id": "sample-project-id",
                "storage_bucket": "sample-project-id.firebasestorage.app"
              },
              "client": [
                {
                  "client_info": {
                    "mobilesdk_app_id": "1:1234567890:android:abcdef123456",
                    "android_client_info": {
                      "package_name": "com.test.no_firebase"
                    }
                  },
                  "oauth_client": [
                    {
                      "client_id": "1234567890-webtest.apps.googleusercontent.com",
                      "client_type": 3
                    }
                  ],
                  "api_key": [
                    {
                      "current_key": "FakeTestKeyValue1234567890"
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        try {
            val parsed = com.example.core.parseGoogleServicesJson(sampleJson, "com.test.no_firebase")
            assertEquals("com.test.no_firebase", parsed?.packageName)
            assertEquals("1:1234567890:android:abcdef123456", parsed?.appId)
            assertEquals("FakeTestKeyValue1234567890", parsed?.apiKey)
            assertEquals("sample-project-id", parsed?.projectId)
            assertEquals("1234567890-webtest.apps.googleusercontent.com", parsed?.webClientId)

            val wrongPkgJson = sampleJson.replace("com.test.no_firebase", "com.other.pkg")
            val mismatchResult = com.example.core.importGoogleServicesJson(fakeCtx, wrongPkgJson)
            assertTrue(mismatchResult.isFailure)

            val importResult = com.example.core.importGoogleServicesJson(fakeCtx, sampleJson)
            assertTrue("Expected import success, got: ${importResult.exceptionOrNull()}", importResult.isSuccess)
            assertEquals(
                "1234567890-webtest.apps.googleusercontent.com",
                com.example.core.getRuntimeGoogleWebClientId(fakeCtx)
            )
            assertTrue(com.google.firebase.FirebaseApp.getApps(fakeCtx).isNotEmpty())
            assertEquals(null, com.example.core.lastFirebaseInitDiagnostic)
        } finally {
            com.google.firebase.FirebaseApp.getApps(fakeCtx).toList().forEach { runCatching { it.delete() } }
            fakeCtx.getSharedPreferences("asu_runtime_google_services", android.content.Context.MODE_PRIVATE)
                .edit()
                .clear()
                .commit()
            com.example.core.ensureFirebaseAppInitialized(realCtx)
        }
    }

    @Test
    fun `app check uses recaptcha on real debug devices without intent debug token`() {
        org.junit.Assert.assertFalse(
            com.example.core.shouldUseDebugAppCheckProvider(
                isDebugBuild = true,
                hasIntentDebugToken = false,
                hasPersistedExplicitDebugToken = false,
                hasRecaptchaSiteKey = true,
                isRobolectric = false
            )
        )
        assertTrue(
            com.example.core.shouldUseDebugAppCheckProvider(
                isDebugBuild = true,
                hasIntentDebugToken = true,
                hasPersistedExplicitDebugToken = false,
                hasRecaptchaSiteKey = true,
                isRobolectric = false
            )
        )
        assertTrue(
            com.example.core.shouldUseDebugAppCheckProvider(
                isDebugBuild = true,
                hasIntentDebugToken = false,
                hasPersistedExplicitDebugToken = true,
                hasRecaptchaSiteKey = true,
                isRobolectric = false
            )
        )
        org.junit.Assert.assertFalse(
            com.example.core.shouldUseDebugAppCheckProvider(
                isDebugBuild = false,
                hasIntentDebugToken = true,
                hasPersistedExplicitDebugToken = true,
                hasRecaptchaSiteKey = true,
                isRobolectric = false
            )
        )
    }
}



