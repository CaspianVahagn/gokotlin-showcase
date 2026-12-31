@file:GoBlankImport("modernc.org/sqlite")

import auth.parseToken
import go.bytes.replace
import go.context.Context
import go.context.background
import go.context.withValue
import go.database.sql.DB
import go.database.sql.open
import go.errors.`is`
import go.expvar
import go.flag.ExitOnError
import go.flag.newFlagSet
import go.fmt.fprintf
import go.io.Writer
import go.log.slog.Logger
import go.log.slog.setDefault
import go.net.http.*
import go.net.http.pprof
import go.os.args
import go.os.exit
import go.os.getenv
import go.os.signal.notifyContext
import go.os.stderr
import go.os.stdout
import go.runtime.debug.readBuildInfo
import go.runtime.debug.setGCPercent
import go.syscall.SIGINT
import go.syscall.SIGTERM
import go.time.Time
import go.time.since
import gokotlin.GoBlankImport
import gokotlin.GoEmbed
import gokotlin.GoTag
import gokotlin.GoTags
import gokotlin.concurrent.onDone
import gokotlin.concurrent.seconds
import gokotlin.concurrent.withTimeout
import gokotlin.embedded
import gokotlin.http.*
import sqlite.Database
import gokotlin.slog.attr
import gokotlin.slog.jsonLogger
import go.time.now

fun main() {
    try {
        run(go.context.background(), stdout, args, Version)
    } catch (e: Exception) {
        fprintf(stderr, "%s\n", e.message)
        exit(1)
    }
}

/** Set at build time: `go build -ldflags "-X main.Version=v1.0.0"`. Optional; see [handleGetHealth]. */
var Version: String = ""

@GoEmbed("schema.sql")
val ddl: String = embedded()

/**
 * Initiates and starts the HTTP server and blocks until an OS signal cancels the context. Flags: `-port` (default 8080),
 * `-jwt-secret`, `-db` (a database file; empty is in memory).
 */
fun run(parent: Context, w: Writer, args: List<String>, version: String) {
    var port = 8080u
    var jwtSecret = "default-secret"
    var dbPath = ""
    val fs = newFlagSet(args[0], ExitOnError)
    fs.setOutput(w)
    fs.uintVar(port, "port", 8080u, "port for HTTP API")
    fs.stringVar(jwtSecret, "jwt-secret", "default-secret", "JWT signing secret")
    fs.stringVar(dbPath, "db", "", "database connection string (empty for in-memory)")
    fs.parse(args.drop(1))

    val (ctx, cancel) = notifyContext(parent, SIGINT, SIGTERM)
    setDefault(jsonLogger(w))
    val log = go.log.slog.default()

    // The live heap is a few megabytes, so Go would collect it all the time under load. This costs about 15 MB. GOGC in the environment wins.
    if (getenv("GOGC").isEmpty()) setGCPercent(400)

    val db = open("sqlite", if (dbPath.isNotEmpty()) dbPath else ":memory:")
    try {
        // one connection: SQLite locks, and an in-memory database lives in a single connection
        val connections = getenv("REALWORLD_CONNECTIONS")
        if (connections.isEmpty()) {
            db.setMaxOpenConns(1)
            db.exec("PRAGMA foreign_keys=ON")
        } else {
            openConnections(db, connections)
        }
        db.exec(ddl)

        // REALWORLD_QUEUE=off, for measurements: without the queue
        val workers = if (getenv("REALWORLD_QUEUE") == "off") 0 else connections.toIntOrNull() ?: 1
        val database = Database(db, workers)

        val server = Server()
        server.addr = ":$port"
        server.handler = route(log, version, database, jwtSecret)
        server.readHeaderTimeout = 10.seconds

        val errChan = Chan<GoError>(1)
        go {
            log.infoContext(ctx, "server started", attr("port", port.toLong()), attr("version", version))
            try {
                server.listenAndServe()
            } catch (e: GoError) {
                if (!`is`(e, errServerClosed)) errChan.send(e)
            }
        }

        select {
            onReceive(errChan) { e -> throw e }
            onDone(ctx) {
                log.infoContext(ctx, "shutting down server")
                val (shutdownCtx, shutdownCancel) = go.context.background().withTimeout(10.seconds)
                try {
                    server.shutdown(shutdownCtx)
                } finally {
                    shutdownCancel()
                }
                cancel()
            }
        }
    } finally {
        db.close()
    }
}

/**
 * `REALWORLD_CONNECTIONS=N`, for measurements: N connections to a database file in WAL mode, all with the same settings, so that several
 * requests can read at once. The pool keeps all of them open. realworld-kmp does the same.
 */
private fun openConnections(db: DB, value: String) {
    val n = value.toIntOrNull()?.takeIf { it > 0 } ?: throw IllegalArgumentException("REALWORLD_CONNECTIONS is not a number of connections: $value")
    db.setMaxOpenConns(n)
    db.setMaxIdleConns(n)
    val ctx = background()
    val connections = List(n) { db.conn(ctx) }
    var journal = ""
    connections.first().queryRowContext(ctx, "PRAGMA journal_mode=WAL").scan(ptr(journal))
    if (n > 1 && journal != "wal") throw IllegalArgumentException("REALWORLD_CONNECTIONS=$n needs a database file")
    for (connection in connections) {
        for (setting in listOf("foreign_keys=ON", "synchronous=NORMAL", "busy_timeout=5000", "cache_size=-2000", "mmap_size=0")) {
            connection.execContext(ctx, "PRAGMA $setting")
        }
        connection.close()
    }
}

/** All routes behind the middleware (`recovery` outermost, then `accesslog`, then `cors`). The single source of truth for the routes. */
fun route(log: Logger, version: String, db: Database, jwtSecret: String): Handler {
    val mux = newServeMux {
        get("/health", handleGetHealth(version))
        get("/openapi.yaml", handleGetOpenAPI(version))
        handle("/debug/", handleGetDebug())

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
    return recovery(accesslog(cors(mux), log), log)
}

@GoTags("json")
class HealthResponse(
    @GoTag.Json("Version") var version: String,
    @GoTag.Json("Uptime") var uptime: String,
    @GoTag.Json("LastCommitHash") var lastCommitHash: String,
    @GoTag.Json("LastCommitTime") var lastCommitTime: Time,
    @GoTag.Json("DirtyBuild") var dirtyBuild: Boolean,
)

/**
 * Responds with the health of the service: version (set with `-ldflags "-X main.Version=..."`), uptime, and the VCS revision, time and
 * modified flag that the Go toolchain records in the binary.
 */
fun handleGetHealth(version: String): (ResponseWriter, Request) -> Unit {
    var revision = ""
    var revisionTime = Time()
    var dirty = false
    val (buildInfo, _) = readBuildInfo()
    for (kv in buildInfo!!.settings) {
        if (kv.value.isEmpty()) continue
        when (kv.key) {
            "vcs.revision" -> revision = kv.value
            "vcs.time" -> revisionTime = go.time.parseResult(go.time.RFC3339, kv.value).getOrDefault(Time())
            "vcs.modified" -> dirty = kv.value == "true"
        }
    }
    val up = now()
    return { w, _ ->
        w.json(HealthResponse(version, since(up).toString(), revision, revisionTime, dirty))
    }
}

/** pprof and expvar, the same routes as the init functions of `net/http/pprof` and `expvar` register. */
fun handleGetDebug(): Handler = newServeMux {
    handleFunc("/debug/pprof/") { w, r -> pprof.index(w, r) }
    handleFunc("/debug/pprof/cmdline") { w, r -> pprof.cmdline(w, r) }
    handleFunc("/debug/pprof/profile") { w, r -> pprof.profile(w, r) }
    handleFunc("/debug/pprof/symbol") { w, r -> pprof.symbol(w, r) }
    handleFunc("/debug/pprof/trace") { w, r -> pprof.trace(w, r) }
    handle("/debug/vars", expvar.handler())
}

@GoEmbed("openapi.yaml")
val openAPI: ByteArray = embedded()

/** Serves the embedded OpenAPI file; its `${{ VERSION }}` placeholder is replaced by the version. */
fun handleGetOpenAPI(version: String): (ResponseWriter, Request) -> Unit {
    val body = replace(openAPI, "\${{ VERSION }}".toByteArray(), version.toByteArray(), 1)
    return { w, _ ->
        w.header().set("Content-Type", "application/yaml")
        w.writeHeader(200)
        w.write(body)
    }
}

/** Wraps a [ResponseWriter] and records the status and the number of bytes written. */
internal class ResponseRecorder(private val inner: ResponseWriter) : ResponseWriter {
    var status = 0
    var numBytes = 0

    override fun header(): Header = inner.header()

    override fun write(p: ByteArray): Int {
        numBytes += p.size
        return inner.write(p)
    }

    override fun writeHeader(statusCode: Int) {
        status = statusCode
        inner.writeHeader(statusCode)
    }
}

/** Logs every request: latency, method, path, query, ip, response status and bytes sent. */
fun accesslog(handler: Handler, log: Logger): Handler = handler.wrap { w, r, next ->
    val start = now()
    val wr = ResponseRecorder(w)
    next.serveHTTP(wr, r)
    log.infoContext(r.context(), "accessed",
        attr("latency", since(start).toString()),
        attr("method", r.method),
        attr("path", r.url.path),
        attr("query", r.url.rawQuery),
        attr("ip", r.remoteAddr),
        attr("status", wr.status),
        attr("bytes", wr.numBytes))
}

/** Recovers from a panic in a handler, logs it and answers 500 unless the response has started. Must be the outermost middleware. */
fun recovery(handler: Handler, log: Logger): Handler = handler.wrap { w, r, next ->
    val wr = ResponseRecorder(w)
    try {
        next.serveHTTP(wr, r)
    } catch (e: Throwable) {
        // http.ErrAbortHandler is how a handler stops a response on purpose: no log, no 500
        if (e is GoError && `is`(e, errAbortHandler)) return@wrap
        log.errorContext(r.context(), "panic!",
            attr("error", e.message ?: ""),
            attr("stack", e.stackTraceToString()),
            attr("method", r.method),
            attr("path", r.url.path),
            attr("query", r.url.rawQuery),
            attr("ip", r.remoteAddr))
        if (wr.status == 0) error(w, e.message ?: "", 500)
    }
}

/** Allows every origin, as the RealWorld frontends need; answers a preflight `OPTIONS` request with 200. */
fun cors(handler: Handler): Handler = handler.wrap { w, r, next ->
    w.header().set("Access-Control-Allow-Origin", "*")
    if (r.method == "OPTIONS") {
        w.writeHeader(200)
    } else {
        next.serveHTTP(w, r)
    }
}

private const val TOKEN_PREFIX = "Token "

/** The user id of an `Authorization: Token <jwt>` header; an [ApiException] 401 says what is wrong with it. */
private fun requireUser(r: Request, jwtSecret: String): Long {
    val header = r.header.get("Authorization")
    if (header.isEmpty()) apiError(401, "missing authorization header")
    if (!header.startsWith(TOKEN_PREFIX)) apiError(401, "invalid authorization header format")
    return try {
        parseToken(header.removePrefix(TOKEN_PREFIX), jwtSecret).userId
    } catch (e: Exception) {
        apiError(401, "invalid or expired token")
    }
}

private fun Request.withUser(userId: Long): Request = withContext(withValue(context(), UserIDKey, userId))!!

/** Validates the JWT and puts the user id in the request context; 401 when the token is missing or invalid. */
fun authenticate(next: (ResponseWriter, Request) -> Unit, jwtSecret: String): (ResponseWriter, Request) -> Unit = { w, r ->
    guarded(w) {
        val userId = requireUser(r, jwtSecret)
        next(w, r.withUser(userId))
    }
}

/** Like [authenticate], but a missing or invalid token continues as an anonymous request. */
fun authenticateOptional(next: (ResponseWriter, Request) -> Unit, jwtSecret: String): (ResponseWriter, Request) -> Unit = { w, r ->
    val userId = try {
        requireUser(r, jwtSecret)
    } catch (e: ApiException) {
        null
    }
    next(w, if (userId == null) r else r.withUser(userId))
}
