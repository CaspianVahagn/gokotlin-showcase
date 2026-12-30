package conduit

import conduit.http.Headers
import conduit.http.Mux
import conduit.http.Request
import conduit.http.Response
import conduit.http.BodyContent
import conduit.http.Target
import conduit.http.cleanPath
import conduit.http.formatAddress
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class HttpTest {
    private val mux = Mux {
        for (path in listOf("/a/{name}", "/a/{name}/b", "/a/feed")) get(path) { Response(200, body = "$path ${it.pathValue("name")}".encodeToByteArray()) }
        put("/a/{name}") { Response(200, body = "put".encodeToByteArray()) }
        any("/tree/") { Response(200, body = "tree".encodeToByteArray()) }
    }

    private fun serve(method: String, target: String): Response = runBlocking {
        mux.serve(Request(method, assertNotNull(Target.parse(target)), Headers(emptyList()), "", 1) { BodyContent(ByteArray(0), null) })
    }

    private fun bodyOf(method: String, target: String) = serve(method, target).body.decodeToString()

    @Test
    fun routes() {
        assertEquals("/a/{name} x y", bodyOf("GET", "/a/x%20y"))
        assertEquals("/a/{name} x/y", bodyOf("GET", "/a/x%2Fy"))
        assertEquals("/a/feed ", bodyOf("GET", "/a/feed?q"))
        assertEquals("put", bodyOf("PUT", "/a/feed"))
        assertEquals("/a/{name}/b feed", bodyOf("HEAD", "/a/feed/b"))
        assertEquals("tree", bodyOf("PATCH", "/tree/x/y"))
        assertEquals(404, serve("GET", "/a/").status)
        assertEquals(404, serve("GET", "/a/%2F").status)
        assertEquals(404, serve("GET", "/b").status)
    }

    @Test
    fun methodsAndRedirects() {
        val notAllowed = serve("DELETE", "/a/x")
        assertEquals(405, notAllowed.status)
        assertEquals("GET, HEAD, PUT", notAllowed.headers.first { it.first == "Allow" }.second)
        for ((from, to) in mapOf("/tree" to "/tree/", "//a/./x/../y?q=1" to "/a/y?q=1", "/tree/x/.." to "/tree/")) {
            val redirect = serve("GET", from)
            assertEquals(307, redirect.status, from)
            assertEquals(to, redirect.headers.first { it.first == "Location" }.second)
        }
    }

    @Test
    fun targets() {
        assertNull(Target.parse("a"))
        assertNull(Target.parse("/%zz"))
        assertNull(Target.parse("http://a^b/"))
        assertNull(Target.parse("/\u0001"))
        assertEquals("/x", Target.parse("http://host/x?y")?.path)
        val target = assertNotNull(Target.parse("/x?a=1+2&a=3&b=%zz&b=4&c;d=5&e&f=%C3%A9"))
        assertEquals("1 2", target.query("a"))
        assertEquals("4", target.query("b"))
        assertNull(target.query("d"))
        assertEquals("", target.query("e"))
        assertEquals("é", target.query("f"))
        assertEquals("/", cleanPath("/../."))
        assertEquals("/a/", cleanPath("/a//"))
    }

    @Test
    fun addresses() {
        val mapped = ByteArray(16).also { it[10] = -1; it[11] = -1; it[12] = 127; it[15] = 1 }
        assertEquals("127.0.0.1:80", formatAddress(mapped, 80))
        assertEquals("[::1]:80", formatAddress(ByteArray(16).also { it[15] = 1 }, 80))
    }
}
