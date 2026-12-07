package com.example.core

import android.content.Context
import android.content.Intent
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

@Volatile
private var appCheckInstalled = false

@Volatile
var lastFirebaseInitDiagnostic: String? = null
    private set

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

    // Fallback for OEM ROMs / Dual-App / Work-Profile where Play Services'
    // StringResourceValueReader resolves the wrong package for google_app_id.
    val appId = readPackageStringRes(appContext, "google_app_id")
    val apiKey = readPackageStringRes(appContext, "google_api_key")
    val projectId = readPackageStringRes(appContext, "project_id")
    if (!appId.isNullOrBlank() && !apiKey.isNullOrBlank()) {
        val optionsBuilder = FirebaseOptions.Builder()
            .setApplicationId(appId)
            .setApiKey(apiKey)
        if (!projectId.isNullOrBlank()) {
            optionsBuilder.setProjectId(projectId)
        }
        readPackageStringRes(appContext, "gcm_defaultSenderId")?.let {
            optionsBuilder.setGcmSenderId(it)
        }
        readPackageStringRes(appContext, "google_storage_bucket")?.let {
            optionsBuilder.setStorageBucket(it)
        }
        val fallbackAttempt = runCatching {
            FirebaseApp.initializeApp(appContext, optionsBuilder.build())
        }
        if (fallbackAttempt.getOrNull() != null || FirebaseApp.getApps(appContext).isNotEmpty()) {
            lastFirebaseInitDiagnostic = null
            Log.i(TAG, "FirebaseApp initialized via package resource fallback.")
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

        if (BuildConfig.DEBUG) {
            val debugToken = runCatching { intent?.getStringExtra(DEBUG_TOKEN_EXTRA) }.getOrNull()

            if (!debugToken.isNullOrEmpty()) {
                val persistenceKey = FirebaseApp.getInstance().persistenceKey
                val prefs = appContext.getSharedPreferences(
                    "$DEBUG_STORE_PREFIX$persistenceKey",
                    Context.MODE_PRIVATE
                )
                prefs.edit()
                    .putString(DEBUG_SECRET_KEY, debugToken)
                    .commit()
                Log.d(TAG, "App Check debug secret configured successfully.")
            } else {
                Log.w(TAG, "No debug token found in Intent extra.")
            }

            FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                DebugAppCheckProviderFactory.getInstance()
            )
            appCheckInstalled = true
            Log.d(TAG, "DebugAppCheckProviderFactory installed.")
        } else {
            val resId = appContext.resources.getIdentifier(
                RECAPTCHA_SITE_KEY_RES,
                "string",
                appContext.packageName
            )
            if (resId != 0) {
                val siteKey = appContext.getString(resId)
                if (siteKey.isNotBlank()) {
                    FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                        RecaptchaAppCheckProviderFactory.getInstance(siteKey)
                    )
                    appCheckInstalled = true
                    Log.d(TAG, "RecaptchaAppCheckProviderFactory installed.")
                } else {
                    Log.e(TAG, "recaptcha_site_key resource string is blank.")
                }
            } else {
                Log.e(TAG, "recaptcha_site_key string resource not found in package.")
            }
        }
    } catch (t: Throwable) {
        lastFirebaseInitDiagnostic = t.localizedMessage ?: t.javaClass.simpleName
        Log.e(TAG, "Failed to initialize Firebase App Check", t)
    }
}
