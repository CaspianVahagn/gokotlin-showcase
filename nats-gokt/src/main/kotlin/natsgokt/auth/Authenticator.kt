package natsgokt.auth

import go.crypto.subtle.constantTimeCompare
import natsgokt.config.AuthOptions
import natsgokt.config.Permissions
import natsgokt.protocol.ConnectInfo

const val AUTHENTICATION_TIMEOUT = "Authentication Timeout"

/** Checks the credentials of a `CONNECT` against the configured users and tokens. */
class Authenticator(private val options: AuthOptions) {
    private val users = options.users.associateBy { it.user }

    val required: Boolean get() = options.required

    /** The permissions of the authenticated client; null when the credentials are wrong (`-ERR 'Authorization Violation'`). */
    fun authenticate(info: ConnectInfo): Permissions? {
        if (!required) return Permissions()
        if (info.user.isNotEmpty()) {
            val user = users[info.user] ?: return null
            return if (sameSecret(user.password, info.pass)) user.permissions else null
        }
        if (info.authToken.isNotEmpty()) return options.tokens.firstOrNull { sameSecret(it.token, info.authToken) }?.permissions
        return null
    }

    /** Compared in constant time, so the time of a refusal does not tell how much of a secret was right. */
    private fun sameSecret(expected: String, given: String): Boolean =
        constantTimeCompare(expected.encodeToByteArray(), given.encodeToByteArray()) == 1
}
