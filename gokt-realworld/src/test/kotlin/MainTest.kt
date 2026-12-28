import go.context.Context
import go.net.http.HandlerFunc
import go.net.http.errAbortHandler
import go.net.listen
import go.net.splitHostPort
import go.net.http.Request
import go.net.http.ResponseWriter
import go.strings.Builder
import go.net.http.httptest.newRecorder
import go.net.http.httptest.newRequest
import go.time.Millisecond
import go.time.sleep
import go.time.since
import go.time.now
import go.time.times
import gokotlin.GoTag
import gokotlin.GoTags
import gokotlin.concurrent.seconds
import gokotlin.concurrent.withCancel
import gokotlin.http.client
import gokotlin.http.get
import gokotlin.httptest.bodyText
import gokotlin.httptest.serve
import gokotlin.json.decodeJson
import gokotlin.slog.jsonLogger
import gokotlin.slog.textLogger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@GoTags("json")
class HealthView(
    @GoTag.Json("Version") var version: String = "",
    @GoTag.Json("Uptime") var uptime: String = "",
    @GoTag.Json("LastCommitHash") var lastCommitHash: String = "",
    @GoTag.Json("LastCommitTime") var lastCommitTime: String = "",
    @GoTag.Json("DirtyBuild") var dirtyBuild: Boolean = false,
)

@GoTags("json")
class AccessRecord(var method: String = "", var path: String = "", var query: String = "", var status: Int = 0, var bytes: Int = 0)

class MainTest {
    @Test
    fun getHealth() {
        val app = newApp()
        val rec = app.get("/health")
        assertEquals(200, rec.code)
        assertEquals("application/json", rec.header().get("Content-Type"))
        val health = rec.bodyText().decodeJson(HealthView())
        assertEquals("vtest", health.version)
        assertTrue(health.uptime.isNotEmpty())
    }

    @Test
    fun getOpenApi() {
        val rec = newApp().get("/openapi.yaml")
        assertEquals(200, rec.code)
        assertEquals("application/yaml", rec.header().get("Content-Type"))
        assertTrue(rec.bodyText().contains("openapi: 3.0.1"))
        assertTrue(rec.bodyText().contains("version: "))
    }

    @Test
    fun accessLogMiddleware() {
        class AccessCase(val method: String, val path: String, val query: String, val status: Int, val body: String)
        val cases = listOf(
            AccessCase("GET", "/test", "?key=value", 200, """{"hello":"world"}"""),
            AccessCase("POST", "/api", "", 201, """{"id":1}"""),
            AccessCase("DELETE", "/users/1", "", 204, ""),
        )
        for (c in cases) {
            val buffer = Builder()
            val handler = accesslog(HandlerFunc { w, _ ->
                w.writeHeader(c.status)
                // a 204 response refuses even an empty write: upstream ignores that error too (`w.Write(body) //nolint:errcheck`)
                try {
                    w.write(c.body.toByteArray())
                } catch (_: GoError) {
                }
            }, jsonLogger(buffer))
            handler.serve(c.method, c.path + c.query, c.body)
            val log = buffer.toString().decodeJson(AccessRecord())
            assertEquals(c.method, log.method)
            assertEquals(c.path, log.path)
            assertEquals(c.query.removePrefix("?"), log.query)
            assertEquals(c.body.length, log.bytes)
            assertEquals(c.status, log.status)
        }
    }

    @Test
    fun recoveryNormalHandlerIsUntouched() {
        val buffer = Builder()
        val handler = recovery(HandlerFunc { w, _ ->
            w.writeHeader(200)
            w.write("success".toByteArray())
        }, textLogger(buffer))
        val rec = handler.serve("GET", "/test")
        assertEquals(200, rec.code)
        assertEquals("success", rec.bodyText())
        assertEquals("", buffer.toString())
    }

    @Test
    fun recoveryAbortHandlerIsSwallowedSilently() {
        val buffer = Builder()
        val handler = recovery(HandlerFunc { _, _ -> throw errAbortHandler!! }, textLogger(buffer))
        val rec = handler.serve("GET", "/test")
        assertEquals(200, rec.code)
        assertEquals("", buffer.toString())
    }

    @Test
    fun recoveryPanicIsLoggedAndAnswered500() {
        val buffer = Builder()
        val handler = recovery(HandlerFunc { _, _ -> throw IllegalStateException("something went wrong") }, textLogger(buffer))
        val rec = handler.serve("GET", "/test")
        assertEquals(500, rec.code)
        assertEquals("something went wrong\n", rec.bodyText())
        assertTrue(buffer.toString().contains("panic!"))
        assertTrue(buffer.toString().contains("something went wrong"))
    }

    @Test
    fun recoveryAlsoCatchesGoRuntimePanics() {
        val zero = "0".toInt()
        val empty = emptyList<Int>()
        for (boom in listOf<() -> Unit>({ println(1 / zero) }, { println(empty[3]) })) {
            val buffer = Builder()
            val handler = recovery(HandlerFunc { _, _ -> boom() }, textLogger(buffer))
            val rec = handler.serve("GET", "/test")
            assertEquals(500, rec.code)
            assertTrue(buffer.toString().contains("panic!"))
        }
    }

    @Test
    fun recoveryAfterTheResponseStartedKeepsIt() {
        val buffer = Builder()
        val handler = recovery(HandlerFunc { w, _ ->
            w.writeHeader(202)
            throw IllegalStateException("late")
        }, textLogger(buffer))
        val rec = handler.serve("GET", "/test")
        assertEquals(202, rec.code)
        assertTrue(buffer.toString().contains("panic!"))
    }

    @Test
    fun corsPreflightRequest() {
        val rec = newApp().call("OPTIONS", "/api/users")
        assertEquals(200, rec.code)
        assertEquals("*", rec.header().get("Access-Control-Allow-Origin"))
        assertEquals("", rec.bodyText())
    }

    @Test
    fun corsHeadersOnActualRequests() {
        val app = newApp()
        assertEquals("*", app.get("/health").header().get("Access-Control-Allow-Origin"))
        assertEquals("*", app.post("/api/users", "{}").header().get("Access-Control-Allow-Origin"))
        // also on an error and on a route that does not exist
        assertEquals("*", app.get("/api/user").header().get("Access-Control-Allow-Origin"))
        assertEquals("*", app.get("/nothing-here").header().get("Access-Control-Allow-Origin"))
    }

    @Test
    fun unknownRoutesAndMethods() {
        val app = newApp()
        assertEquals(404, app.get("/nothing-here").code)
        assertEquals(405, app.call("PATCH", "/api/tags").code)
        assertEquals("GET, HEAD", app.call("PATCH", "/api/tags").header().get("Allow"))
    }

    @Test
    fun debugRoutesAreServed() {
        val app = newApp()
        assertEquals(200, app.get("/debug/vars").code)
        assertEquals(200, app.get("/debug/pprof/cmdline").code)
        assertTrue(app.get("/debug/pprof/").bodyText().contains("goroutine"))
    }

    /** Like upstream's TestMain: `run` on a free port with flags, a real HTTP request, then the shutdown through the context. */
    @Test
    fun runServesAndStopsWhenTheContextIsCancelled() {
        val listener = listen("tcp", "127.0.0.1:0")
        val (_, port) = splitHostPort(listener.addr().toString())
        listener.close()

        val (ctx, cancel) = go.context.background().withCancel()
        val done = Chan<String>(1)
        go {
            try {
                run(ctx, Builder(), listOf("test", "-port", port, "-jwt-secret", TEST_SECRET, "-db", ""), "vrun")
                done.send("")
            } catch (e: Exception) {
                done.send(e.message ?: "failed")
            }
        }
        val c = client {
            baseUrl = "http://127.0.0.1:$port"
            timeout = 5.seconds
        }
        val start = now()
        var health = HealthView()
        while (true) {
            try {
                health = c.get("/health", HealthView())
                break
            } catch (e: GoError) {
                assertTrue(since(start).seconds() < 5.0, "server did not start: ${e.message}")
                sleep(50 * Millisecond)
            }
        }
        assertEquals("vrun", health.version)
        cancel()
        assertEquals("", done.receive())
    }
}
