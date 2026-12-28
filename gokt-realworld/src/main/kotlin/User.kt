import auth.generateToken
import go.context.Context
import go.database.sql.DB
import go.net.http.Request
import go.net.http.ResponseWriter
import go.net.http.error
import gokotlin.GoTag
import gokotlin.GoTags
import gokotlin.http.json
import gokotlin.json.jsonDecoder
import gokotlin.sql.isNoRows
import gokotlin.sql.transaction
import go.context.withValue
import sqlite.Queries

/** The key of the signed-in user's id in the request context (upstream: `type contextKey string`). */
object UserIDKey

/** The id that `authenticate` / `authenticateOptional` stored in the request context, or null for an anonymous request. */
val Request.userId: Long? get() = context().value(UserIDKey) as? Long

/** An error response: [status] and the messages of `{"errors": {"body": [...]}}`. */
class ApiException(val status: Int, val errors: List<String>) : Exception(errors.joinToString("; "))

fun apiError(status: Int, message: String): Nothing = throw ApiException(status, listOf(message))

/** A request body that is not JSON of the expected shape: answered as plain text (`http.Error`), as upstream does. */
class BadRequestBody(message: String) : Exception(message)

/**
 * Runs a handler body and turns what it throws into the response upstream writes with `encodeErrorResponse`: an [ApiException] as it is,
 * a database error (a `GoError`) as 500 with the driver's message. Kotlin exceptions must not leave a function that Go calls.
 */
fun guarded(w: ResponseWriter, block: () -> Unit) {
    try {
        block()
    } catch (e: ApiException) {
        encodeErrorResponse(e.status, e.errors, w)
    } catch (e: BadRequestBody) {
        error(w, e.message ?: "", 400)
    } catch (e: GoError) {
        encodeErrorResponse(500, listOf(e.message), w)
    }
}

/** Decodes the request body into [target] as `json.NewDecoder(r.Body).Decode` does and returns it. */
fun <T : Any> Request.decodeBody(target: T): T {
    try {
        body!!.jsonDecoder().decode(target)
    } catch (e: GoError) {
        throw BadRequestBody(e.message)
    }
    return target
}

fun encodeErrorResponse(status: Int, errs: List<String>, w: ResponseWriter) {
    encodeResponse(status, ErrorResponseBody(ErrorBody(errs)), w)
}

fun encodeResponse(status: Int, body: Any, w: ResponseWriter) {
    w.json(body, status)
}

fun String.orNull(): String? = ifEmpty { null }

@GoTags("json")
class ErrorBody(var body: List<String> = emptyList())

@GoTags("json")
class ErrorResponseBody(val errors: ErrorBody = ErrorBody())

// ---- POST /api/users

@GoTags("json")
class UserPostFields(var username: String = "", var email: String = "", var password: String = "")

@GoTags("json")
private class UserPostRequestBody(var user: UserPostFields? = UserPostFields()) {
    fun validate(): List<String> {
        val u = user ?: UserPostFields()
        return buildList {
            if (u.email.isEmpty()) add("email is required")
            if (u.password.isEmpty()) add("password is required")
            if (u.username.isEmpty()) add("username is required")
        }
    }
}

@GoTags("json")
class UserPostResponseBody(var email: String, var token: String, var username: String, var bio: String, var image: String)

fun userResponse(user: sqlite.User, token: String) =
    UserPostResponseBody(user.email, token, user.username, user.bio ?: "", user.image ?: "")

fun handlePostUsers(db: DB, jwtSecret: String): (ResponseWriter, Request) -> Unit = { w, r ->
    guarded(w) {
        val request = r.decodeBody(UserPostRequestBody())
        val errs = request.validate()
        if (errs.isNotEmpty()) throw ApiException(422, errs)
        val fields = request.user!!

        val user = db.transaction(r.context()) {
            val queries = Queries(this, r.context())
            if (queries.getUserByEmail(fields.email) != null) apiError(409, "user with email ${fields.email} already exists")
            queries.createUser(fields.username, fields.email, fields.password)
        }
        encodeResponse(201, userResponse(user, generateToken(user.id, user.username, jwtSecret)), w)
    }
}

// ---- POST /api/users/login

@GoTags("json")
class UserLoginFields(var email: String = "", var password: String = "")

@GoTags("json")
private class UserLoginRequestBody(var user: UserLoginFields? = UserLoginFields()) {
    fun validate(): List<String> {
        val u = user ?: UserLoginFields()
        return buildList {
            if (u.email.isEmpty()) add("email is required")
            if (u.password.isEmpty()) add("password is required")
        }
    }
}

fun handlePostUsersLogin(db: DB, jwtSecret: String): (ResponseWriter, Request) -> Unit = { w, r ->
    guarded(w) {
        val request = r.decodeBody(UserLoginRequestBody())
        val errs = request.validate()
        if (errs.isNotEmpty()) throw ApiException(422, errs)
        val fields = request.user!!

        val user = db.transaction(r.context()) { Queries(this, r.context()).getUserByEmail(fields.email) }
        // plain text comparison, as upstream
        if (user == null || user.password != fields.password) apiError(401, "invalid credentials")
        encodeResponse(200, userResponse(user, generateToken(user.id, user.username, jwtSecret)), w)
    }
}

// ---- GET /api/user, PUT /api/user

fun handleGetUser(db: DB, jwtSecret: String): (ResponseWriter, Request) -> Unit = { w, r ->
    guarded(w) {
        val userId = r.userId ?: apiError(401, "unauthorized")
        val user = db.transaction(r.context()) { Queries(this, r.context()).getUserById(userId) } ?: apiError(401, "user not found")
        encodeResponse(200, userResponse(user, generateToken(user.id, user.username, jwtSecret)), w)
    }
}

@GoTags("json")
class UserPutFields(
    @GoTag.Json("email", omitEmpty = true) var email: String = "",
    @GoTag.Json("username", omitEmpty = true) var username: String = "",
    @GoTag.Json("password", omitEmpty = true) var password: String = "",
    @GoTag.Json("bio", omitEmpty = true) var bio: String = "",
    @GoTag.Json("image", omitEmpty = true) var image: String = "",
)

@GoTags("json")
private class UserPutRequestBody(var user: UserPutFields? = UserPutFields())

fun handlePutUser(db: DB, jwtSecret: String): (ResponseWriter, Request) -> Unit = { w, r ->
    guarded(w) {
        val userId = r.userId ?: apiError(401, "unauthorized")
        val request = r.decodeBody(UserPutRequestBody())
        val fields = request.user ?: UserPutFields()

        // an empty field keeps the stored value (COALESCE)
        val user = db.transaction(r.context()) {
            Queries(this, r.context()).updateUser(userId, fields.email.orNull(), fields.username.orNull(), fields.password.orNull(), fields.bio.orNull(), fields.image.orNull())
        }
        encodeResponse(200, userResponse(user, generateToken(user.id, user.username, jwtSecret)), w)
    }
}
