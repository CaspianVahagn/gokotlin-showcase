package conduit

import conduit.auth.generateToken
import conduit.auth.parseToken
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.kotlincrypto.macs.hmac.sha2.HmacSHA256

class JwtTest {
    private val base64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

    private fun token(claims: String, header: String = """{"alg":"HS256"}""", secret: String = "s"): String {
        val signed = base64.encode(header.encodeToByteArray()) + "." + base64.encode(claims.encodeToByteArray())
        return signed + "." + base64.encode(HmacSHA256(secret.encodeToByteArray()).doFinal(signed.encodeToByteArray()))
    }

    private fun rejects(token: String) { assertFailsWith<IllegalArgumentException>(token) { parseToken(token, "s", now = 1000) } }

    @Test
    fun knownToken() {
        // the example of jwt.io, without the claims that this server needs
        val example = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiIxMjM0NTY3ODkwIiwibmFtZSI6IkpvaG4gRG9lIiwiaWF0IjoxNTE2MjM5MDIyfQ." +
            "SflKxwRJSMeKKF2QT4fwpMeJf36POk6yJV_adQssw5c"
        val e = assertFailsWith<IllegalArgumentException> { parseToken(example, "your-256-bit-secret") }
        assertEquals("invalid user_id claim", e.message)
        assertEquals("signature is invalid", assertFailsWith<IllegalArgumentException> { parseToken(example, "other") }.message)
    }

    @Test
    fun ownTokens() {
        for (secret in listOf("s", "", "ü".repeat(100))) {
            val claims = parseToken(generateToken(42, "a<b>\"é", secret), secret)
            assertEquals(42, claims.userId)
            assertEquals("a<b>\"é", claims.username)
        }
    }

    @Test
    fun claims() {
        assertEquals(7, parseToken(token("""{"user_id":7.9,"username":""}"""), "s").userId)
        assertEquals(7, parseToken(token("""{"user_id":7,"username":"a","exp":1001,"nbf":1000}"""), "s", now = 1000).userId)
        rejects(token("""{"user_id":7,"username":"a","exp":1000}"""))
        rejects(token("""{"user_id":7,"username":"a","nbf":1001}"""))
        rejects(token("""{"user_id":7,"username":"a","exp":"2000"}"""))
        rejects(token("""{"user_id":"7","username":"a"}"""))
        rejects(token("""{"user_id":7}"""))
        rejects(token("""{"user_id":7,"username":"a"} x"""))
        rejects(token("null"))
    }

    @Test
    fun malformedTokens() {
        val good = token("""{"user_id":7,"username":"a"}""")
        parseToken(good, "s")
        rejects(token("""{"user_id":7,"username":"a"}""", header = """{"alg":"none"}"""))
        rejects(token("""{"user_id":7,"username":"a"}""", header = """{"alg":"RS256"}"""))
        rejects(token("""{"user_id":7,"username":"a"}""", header = "{}"))
        rejects(token("""{"user_id":7,"username":"a"}""", secret = "t"))
        for (bad in listOf("", "a.b", "$good.x", "$good=", good.dropLast(1), " $good")) rejects(bad)
    }
}
