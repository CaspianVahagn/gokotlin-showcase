import go.database.sql.open
import go.io.discard
import go.net.http.Handler
import go.net.http.httptest.ResponseRecorder
import gokotlin.GoTag
import gokotlin.GoTags
import gokotlin.httptest.bodyText
import gokotlin.httptest.serve
import gokotlin.json.decodeJson
import gokotlin.slog.jsonLogger
import kotlin.test.assertEquals

const val TEST_SECRET = "test-secret"

// What the tests read from the responses: only the fields they check (upstream's test files declare the same kind of structs).

@GoTags("json")
class UserView(var email: String = "", var token: String = "", var username: String = "", var bio: String = "", var image: String = "")

@GoTags("json")
class ErrorsView(@GoTag("json", "errors") var errorsOrNull: ErrorBodyView? = null) {
    val errors: ErrorBodyView get() = errorsOrNull!!
}

@GoTags("json")
class ErrorBodyView(var body: List<String> = emptyList())

@GoTags("json")
class AuthorView(var username: String = "", var bio: String = "", var image: String = "", var following: Boolean = false)

@GoTags("json")
class ArticleView(
    var slug: String = "",
    var title: String = "",
    var description: String = "",
    var body: String = "",
    var tagList: List<String> = emptyList(),
    var createdAt: String = "",
    var updatedAt: String = "",
    var favorited: Boolean = false,
    var favoritesCount: Long = 0,
    @GoTag("json", "author") var authorOrNull: AuthorView? = null,
) {
    val author: AuthorView get() = authorOrNull!!
}

@GoTags("json")
class ArticleBodyView(@GoTag("json", "article") var articleOrNull: ArticleView? = null) {
    val article: ArticleView get() = articleOrNull!!
}

@GoTags("json")
class ArticlesView(var articles: List<ArticleView> = emptyList(), var articlesCount: Long = 0)

@GoTags("json")
class ProfileBodyView(@GoTag("json", "profile") var profileOrNull: AuthorView? = null) {
    val profile: AuthorView get() = profileOrNull!!
}

@GoTags("json")
class CommentView(
    var id: Long = 0,
    var createdAt: String = "",
    var updatedAt: String = "",
    var body: String = "",
    @GoTag("json", "author") var authorOrNull: AuthorView? = null,
) {
    val author: AuthorView get() = authorOrNull!!
}

@GoTags("json")
class CommentBodyView(@GoTag("json", "comment") var commentOrNull: CommentView? = null) {
    val comment: CommentView get() = commentOrNull!!
}

@GoTags("json")
class CommentsView(var comments: List<CommentView> = emptyList())

@GoTags("json")
class TagsView(var tags: List<String> = emptyList())

class Session(val username: String, val email: String, val token: String)

/**
 * The whole server in one process: the routes behind the middleware on a fresh in-memory database (one per test, so tests do not share
 * data). Requests go through `Handler.ServeHTTP`; no socket is opened.
 */
class App(private val handler: Handler) {
    /** [token] is sent as `Authorization: Token <token>`; [authorization] is the whole header value. */
    fun call(method: String, path: String, body: String? = null, token: String? = null, authorization: String? = null): ResponseRecorder {
        val setup: go.net.http.Request.() -> Unit = {
            if (token != null) header.set("Authorization", "Token $token")
            if (authorization != null) header.set("Authorization", authorization)
        }
        return if (body == null) handler.serve(method, path, setup) else handler.serve(method, path, body, setup)
    }

    fun get(path: String, token: String? = null) = call("GET", path, null, token)
    fun post(path: String, body: String?, token: String? = null) = call("POST", path, body, token)
    fun put(path: String, body: String, token: String? = null) = call("PUT", path, body, token)
    fun delete(path: String, token: String? = null) = call("DELETE", path, null, token)

    fun register(username: String): Session {
        val email = "$username@example.com"
        val rec = post("/api/users", """{"user":{"username":"$username","email":"$email","password":"secret-$username"}}""")
        assertEquals(201, rec.code, rec.bodyText())
        return Session(username, email, rec.bodyText().decodeJson(UserView()).token)
    }

    fun createArticle(author: Session, title: String, tags: List<String> = emptyList()): ArticleView {
        val tagList = tags.joinToString(",") { "\"$it\"" }
        val rec = post("/api/articles", """{"article":{"title":"$title","description":"About $title","body":"Body of $title","tagList":[$tagList]}}""", author.token)
        assertEquals(201, rec.code, rec.bodyText())
        return rec.bodyText().decodeJson(ArticleBodyView()).article
    }

    fun comment(token: String, slug: String, body: String): CommentView {
        val rec = post("/api/articles/$slug/comments", """{"comment":{"body":"$body"}}""", token)
        assertEquals(201, rec.code, rec.bodyText())
        return rec.bodyText().decodeJson(CommentBodyView()).comment
    }

    fun follow(follower: Session, username: String) = assertEquals(200, post("/api/profiles/$username/follow", null, follower.token).code)
}

fun newApp(): App {
    val db = open("sqlite", ":memory:")
    db.setMaxOpenConns(1)
    db.exec("PRAGMA foreign_keys=ON")
    db.exec(ddl)
    return App(route(jsonLogger(discard), "vtest", db, TEST_SECRET))
}

fun ResponseRecorder.errors(): List<String> = bodyText().decodeJson(ErrorsView()).errors.body
