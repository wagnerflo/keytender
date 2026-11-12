package de.wagnerflo.keytender.pki

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Base64

/**
 * The parts of a step-ca one-time token the app needs before enrolling.
 * The signature is NOT verified here; step-ca does that. Never log the
 * token itself.
 */
@Serializable
data class TokenClaims(
    val sub: String? = null,
    val sans: List<String> = emptyList(),
    val exp: Long? = null,
) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(jwt: String): TokenClaims {
            val parts = jwt.trim().split('.')
            require(parts.size == 3) {
                "Not a JWT (expected 3 parts, got ${parts.size})"
            }
            val payload =
                Base64.getUrlDecoder().decode(parts[1].trimEnd('='))
            return json.decodeFromString(
                serializer(), payload.decodeToString())
        }
    }
}
