package conduit

import conduit.auth.generateToken
import conduit.sqlite.Database
import conduit.sqlite.User
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import kotlinx.serialization.Serializable

@Serializable
class NewUserRequest(val user: NewUser = NewUser())

@Serializable
class NewUser(val username: String = "", val email: String = "", val password: String = "")

@Serializable
class LoginRequest(val user: Login = Login())

@Serializable
class Login(val email: String = "", val password: String = "")

@Serializable
class UserUpdateRequest(val user: UserUpdate = UserUpdate())

/** An empty field keeps the stored value. */
@Serializable
class UserUpdate(val email: String = "", val username: String = "", val password: String = "", val bio: String = "", val image: String = "")

fun Route.userRoutes(db: Database, jwtSecret: String) {
    fun response(user: User) = userResponse(user, generateToken(user.id, user.username, jwtSecret))

    route("/users") {
        post {
            val new = call.receive<NewUserRequest>().user
            validate(
                "email is required" to new.email.isEmpty(),
                "password is required" to new.password.isEmpty(),
                "username is required" to new.username.isEmpty(),
            )
            val user = db.transaction {
                if (getUserByEmail(new.email) != null) apiError(409, "user with email ${new.email} already exists")
                createUser(new.username, new.email, new.password)
            }
            call.respond(HttpStatusCode.Created, response(user))
        }
        post("/login") {
            val login = call.receive<LoginRequest>().user
            validate(
                "email is required" to login.email.isEmpty(),
                "password is required" to login.password.isEmpty(),
            )
            val user = db.readTransaction { getUserByEmail(login.email) }
            // plain text comparison, as upstream
            if (user == null || user.password != login.password) apiError(401, "invalid credentials")
            call.respond(response(user))
        }
    }
    signedIn {
        route("/user") {
            get {
                val userId = call.userId
                val user = db.readTransaction { getUserById(userId) } ?: apiError(401, "user not found")
                call.respond(response(user))
            }
            put {
                val userId = call.userId
                val new = call.receive<UserUpdateRequest>().user
                val user = db.transaction {
                    updateUser(userId, new.email.ifEmpty { null }, new.username.ifEmpty { null }, new.password.ifEmpty { null },
                        new.bio.ifEmpty { null }, new.image.ifEmpty { null })
                }
                call.respond(response(user))
            }
        }
    }
}

/** 422 with the messages of all checks that failed. */
fun validate(vararg checks: Pair<String, Boolean>) {
    val errors = checks.filter { (_, failed) -> failed }.map { (message, _) -> message }
    if (errors.isNotEmpty()) throw ApiException(422, errors)
}
