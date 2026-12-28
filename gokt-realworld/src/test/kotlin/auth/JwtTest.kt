package auth

import go.encoding.base64.rawURLEncoding
import go.github.com.golang_jwt.jwt.v5.MapClaims
import go.github.com.golang_jwt.jwt.v5.SigningMethodHMAC
import go.github.com.golang_jwt.jwt.v5.newWithClaims
import go.github.com.golang_jwt.jwt.v5.signingMethodHS256
import go.github.com.golang_jwt.jwt.v5.signingMethodHS384
import go.github.com.golang_jwt.jwt.v5.signingMethodHS512
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class JwtTest {
    @Test
    fun generateTokenWithValidInputsReturnsToken() {
        val token = generateToken(123, "testuser", "testsecret")
        assertNotEquals("", token)
        assertEquals(3, token.split(".").size)
    }

    @Test
    fun parseTokenWithValidTokenReturnsTheClaims() {
        val token = generateToken(456, "parseuser", "parsesecret")
        val claims = parseToken(token, "parsesecret")
        assertEquals(456L, claims.userId)
        assertEquals("parseuser", claims.username)
    }

    @Test
    fun parseTokenRejectsAWrongSecretAndGarbage() {
        val token = generateToken(1, "u", "right")
        assertFailsWith<GoError> { parseToken(token, "wrong") }
        assertFailsWith<GoError> { parseToken("not-a-token", "right") }
        assertFailsWith<GoError> { parseToken("", "right") }
    }

    private fun signed(claims: MapClaims): String = newWithClaims(signingMethodHS256, claims).signedString("s".toByteArray())

    @Test
    fun parseTokenRejectsAnExpiredToken() {
        val claims = MapClaims()
        claims["user_id"] = 1
        claims["username"] = "u"
        claims["exp"] = 2
        assertFailsWith<GoError> { parseToken(signed(claims), "s") }
    }

    @Test
    fun parseTokenRejectsAMissingClaim() {
        val noName = MapClaims()
        noName["user_id"] = 1
        noName["exp"] = 4_000_000_000
        assertFailsWith<IllegalArgumentException> { parseToken(signed(noName), "s") }
        val noId = MapClaims()
        noId["username"] = "u"
        assertFailsWith<IllegalArgumentException> { parseToken(signed(noId), "s") }
    }

    /** `jwt.Parse` accepts a token without `exp`, so upstream does. */
    @Test
    fun parseTokenAcceptsATokenWithoutExpiry() {
        val claims = MapClaims()
        claims["user_id"] = 5
        claims["username"] = "u"
        assertEquals(5L, parseToken(signed(claims), "s").userId)
    }

    private fun segment(json: String) = rawURLEncoding.encodeToString(json.toByteArray())

    private fun claimsJson(userId: Int, extra: String = "") =
        """{"user_id":$userId,"username":"victim","iat":1,"exp":4000000000$extra}"""

    /** A token over the given segments, signed (or not) by hand: [parseToken] must judge the bytes, not the decoded values. */
    private fun forge(header: String, payload: String, secret: String?, method: SigningMethodHMAC = signingMethodHS256!!): String {
        val signingInput = segment(header) + "." + segment(payload)
        val signature = if (secret == null) "" else rawURLEncoding.encodeToString(method.sign(signingInput, secret.toByteArray()))
        return "$signingInput.$signature"
    }

    private val hs256 = """{"alg":"HS256","typ":"JWT"}"""

    @Test
    fun forgeHelperMakesAcceptedTokens() {
        // guards the three rejections below: the same helper with the right input is accepted
        assertEquals(7L, parseToken(forge(hs256, claimsJson(7), "s"), "s").userId)
    }

    /** The algorithm-confusion guard of the Keyfunc: a non-HMAC alg must fail in our check, not later in the library's key-type check. */
    @Test
    fun parseTokenRejectsNonHmacAlgorithmsInTheKeyfunc() {
        for (alg in listOf("RS256", "ES256")) {
            val token = forge("""{"alg":"$alg","typ":"JWT"}""", claimsJson(7), null) + "c2ln"
            val e = assertFailsWith<GoError> { parseToken(token, "s") }
            assertTrue(e.message.contains("unexpected signing method"), "$alg: ${e.message}")
        }
    }

    @Test
    fun parseTokenRejectsAlgNone() {
        assertFailsWith<Exception> { parseToken(forge("""{"alg":"none","typ":"JWT"}""", claimsJson(7), null), "s") }
    }

    @Test
    fun parseTokenRejectsAReplacedPayloadWithTheOriginalSignature() {
        val original = forge(hs256, claimsJson(7), "s")
        val signature = original.substringAfterLast('.')
        val tampered = segment(hs256) + "." + segment(claimsJson(1)) + "." + signature
        assertFailsWith<GoError> { parseToken(tampered, "s") }
    }

    /** The decoded values are the same, the bytes are not: the signature of the original must not carry over. Passed with `signingString()`. */
    @Test
    fun parseTokenRejectsAPayloadReEncodedWithAnExtraField() {
        val original = forge(hs256, claimsJson(7), "s")
        val signature = original.substringAfterLast('.')
        val tampered = segment(hs256) + "." + segment(claimsJson(7, ""","x":1""")) + "." + signature
        assertFailsWith<GoError> { parseToken(tampered, "s") }
        // another key order and white space, same values
        val reordered = segment(hs256) + "." + segment("""{ "username":"victim", "user_id":7, "exp":4000000000, "iat":1 }""") + "." + signature
        assertFailsWith<GoError> { parseToken(reordered, "s") }
    }

    @Test
    fun parseTokenRejectsAWrongNumberOfSegments() {
        val ok = forge(hs256, claimsJson(7), "s")
        assertFailsWith<Exception> { parseToken("$ok.extra", "s") }
        assertFailsWith<Exception> { parseToken(ok.substringBeforeLast('.'), "s") }
    }

    /** Upstream's Keyfunc accepts every `*jwt.SigningMethodHMAC`, so HS384 and HS512 tokens signed with the secret are valid there; so here. */
    @Test
    fun parseTokenAcceptsHs384AndHs512LikeUpstream() {
        for ((alg, method) in listOf(Pair("HS384", signingMethodHS384!!), Pair("HS512", signingMethodHS512!!))) {
            val token = forge("""{"alg":"$alg","typ":"JWT"}""", claimsJson(9), "s", method)
            assertEquals(9L, parseToken(token, "s").userId, alg)
            assertFailsWith<GoError> { parseToken(token, "other") }
        }
    }
}
