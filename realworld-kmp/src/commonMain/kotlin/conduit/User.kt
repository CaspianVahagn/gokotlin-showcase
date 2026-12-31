package conduit

import conduit.auth.generateToken
import conduit.http.Handler
import conduit.http.Request
import conduit.http.Response
import conduit.http.json
import conduit.http.textError
import conduit.json.JsonException
import conduit.json.JsonStruct
import conduit.sqlite.Database
import conduit.sqlite.DatabaseException
import conduit.sqlite.User
import kotlinx.serialization.Serializable

/** An error response: [status] and the messages of `{"errors": {"body": [...]}}`. */
class ApiException(val status: Int, val errors: List<String>) : Exception(errors.joinToString("; "))

fun apiError(status: Int, message: String): Nothing = throw ApiException(status, listOf(message))

/** Runs a handler body and turns what it throws into a response: a [JsonException] is plain text, the others are `{"errors": ...}`. */
fun guarded(block: suspend (Request) -> Response): Handler = { request ->
    try {
        block(request)
    } catch (e: ApiException) {
        errorResponse(e.status, e.errors)
    } catch (e: JsonException) {
        textError(e.message ?: "", 400)
    } catch (e: DatabaseException) {
        errorResponse(500, listOf(e.message ?: ""))
    }
}

/** Reads the request body into [target] and returns it. */
suspend fun <T : JsonStruct> Request.decodeBody(target: T): T {
    val body = readBody()
    target.decode(body.bytes, body.error)
    return target
}

private fun errorResponse(status: Int, errors: List<String>) = json(ErrorResponseBody(ErrorBody(errors)), status)

private fun String.orNull(): String? = ifEmpty { null }

@Serializable
class ErrorBody(val body: List<String>)

@Serializable
class ErrorResponseBody(val errors: ErrorBody)

// ---- POST /api/users

private class UserPostFields : JsonStruct("main.UserPostFields") {
    val username by string()
    val email by string()
    val password by string()
}

private class UserPostRequestBody : JsonStruct("main.userPostRequestBody") {
    val user by struct(::UserPostFields)

    fun validate(): List<String> = buildList {
        if (user.email.isEmpty()) add("email is required")
        if (user.password.isEmpty()) add("password is required")
        if (user.username.isEmpty()) add("username is required")
    }
}

@Serializable
class UserPostResponseBody(val email: String, val token: String, val username: String, val bio: String, val image: String)

fun userResponse(user: User, token: String) =
    UserPostResponseBody(user.email, token, user.username, user.bio ?: "", user.image ?: "")

fun handlePostUsers(db: Database, jwtSecret: String): Handler = guarded { r ->
    val request = r.decodeBody(UserPostRequestBody())
    val errs = request.validate()
    if (errs.isNotEmpty()) throw ApiException(422, errs)
    val fields = request.user

    val user = db.transaction {
        if (getUserByEmail(fields.email) != null) apiError(409, "user with email ${fields.email} already exists")
        createUser(fields.username, fields.email, fields.password)
    }
    json(userResponse(user, generateToken(user.id, user.username, jwtSecret)), 201)
}

// ---- POST /api/users/login

private class UserLoginFields : JsonStruct("main.UserLoginFields") {
    val email by string()
    val password by string()
}

private class UserLoginRequestBody : JsonStruct("main.userLoginRequestBody") {
    val user by struct(::UserLoginFields)

    fun validate(): List<String> = buildList {
        if (user.email.isEmpty()) add("email is required")
        if (user.password.isEmpty()) add("password is required")
    }
}

fun handlePostUsersLogin(db: Database, jwtSecret: String): Handler = guarded { r ->
    val request = r.decodeBody(UserLoginRequestBody())
    val errs = request.validate()
    if (errs.isNotEmpty()) throw ApiException(422, errs)
    val fields = request.user

    val user = db.readTransaction { getUserByEmail(fields.email) }
    // plain text comparison, as upstream
    if (user == null || user.password != fields.password) apiError(401, "invalid credentials")
    json(userResponse(user, generateToken(user.id, user.username, jwtSecret)))
}

// ---- GET /api/user, PUT /api/user

fun handleGetUser(db: Database, jwtSecret: String): Handler = guarded { r ->
    val userId = r.userId ?: apiError(401, "unauthorized")
    val user = db.readTransaction { getUserById(userId) } ?: apiError(401, "user not found")
    json(userResponse(user, generateToken(user.id, user.username, jwtSecret)))
}

private class UserPutFields : JsonStruct("main.UserPutFields") {
    val email by string()
    val username by string()
    val password by string()
    val bio by string()
    val image by string()
}

private class UserPutRequestBody : JsonStruct("main.userPutRequestBody") {
    val user by struct(::UserPutFields)
}

fun handlePutUser(db: Database, jwtSecret: String): Handler = guarded { r ->
    val userId = r.userId ?: apiError(401, "unauthorized")
    val request = r.decodeBody(UserPutRequestBody())
    val fields = request.user

    // an empty field keeps the stored value (COALESCE)
    val user = db.transaction {
        updateUser(userId, fields.email.orNull(), fields.username.orNull(), fields.password.orNull(), fields.bio.orNull(), fields.image.orNull())
    }
    json(userResponse(user, generateToken(user.id, user.username, jwtSecret)))
}
