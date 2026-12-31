package conduit

import conduit.sqlite.Database
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route

fun Route.profileRoutes(db: Database) = route("/profiles/{username}") {
    maybeSignedIn {
        get {
            val username = call.parameters["username"]!!
            val viewerId = call.viewerId
            val response = db.readTransaction {
                val user = getUserByUsername(username) ?: apiError(404, "profile not found")
                profileResponse(user, viewerId != null && isFollowing(viewerId, user.id))
            }
            call.respond(response)
        }
    }
    signedIn {
        route("/follow") {
            post {
                val username = call.parameters["username"]!!
                val followerId = call.userId
                val response = db.transaction {
                    val followed = getUserByUsername(username) ?: apiError(404, "profile not found")
                    if (followed.id == followerId) apiError(422, "cannot follow yourself")
                    createFollow(followerId, followed.id)
                    profileResponse(followed, true)
                }
                call.respond(response)
            }
            delete {
                val username = call.parameters["username"]!!
                val followerId = call.userId
                val response = db.transaction {
                    val followed = getUserByUsername(username) ?: apiError(404, "profile not found")
                    if (followed.id == followerId) apiError(422, "cannot unfollow yourself")
                    deleteFollow(followerId, followed.id)
                    profileResponse(followed, false)
                }
                call.respond(response)
            }
        }
    }
}
