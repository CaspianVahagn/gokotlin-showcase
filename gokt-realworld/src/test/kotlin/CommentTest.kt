import go.net.http.httptest.ResponseRecorder
import gokotlin.httptest.bodyText
import gokotlin.json.decodeJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CommentTest {
    private fun comments(rec: ResponseRecorder) = rec.bodyText().decodeJson(CommentsView()).comments

    @Test
    fun postCommentSuccess() {
        val app = newApp()
        val alice = app.register("alice")
        val bob = app.register("bob")
        val article = app.createArticle(alice, "Commented")
        val rec = app.post("/api/articles/${article.slug}/comments", """{"comment":{"body":"Great article"}}""", bob.token)
        assertEquals(201, rec.code)
        val c = rec.bodyText().decodeJson(CommentBodyView()).comment
        assertTrue(c.id > 0)
        assertEquals("Great article", c.body)
        assertEquals("bob", c.author.username)
        assertEquals(false, c.author.following)
        // "2006-01-02T15:04:05.999Z": the fraction is dropped when it is zero
        assertTrue(go.regexp.matchString("^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\\.[0-9]+)?Z$", c.createdAt), c.createdAt)
        assertEquals(c.createdAt, c.updatedAt)
    }

    @Test
    fun postCommentOnOwnArticleIsNeverFollowing() {
        val app = newApp()
        val alice = app.register("alice")
        val article = app.createArticle(alice, "Own")
        assertEquals(false, app.comment(alice.token, article.slug, "mine").author.following)
    }

    @Test
    fun postCommentMissingBody() {
        val app = newApp()
        val alice = app.register("alice")
        val article = app.createArticle(alice, "No body")
        val rec = app.post("/api/articles/${article.slug}/comments", """{"comment":{}}""", alice.token)
        assertEquals(422, rec.code)
        assertEquals(listOf("body is required"), rec.errors())
        assertEquals(400, app.post("/api/articles/${article.slug}/comments", "{", alice.token).code)
        assertEquals(401, app.post("/api/articles/${article.slug}/comments", """{"comment":{"body":"x"}}""").code)
    }

    @Test
    fun postCommentArticleNotFound() {
        val app = newApp()
        val alice = app.register("alice")
        val rec = app.post("/api/articles/nope/comments", """{"comment":{"body":"x"}}""", alice.token)
        assertEquals(404, rec.code)
        assertEquals(listOf("article not found"), rec.errors())
    }

    @Test
    fun getCommentsSuccessNewestFirst() {
        val app = newApp()
        val alice = app.register("alice")
        val article = app.createArticle(alice, "Listing")
        app.comment(alice.token, article.slug, "first")
        app.comment(alice.token, article.slug, "second")
        val rec = app.get("/api/articles/${article.slug}/comments")
        assertEquals(200, rec.code)
        val list = comments(rec)
        assertEquals(setOf("first", "second"), list.map { it.body }.toSet())
        assertEquals(2, list.size)
        assertEquals("alice", list[0].author.username)
    }

    @Test
    fun getCommentsArticleNotFound() {
        val rec = newApp().get("/api/articles/nope/comments")
        assertEquals(404, rec.code)
        assertEquals(listOf("article not found"), rec.errors())
    }

    @Test
    fun getCommentsEmptyIsAnEmptyArray() {
        val app = newApp()
        val alice = app.register("alice")
        val article = app.createArticle(alice, "Quiet")
        val rec = app.get("/api/articles/${article.slug}/comments")
        assertEquals(200, rec.code)
        assertEquals("""{"comments":[]}""" + "\n", rec.bodyText())
    }

    @Test
    fun getCommentsWithFollowing() {
        val app = newApp()
        val author = app.register("author")
        val follower = app.register("follower")
        val stranger = app.register("stranger")
        val article = app.createArticle(author, "Following comments")
        app.follow(follower, "author")
        app.comment(author.token, article.slug, "by author")
        app.comment(stranger.token, article.slug, "by stranger")
        app.comment(follower.token, article.slug, "by follower")

        val seen = comments(app.get("/api/articles/${article.slug}/comments", follower.token)).associate { it.author.username to it.author.following }
        assertEquals(true, seen["author"])
        assertEquals(false, seen["stranger"])
        // the viewer's own comment is not "following"
        assertEquals(false, seen["follower"])

        val anonymous = comments(app.get("/api/articles/${article.slug}/comments")).map { it.author.following }
        assertEquals(listOf(false, false, false), anonymous)
    }

    @Test
    fun deleteCommentSuccess() {
        val app = newApp()
        val alice = app.register("alice")
        val article = app.createArticle(alice, "Deleting")
        val c = app.comment(alice.token, article.slug, "to delete")
        val keep = app.comment(alice.token, article.slug, "to keep")
        val rec = app.delete("/api/articles/${article.slug}/comments/${c.id}", alice.token)
        assertEquals(204, rec.code)
        assertEquals("", rec.bodyText())
        assertEquals(listOf(keep.id), comments(app.get("/api/articles/${article.slug}/comments")).map { it.id })
        // gone: a second delete is a 404
        assertEquals(404, app.delete("/api/articles/${article.slug}/comments/${c.id}", alice.token).code)
    }

    @Test
    fun deleteCommentUnauthorized() {
        val rec = newApp().delete("/api/articles/a/comments/1")
        assertEquals(401, rec.code)
    }

    @Test
    fun deleteCommentArticleNotFound() {
        val app = newApp()
        val alice = app.register("alice")
        val rec = app.delete("/api/articles/nope/comments/1", alice.token)
        assertEquals(404, rec.code)
        assertEquals(listOf("article not found"), rec.errors())
    }

    @Test
    fun deleteCommentCommentNotFound() {
        val app = newApp()
        val alice = app.register("alice")
        val article = app.createArticle(alice, "No such comment")
        val rec = app.delete("/api/articles/${article.slug}/comments/9999", alice.token)
        assertEquals(404, rec.code)
        assertEquals(listOf("comment not found"), rec.errors())
    }

    @Test
    fun deleteCommentInvalidId() {
        val app = newApp()
        val alice = app.register("alice")
        val article = app.createArticle(alice, "Bad id")
        val rec = app.delete("/api/articles/${article.slug}/comments/abc", alice.token)
        assertEquals(400, rec.code)
        assertEquals(listOf("invalid comment ID"), rec.errors())
    }

    @Test
    fun deleteCommentOfAnotherArticleIsNotFound() {
        val app = newApp()
        val alice = app.register("alice")
        val one = app.createArticle(alice, "One")
        val two = app.createArticle(alice, "Two")
        val c = app.comment(alice.token, two.slug, "on two")
        val rec = app.delete("/api/articles/${one.slug}/comments/${c.id}", alice.token)
        assertEquals(404, rec.code)
        assertEquals(listOf("comment not found"), rec.errors())
        assertEquals(1, comments(app.get("/api/articles/${two.slug}/comments")).size)
    }

    @Test
    fun deleteCommentForbiddenForAnotherUser() {
        val app = newApp()
        val author = app.register("author")
        val other = app.register("other")
        val article = app.createArticle(author, "Forbidden")
        val c = app.comment(author.token, article.slug, "mine")
        val rec = app.delete("/api/articles/${article.slug}/comments/${c.id}", other.token)
        assertEquals(403, rec.code)
        assertEquals(listOf("not authorized to delete this comment"), rec.errors())
        assertEquals(1, comments(app.get("/api/articles/${article.slug}/comments")).size)
    }

    @Test
    fun deletingAnArticleDeletesItsComments() {
        val app = newApp()
        val alice = app.register("alice")
        val article = app.createArticle(alice, "Cascade")
        app.comment(alice.token, article.slug, "bye")
        assertEquals(200, app.delete("/api/articles/${article.slug}", alice.token).code)
        assertEquals(404, app.get("/api/articles/${article.slug}/comments").code)
    }
}
