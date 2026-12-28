import gokotlin.httptest.bodyText
import gokotlin.json.decodeJson
import kotlin.test.Test
import kotlin.test.assertEquals

class ProfileTest {
    private fun profile(rec: go.net.http.httptest.ResponseRecorder) = rec.bodyText().decodeJson(ProfileBodyView()).profile

    @Test
    fun getProfileSuccess() {
        val app = newApp()
        val alice = app.register("alice")
        app.put("/api/user", """{"user":{"bio":"I am alice","image":"http://img/a.png"}}""", alice.token)
        val rec = app.get("/api/profiles/alice")
        assertEquals(200, rec.code)
        val p = profile(rec)
        assertEquals("alice", p.username)
        assertEquals("I am alice", p.bio)
        assertEquals("http://img/a.png", p.image)
        assertEquals(false, p.following)
    }

    @Test
    fun getProfileNotFound() {
        val rec = newApp().get("/api/profiles/nobody")
        assertEquals(404, rec.code)
        assertEquals(listOf("profile not found"), rec.errors())
    }

    @Test
    fun getProfileWithAuthAndAfterFollow() {
        val app = newApp()
        val viewer = app.register("viewer")
        app.register("target")
        assertEquals(false, profile(app.get("/api/profiles/target", viewer.token)).following)
        app.follow(viewer, "target")
        assertEquals(true, profile(app.get("/api/profiles/target", viewer.token)).following)
        // anonymous and with a bad token the profile is shown, not followed
        assertEquals(false, profile(app.get("/api/profiles/target")).following)
        assertEquals(false, profile(app.get("/api/profiles/target", "garbage")).following)
    }

    @Test
    fun postFollowSuccessAndIdempotent() {
        val app = newApp()
        val follower = app.register("follower")
        app.register("followed")
        for (i in 1..2) {
            val rec = app.post("/api/profiles/followed/follow", null, follower.token)
            assertEquals(200, rec.code)
            val p = profile(rec)
            assertEquals("followed", p.username)
            assertEquals(true, p.following)
        }
    }

    @Test
    fun postFollowErrors() {
        val app = newApp()
        val alice = app.register("alice")
        val notFound = app.post("/api/profiles/nobody/follow", null, alice.token)
        assertEquals(404, notFound.code)
        assertEquals(listOf("profile not found"), notFound.errors())

        val self = app.post("/api/profiles/alice/follow", null, alice.token)
        assertEquals(422, self.code)
        assertEquals(listOf("cannot follow yourself"), self.errors())

        assertEquals(401, app.post("/api/profiles/alice/follow", null).code)
    }

    @Test
    fun deleteFollowSuccessAndAlreadyUnfollowed() {
        val app = newApp()
        val follower = app.register("follower")
        app.register("followed")
        app.follow(follower, "followed")
        for (i in 1..2) {
            val rec = app.delete("/api/profiles/followed/follow", follower.token)
            assertEquals(200, rec.code)
            assertEquals(false, profile(rec).following)
        }
        assertEquals(false, profile(app.get("/api/profiles/followed", follower.token)).following)
    }

    @Test
    fun deleteFollowErrors() {
        val app = newApp()
        val alice = app.register("alice")
        val notFound = app.delete("/api/profiles/nobody/follow", alice.token)
        assertEquals(404, notFound.code)
        assertEquals(listOf("profile not found"), notFound.errors())

        val self = app.delete("/api/profiles/alice/follow", alice.token)
        assertEquals(422, self.code)
        assertEquals(listOf("cannot unfollow yourself"), self.errors())

        assertEquals(401, app.delete("/api/profiles/alice/follow").code)
    }
}
