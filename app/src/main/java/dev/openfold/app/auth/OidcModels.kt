package dev.openfold.app.auth

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class OidcDiscoveryDocument(
    val issuer: String,
    @SerialName("authorization_endpoint") val authorizationEndpoint: String,
    @SerialName("token_endpoint") val tokenEndpoint: String,
    @SerialName("userinfo_endpoint") val userinfoEndpoint: String? = null,
    @SerialName("end_session_endpoint") val endSessionEndpoint: String? = null
)

@Serializable
data class AuthConfig(
    val serverUrl: String,
    val clientId: String = DEFAULT_CLIENT_ID,
    val redirectUri: String = DEFAULT_REDIRECT_URI,
    val scopes: String = DEFAULT_SCOPES,
    val discovery: OidcDiscoveryDocument
) {
    companion object {
        const val DEFAULT_CLIENT_ID = "OpenFold"
        const val DEFAULT_REDIRECT_URI = "openfold://callback"
        const val DEFAULT_SCOPES = "openid profile email offline_access groups"
    }
}

@Serializable
data class TokenState(
    val accessToken: String,
    val refreshToken: String? = null,
    val idToken: String? = null,
    val expiresAtEpochMs: Long,
    val userDisplayName: String? = null,
    val userEmail: String? = null
) {
    fun isAccessTokenValid(nowMs: Long = System.currentTimeMillis(), skewMs: Long = 60_000L): Boolean {
        return accessToken.isNotBlank() && (expiresAtEpochMs - skewMs) > nowMs
    }
}

@Serializable
data class PendingAuthRequest(
    val state: String,
    val codeVerifier: String,
    val authConfig: AuthConfig,
    val createdAtEpochMs: Long = System.currentTimeMillis()
)
