package com.example.core

import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.example.BuildConfig
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory
import com.google.firebase.appcheck.recaptcha.RecaptchaAppCheckProviderFactory

private const val TAG = "AppCheckInit"

private const val DEBUG_TOKEN_EXTRA = "FIREBASE_APPCHECK_DEBUG_TOKEN"
private const val DEBUG_STORE_PREFIX = "com.google.firebase.appcheck.debug.store."
private const val DEBUG_SECRET_KEY = "com.google.firebase.appcheck.debug.DEBUG_SECRET"
private const val RECAPTCHA_SITE_KEY_RES = "recaptcha_site_key"

private const val RUNTIME_GS_PREFS = "asu_runtime_google_services"
private const val KEY_GS_APP_ID = "google_app_id"
private const val KEY_GS_API_KEY = "google_api_key"
private const val KEY_GS_PROJECT_ID = "project_id"
private const val KEY_GS_SENDER_ID = "gcm_defaultSenderId"
private const val KEY_GS_STORAGE_BUCKET = "google_storage_bucket"
private const val KEY_GS_WEB_CLIENT_ID = "default_web_client_id"
private const val KEY_EXPLICIT_DEBUG_TOKEN_SET = "explicit_appcheck_debug_token_set"

data class ParsedGoogleServicesConfig(
    val packageName: String,
    val appId: String,
    val apiKey: String,
    val projectId: String?,
    val gcmSenderId: String?,
    val storageBucket: String?,
    val webClientId: String?
)

@Volatile
private var appCheckInstalled = false

@Volatile
var lastFirebaseInitDiagnostic: String? = null
    private set

fun parseGoogleServicesJson(
    rawJson: String,
    targetPackageName: String = BuildConfig.APPLICATION_ID
): ParsedGoogleServicesConfig? {
    return runCatching {
        val root = org.json.JSONObject(rawJson)
        val projectInfo = root.optJSONObject("project_info")
        val projectId = projectInfo?.optString("project_id")?.trim()?.takeIf { it.isNotEmpty() }
        val projectNumber = projectInfo?.optString("project_number")?.trim()?.takeIf { it.isNotEmpty() }
        val storageBucket = projectInfo?.optString("storage_bucket")?.trim()?.takeIf { it.isNotEmpty() }
        val clients = root.optJSONArray("client") ?: return@runCatching null

        var matchedClient: org.json.JSONObject? = null
        var fallbackClient: org.json.JSONObject? = null
        for (i in 0 until clients.length()) {
            val client = clients.optJSONObject(i) ?: continue
            if (fallbackClient == null) fallbackClient = client
            val pkg = client.optJSONObject("client_info")
                ?.optJSONObject("android_client_info")
                ?.optString("package_name")
                ?.trim()
            if (pkg.equals(targetPackageName, ignoreCase = true)) {
                matchedClient = client
                break
            }
        }
        val chosen = matchedClient ?: fallbackClient ?: return@runCatching null
        val clientInfo = chosen.optJSONObject("client_info")
        val pkg = clientInfo?.optJSONObject("android_client_info")
            ?.optString("package_name")?.trim().orEmpty()
        val appId = clientInfo?.optString("mobilesdk_app_id")?.trim().orEmpty()

        val apiKeys = chosen.optJSONArray("api_key")
        var apiKey = ""
        if (apiKeys != null) {
            for (i in 0 until apiKeys.length()) {
                val key = apiKeys.optJSONObject(i)?.optString("current_key")?.trim().orEmpty()
                if (key.isNotEmpty()) {
                    apiKey = key
                    break
                }
            }
        }
        if (appId.isBlank() || apiKey.isBlank()) return@runCatching null

        var webClientId: String? = null
        val oauthClients = chosen.optJSONArray("oauth_client")
        if (oauthClients != null) {
            for (i in 0 until oauthClients.length()) {
                val oc = oauthClients.optJSONObject(i) ?: continue
                if (oc.optInt("client_type") == 3) {
                    val cid = oc.optString("client_id").trim()
                    if (cid.isNotEmpty()) {
                        webClientId = cid
                        break
                    }
                }
            }
        }
        if (webClientId == null) {
            val otherClients = chosen.optJSONObject("services")
                ?.optJSONObject("appinvite_service")
                ?.optJSONArray("other_platform_oauth_client")
            if (otherClients != null) {
                for (i in 0 until otherClients.length()) {
                    val oc = otherClients.optJSONObject(i) ?: continue
                    if (oc.optInt("client_type") == 3) {
                        val cid = oc.optString("client_id").trim()
                        if (cid.isNotEmpty()) {
                            webClientId = cid
                            break
                        }
                    }
                }
            }
        }

        ParsedGoogleServicesConfig(
            packageName = pkg,
            appId = appId,
            apiKey = apiKey,
            projectId = projectId,
            gcmSenderId = projectNumber,
            storageBucket = storageBucket,
            webClientId = webClientId
        )
    }.getOrNull()
}

fun getRuntimeGoogleWebClientId(context: Context): String? {
    val appContext = context.applicationContext ?: context
    return runCatching {
        appContext.getSharedPreferences(RUNTIME_GS_PREFS, Context.MODE_PRIVATE)
            .getString(KEY_GS_WEB_CLIENT_ID, null)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }.getOrNull()
}

@Synchronized
fun importGoogleServicesJson(context: Context, rawJson: String): Result<String> {
    val appContext = context.applicationContext ?: context
    val parsed = parseGoogleServicesJson(rawJson, appContext.packageName)
        ?: return Result.failure(IllegalArgumentException("File bukan format google-services.json yang valid."))
    if (parsed.packageName.isNotBlank() && !parsed.packageName.equals(appContext.packageName, ignoreCase = true)) {
        return Result.failure(
            IllegalArgumentException(
                "google-services.json tidak berisi package ${appContext.packageName} (ditemukan ${parsed.packageName})."
            )
        )
    }

    appContext.getSharedPreferences(RUNTIME_GS_PREFS, Context.MODE_PRIVATE)
        .edit()
        .putString(KEY_GS_APP_ID, parsed.appId)
        .putString(KEY_GS_API_KEY, parsed.apiKey)
        .putString(KEY_GS_PROJECT_ID, parsed.projectId.orEmpty())
        .putString(KEY_GS_SENDER_ID, parsed.gcmSenderId.orEmpty())
        .putString(KEY_GS_STORAGE_BUCKET, parsed.storageBucket.orEmpty())
        .putString(KEY_GS_WEB_CLIENT_ID, parsed.webClientId.orEmpty())
        .commit()

    val ok = ensureFirebaseAppInitialized(appContext)
    return if (ok) {
        runCatching { ensureAppCheckConfiguredIfUnset(appContext) }
        val proj = parsed.projectId ?: parsed.packageName
        Result.success("Konfigurasi Firebase ($proj) berhasil dimuat. Silakan ketuk Masuk dengan Google.")
    } else {
        Result.failure(
            IllegalStateException(
                lastFirebaseInitDiagnostic ?: "Gagal menginisialisasi Firebase dari file yang dipilih."
            )
        )
    }
}

private fun readPackageStringRes(context: Context, name: String): String? {
    val candidatePackages = listOfNotNull(
        context.packageName,
        context.applicationContext?.packageName,
        BuildConfig.APPLICATION_ID,
        "com.example"
    ).distinct()
    for (pkg in candidatePackages) {
        val resId = context.resources.getIdentifier(name, "string", pkg)
        if (resId != 0) {
            val value = runCatching { context.getString(resId).trim() }
                .getOrNull()
                ?.takeIf { it.isNotEmpty() }
            if (value != null) return value
        }
    }
    return null
}

@Synchronized
fun ensureFirebaseAppInitialized(context: Context): Boolean {
    val appContext = context.applicationContext ?: context
    val existingApps = runCatching { FirebaseApp.getApps(appContext) }.getOrNull()
    if (!existingApps.isNullOrEmpty()) {
        lastFirebaseInitDiagnostic = null
        return true
    }

    val standardAttempt = runCatching { FirebaseApp.initializeApp(appContext) }
    val afterStandard = runCatching { FirebaseApp.getApps(appContext) }.getOrNull()
    if (standardAttempt.getOrNull() != null || !afterStandard.isNullOrEmpty()) {
        lastFirebaseInitDiagnostic = null
        return true
    }

    // Fallback for OEM ROMs / Dual-App / Work-Profile OR runtime-imported google-services.json
    val prefs = runCatching {
        appContext.getSharedPreferences(RUNTIME_GS_PREFS, Context.MODE_PRIVATE)
    }.getOrNull()
    val appId = readPackageStringRes(appContext, "google_app_id")
        ?: prefs?.getString(KEY_GS_APP_ID, null)?.trim()?.takeIf { it.isNotEmpty() }
    val apiKey = readPackageStringRes(appContext, "google_api_key")
        ?: prefs?.getString(KEY_GS_API_KEY, null)?.trim()?.takeIf { it.isNotEmpty() }
    val projectId = readPackageStringRes(appContext, "project_id")
        ?: prefs?.getString(KEY_GS_PROJECT_ID, null)?.trim()?.takeIf { it.isNotEmpty() }
    val senderId = readPackageStringRes(appContext, "gcm_defaultSenderId")
        ?: prefs?.getString(KEY_GS_SENDER_ID, null)?.trim()?.takeIf { it.isNotEmpty() }
    val storageBucket = readPackageStringRes(appContext, "google_storage_bucket")
        ?: prefs?.getString(KEY_GS_STORAGE_BUCKET, null)?.trim()?.takeIf { it.isNotEmpty() }

    if (!appId.isNullOrBlank() && !apiKey.isNullOrBlank()) {
        val optionsBuilder = FirebaseOptions.Builder()
            .setApplicationId(appId)
            .setApiKey(apiKey)
        if (!projectId.isNullOrBlank()) {
            optionsBuilder.setProjectId(projectId)
        }
        if (!senderId.isNullOrBlank()) {
            optionsBuilder.setGcmSenderId(senderId)
        }
        if (!storageBucket.isNullOrBlank()) {
            optionsBuilder.setStorageBucket(storageBucket)
        }
        val fallbackAttempt = runCatching {
            FirebaseApp.initializeApp(appContext, optionsBuilder.build())
        }
        if (fallbackAttempt.getOrNull() != null || FirebaseApp.getApps(appContext).isNotEmpty()) {
            lastFirebaseInitDiagnostic = null
            Log.i(TAG, "FirebaseApp initialized via package/runtime fallback.")
            return true
        }
        val fbErr = fallbackAttempt.exceptionOrNull()?.localizedMessage
        lastFirebaseInitDiagnostic = "fallback_failed:${fbErr ?: "unknown"}"
        Log.e(TAG, "Fallback FirebaseApp initialization failed: $fbErr")
        return false
    }

    val stdErr = standardAttempt.exceptionOrNull()?.localizedMessage
    lastFirebaseInitDiagnostic = buildString {
        append("missing_google_services_resources")
        append(" (pkg=${appContext.packageName}, appId=${appId != null}, apiKey=${apiKey != null})")
        if (!stdErr.isNullOrBlank()) append(" ($stdErr)")
    }
    Log.e(TAG, "FirebaseApp initialization returned null; google_app_id/apiKey missing for ${appContext.packageName}")
    return false
}

@Synchronized
fun ensureAppCheckConfiguredIfUnset(context: Context) {
    val appContext = context.applicationContext ?: context
    val firebaseReady = runCatching { ensureFirebaseAppInitialized(appContext) }.getOrDefault(false)
    if (!appCheckInstalled && firebaseReady) {
        configureAppCheck(appContext, null)
    }
}

private fun isRobolectricRuntime(): Boolean =
    Build.FINGERPRINT.equals("robolectric", ignoreCase = true) ||
        runCatching { Class.forName("org.robolectric.Robolectric") != null }.getOrDefault(false)

internal fun shouldUseDebugAppCheckProvider(
    isDebugBuild: Boolean,
    hasIntentDebugToken: Boolean,
    hasPersistedExplicitDebugToken: Boolean,
    hasRecaptchaSiteKey: Boolean,
    isRobolectric: Boolean = isRobolectricRuntime()
): Boolean {
    if (!isDebugBuild) return false
    if (hasIntentDebugToken || hasPersistedExplicitDebugToken) return true
    if (isRobolectric) return true
    return !hasRecaptchaSiteKey
}

@Synchronized
fun configureAppCheck(context: Context, intent: Intent?) {
    val appContext = context.applicationContext ?: context
    try {
        if (!ensureFirebaseAppInitialized(appContext)) {
            return
        }
        if (appCheckInstalled && intent?.hasExtra(DEBUG_TOKEN_EXTRA) != true) {
            return
        }

        val firebaseApp = FirebaseApp.getApps(appContext).firstOrNull() ?: return
        val appCheck = runCatching { FirebaseAppCheck.getInstance(firebaseApp) }.getOrNull() ?: run {
            Log.w(TAG, "FirebaseAppCheck instance unavailable for ${firebaseApp.name}; skipping App Check.")
            return
        }

        val runtimePrefs = appContext.getSharedPreferences(RUNTIME_GS_PREFS, Context.MODE_PRIVATE)
        val debugToken = runCatching { intent?.getStringExtra(DEBUG_TOKEN_EXTRA)?.trim() }.getOrNull()
        val hasIntentToken = !debugToken.isNullOrEmpty()

        if (BuildConfig.DEBUG && hasIntentToken) {
            val persistenceKey = firebaseApp.persistenceKey
            val prefs = appContext.getSharedPreferences(
                "$DEBUG_STORE_PREFIX$persistenceKey",
                Context.MODE_PRIVATE
            )
            prefs.edit()
                .putString(DEBUG_SECRET_KEY, debugToken)
                .commit()
            runtimePrefs.edit()
                .putBoolean(KEY_EXPLICIT_DEBUG_TOKEN_SET, true)
                .commit()
            Log.d(TAG, "App Check debug secret configured successfully.")
        }

        val hasPersistedExplicitToken = runtimePrefs.getBoolean(KEY_EXPLICIT_DEBUG_TOKEN_SET, false)
        val siteKey = readPackageStringRes(appContext, RECAPTCHA_SITE_KEY_RES)

        val useDebugProvider = shouldUseDebugAppCheckProvider(
            isDebugBuild = BuildConfig.DEBUG,
            hasIntentDebugToken = hasIntentToken,
            hasPersistedExplicitDebugToken = hasPersistedExplicitToken,
            hasRecaptchaSiteKey = !siteKey.isNullOrBlank()
        )

        if (useDebugProvider) {
            if (!hasIntentToken) {
                Log.w(TAG, "Using DebugAppCheckProviderFactory without Intent debug token extra.")
            }
            appCheck.installAppCheckProviderFactory(
                DebugAppCheckProviderFactory.getInstance()
            )
            appCheckInstalled = true
            Log.d(TAG, "DebugAppCheckProviderFactory installed.")
        } else if (!siteKey.isNullOrBlank()) {
            appCheck.installAppCheckProviderFactory(
                RecaptchaAppCheckProviderFactory.getInstance(siteKey)
            )
            appCheckInstalled = true
            Log.d(TAG, "RecaptchaAppCheckProviderFactory installed.")
        } else {
            Log.e(TAG, "recaptcha_site_key string resource not found or blank in package.")
        }
    } catch (t: Throwable) {
        Log.w(TAG, "Failed to initialize Firebase App Check", t)
    }
}
