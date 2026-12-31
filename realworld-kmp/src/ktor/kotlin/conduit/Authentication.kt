package conduit

import conduit.auth.AuthClaims
import conduit.auth.parseToken
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.AuthenticationFailedCause
import io.ktor.server.auth.AuthenticationStrategy
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.routing.Route

private const val TOKEN = "token"
private const val PREFIX = "Token "

/**
 * `Authorization: Token <jwt>`. Not Ktor's JWT provider, which exists on the JVM only; the token is checked by the same code as in
 * the other programs, and a 401 says what is wrong.
 */
fun Application.tokenAuthentication(secret: String) = install(Authentication) {
    provider(TOKEN) {
        authenticate { context ->
            val header = context.call.request.headers[HttpHeaders.Authorization]
            val problem = when {
                header.isNullOrEmpty() -> "missing authorization header"
                !header.startsWith(PREFIX) -> "invalid authorization header format"
                else -> try {
                    context.principal(parseToken(header.removePrefix(PREFIX), secret))
                    return@authenticate
                } catch (e: IllegalArgumentException) {
                    "invalid or expired token"
                }
            }
            // "no credentials" for a bad token too: an optional route then serves it as an anonymous request
            context.challenge(TOKEN, AuthenticationFailedCause.NoCredentials) { challenge, call ->
                call.respondErrors(HttpStatusCode.Unauthorized, listOf(problem))
                challenge.complete()
            }
        }
    }
}

/** Routes that need a signed-in user. */
fun Route.signedIn(build: Route.() -> Unit) = authenticate(TOKEN, build = build)

/** Routes that answer anonymous requests too. */
fun Route.maybeSignedIn(build: Route.() -> Unit) = authenticate(TOKEN, strategy = AuthenticationStrategy.Optional, build = build)

/** The user of a [signedIn] route. */
val ApplicationCall.userId: Long get() = principal<AuthClaims>()!!.userId

/** The user of a [maybeSignedIn] route, or null. */
val ApplicationCall.viewerId: Long? get() = principal<AuthClaims>()?.userId
