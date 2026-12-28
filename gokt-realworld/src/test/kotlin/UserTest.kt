import auth.parseToken
import gokotlin.httptest.bodyText
import gokotlin.json.decodeJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class UserTest {
    @Test
    fun postUsersValidation() {
        val cases = listOf(
            Pair("""{"user":{"username":"","email":"a@b.c","password":"p"}}""", listOf("username is required")),
            Pair("""{"user":{"username":"u","email":"","password":"p"}}""", listOf("email is required")),
            Pair("""{"user":{"username":"u","email":"a@b.c","password":""}}""", listOf("password is required")),
            Pair("""{"user":{}}""", listOf("email is required", "password is required", "username is required")),
            Pair("""{"user":null}""", listOf("email is required", "password is required", "username is required")),
        )
        for ((body, want) in cases) {
            val rec = newApp().post("/api/users", body)
            assertEquals(422, rec.code, body)
            assertEquals(want, rec.errors(), body)
            assertEquals("application/json", rec.header().get("Content-Type"))
        }
    }

    @Test
    fun postUsersInvalidBodyIsPlainTextBadRequest() {
        for (body in listOf("", "{", "[1]", """{"user":{"username":5}}""")) {
            val rec = newApp().post("/api/users", body)
            assertEquals(400, rec.code, body)
            assertTrue(rec.header().get("Content-Type").startsWith("text/plain"), body)
        }
    }

    @Test
    fun postUsersCreateUserAndRejectsDuplicateEmail() {
        val app = newApp()
        val rec = app.post("/api/users", """{"user":{"username":"create_test","email":"c@example.org","password":"pw"}}""")
        assertEquals(201, rec.code)
        val user = rec.bodyText().decodeJson(UserView())
        assertEquals("create_test", user.username)
        assertEquals("c@example.org", user.email)
        assertEquals("", user.bio)
        assertEquals("", user.image)

        val again = app.post("/api/users", """{"user":{"username":"other","email":"c@example.org","password":"pw"}}""")
        assertEquals(409, again.code)
        assertEquals(listOf("user with email c@example.org already exists"), again.errors())
    }

    @Test
    fun postUsersReturnsValidJwt() {
        val rec = newApp().post("/api/users", """{"user":{"username":"jwt_user","email":"jwt@example.org","password":"testpass"}}""")
        assertEquals(201, rec.code)
        val user = rec.bodyText().decodeJson(UserView())
        assertNotEquals("token", user.token)
        val claims = parseToken(user.token, TEST_SECRET)
        assertEquals("jwt_user", claims.username)
        assertTrue(claims.userId > 0)
    }

    @Test
    fun postUsersLoginValidation() {
        val cases = listOf(
            Pair("""{"user":{"email":"","password":"p"}}""", listOf("email is required")),
            Pair("""{"user":{"email":"a@b.c","password":""}}""", listOf("password is required")),
            Pair("""{"user":{}}""", listOf("email is required", "password is required")),
        )
        for ((body, want) in cases) {
            val rec = newApp().post("/api/users/login", body)
            assertEquals(422, rec.code, body)
            assertEquals(want, rec.errors(), body)
        }
        assertEquals(400, newApp().post("/api/users/login", "{").code)
    }

    @Test
    fun postUsersLoginUserNotFoundAndWrongPassword() {
        val app = newApp()
        val unknown = app.post("/api/users/login", """{"user":{"email":"nobody@example.com","password":"x"}}""")
        assertEquals(401, unknown.code)
        assertEquals(listOf("invalid credentials"), unknown.errors())

        val alice = app.register("alice")
        val wrong = app.post("/api/users/login", """{"user":{"email":"${alice.email}","password":"wrong"}}""")
        assertEquals(401, wrong.code)
        assertEquals(listOf("invalid credentials"), wrong.errors())
    }

    @Test
    fun postUsersLoginSuccessReturnsValidJwt() {
        val app = newApp()
        val alice = app.register("alice")
        val rec = app.post("/api/users/login", """{"user":{"email":"${alice.email}","password":"secret-alice"}}""")
        assertEquals(200, rec.code)
        val user = rec.bodyText().decodeJson(UserView())
        assertEquals("alice", user.username)
        assertEquals(alice.email, user.email)
        val claims = parseToken(user.token, TEST_SECRET)
        assertEquals("alice", claims.username)
        assertTrue(claims.userId > 0)
    }

    @Test
    fun getUserSuccess() {
        val app = newApp()
        val alice = app.register("alice")
        val rec = app.get("/api/user", alice.token)
        assertEquals(200, rec.code)
        val user = rec.bodyText().decodeJson(UserView())
        assertEquals("alice", user.username)
        assertEquals(alice.email, user.email)
        assertEquals("alice", parseToken(user.token, TEST_SECRET).username)
    }

    @Test
    fun getUserRejectsMissingAndInvalidTokens() {
        val app = newApp()
        val missing = app.get("/api/user")
        assertEquals(401, missing.code)
        assertEquals(listOf("missing authorization header"), missing.errors())

        val invalid = app.get("/api/user", "not.a.token")
        assertEquals(401, invalid.code)
        assertEquals(listOf("invalid or expired token"), invalid.errors())

        // another secret signs a well-formed token: the signature does not verify
        val foreign = auth.generateToken(1, "alice", "another-secret")
        assertEquals(401, app.get("/api/user", foreign).code)
    }

    @Test
    fun getUserRejectsHeaderWithoutTokenPrefix() {
        val app = newApp()
        val alice = app.register("alice")
        val rec = app.call("GET", "/api/user", authorization = "Bearer ${alice.token}")
        assertEquals(401, rec.code)
        assertEquals(listOf("invalid authorization header format"), rec.errors())
    }

    @Test
    fun getUserOfDeletedUserIsUnauthorized() {
        val app = newApp()
        val ghost = auth.generateToken(4711, "ghost", TEST_SECRET)
        val rec = app.get("/api/user", ghost)
        assertEquals(401, rec.code)
        assertEquals(listOf("user not found"), rec.errors())
    }

    @Test
    fun putUserSuccess() {
        val app = newApp()
        val alice = app.register("alice")
        val rec = app.put("/api/user", """{"user":{"email":"new@example.com","username":"alice2","password":"newpw","bio":"my bio","image":"http://img/a.png"}}""", alice.token)
        assertEquals(200, rec.code)
        val user = rec.bodyText().decodeJson(UserView())
        assertEquals("new@example.com", user.email)
        assertEquals("alice2", user.username)
        assertEquals("my bio", user.bio)
        assertEquals("http://img/a.png", user.image)
        // the new password and the new email log in, the old email does not
        assertEquals(200, app.post("/api/users/login", """{"user":{"email":"new@example.com","password":"newpw"}}""").code)
        assertEquals(401, app.post("/api/users/login", """{"user":{"email":"${alice.email}","password":"newpw"}}""").code)
    }

    @Test
    fun putUserUnauthorized() {
        val rec = newApp().put("/api/user", """{"user":{"bio":"x"}}""")
        assertEquals(401, rec.code)
    }

    @Test
    fun putUserPartialUpdateKeepsTheOtherFields() {
        val app = newApp()
        val alice = app.register("alice")
        assertEquals(200, app.put("/api/user", """{"user":{"bio":"first","image":"http://img/1.png"}}""", alice.token).code)
        val rec = app.put("/api/user", """{"user":{"bio":"second"}}""", alice.token)
        assertEquals(200, rec.code)
        val user = rec.bodyText().decodeJson(UserView())
        assertEquals("second", user.bio)
        assertEquals("http://img/1.png", user.image)
        assertEquals("alice", user.username)
        assertEquals(alice.email, user.email)
    }

    @Test
    fun putUserEmptyBodyChangesNothing() {
        val app = newApp()
        val alice = app.register("alice")
        val rec = app.put("/api/user", "{}", alice.token)
        assertEquals(200, rec.code)
        val user = rec.bodyText().decodeJson(UserView())
        assertEquals("alice", user.username)
        assertEquals(alice.email, user.email)
        // an empty string is "not given", so a bio cannot be cleared (as upstream)
        assertEquals(200, app.put("/api/user", """{"user":{"bio":"kept"}}""", alice.token).code)
        assertEquals("kept", app.put("/api/user", """{"user":{"bio":""}}""", alice.token).bodyText().decodeJson(UserView()).bio)
    }

    @Test
    fun putUserInvalidBody() {
        val app = newApp()
        val alice = app.register("alice")
        assertEquals(400, app.put("/api/user", "[", alice.token).code)
    }
}
