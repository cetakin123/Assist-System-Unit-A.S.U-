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
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.auth
import com.example.core.ensureFirebaseAppInitialized
import com.example.core.lastFirebaseInitDiagnostic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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

        val activity = activityContext.findActivity() ?: return Result.success(null)
        val cm = credentialManager ?: return Result.success(null)
        val serverClientId = resolveDefaultWebClientId(activity)
        if (serverClientId.isBlank()) {
            return Result.success(null)
        }

        return try {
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
            Log.w("GoogleAuthManager", "Silent auto sign-in cancelled by user", e)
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
        if (cm == null) {
            val msg = "Layanan Credential Manager Google tidak tersedia di perangkat ini."
            _authState.value = AuthUiState.Error(msg)
            return Result.failure(IllegalStateException(msg))
        }

        val serverClientId = resolveDefaultWebClientId(activity)
        if (serverClientId.isBlank()) {
            val msg = "Konfigurasi Google Client ID belum tersedia. Pastikan google-services.json aktif saat build APK."
            _authState.value = AuthUiState.Error(msg)
            return Result.failure(IllegalStateException(msg))
        }

        _authState.value = AuthUiState.Loading
        return try {
            val signInWithGoogleOption = GetSignInWithGoogleOption.Builder(serverClientId)
                .build()

            val request = GetCredentialRequest.Builder()
                .addCredentialOption(signInWithGoogleOption)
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
            Log.w("GoogleAuthManager", "Google Sign-In cancelled by user", e)
            _authState.value = AuthUiState.Idle
            Result.failure(e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("GoogleAuthManager", "Google Sign-In failed", e)
            val friendly = when {
                e.message?.contains("Developer error", ignoreCase = true) == true ||
                    e.message?.contains("10:", ignoreCase = true) == true ->
                    "Gagal login Google: SHA-1 sertifikat APK belum cocok dengan project Firebase. Pastikan APK ditandatangani dengan keystore yang sama."
                e.message?.contains("network", ignoreCase = true) == true ->
                    "Koneksi internet bermasalah saat login Google. Coba lagi."
                else -> "Login Google gagal: ${e.localizedMessage ?: "Silakan coba lagi."}"
            }
            _authState.value = AuthUiState.Error(friendly)
            Result.failure(e)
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
