package dev.openfold.app.auth

import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom

class AuthException(message: String, cause: Throwable? = null) : IOException(message, cause)

sealed interface AuthStatus {
    data object LoggedOut : AuthStatus
    data class Authenticated(
        val config: AuthConfig,
        val tokenState: TokenState
    ) : AuthStatus
}

class OidcAuthManager(
    private val tokenStore: SecureTokenStore,
    private val httpClient: OkHttpClient
) {
    private val refreshMutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    private val _authStatus = MutableStateFlow(loadInitialStatus())
    val authStatus: StateFlow<AuthStatus> = _authStatus.asStateFlow()

    private fun loadInitialStatus(): AuthStatus {
        val config = tokenStore.loadAuthConfig()
        val token = tokenStore.loadTokenState()
        return if (config != null && token != null) {
            AuthStatus.Authenticated(config, token)
        } else {
            AuthStatus.LoggedOut
        }
    }

    fun getStoredConfig(): AuthConfig? = tokenStore.loadAuthConfig()

    fun currentServerUrl(): String? = tokenStore.loadAuthConfig()?.serverUrl

    suspend fun discover(rawServerUrl: String): OidcDiscoveryDocument = withContext(Dispatchers.IO) {
        val normalized = normalizeServerUrl(rawServerUrl)
        val primaryUrl = "$normalized/.well-known/openid-configuration"

        try {
            return@withContext fetchDiscoveryDocument(primaryUrl)
        } catch (primaryErr: Exception) {
            // Fallback: check OpenCloud web config.json for metadata_url
            val configJsonUrl = "$normalized/config.json"
            val req = Request.Builder().url(configJsonUrl).get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string().orEmpty()
                    val root = json.parseToJsonElement(body).jsonObject
                    val metadataUrl = root["openIdConnect"]?.jsonObject?.get("metadata_url")?.jsonPrimitive?.content
                    if (!metadataUrl.isNullOrBlank()) {
                        return@withContext fetchDiscoveryDocument(metadataUrl)
                    }
                }
            }
            throw AuthException("OIDC-Discovery unter $primaryUrl fehlgeschlagen: ${primaryErr.message}", primaryErr)
        }
    }

    private fun fetchDiscoveryDocument(url: String): OidcDiscoveryDocument {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .get()
            .build()
        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw AuthException("Discovery HTTP ${response.code} bei $url")
            }
            val body = response.body?.string() ?: throw AuthException("Leere Discovery-Antwort")
            return json.decodeFromString(OidcDiscoveryDocument.serializer(), body)
        }
    }

    fun startAuthorization(config: AuthConfig): Uri {
        val codeVerifier = generateRandomUrlSafe(64)
        val codeChallenge = computeS256Challenge(codeVerifier)
        val state = generateRandomUrlSafe(32)

        val pending = PendingAuthRequest(
            state = state,
            codeVerifier = codeVerifier,
            authConfig = config
        )
        tokenStore.saveAuthConfig(config)
        tokenStore.savePendingAuth(pending)

        return Uri.parse(config.discovery.authorizationEndpoint).buildUpon()
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("client_id", config.clientId)
            .appendQueryParameter("redirect_uri", config.redirectUri)
            .appendQueryParameter("scope", config.scopes)
            .appendQueryParameter("state", state)
            .appendQueryParameter("code_challenge", codeChallenge)
            .appendQueryParameter("code_challenge_method", "S256")
            .build()
    }

    suspend fun handleCallback(callbackUri: Uri): TokenState = withContext(Dispatchers.IO) {
        val error = callbackUri.getQueryParameter("error")
        if (!error.isNullOrBlank()) {
            val desc = callbackUri.getQueryParameter("error_description")
            tokenStore.clearPendingAuth()
            throw AuthException("OIDC-Fehler: $error${if (desc != null) " ($desc)" else ""}")
        }

        val code = callbackUri.getQueryParameter("code")
            ?: throw AuthException("Kein Authorization-Code im Callback enthalten")
        val returnedState = callbackUri.getQueryParameter("state")
        val pending = tokenStore.loadPendingAuth()
            ?: throw AuthException("Kein laufender Login-Vorgang gefunden – bitte erneut anmelden")

        if (returnedState != pending.state) {
            tokenStore.clearPendingAuth()
            throw AuthException("OIDC State stimmt nicht überein (CSRF-Prüfung fehlgeschlagen)")
        }

        val config = pending.authConfig
        val form = FormBody.Builder()
            .add("grant_type", "authorization_code")
            .add("code", code)
            .add("redirect_uri", config.redirectUri)
            .add("client_id", config.clientId)
            .add("code_verifier", pending.codeVerifier)
            .build()

        val tokenResp = executeTokenRequest(config.discovery.tokenEndpoint, form)
        val userInfo = fetchUserInfo(config.discovery.userinfoEndpoint, tokenResp.accessToken)

        val tokenState = TokenState(
            accessToken = tokenResp.accessToken,
            refreshToken = tokenResp.refreshToken,
            idToken = tokenResp.idToken,
            expiresAtEpochMs = System.currentTimeMillis() + (tokenResp.expiresIn ?: 300L) * 1000L,
            userDisplayName = userInfo.first,
            userEmail = userInfo.second
        )

        tokenStore.saveAuthConfig(config)
        tokenStore.saveTokenState(tokenState)
        tokenStore.clearPendingAuth()
        _authStatus.value = AuthStatus.Authenticated(config, tokenState)
        tokenState
    }

    suspend fun getValidAccessToken(forceRefresh: Boolean = false): String {
        val current = tokenStore.loadTokenState()
            ?: throw AuthException("Nicht angemeldet")
        if (!forceRefresh && current.isAccessTokenValid()) {
            return current.accessToken
        }

        return refreshMutex.withLock {
            val latest = tokenStore.loadTokenState()
                ?: throw AuthException("Nicht angemeldet")
            if (!forceRefresh && latest.isAccessTokenValid()) {
                return@withLock latest.accessToken
            }

            val config = tokenStore.loadAuthConfig()
                ?: throw AuthException("OIDC-Konfiguration fehlt")
            val refreshToken = latest.refreshToken
                ?: throw AuthException("Kein Refresh-Token vorhanden – bitte erneut anmelden")

            withContext(Dispatchers.IO) {
                val form = FormBody.Builder()
                    .add("grant_type", "refresh_token")
                    .add("refresh_token", refreshToken)
                    .add("client_id", config.clientId)
                    .build()

                val refreshed = try {
                    executeTokenRequest(config.discovery.tokenEndpoint, form)
                } catch (e: AuthException) {
                    throw AuthException("Token-Refresh fehlgeschlagen – bitte erneut anmelden: ${e.message}", e)
                }

                val updated = latest.copy(
                    accessToken = refreshed.accessToken,
                    refreshToken = refreshed.refreshToken ?: latest.refreshToken,
                    idToken = refreshed.idToken ?: latest.idToken,
                    expiresAtEpochMs = System.currentTimeMillis() + (refreshed.expiresIn ?: 300L) * 1000L
                )
                tokenStore.saveTokenState(updated)
                _authStatus.value = AuthStatus.Authenticated(config, updated)
                updated.accessToken
            }
        }
    }

    fun logout() {
        tokenStore.clearAll()
        _authStatus.value = AuthStatus.LoggedOut
    }

    private fun executeTokenRequest(tokenEndpoint: String, form: FormBody): TokenEndpointResponse {
        val req = Request.Builder()
            .url(tokenEndpoint)
            .header("Accept", "application/json")
            .post(form)
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw AuthException("Token-Endpunkt HTTP ${resp.code}: ${body.take(240)}")
            }
            return json.decodeFromString(TokenEndpointResponse.serializer(), body)
        }
    }

    private fun fetchUserInfo(userinfoEndpoint: String?, accessToken: String): Pair<String?, String?> {
        if (userinfoEndpoint.isNullOrBlank()) return null to null
        return runCatching {
            val req = Request.Builder()
                .url(userinfoEndpoint)
                .header("Authorization", "Bearer $accessToken")
                .header("Accept", "application/json")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null to null
                val obj = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                val name = obj["name"]?.jsonPrimitive?.content
                    ?: obj["preferred_username"]?.jsonPrimitive?.content
                val email = obj["email"]?.jsonPrimitive?.content
                name to email
            }
        }.getOrDefault(null to null)
    }

    @Serializable
    private data class TokenEndpointResponse(
        @SerialName("access_token") val accessToken: String,
        @SerialName("refresh_token") val refreshToken: String? = null,
        @SerialName("id_token") val idToken: String? = null,
        @SerialName("expires_in") val expiresIn: Long? = null
    )

    companion object {
        fun normalizeServerUrl(raw: String): String {
            val trimmed = raw.trim().trimEnd('/')
            return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                trimmed
            } else {
                "https://$trimmed"
            }
        }

        private fun generateRandomUrlSafe(byteCount: Int): String {
            val bytes = ByteArray(byteCount)
            SecureRandom().nextBytes(bytes)
            return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        }

        private fun computeS256Challenge(verifier: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(verifier.toByteArray(Charsets.US_ASCII))
            return Base64.encodeToString(digest, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        }
    }
}
