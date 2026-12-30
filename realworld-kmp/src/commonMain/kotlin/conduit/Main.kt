package conduit

import conduit.auth.parseToken
import conduit.golang.FlagExit
import conduit.golang.Flags
import conduit.golang.Logger
import conduit.golang.toGoString
import conduit.http.Handler
import conduit.http.Mux
import conduit.http.Request
import conduit.http.Response
import conduit.http.Server
import conduit.http.textError
import conduit.sqlite.Database
import kotlinx.coroutines.CancellationException
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** Runs the program and returns its exit code; [program] is the name that the usage text shows. */
suspend fun main(program: String, args: List<String>): Int = try {
    run(program, args, Embedded.VERSION)
    0
} catch (e: FlagExit) {
    writeStdout(e.output.encodeToByteArray())
    e.code
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    writeStderr("${e.message}\n")
    1
}

/**
 * Starts the HTTP server and waits for SIGINT or SIGTERM. Flags: `-port` (default 8080), `-jwt-secret`, `-db` (a database file; empty
 * is in memory).
 */
private suspend fun run(program: String, args: List<String>, version: String) {
    var port = 8080uL
    var jwtSecret = "default-secret"
    var dbPath = ""
    val flags = Flags(program)
    flags.uint("port", port, "port for HTTP API") { port = it }
    flags.string("jwt-secret", jwtSecret, "JWT signing secret") { jwtSecret = it }
    flags.string("db", dbPath, "database connection string (empty for in-memory)") { dbPath = it }
    flags.parse(args)

    val signal = ShutdownSignal()
    val log = Logger()
    val db = Database.open(dbPath, environmentVariable("REALWORLD_CONNECTIONS") ?: "")
    try {
        db.executeScript(Embedded.SCHEMA)
        val server = Server(route(log, version, db, jwtSecret, listOf(program) + args))
        log.info("server started", "port" to port, "version" to version)
        server.listen(port)

        signal.await()
        log.info("shutting down server")
        server.shutdown(10.seconds)
    } finally {
        db.close()
    }
}

/** All routes behind the middleware (`recovery` outermost, then `accesslog`, then `cors`). The single source of truth for the routes. */
private fun route(log: Logger, version: String, db: Database, jwtSecret: String, commandLine: List<String>): Handler {
    val mux = Mux {
        get("/health", handleGetHealth(version))
        get("/openapi.yaml", handleGetOpenAPI(version))
        debugRoutes(commandLine)

        post("/api/users", handlePostUsers(db, jwtSecret))
        post("/api/users/login", handlePostUsersLogin(db, jwtSecret))
        get("/api/user", authenticate(handleGetUser(db, jwtSecret), jwtSecret))
        put("/api/user", authenticate(handlePutUser(db, jwtSecret), jwtSecret))
        get("/api/profiles/{username}", authenticateOptional(handleGetProfilesUsername(db), jwtSecret))
        post("/api/profiles/{username}/follow", authenticate(handlePostProfilesUsernameFollow(db), jwtSecret))
        delete("/api/profiles/{username}/follow", authenticate(handleDeleteProfilesUsernameFollow(db), jwtSecret))
        get("/api/tags", handleGetTags(db))
        get("/api/articles/feed", authenticate(handleGetArticlesFeed(db), jwtSecret))
        get("/api/articles", authenticateOptional(handleGetArticles(db), jwtSecret))
        post("/api/articles", authenticate(handlePostArticles(db), jwtSecret))
        get("/api/articles/{slug}", authenticateOptional(handleGetArticlesSlug(db), jwtSecret))
        put("/api/articles/{slug}", authenticate(handlePutArticlesSlug(db), jwtSecret))
        delete("/api/articles/{slug}", authenticate(handleDeleteArticlesSlug(db), jwtSecret))
        post("/api/articles/{slug}/comments", authenticate(handlePostArticlesSlugComments(db), jwtSecret))
        get("/api/articles/{slug}/comments", authenticateOptional(handleGetArticlesSlugComments(db), jwtSecret))
        delete("/api/articles/{slug}/comments/{id}", authenticate(handleDeleteArticlesSlugCommentsID(db), jwtSecret))
        post("/api/articles/{slug}/favorite", authenticate(handlePostArticlesSlugFavorite(db), jwtSecret))
        delete("/api/articles/{slug}/favorite", authenticate(handleDeleteArticlesSlugFavorite(db), jwtSecret))
    }
    return recovery(accesslog(cors(mux::serve), log), log)
}

/** Logs every request: latency, method, path, query, ip, response status and bytes sent. */
private fun accesslog(next: Handler, log: Logger): Handler = { request ->
    val start = TimeSource.Monotonic.markNow()
    val response = next(request)
    log.info("accessed",
        "latency" to start.elapsedNow().toGoString(),
        "method" to request.method,
        "path" to request.target.path,
        "query" to request.target.rawQuery,
        "ip" to request.remoteAddress,
        "status" to (response.status ?: 0),
        "bytes" to response.body.size)
    response
}

/** Logs what a handler throws unexpectedly and answers 500. Must be the outermost middleware. */
private fun recovery(next: Handler, log: Logger): Handler = { request ->
    try {
        next(request)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        log.error("panic!",
            "error" to (e.message ?: ""),
            "stack" to e.stackTraceToString(),
            "method" to request.method,
            "path" to request.target.path,
            "query" to request.target.rawQuery,
            "ip" to request.remoteAddress)
        textError(e.message ?: "", 500)
    }
}

/** Allows every origin, as the RealWorld frontends need; answers a preflight `OPTIONS` request with 200. */
private fun cors(next: Handler): Handler = { request ->
    val response = if (request.method == "OPTIONS") Response(200) else next(request)
    response.withHeader("Access-Control-Allow-Origin", "*")
}

private const val TOKEN_PREFIX = "Token "

/** The user id of an `Authorization: Token <jwt>` header; an [ApiException] 401 says what is wrong with it. */
private fun requireUser(request: Request, jwtSecret: String): Long {
    val header = request.headers["Authorization"]
    if (header.isEmpty()) apiError(401, "missing authorization header")
    if (!header.startsWith(TOKEN_PREFIX)) apiError(401, "invalid authorization header format")
    return try {
        parseToken(header.removePrefix(TOKEN_PREFIX), jwtSecret).userId
    } catch (e: IllegalArgumentException) {
        apiError(401, "invalid or expired token")
    }
}

/** Checks the token and stores the user id in the request; 401 when the token is missing or invalid. */
private fun authenticate(next: Handler, jwtSecret: String): Handler = guarded { request ->
    request.userId = requireUser(request, jwtSecret)
    next(request)
}

/** Like [authenticate], but a missing or invalid token continues as an anonymous request. */
private fun authenticateOptional(next: Handler, jwtSecret: String): Handler = { request ->
    request.userId = try {
        requireUser(request, jwtSecret)
    } catch (e: ApiException) {
        null
    }
    next(request)
}
