package com.example.data

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.util.Log
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialInterruptedException
import androidx.credentials.exceptions.GetCredentialProviderConfigurationException
import androidx.credentials.exceptions.GetCredentialUnsupportedException
import androidx.credentials.exceptions.NoCredentialException
import com.example.core.ensureFirebaseAppInitialized
import com.example.core.lastFirebaseInitDiagnostic
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.OAuthProvider
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

sealed interface AuthUiState {
    data object Idle : AuthUiState
    data object Loading : AuthUiState
    data class SignedIn(
        val uid: String,
        val email: String?,
        val displayName: String?
    ) : AuthUiState
    data class Error(val message: String) : AuthUiState
}

tailrec fun Context?.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

class GoogleAuthManager(private val appContext: Context) {
    private val credentialManager: CredentialManager? by lazy {
        runCatching { CredentialManager.create(appContext) }.getOrNull()
    }
    private val authMutex = Mutex()

    private val _authState = MutableStateFlow<AuthUiState>(readInitialAuthState())
    val authState: StateFlow<AuthUiState> = _authState.asStateFlow()

    private fun readInitialAuthState(): AuthUiState {
        return runCatching {
            if (!ensureFirebaseAppInitialized(appContext)) return AuthUiState.Idle
            Firebase.auth.currentUser?.let {
                AuthUiState.SignedIn(it.uid, it.email, it.displayName)
            } ?: AuthUiState.Idle
        }.getOrDefault(AuthUiState.Idle)
    }

    fun refreshCurrentUser(): FirebaseUser? {
        val user = runCatching {
            if (!ensureFirebaseAppInitialized(appContext)) null else Firebase.auth.currentUser
        }.getOrNull()
        _authState.value = if (user != null) {
            AuthUiState.SignedIn(user.uid, user.email, user.displayName)
        } else if (_authState.value is AuthUiState.SignedIn) {
            AuthUiState.Idle
        } else {
            _authState.value
        }
        return user
    }

    fun clearError() {
        if (_authState.value is AuthUiState.Error) {
            val user = runCatching {
                if (!ensureFirebaseAppInitialized(appContext)) null else Firebase.auth.currentUser
            }.getOrNull()
            _authState.value = if (user != null) {
                AuthUiState.SignedIn(user.uid, user.email, user.displayName)
            } else {
                AuthUiState.Idle
            }
        }
    }

    suspend fun attemptAutoSignIn(activityContext: Context): Result<FirebaseUser?> {
        if (!ensureFirebaseAppInitialized(appContext)) {
            return Result.success(null)
        }
        val existing = runCatching { Firebase.auth.currentUser }.getOrNull()
        if (existing != null) {
            _authState.value = AuthUiState.SignedIn(existing.uid, existing.email, existing.displayName)
            return Result.success(existing)
        }

        // Complete any pending browser OAuth sign-in if the OS recreated MainActivity during redirect
        val pendingTask = runCatching { Firebase.auth.pendingAuthResult }.getOrNull()
        if (pendingTask != null) {
            val pendingUser = runCatching { pendingTask.awaitTask().user }.getOrNull()
            if (pendingUser != null) {
                _authState.value = AuthUiState.SignedIn(
                    pendingUser.uid,
                    pendingUser.email,
                    pendingUser.displayName
                )
                return Result.success(pendingUser)
            }
        }

        val activity = activityContext.findActivity() ?: return Result.success(null)
        val cm = credentialManager ?: return Result.success(null)
        val serverClientId = resolveDefaultWebClientId(activity)
        if (serverClientId.isBlank()) {
            return Result.success(null)
        }

        return authMutex.withLock {
            val latestUser = runCatching { Firebase.auth.currentUser }.getOrNull()
            if (latestUser != null) {
                _authState.value = AuthUiState.SignedIn(latestUser.uid, latestUser.email, latestUser.displayName)
                return@withLock Result.success(latestUser)
            }
            try {
                val googleIdOption = GetGoogleIdOption.Builder()
                    .setFilterByAuthorizedAccounts(true)
                    .setServerClientId(serverClientId)
                    .setAutoSelectEnabled(true)
                    .build()

                val request = GetCredentialRequest.Builder()
                    .addCredentialOption(googleIdOption)
                    .build()

                val result = cm.getCredential(
                    request = request,
                    context = activity
                )
                val credential = result.credential
                if (credential is CustomCredential &&
                    credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
                ) {
                    val googleIdTokenCredential = GoogleIdTokenCredential.createFrom(credential.data)
                    val authCredential = GoogleAuthProvider.getCredential(googleIdTokenCredential.idToken, null)
                    val authResult = Firebase.auth.signInWithCredential(authCredential).awaitTask()
                    val user = authResult.user
                    if (user != null) {
                        _authState.value = AuthUiState.SignedIn(user.uid, user.email, user.displayName)
                    }
                    Result.success(user)
                } else {
                    Result.success(null)
                }
            } catch (e: GetCredentialCancellationException) {
                Log.w("GoogleAuthManager", "Silent auto sign-in cancelled", e)
                Result.success(null)
            } catch (e: NoCredentialException) {
                Log.d("GoogleAuthManager", "No previously authorized Google credential for auto sign-in")
                Result.success(null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("GoogleAuthManager", "Silent auto sign-in skipped", e)
                Result.success(null)
            }
        }
    }

    suspend fun signInWithGoogle(activityContext: Context): Result<FirebaseUser> {
        if (!ensureFirebaseAppInitialized(appContext)) {
            val diag = lastFirebaseInitDiagnostic?.let { " ($it)" }.orEmpty()
            val msg = "Firebase belum terkonfigurasi di APK ini$diag. Pastikan app/google-services.json (atau GitHub Secret GOOGLE_SERVICES_JSON) aktif saat build."
            _authState.value = AuthUiState.Error(msg)
            return Result.failure(IllegalStateException(msg))
        }

        val activity = activityContext.findActivity()
        if (activity == null) {
            val msg = "Gagal membuka halaman login Google dari konteks ini."
            _authState.value = AuthUiState.Error(msg)
            return Result.failure(IllegalStateException(msg))
        }

        val cm = credentialManager
        val serverClientId = resolveDefaultWebClientId(activity)
        if (cm == null || serverClientId.isBlank()) {
            Log.w("GoogleAuthManager", "CredentialManager/serverClientId unavailable; falling back to Browser OAuth.")
            return signInWithGoogleViaBrowser(activity)
        }

        return authMutex.withLock {
            _authState.value = AuthUiState.Loading
            try {
                val signInWithGoogleOption = GetSignInWithGoogleOption.Builder(serverClientId)
                    .build()
                val primaryRequest = GetCredentialRequest.Builder()
                    .addCredentialOption(signInWithGoogleOption)
                    .build()

                val credential = try {
                    cm.getCredential(request = primaryRequest, context = activity).credential
                } catch (primaryErr: Exception) {
                    if (primaryErr is CancellationException) {
                        throw primaryErr
                    }
                    val shouldRetryWithGoogleIdOption = primaryErr is NoCredentialException ||
                        primaryErr is GetCredentialInterruptedException ||
                        primaryErr is GetCredentialProviderConfigurationException ||
                        primaryErr is GetCredentialUnsupportedException
                    if (!shouldRetryWithGoogleIdOption) {
                        throw primaryErr
                    }
                    Log.w(
                        "GoogleAuthManager",
                        "GetSignInWithGoogleOption failed (${primaryErr.javaClass.simpleName}); retrying with GetGoogleIdOption",
                        primaryErr
                    )
                    val googleIdOption = GetGoogleIdOption.Builder()
                        .setFilterByAuthorizedAccounts(false)
                        .setServerClientId(serverClientId)
                        .setAutoSelectEnabled(false)
                        .build()
                    val fallbackRequest = GetCredentialRequest.Builder()
                        .addCredentialOption(googleIdOption)
                        .build()
                    cm.getCredential(request = fallbackRequest, context = activity).credential
                }

                if (credential is CustomCredential &&
                    credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
                ) {
                    val googleIdTokenCredential = GoogleIdTokenCredential.createFrom(credential.data)
                    val firebaseCredential = GoogleAuthProvider.getCredential(googleIdTokenCredential.idToken, null)
                    val authResult = Firebase.auth.signInWithCredential(firebaseCredential).awaitTask()
                    val user = authResult.user
                        ?: throw IllegalStateException("Akun Google berhasil dipilih, tetapi sesi Firebase kosong.")
                    _authState.value = AuthUiState.SignedIn(user.uid, user.email, user.displayName)
                    Result.success(user)
                } else {
                    val msg = "Tipe kredensial yang dipilih bukan akun Google."
                    _authState.value = AuthUiState.Error(msg)
                    Result.failure(IllegalStateException(msg))
                }
            } catch (e: GetCredentialCancellationException) {
                Log.w("GoogleAuthManager", "Google Sign-In cancelled/interrupted: ${e.message}", e)
                _authState.value = AuthUiState.Error(
                    "Pemilihan akun Google terputus sebelum masuk (sering terjadi di POCO/MIUI jika jendela pop-up latar belakang dibatasi atau Google Play Services membatalkan sesi). Coba lagi, atau ketuk 'Login Google via Browser' di bawah."
                )
                Result.failure(e)
            } catch (e: NoCredentialException) {
                Log.w("GoogleAuthManager", "NoCredentialException; trying Browser OAuth fallback", e)
                signInWithGoogleViaBrowserInternal(activity)
            } catch (e: GetCredentialProviderConfigurationException) {
                Log.w("GoogleAuthManager", "ProviderConfigurationException; trying Browser OAuth fallback", e)
                signInWithGoogleViaBrowserInternal(activity)
            } catch (e: GetCredentialUnsupportedException) {
                Log.w("GoogleAuthManager", "CredentialUnsupportedException; trying Browser OAuth fallback", e)
                signInWithGoogleViaBrowserInternal(activity)
            } catch (e: GetCredentialInterruptedException) {
                Log.w("GoogleAuthManager", "CredentialInterruptedException; trying Browser OAuth fallback", e)
                signInWithGoogleViaBrowserInternal(activity)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("GoogleAuthManager", "Google Sign-In failed", e)
                val friendly = mapFriendlySignInError(e)
                _authState.value = AuthUiState.Error(friendly)
                Result.failure(e)
            }
        }
    }

    suspend fun signInWithGoogleViaBrowser(activityContext: Context): Result<FirebaseUser> {
        if (!ensureFirebaseAppInitialized(appContext)) {
            val diag = lastFirebaseInitDiagnostic?.let { " ($it)" }.orEmpty()
            val msg = "Firebase belum terkonfigurasi di APK ini$diag."
            _authState.value = AuthUiState.Error(msg)
            return Result.failure(IllegalStateException(msg))
        }
        val activity = activityContext.findActivity()
        if (activity == null) {
            val msg = "Gagal membuka browser login Google dari konteks ini."
            _authState.value = AuthUiState.Error(msg)
            return Result.failure(IllegalStateException(msg))
        }
        return authMutex.withLock {
            _authState.value = AuthUiState.Loading
            signInWithGoogleViaBrowserInternal(activity)
        }
    }

    private suspend fun signInWithGoogleViaBrowserInternal(activity: Activity): Result<FirebaseUser> {
        return try {
            val provider = OAuthProvider.newBuilder("google.com")
                .addCustomParameter("prompt", "select_account")
                .build()
            val pendingTask = runCatching { Firebase.auth.pendingAuthResult }.getOrNull()
            val authResult = if (pendingTask != null) {
                pendingTask.awaitTask()
            } else {
                Firebase.auth.startActivityForSignInWithProvider(activity, provider).awaitTask()
            }
            val user = authResult.user
                ?: throw IllegalStateException("Login Google selesai, tetapi sesi Firebase kosong.")
            _authState.value = AuthUiState.SignedIn(user.uid, user.email, user.displayName)
            Result.success(user)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("GoogleAuthManager", "Browser Google OAuth failed", e)
            val friendly = mapFriendlySignInError(e, isBrowserFallback = true)
            _authState.value = AuthUiState.Error(friendly)
            Result.failure(e)
        }
    }

    private fun mapFriendlySignInError(e: Exception, isBrowserFallback: Boolean = false): String {
        val msg = e.message.orEmpty()
        return when {
            msg.contains("Developer error", ignoreCase = true) ||
                msg.contains("10:", ignoreCase = true) ->
                "Gagal login Google (Developer Error 10): SHA-1 sertifikat APK belum cocok dengan project Firebase. Pastikan menggunakan APK dari AI Studio atau keystore yang terdaftar."
            msg.contains("16:", ignoreCase = true) ||
                msg.contains("temporarily blocked", ignoreCase = true) ||
                msg.contains("Too many canceled", ignoreCase = true) ||
                msg.contains("reauth", ignoreCase = true) ->
                "Google Play Services membatasi sementara dialog akun (Error 16 / Cooldown). Ketuk 'Login Google via Browser' di bawah agar bisa langsung masuk."
            msg.contains("Token used too early", ignoreCase = true) ||
                msg.contains("expired", ignoreCase = true) ||
                msg.contains("invalid-credential", ignoreCase = true) ->
                "Token login Google ditolak karena selisih waktu. Aktifkan 'Tanggal & Waktu Otomatis' di pengaturan HP lalu coba lagi."
            msg.contains("network", ignoreCase = true) ||
                msg.contains("Unable to resolve host", ignoreCase = true) ||
                msg.contains("timeout", ignoreCase = true) ->
                "Koneksi internet bermasalah saat menghubungi server Google/Firebase. Cek jaringan atau matikan DNS/VPN pemblokir lalu coba lagi."
            isBrowserFallback ->
                "Login Google via Browser gagal: ${e.localizedMessage ?: "Pastikan Chrome/browser aktif lalu coba lagi."}"
            else ->
                "Login Google gagal (${e.javaClass.simpleName}): ${e.localizedMessage ?: "Coba tombol 'Login Google via Browser' di bawah."}"
        }
    }

    suspend fun signOut(onBeforeFirebaseSignOut: suspend () -> Unit = {}) {
        withContext(NonCancellable) {
            runCatching { onBeforeFirebaseSignOut() }
            runCatching {
                credentialManager?.clearCredentialState(ClearCredentialStateRequest())
            }
            runCatching { Firebase.auth.signOut() }
            _authState.value = AuthUiState.Idle
        }
    }

    private fun resolveDefaultWebClientId(context: Context): String {
        val fromRes = runCatching {
            @Suppress("DiscouragedApi")
            val resId = context.resources.getIdentifier(
                "default_web_client_id",
                "string",
                context.packageName
            )
            if (resId != 0) context.getString(resId) else ""
        }.getOrNull().orEmpty()
        if (fromRes.isNotBlank()) return fromRes
        return com.example.core.getRuntimeGoogleWebClientId(context).orEmpty()
    }
}
