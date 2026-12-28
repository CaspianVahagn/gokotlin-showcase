import go.database.sql.DB
import go.net.http.Request
import go.net.http.ResponseWriter
import gokotlin.GoTags
import gokotlin.sql.transaction
import sqlite.Queries
import sqlite.User

@GoTags("json")
class ProfileGetResponseBody(var username: String, var bio: String, var image: String, var following: Boolean)

@GoTags("json")
class ProfileGetResponseWrapper(val profile: ProfileGetResponseBody)

fun profileResponse(user: User, following: Boolean) =
    ProfileGetResponseWrapper(ProfileGetResponseBody(user.username, user.bio ?: "", user.image ?: "", following))

fun handleGetProfilesUsername(db: DB): (ResponseWriter, Request) -> Unit = { w, r ->
    guarded(w) {
        val username = r.pathValue("username")
        val viewerId = r.userId
        val response = db.transaction(r.context()) {
            val queries = Queries(this, r.context())
            val user = queries.getUserByUsername(username) ?: apiError(404, "profile not found")
            profileResponse(user, viewerId != null && queries.isFollowing(viewerId, user.id))
        }
        encodeResponse(200, response, w)
    }
}

fun handlePostProfilesUsernameFollow(db: DB): (ResponseWriter, Request) -> Unit = { w, r ->
    guarded(w) {
        val username = r.pathValue("username")
        val followerId = r.userId ?: apiError(401, "unauthorized")
        val response = db.transaction(r.context()) {
            val queries = Queries(this, r.context())
            val followed = queries.getUserByUsername(username) ?: apiError(404, "profile not found")
            if (followed.id == followerId) apiError(422, "cannot follow yourself")
            queries.createFollow(followerId, followed.id)
            profileResponse(followed, true)
        }
        encodeResponse(200, response, w)
    }
}

fun handleDeleteProfilesUsernameFollow(db: DB): (ResponseWriter, Request) -> Unit = { w, r ->
    guarded(w) {
        val username = r.pathValue("username")
        val followerId = r.userId ?: apiError(401, "unauthorized")
        val response = db.transaction(r.context()) {
            val queries = Queries(this, r.context())
            val followed = queries.getUserByUsername(username) ?: apiError(404, "profile not found")
            if (followed.id == followerId) apiError(422, "cannot unfollow yourself")
            queries.deleteFollow(followerId, followed.id)
            profileResponse(followed, false)
        }
        encodeResponse(200, response, w)
    }
}
