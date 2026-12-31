package conduit

import conduit.golang.Logger
import conduit.sqlite.DatabaseException
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.ContentTransformationException
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.response.respond

/** `{"errors": {"body": [...]}}`, the error shape of the API. */
suspend fun ApplicationCall.respondErrors(status: HttpStatusCode, errors: List<String>) =
    respond(status, ErrorResponseBody(ErrorBody(errors)))

fun Application.errorPages(log: Logger) = install(StatusPages) {
    // Registered first: for a subclass of a registered class, StatusPages on Kotlin/Native takes the last handler that matches,
    // not the nearest one as on the JVM.
    exception<Throwable> { call, e ->
        log.error("panic!",
            "error" to (e.message ?: ""),
            "stack" to e.stackTraceToString(),
            "method" to call.request.httpMethod.value,
            "path" to call.request.path())
        call.respondErrors(HttpStatusCode.InternalServerError, listOf(e.message ?: ""))
    }
    exception<ApiException> { call, e -> call.respondErrors(HttpStatusCode.fromValue(e.status), e.errors) }
    exception<DatabaseException> { call, e -> call.respondErrors(HttpStatusCode.InternalServerError, listOf(e.message ?: "")) }
    // a body that is not the expected JSON
    exception<BadRequestException> { call, e -> call.respondErrors(HttpStatusCode.BadRequest, listOf(e.message ?: "")) }
    // a body whose Content-Type is not JSON
    exception<ContentTransformationException> { call, e -> call.respondErrors(HttpStatusCode.UnsupportedMediaType, listOf(e.message ?: "")) }
}
