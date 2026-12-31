package conduit

import conduit.http.Handler
import conduit.http.json
import conduit.sqlite.Database
import conduit.sqlite.User
import kotlinx.serialization.Serializable

@Serializable
class ProfileGetResponseBody(val username: String, val bio: String, val image: String, val following: Boolean)

@Serializable
class ProfileGetResponseWrapper(val profile: ProfileGetResponseBody)

fun profileResponse(user: User, following: Boolean) =
    ProfileGetResponseWrapper(ProfileGetResponseBody(user.username, user.bio ?: "", user.image ?: "", following))

fun handleGetProfilesUsername(db: Database): Handler = guarded { r ->
    val username = r.pathValue("username")
    val viewerId = r.userId
    val response = db.readTransaction {
        val user = getUserByUsername(username) ?: apiError(404, "profile not found")
        profileResponse(user, viewerId != null && isFollowing(viewerId, user.id))
    }
    json(response)
}

fun handlePostProfilesUsernameFollow(db: Database): Handler = guarded { r ->
    val username = r.pathValue("username")
    val followerId = r.userId ?: apiError(401, "unauthorized")
    val response = db.transaction {
        val followed = getUserByUsername(username) ?: apiError(404, "profile not found")
        if (followed.id == followerId) apiError(422, "cannot follow yourself")
        createFollow(followerId, followed.id)
        profileResponse(followed, true)
    }
    json(response)
}

fun handleDeleteProfilesUsernameFollow(db: Database): Handler = guarded { r ->
    val username = r.pathValue("username")
    val followerId = r.userId ?: apiError(401, "unauthorized")
    val response = db.transaction {
        val followed = getUserByUsername(username) ?: apiError(404, "profile not found")
        if (followed.id == followerId) apiError(422, "cannot unfollow yourself")
        deleteFollow(followerId, followed.id)
        profileResponse(followed, false)
    }
    json(response)
}
