package auth

import go.github.com.golang_jwt.jwt.v5.*
import go.time.now

/** What the token says about the user (upstream: `auth.Claims`). */
class AuthClaims(val userId: Long, val username: String)

private const val WEEK_SECONDS = 7L * 24 * 60 * 60

/** An HS256 token with the user's id and name that expires in 7 days. */
fun generateToken(userId: Long, username: String, secret: String): String {
    val issued = now().unix()
    val claims = MapClaims()
    claims["user_id"] = userId
    claims["username"] = username
    claims["iat"] = issued
    claims["exp"] = issued + WEEK_SECONDS
    return newWithClaims(signingMethodHS256, claims).signedString(secret.toByteArray())
}

/** The claims of a token that is signed with [secret] (HMAC only) and not expired; throws a `GoError` or [IllegalArgumentException] otherwise. */
fun parseToken(tokenString: String, secret: String): AuthClaims {
    val claims = MapClaims()
    parseWithClaims(tokenString, claims, { token ->
        // Validate the signing method
        if (token.method !is SigningMethodHMAC) throw IllegalArgumentException("unexpected signing method")
        secret.toByteArray()
    })
    // JSON numbers are float64
    val userId = claims["user_id"] as? Double ?: throw IllegalArgumentException("invalid user_id claim")
    val username = claims["username"] as? String ?: throw IllegalArgumentException("invalid username claim")
    return AuthClaims(userId.toLong(), username)
}
