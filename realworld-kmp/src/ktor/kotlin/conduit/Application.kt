package conduit

import conduit.golang.Logger
import conduit.golang.toGoString
import conduit.sqlite.Database
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.plugins.autohead.AutoHeadResponse
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.cors.routing.CORS
import io.ktor.server.plugins.defaultheaders.DefaultHeaders
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.serialization.json.Json
import kotlin.time.TimeSource

/** The whole server: the plugins and the routes. */
fun Application.conduit(db: Database, jwtSecret: String, version: String, log: Logger) {
    // first, so that it also sees what the other plugins answer themselves
    install(AccessLog) { logger = log }
    install(DefaultHeaders)
    install(CORS) {
        anyHost()
        allowMethod(HttpMethod.Put)
        allowMethod(HttpMethod.Delete)
        allowHeader(HttpHeaders.Authorization)
        allowNonSimpleContentTypes = true
    }
    install(AutoHeadResponse)
    install(ContentNegotiation) {
        json(Json {
            ignoreUnknownKeys = true
            coerceInputValues = true // a null field counts as a missing one
        })
    }
    errorPages(log)
    tokenAuthentication(jwtSecret)

    val up = TimeSource.Monotonic.markNow()
    val commitTime = Embedded.VCS_TIME.ifEmpty { "0001-01-01T00:00:00Z" }
    val openApi = Embedded.OPENAPI.replaceFirst("\${{ VERSION }}", version).encodeToByteArray()

    routing {
        get("/health") {
            call.respond(HealthResponse(version, up.elapsedNow().toGoString(), Embedded.VCS_REVISION, commitTime, Embedded.VCS_MODIFIED))
        }
        get("/openapi.yaml") {
            call.respondBytes(openApi, ContentType("application", "yaml"))
        }
        route("/api") {
            userRoutes(db, jwtSecret)
            profileRoutes(db)
            articleRoutes(db)
            commentRoutes(db)
            get("/tags") {
                call.respond(TagsResponseBody(db.readTransaction { getAllTags() }))
            }
        }
    }
}
