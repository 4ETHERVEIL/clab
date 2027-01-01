package com.colabpribadi.app.auth

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import com.colabpribadi.app.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.openid.appauth.AuthState
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationService
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.ResponseTypeValues
import net.openid.appauth.TokenResponse
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class AuthException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Menyimpan status OAuth AppAuth (access token, refresh token, ID token) di SharedPreferences
 * privat aplikasi. Refresh token tidak pernah meninggalkan perangkat.
 */
class AuthRepository(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("colab_auth", Context.MODE_PRIVATE)
    private val tokenMutex = Mutex()

    val service: AuthorizationService = AuthorizationService(appContext)

    private val _authState = MutableStateFlow<AuthState?>(loadState())
    val authState: StateFlow<AuthState?> = _authState.asStateFlow()

    val clientId: String = BuildConfig.CLIENT_ID.trim()
    val redirectScheme: String = BuildConfig.REDIRECT_SCHEME
    val redirectUri: Uri = Uri.parse("$redirectScheme:/oauth2redirect")

    val isConfigured: Boolean =
        clientId.isNotBlank() &&
            clientId.endsWith(".apps.googleusercontent.com") &&
            !redirectScheme.endsWith(".placeholder")

    val isLoggedIn: Boolean
        get() = _authState.value?.isAuthorized == true

    private val serviceConfig = AuthorizationServiceConfiguration(
        Uri.parse(AUTHORIZATION_ENDPOINT),
        Uri.parse(TOKEN_ENDPOINT)
    )

    private fun loadState(): AuthState? {
        val raw = prefs.getString(KEY_AUTH_STATE, null) ?: return null
        return runCatching { AuthState.jsonDeserialize(raw) }.getOrNull()
    }

    private fun persist(state: AuthState?) {
        if (state == null) {
            prefs.edit().remove(KEY_AUTH_STATE).apply()
        } else {
            prefs.edit().putString(KEY_AUTH_STATE, state.jsonSerializeString()).apply()
        }
        _authState.value = state
    }

    fun createAuthorizationRequest(): AuthorizationRequest {
        check(isConfigured) {
            "COLAB_CLIENT_ID belum diisi dengan benar di gradle.properties."
        }
        return AuthorizationRequest.Builder(
            serviceConfig,
            clientId,
            ResponseTypeValues.CODE,
            redirectUri
        )
            .setScope(SCOPES)
            .setPromptValues(AuthorizationRequest.Prompt.CONSENT)
            .setAdditionalParameters(
                mapOf(
                    "access_type" to "offline"
                )
            )
            .build()
    }

    /**
     * Menyelesaikan alur login dari Intent hasil redirect (AuthorizationResponse / error).
     * Menukar authorization code + PKCE verifier menjadi token di background thread AppAuth.
     */
    suspend fun completeAuthorization(intent: Intent): Result<Unit> = tokenMutex.withLock {
        val response = AuthorizationResponse.fromIntent(intent)
        val authException = AuthorizationException.fromIntent(intent)

        if (response == null) {
            val message = authException?.let { describeAuthException(it) }
                ?: "Respons login dari Google tidak valid atau dibatalkan."
            return Result.failure(AuthException(message, authException))
        }
        if (authException != null) {
            return Result.failure(
                AuthException(
                    describeAuthException(authException) ?: "Login gagal atau dibatalkan.",
                    authException
                )
            )
        }

        val state = AuthState(response, null)
        val tokenResponse: TokenResponse = try {
            withTimeout(TOKEN_EXCHANGE_TIMEOUT_MS) {
                suspendCancellableCoroutine<TokenResponse> { cont ->
                    service.performTokenRequest(response.createTokenExchangeRequest()) { token, ex ->
                        if (token != null && ex == null) {
                            if (cont.isActive) cont.resume(token)
                        } else {
                            if (cont.isActive) {
                                cont.resumeWithException(
                                    AuthException(
                                        describeAuthException(ex) ?: "Google tidak mengembalikan token.",
                                        ex
                                    )
                                )
                            }
                        }
                    }
                }
            }
        } catch (e: TimeoutCancellationException) {
            return Result.failure(
                AuthException("Waktu habis saat menghubungi server Google. Periksa koneksi lalu coba lagi.")
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            return Result.failure(t)
        }

        state.update(tokenResponse, null)
        persist(state)
        Result.success(Unit)
    }

    /**
     * Mengembalikan access token yang masih berlaku. AppAuth otomatis memakai refresh token
     * bila access token sudah mendekati kedaluwarsa (toleransi bawaan AppAuth).
     * [force] memaksa refresh, dipakai ketika API mengembalikan 401.
     */
    suspend fun freshAccessToken(force: Boolean = false): String = tokenMutex.withLock {
        val state = _authState.value?.takeIf { it.isAuthorized }
            ?: throw AuthException("Anda belum masuk. Silakan login dengan akun Google Anda.")

        if (force) {
            state.setNeedsTokenRefresh(true)
        }

        val token = try {
            suspendCancellableCoroutine<String> { cont ->
                state.performActionWithFreshTokens(
                    service,
                    AuthState.AuthStateAction { accessToken, _, exception ->
                        if (exception != null) {
                            if (cont.isActive) {
                                cont.resumeWithException(
                                    AuthException(
                                        "Gagal memperbarui token Google: ${describeAuthException(exception)}",
                                        exception
                                    )
                                )
                            }
                        } else if (accessToken.isNullOrBlank()) {
                            if (cont.isActive) {
                                cont.resumeWithException(
                                    AuthException("Google tidak mengembalikan access token. Silakan login ulang.")
                                )
                            }
                        } else {
                            if (cont.isActive) cont.resume(accessToken)
                        }
                    }
                )
            }
        } catch (t: Throwable) {
            // Bersihkan flag paksa agar percobaan berikutnya tidak memaksa refresh terus-menerus.
            if (force) state.setNeedsTokenRefresh(false)
            throw t
        }

        if (force) state.setNeedsTokenRefresh(false)
        // Simpan token hasil refresh agar tetap tersedia setelah aplikasi ditutup.
        prefs.edit().putString(KEY_AUTH_STATE, state.jsonSerializeString()).apply()
        _authState.value = state
        token
    }

    fun logout() {
        persist(null)
    }

    /** Menghapus state tanpa lock, dipakai saat aplikasi menerima invalid_grant. */
    fun clearLocalSession() {
        persist(null)
    }

    private fun describeAuthException(ex: AuthorizationException?): String? {
        if (ex == null) return null
        val detail = listOfNotNull(
            ex.errorDescription?.takeIf { it.isNotBlank() },
            ex.message?.takeIf { it.isNotBlank() && it != ex.errorDescription }
        ).joinToString(" — ")
        return detail.ifBlank { "Kode error OAuth: ${ex.code}" }
    }

    private fun idTokenClaims(): JSONObject? {
        val jwt = _authState.value?.idToken ?: return null
        val parts = jwt.split('.')
        if (parts.size < 2) return null
        return runCatching {
            val payload = parts[1]
            val padded = payload + "=".repeat((4 - payload.length % 4) % 4)
            val bytes = Base64.decode(padded, Base64.URL_SAFE or Base64.NO_WRAP)
            JSONObject(String(bytes, Charsets.UTF_8))
        }.getOrNull()
    }

    fun accountEmail(): String? =
        idTokenClaims()?.optString("email")?.takeIf { it.isNotBlank() }

    fun accountName(): String {
        val claims = idTokenClaims()
        val name = claims?.optString("name")?.takeIf { it.isNotBlank() }
        return name ?: accountEmail() ?: "Akun Google"
    }

    companion object {
        private const val KEY_AUTH_STATE = "auth_state"
        private const val TOKEN_EXCHANGE_TIMEOUT_MS = 45_000L
        private const val AUTHORIZATION_ENDPOINT = "https://accounts.google.com/o/oauth2/v2/auth"
        private const val TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token"
        const val SCOPES = "openid email https://www.googleapis.com/auth/colaboratory"
    }
}
