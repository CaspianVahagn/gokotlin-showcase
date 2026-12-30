package conduit.auth

import conduit.json.JsonScanner
import conduit.json.escapeHtml
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.kotlincrypto.macs.hmac.sha2.HmacSHA256
import org.kotlincrypto.macs.hmac.sha2.HmacSHA384
import org.kotlincrypto.macs.hmac.sha2.HmacSHA512
import kotlin.io.encoding.Base64
import kotlin.time.Clock

/** What the token says about the user. */
class AuthClaims(val userId: Long, val username: String)

/** The claims of a new token, in the order in which Go writes the keys of a map. */
@Serializable
private class Claims(val exp: Long, val iat: Long, @SerialName("user_id") val userId: Long, val username: String)

private const val WEEK_SECONDS = 7L * 24 * 60 * 60

private val base64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
private val header = base64.encode("""{"alg":"HS256","typ":"JWT"}""".encodeToByteArray())

/** An HS256 token with the user's id and name that expires in 7 days. */
fun generateToken(userId: Long, username: String, secret: String): String {
    val issued = Clock.System.now().epochSeconds
    val claims = escapeHtml(Json.encodeToString(Claims(issued + WEEK_SECONDS, issued, userId, username)))
    val signed = "$header.${base64.encode(claims.encodeToByteArray())}"
    return "$signed.${base64.encode(sign("HS256", signed, secret))}"
}

/** The claims of a token that is signed with [secret] (HMAC only) and not expired; throws [IllegalArgumentException] otherwise. */
fun parseToken(token: String, secret: String, now: Long = Clock.System.now().epochSeconds): AuthClaims {
    val parts = token.split('.')
    require(parts.size == 3) { "token contains an invalid number of segments" }
    val algorithm = readObject(decodeBase64(parts[0]))["alg"] as? String
    val claims = readObject(decodeBase64(parts[1]))
    val signature = sign(requireNotNull(algorithm) { "signing method is missing" }, "${parts[0]}.${parts[1]}", secret)
    require(equalInConstantTime(signature, decodeBase64(parts[2]))) { "signature is invalid" }

    val expires = claims.time("exp")
    require(expires == null || now < expires) { "token is expired" }
    val notBefore = claims.time("nbf")
    require(notBefore == null || now >= notBefore) { "token is not valid yet" }
    return AuthClaims(
        requireNotNull(claims["user_id"] as? Double) { "invalid user_id claim" }.toLong(),
        requireNotNull(claims["username"] as? String) { "invalid username claim" },
    )
}

private fun sign(algorithm: String, text: String, secret: String): ByteArray {
    // the library refuses an empty key; HMAC pads keys with zeros, so one zero byte is the same key
    val key = secret.encodeToByteArray().ifEmpty { byteArrayOf(0) }
    val mac = when (algorithm) {
        "HS256" -> HmacSHA256(key)
        "HS384" -> HmacSHA384(key)
        "HS512" -> HmacSHA512(key)
        else -> throw IllegalArgumentException("unexpected signing method")
    }
    return mac.doFinal(text.encodeToByteArray())
}

private inline fun ByteArray.ifEmpty(default: () -> ByteArray) = if (isEmpty()) default() else this

private fun equalInConstantTime(a: ByteArray, b: ByteArray): Boolean =
    a.size == b.size && a.indices.fold(0) { difference, i -> difference or (a[i].toInt() xor b[i].toInt()) } == 0

/** Seconds since 1970; null when missing or 0. */
private fun Map<String, Any?>.time(name: String): Long? {
    if (name !in this) return null
    val seconds = requireNotNull(this[name] as? Double) { "$name is invalid" }
    // out of range is the smallest number in Go on amd64, not the largest
    return if (seconds == 0.0) null else if (seconds >= Long.MAX_VALUE.toDouble()) Long.MIN_VALUE else seconds.toLong()
}

/** The strings (String) and numbers (Double) of a JSON object; other values are only present. */
private fun readObject(bytes: ByteArray): Map<String, Any?> {
    val input = JsonScanner(bytes)
    input.check(alone = true)
    val values = mutableMapOf<String, Any?>()
    if (input.kind() == "null") return values
    require(input.kind() == "object") { "not a JSON object" }
    input.members { name ->
        values[name] = when (input.kind()) {
            "string" -> input.string()
            "number" -> input.double()
            else -> { input.skip(); null }
        }
    }
    return values
}

/** URL-safe Base64 without padding. Like Go, and unlike `kotlin.io.encoding`, it ignores unused bits of the last character. */
private fun decodeBase64(text: String): ByteArray {
    require(text.length % 4 != 1) { "illegal base64 data" }
    val out = ByteArray(text.length * 6 / 8)
    var bits = 0
    var count = 0
    var n = 0
    for (c in text) {
        val value = when (c) {
            in 'A'..'Z' -> c - 'A'
            in 'a'..'z' -> c - 'a' + 26
            in '0'..'9' -> c - '0' + 52
            '-' -> 62
            '_' -> 63
            else -> throw IllegalArgumentException("illegal base64 data")
        }
        bits = (bits shl 6) or value
        count += 6
        if (count >= 8) {
            count -= 8
            out[n++] = (bits shr count).toByte()
        }
    }
    return out
}
