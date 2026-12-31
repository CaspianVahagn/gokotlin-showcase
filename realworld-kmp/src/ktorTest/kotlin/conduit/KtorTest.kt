package conduit

import conduit.golang.Logger
import conduit.sqlite.Database
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

class KtorTest {
    @Test
    fun loginAndAnArticleWithAndWithoutAToken() = conduitTest { client ->
        client.send("/api/users", """{"user":{"username":"ann","email":"ann@example.com","password":"secret"}}""")
        val login = client.send("/api/users/login", """{"user":{"email":"ann@example.com","password":"secret"}}""")
        assertEquals(HttpStatusCode.OK, login.status)
        val token = login.json("token").jsonPrimitive.content

        val article = """{"article":{"title":"My Title!","description":"d","body":"b","tagList":["x"]}}"""
        val anonymous = client.send("/api/articles", article)
        assertEquals(HttpStatusCode.Unauthorized, anonymous.status)
        assertEquals("missing authorization header", anonymous.error())

        val created = client.send("/api/articles", article, token)
        assertEquals(HttpStatusCode.Created, created.status)
        assertEquals("my-title", created.json("article").text("slug"))

        // reading needs no token, and a broken one reads as nobody
        assertEquals(HttpStatusCode.OK, client.get("/api/articles/my-title").status)
        assertEquals(HttpStatusCode.OK, client.get("/api/articles/my-title") { header("Authorization", "Token broken") }.status)
        assertEquals("my-title", client.get("/api/articles/my-title") { header("Authorization", "Token $token") }.json("article").text("slug"))
    }

    @Test
    fun errorsAreJson() = conduitTest { client ->
        val invalid = client.send("/api/users", """{"user":{"email":null}}""")
        assertEquals(HttpStatusCode.UnprocessableEntity, invalid.status)
        assertEquals("""{"errors":{"body":["email is required","password is required","username is required"]}}""", invalid.bodyAsText())

        val broken = client.send("/api/users", "{")
        assertEquals(HttpStatusCode.BadRequest, broken.status)
        broken.error()

        val text = client.post("/api/users") {
            contentType(ContentType.Text.Plain)
            setBody("{}")
        }
        assertEquals(HttpStatusCode.UnsupportedMediaType, text.status)

        val unknown = client.get("/api/articles/none")
        assertEquals(HttpStatusCode.NotFound, unknown.status)
        assertEquals("article not found", unknown.error())
    }

    private fun conduitTest(block: suspend (HttpClient) -> Unit) {
        val db = Database.open("")
        try {
            db.executeScript(Embedded.SCHEMA)
            testApplication {
                application { conduit(db, "secret", "test", Logger()) }
                block(client)
            }
        } finally {
            db.close()
        }
    }

    private suspend fun HttpClient.send(path: String, body: String, token: String? = null) = post(path) {
        contentType(ContentType.Application.Json)
        if (token != null) header(HttpHeaders.Authorization, "Token $token")
        setBody(body)
    }

    private suspend fun HttpResponse.json(member: String): JsonElement = Json.parseToJsonElement(bodyAsText()).jsonObject.getValue(member)

    private fun JsonElement.text(member: String) = jsonObject.getValue(member).jsonPrimitive.content

    private suspend fun HttpResponse.error() = json("errors").jsonObject.getValue("body").jsonArray.single().jsonPrimitive.content
}
