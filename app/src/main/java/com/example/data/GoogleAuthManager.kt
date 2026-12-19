package com.example.data

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.example.core.ensureFirebaseAppInitialized
import com.example.core.lastFirebaseInitDiagnostic
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInClient
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.auth.api.signin.GoogleSignInStatusCodes
import com.google.android.gms.common.api.ApiException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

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
    @Volatile
    private var credManCancellationCount: Int = 0

    private val _authState = MutableStateFlow<AuthUiState>(readInitialAuthState())
    val authState: StateFlow<AuthUiState> = _authState.asStateFlow()

    private fun shouldPreferClassicGoogleSignIn(): Boolean =
        Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2

    internal fun shouldFallbackToClassicAfterCredManCancel(
        errorMessage: String?,
        hasLegacyLauncher: Boolean
    ): Boolean {
        if (!hasLegacyLauncher) return false
        if (credManCancellationCount >= 1) return true
        val lower = errorMessage.orEmpty().lowercase()
        return lower.contains("16") ||
            lower.contains("blocked") ||
            lower.contains("temporarily") ||
            lower.contains("failed") ||
            lower.contains("error") ||
            lower.contains("unavailable") ||
            lower.contains("no credential") ||
            lower.contains("developer")
    }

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

        val activity = activityContext.findActivity() ?: return Result.success(null)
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

            if (shouldPreferClassicGoogleSignIn()) {
                return@withLock attemptClassicSilentSignIn(activity, serverClientId)
            }

            val cm = credentialManager ?: return@withLock attemptClassicSilentSignIn(activity, serverClientId)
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
                    val user = signInFirebaseWithGoogleIdToken(googleIdTokenCredential.idToken)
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

    @Suppress("DEPRECATION")
    private suspend fun attemptClassicSilentSignIn(
        activity: Activity,
        serverClientId: String
    ): Result<FirebaseUser?> {
        return try {
            val last = GoogleSignIn.getLastSignedInAccount(activity)
            val idToken = last?.idToken
            if (!idToken.isNullOrBlank()) {
                val user = signInFirebaseWithGoogleIdToken(idToken)
                return Result.success(user)
            }
            if (last == null) {
                return Result.success(null)
            }
            val client = buildGoogleSignInClient(activity, serverClientId) ?: return Result.success(null)
            val account = client.silentSignIn().awaitTask()
            val refreshedToken = account.idToken
            if (!refreshedToken.isNullOrBlank()) {
                val user = signInFirebaseWithGoogleIdToken(refreshedToken)
                Result.success(user)
            } else {
                Result.success(null)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d("GoogleAuthManager", "Classic silent sign-in skipped: ${e.message}")
            Result.success(null)
        }
    }

    /**
     * Initiates Google Sign-In.
     * - On Android 12 and below (API <= 32, including Android 10/11/12 & MIUI/POCO), launches
     *   native GoogleSignInClient picker directly via [onLaunchLegacySignInIntent].
     * - On Android 13+, uses Credential Manager (GetSignInWithGoogleOption) and automatically falls
     *   back to native GoogleSignInClient if Credential Manager fails or is restricted.
     */
    suspend fun signInWithGoogle(
        activityContext: Context,
        onLaunchLegacySignInIntent: ((Intent) -> Unit)? = null
    ): Result<FirebaseUser?> {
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

        val serverClientId = resolveDefaultWebClientId(activity)
        if (serverClientId.isBlank()) {
            val msg = "Konfigurasi Google Client ID belum tersedia. Pastikan google-services.json aktif saat build APK."
            _authState.value = AuthUiState.Error(msg)
            return Result.failure(IllegalStateException(msg))
        }

        val cm = credentialManager
        if ((shouldPreferClassicGoogleSignIn() || credManCancelledForceClassic() || cm == null) &&
            onLaunchLegacySignInIntent != null
        ) {
            return launchClassicGoogleSignIn(activity, serverClientId, onLaunchLegacySignInIntent)
        }
        if (cm == null) {
            val msg = "Layanan Google Sign-In tidak tersedia di perangkat ini."
            _authState.value = AuthUiState.Error(msg)
            return Result.failure(IllegalStateException(msg))
        }

        return authMutex.withLock {
            _authState.value = AuthUiState.Loading
            try {
                val signInWithGoogleOption = GetSignInWithGoogleOption.Builder(serverClientId)
                    .build()
                val primaryRequest = GetCredentialRequest.Builder()
                    .addCredentialOption(signInWithGoogleOption)
                    .build()

                val result = cm.getCredential(request = primaryRequest, context = activity)
                val credential = result.credential
                if (credential is CustomCredential &&
                    credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
                ) {
                    val googleIdTokenCredential = GoogleIdTokenCredential.createFrom(credential.data)
                    val user = signInFirebaseWithGoogleIdToken(googleIdTokenCredential.idToken)
                    Result.success(user)
                } else {
                    val msg = "Tipe kredensial yang dipilih bukan akun Google."
                    _authState.value = AuthUiState.Error(msg)
                    Result.failure(IllegalStateException(msg))
                }
            } catch (e: GetCredentialCancellationException) {
                Log.w(
                    "GoogleAuthManager",
                    "CredentialManager cancelled (count=$credManCancellationCount): ${e.message}",
                    e
                )
                if (shouldFallbackToClassicAfterCredManCancel(e.message, onLaunchLegacySignInIntent != null) &&
                    onLaunchLegacySignInIntent != null
                ) {
                    credManCancellationCount = 0
                    return@withLock launchClassicGoogleSignInLocked(
                        activity = activity,
                        serverClientId = serverClientId,
                        onLaunchLegacySignInIntent = onLaunchLegacySignInIntent
                    )
                }
                credManCancellationCount += 1
                val classicHint = if (onLaunchLegacySignInIntent != null) {
                    " Ketuk Masuk dengan Google lagi untuk otomatis beralih ke pemilih akun klasik."
                } else {
                    " Ketuk Masuk dengan Google untuk mencoba lagi."
                }
                _authState.value = AuthUiState.Error(
                    "Pemilihan akun Google dibatalkan atau terputus dari layanan sistem.$classicHint"
                )
                Result.failure(e)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val shouldFallbackToClassic = onLaunchLegacySignInIntent != null && (
                    e is GetCredentialException ||
                        e.message?.contains("16:", ignoreCase = true) == true ||
                        e.message?.contains("temporarily blocked", ignoreCase = true) == true
                    )
                if (shouldFallbackToClassic && onLaunchLegacySignInIntent != null) {
                    Log.w(
                        "GoogleAuthManager",
                        "CredentialManager failed (${e.javaClass.simpleName}); switching to classic GoogleSignInClient",
                        e
                    )
                    return@withLock launchClassicGoogleSignInLocked(
                        activity = activity,
                        serverClientId = serverClientId,
                        onLaunchLegacySignInIntent = onLaunchLegacySignInIntent
                    )
                }
                Log.e("GoogleAuthManager", "Google Sign-In failed", e)
                _authState.value = AuthUiState.Error(mapFriendlySignInError(e))
                Result.failure(e)
            }
        }
    }

    private suspend fun launchClassicGoogleSignIn(
        activity: Activity,
        serverClientId: String,
        onLaunchLegacySignInIntent: (Intent) -> Unit
    ): Result<FirebaseUser?> = authMutex.withLock {
        _authState.value = AuthUiState.Loading
        launchClassicGoogleSignInLocked(activity, serverClientId, onLaunchLegacySignInIntent)
    }

    @Suppress("DEPRECATION")
    private suspend fun launchClassicGoogleSignInLocked(
        activity: Activity,
        serverClientId: String,
        onLaunchLegacySignInIntent: (Intent) -> Unit
    ): Result<FirebaseUser?> {
        return try {
            val client = buildGoogleSignInClient(activity, serverClientId)
                ?: throw IllegalStateException("Google Play Services Sign-In tidak tersedia.")
            // Clear cached Play Services Google account selection so picker always opens cleanly
            withTimeoutOrNull(1500L) { runCatching { client.signOut().awaitTask() } }
            onLaunchLegacySignInIntent(client.signInIntent)
            Result.success(null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("GoogleAuthManager", "Failed launching classic GoogleSignIn intent", e)
            _authState.value = AuthUiState.Error(mapFriendlySignInError(e))
            Result.failure(e)
        }
    }

    @Suppress("DEPRECATION")
    suspend fun handleLegacyGoogleSignInResult(
        resultCode: Int,
        data: Intent?
    ): Result<FirebaseUser?> {
        return authMutex.withLock {
            if (data == null && resultCode != Activity.RESULT_OK) {
                _authState.value = AuthUiState.Idle
                return@withLock Result.success(null)
            }
            _authState.value = AuthUiState.Loading
            try {
                val task = GoogleSignIn.getSignedInAccountFromIntent(data)
                val account = task.awaitTask()
                val idToken = account.idToken
                if (idToken.isNullOrBlank()) {
                    throw IllegalStateException(
                        "Akun Google dipilih (${account.email ?: "tanpa email"}), tetapi ID Token kosong. Periksa SHA-1 & default_web_client_id di Firebase."
                    )
                }
                val user = signInFirebaseWithGoogleIdToken(idToken)
                Result.success(user)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (e.statusCode == GoogleSignInStatusCodes.SIGN_IN_CANCELLED ||
                    e.statusCode == com.google.android.gms.common.api.CommonStatusCodes.CANCELED
                ) {
                    Log.w("GoogleAuthManager", "Classic Google Sign-In cancelled by user (code=${e.statusCode})")
                    _authState.value = AuthUiState.Idle
                    return@withLock Result.success(null)
                }
                Log.e("GoogleAuthManager", "Classic Google Sign-In ApiException code=${e.statusCode}", e)
                _authState.value = AuthUiState.Error(mapClassicApiException(e))
                Result.failure(e)
            } catch (e: Exception) {
                Log.e("GoogleAuthManager", "Classic Google Sign-In failed", e)
                _authState.value = AuthUiState.Error(mapFriendlySignInError(e))
                Result.failure(e)
            }
        }
    }

    private fun credManCancelledForceClassic(): Boolean =
        credManCancellationCount >= 1

    private suspend fun signInFirebaseWithGoogleIdToken(idToken: String): FirebaseUser {
        val firebaseCredential = GoogleAuthProvider.getCredential(idToken, null)
        val authResult = Firebase.auth.signInWithCredential(firebaseCredential).awaitTask()
        val user = authResult.user
            ?: throw IllegalStateException("Akun Google berhasil dipilih, tetapi sesi Firebase kosong.")
        credManCancellationCount = 0
        _authState.value = AuthUiState.SignedIn(user.uid, user.email, user.displayName)
        return user
    }

    @Suppress("DEPRECATION")
    private fun buildGoogleSignInClient(context: Context, serverClientId: String): GoogleSignInClient? {
        if (serverClientId.isBlank()) return null
        return runCatching {
            val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
                .requestIdToken(serverClientId)
                .requestEmail()
                .build()
            GoogleSignIn.getClient(context, gso)
        }.getOrNull()
    }

    private fun mapClassicApiException(e: ApiException): String {
        return when (e.statusCode) {
            GoogleSignInStatusCodes.DEVELOPER_ERROR, 10 -> buildDeveloperError10Message()
            GoogleSignInStatusCodes.NETWORK_ERROR, 7 ->
                "Koneksi internet bermasalah saat menghubungi Google. Periksa jaringan lalu coba lagi."
            GoogleSignInStatusCodes.SIGN_IN_FAILED, 12500 ->
                "Layanan Google Play Services perlu diperbarui atau konfigurasi Web Client ID belum cocok (Error 12500)."
            GoogleSignInStatusCodes.TIMEOUT, 15 ->
                "Waktu koneksi ke Google habis. Coba lagi."
            else ->
                "Login Google gagal (Kode ${e.statusCode}): ${e.localizedMessage ?: "Coba lagi."}"
        }
    }

    private fun mapFriendlySignInError(e: Exception): String {
        val msg = e.message.orEmpty()
        return when {
            msg.contains("Developer error", ignoreCase = true) ||
                msg.contains("10:", ignoreCase = true) ->
                buildDeveloperError10Message()
            msg.contains("Token used too early", ignoreCase = true) ||
                msg.contains("expired", ignoreCase = true) ||
                msg.contains("invalid-credential", ignoreCase = true) ->
                "Token login Google ditolak karena selisih waktu. Aktifkan Tanggal & Waktu Otomatis di pengaturan HP lalu coba lagi."
            msg.contains("network", ignoreCase = true) ||
                msg.contains("Unable to resolve host", ignoreCase = true) ||
                msg.contains("timeout", ignoreCase = true) ->
                "Koneksi internet bermasalah saat menghubungi Google/Firebase. Cek jaringan lalu coba lagi."
            else ->
                "Login Google gagal: ${e.localizedMessage ?: "Silakan coba lagi."}"
        }
    }

    private fun buildDeveloperError10Message(): String {
        val sha1 = readApkSigningSha1(appContext)
        val pkg = appContext.packageName
        return buildString {
            append("Gagal login Google (Developer Error 10): SHA-1 sertifikat APK belum cocok dengan project Firebase.")
            if (!sha1.isNullOrBlank()) {
                append("\nSHA-1 APK terpasang: $sha1 (package: $pkg)")
                append("\nPasang ulang APK terbaru dari build AI Studio / GitHub yang memakai keystore terdaftar, atau tambahkan SHA-1 di atas ke Firebase Console.")
            } else {
                append(" Pastikan menggunakan APK resmi dari AI Studio atau keystore yang terdaftar.")
            }
        }
    }

    private fun readApkSigningSha1(context: Context): String? {
        return runCatching {
            val pm = context.packageManager
            val rawCertBytes: ByteArray? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val pkgInfo = pm.getPackageInfo(
                    context.packageName,
                    android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
                )
                pkgInfo.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray()
                    ?: pkgInfo.signingInfo?.signingCertificateHistory?.firstOrNull()?.toByteArray()
            } else {
                @Suppress("DEPRECATION")
                val pkgInfo = pm.getPackageInfo(
                    context.packageName,
                    android.content.pm.PackageManager.GET_SIGNATURES
                )
                @Suppress("DEPRECATION")
                pkgInfo.signatures?.firstOrNull()?.toByteArray()
            }
            val bytes = rawCertBytes ?: return null
            val digest = java.security.MessageDigest.getInstance("SHA-1").digest(bytes)
            digest.joinToString(":") { "%02X".format(it) }
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    suspend fun signOut(onBeforeFirebaseSignOut: suspend () -> Unit = {}) {
        withContext(NonCancellable) {
            runCatching { onBeforeFirebaseSignOut() }
            runCatching {
                credentialManager?.clearCredentialState(ClearCredentialStateRequest())
            }
            runCatching {
                val clientId = resolveDefaultWebClientId(appContext)
                buildGoogleSignInClient(appContext, clientId)?.signOut()?.awaitTask()
            }
            runCatching { Firebase.auth.signOut() }
            credManCancellationCount = 0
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
