import go.net.http.httptest.ResponseRecorder
import gokotlin.httptest.bodyText
import gokotlin.json.decodeJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ArticleTest {
    private fun article(rec: ResponseRecorder) = rec.bodyText().decodeJson(ArticleBodyView()).article
    private fun list(rec: ResponseRecorder) = rec.bodyText().decodeJson(ArticlesView())
    private fun slugs(rec: ResponseRecorder) = list(rec).articles.map { it.slug }

    // ---- POST /api/articles

    @Test
    fun postArticlesSuccess() {
        val app = newApp()
        val alice = app.register("alice")
        val rec = app.post("/api/articles", """{"article":{"title":"How to train your dragon","description":"Ever wonder how?","body":"You have to believe","tagList":["training","dragons"]}}""", alice.token)
        assertEquals(201, rec.code)
        val a = article(rec)
        assertEquals("how-to-train-your-dragon", a.slug)
        assertEquals("How to train your dragon", a.title)
        assertEquals("Ever wonder how?", a.description)
        assertEquals("You have to believe", a.body)
        assertEquals(listOf("dragons", "training"), a.tagList)
        assertEquals(false, a.favorited)
        assertEquals(0L, a.favoritesCount)
        assertEquals("alice", a.author.username)
        assertEquals(false, a.author.following)
        // "2006-01-02T15:04:05.000Z"
        assertTrue(go.regexp.matchString("^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}\\.[0-9]{3}Z$", a.createdAt), a.createdAt)
    }

    @Test
    fun postArticlesWithoutTagsHasAnEmptyTagList() {
        val app = newApp()
        val alice = app.register("alice")
        val rec = app.post("/api/articles", """{"article":{"title":"No tags","description":"d","body":"b"}}""", alice.token)
        assertEquals(201, rec.code)
        assertTrue(rec.bodyText().contains(""""tagList":[]"""), rec.bodyText())
    }

    @Test
    fun postArticlesValidation() {
        val app = newApp()
        val alice = app.register("alice")
        val cases = listOf(
            Pair("""{"article":{"description":"d","body":"b"}}""", listOf("title is required")),
            Pair("""{"article":{"title":"t","body":"b"}}""", listOf("description is required")),
            Pair("""{"article":{"title":"t","description":"d"}}""", listOf("body is required")),
            Pair("""{"article":{}}""", listOf("title is required", "description is required", "body is required")),
        )
        for ((body, want) in cases) {
            val rec = app.post("/api/articles", body, alice.token)
            assertEquals(422, rec.code, body)
            assertEquals(want, rec.errors(), body)
        }
        assertEquals(400, app.post("/api/articles", "{", alice.token).code)
    }

    @Test
    fun postArticlesUnauthorized() {
        val rec = newApp().post("/api/articles", """{"article":{"title":"t","description":"d","body":"b"}}""")
        assertEquals(401, rec.code)
        assertEquals(listOf("missing authorization header"), rec.errors())
    }

    @Test
    fun postArticlesDuplicateSlugIsAServerError() {
        val app = newApp()
        val alice = app.register("alice")
        app.createArticle(alice, "Same Title")
        val rec = app.post("/api/articles", """{"article":{"title":"same title","description":"d","body":"b"}}""", alice.token)
        assertEquals(500, rec.code)
        assertTrue(rec.errors()[0].contains("UNIQUE constraint failed: articles.slug"), rec.bodyText())
    }

    @Test
    fun generateSlugRules() {
        val cases = listOf(
            Pair("How to train your dragon", "how-to-train-your-dragon"),
            Pair("  Spaces   and -- dashes!! ", "spaces-and-dashes"),
            Pair("Ünïcode 日本語 title", "ncode-title"),
            Pair("UPPER_lower 123", "upperlower-123"),
            Pair("---", ""),
            Pair("", ""),
        )
        for ((title, want) in cases) assertEquals(want, generateSlug(title), title)
    }

    // ---- GET /api/articles/{slug}

    @Test
    fun getArticlesSlugSuccess() {
        val app = newApp()
        val alice = app.register("alice")
        val created = app.createArticle(alice, "Get me", listOf("a", "b"))
        val rec = app.get("/api/articles/${created.slug}")
        assertEquals(200, rec.code)
        val a = article(rec)
        assertEquals(created.slug, a.slug)
        assertEquals("Get me", a.title)
        assertEquals(listOf("a", "b"), a.tagList)
        assertEquals("alice", a.author.username)
        assertEquals(false, a.favorited)
        assertEquals(created.createdAt, a.createdAt)
    }

    @Test
    fun getArticlesSlugNotFound() {
        val rec = newApp().get("/api/articles/nope")
        assertEquals(404, rec.code)
        assertEquals(listOf("article not found"), rec.errors())
    }

    @Test
    fun getArticlesSlugAuthenticated() {
        val app = newApp()
        val author = app.register("author")
        val reader = app.register("reader")
        val created = app.createArticle(author, "Authenticated")
        var a = article(app.get("/api/articles/${created.slug}", reader.token))
        assertEquals(false, a.favorited)
        assertEquals(false, a.author.following)

        app.follow(reader, "author")
        assertEquals(200, app.post("/api/articles/${created.slug}/favorite", null, reader.token).code)
        a = article(app.get("/api/articles/${created.slug}", reader.token))
        assertEquals(true, a.favorited)
        assertEquals(1L, a.favoritesCount)
        assertEquals(true, a.author.following)
        // a token that does not verify is an anonymous request
        a = article(app.get("/api/articles/${created.slug}", "bad.token.here"))
        assertEquals(false, a.favorited)
        assertEquals(1L, a.favoritesCount)
    }

    // ---- PUT /api/articles/{slug}

    @Test
    fun putArticlesSlugSuccessRenewsTheSlugWithTheTitle() {
        val app = newApp()
        val alice = app.register("alice")
        val created = app.createArticle(alice, "Original title", listOf("t1"))
        val rec = app.put("/api/articles/${created.slug}", """{"article":{"title":"Updated Title","description":"new d","body":"new b"}}""", alice.token)
        assertEquals(200, rec.code)
        val a = article(rec)
        assertEquals("updated-title", a.slug)
        assertEquals("Updated Title", a.title)
        assertEquals("new d", a.description)
        assertEquals("new b", a.body)
        assertEquals(listOf("t1"), a.tagList)
        assertEquals(404, app.get("/api/articles/${created.slug}").code)
        assertEquals(200, app.get("/api/articles/updated-title").code)
    }

    @Test
    fun putArticlesSlugPartialUpdate() {
        val app = newApp()
        val alice = app.register("alice")
        val created = app.createArticle(alice, "Partial")
        val a = article(app.put("/api/articles/${created.slug}", """{"article":{"body":"only the body"}}""", alice.token))
        assertEquals(created.slug, a.slug)
        assertEquals("Partial", a.title)
        assertEquals(created.description, a.description)
        assertEquals("only the body", a.body)
    }

    @Test
    fun putArticlesSlugErrors() {
        val app = newApp()
        val alice = app.register("alice")
        val bob = app.register("bob")
        val created = app.createArticle(alice, "Mine")

        val notFound = app.put("/api/articles/nope", """{"article":{"body":"x"}}""", alice.token)
        assertEquals(404, notFound.code)
        assertEquals(listOf("article not found"), notFound.errors())

        val forbidden = app.put("/api/articles/${created.slug}", """{"article":{"body":"x"}}""", bob.token)
        assertEquals(403, forbidden.code)
        assertEquals(listOf("not authorized to update this article"), forbidden.errors())
        assertEquals(created.body, article(app.get("/api/articles/${created.slug}")).body)

        assertEquals(401, app.put("/api/articles/${created.slug}", """{"article":{"body":"x"}}""").code)
        assertEquals(400, app.put("/api/articles/${created.slug}", "{", alice.token).code)
    }

    // ---- DELETE /api/articles/{slug}

    @Test
    fun deleteArticlesSlugSuccess() {
        val app = newApp()
        val alice = app.register("alice")
        val created = app.createArticle(alice, "Delete me", listOf("gone"))
        val rec = app.delete("/api/articles/${created.slug}", alice.token)
        assertEquals(200, rec.code)
        assertEquals("", rec.bodyText())
        assertEquals(404, app.get("/api/articles/${created.slug}").code)
        // the article's tag rows go with it (ON DELETE CASCADE), the tag stays
        assertEquals(listOf("gone"), app.get("/api/tags").bodyText().decodeJson(TagsView()).tags)
    }

    @Test
    fun deleteArticlesSlugErrors() {
        val app = newApp()
        val alice = app.register("alice")
        val bob = app.register("bob")
        val created = app.createArticle(alice, "Protected")

        val notFound = app.delete("/api/articles/nope", alice.token)
        assertEquals(404, notFound.code)
        assertEquals(listOf("article not found"), notFound.errors())

        val forbidden = app.delete("/api/articles/${created.slug}", bob.token)
        assertEquals(403, forbidden.code)
        assertEquals(listOf("not authorized to delete this article"), forbidden.errors())
        assertEquals(200, app.get("/api/articles/${created.slug}").code)

        assertEquals(401, app.delete("/api/articles/${created.slug}").code)
    }

    // ---- GET /api/articles

    @Test
    fun getArticlesSuccessNewestFirstWithCount() {
        val app = newApp()
        val alice = app.register("alice")
        for (n in 1..3) app.createArticle(alice, "Article $n", listOf("tag$n"))
        val rec = app.get("/api/articles")
        assertEquals(200, rec.code)
        val l = list(rec)
        assertEquals(3L, l.articlesCount)
        assertEquals(3, l.articles.size)
        // list items have no body
        assertEquals("", l.articles[0].body)
        assertEquals(listOf("tag1"), l.articles.first { it.slug == "article-1" }.tagList)
        assertEquals("alice", l.articles[0].author.username)
    }

    @Test
    fun getArticlesEmptyIsAnEmptyArray() {
        val rec = newApp().get("/api/articles")
        assertEquals(200, rec.code)
        assertEquals("""{"articles":[],"articlesCount":0}""" + "\n", rec.bodyText())
    }

    @Test
    fun getArticlesWithLimitAndOffset() {
        val app = newApp()
        val alice = app.register("alice")
        for (n in 1..5) app.createArticle(alice, "Page $n")
        assertEquals(2, list(app.get("/api/articles?limit=2")).articles.size)
        assertEquals(5L, list(app.get("/api/articles?limit=2")).articlesCount)
        val page = list(app.get("/api/articles?limit=2&offset=4"))
        assertEquals(1, page.articles.size)
        assertEquals(5L, page.articlesCount)
        val all = slugs(app.get("/api/articles"))
        assertEquals(all.subList(1, 3), slugs(app.get("/api/articles?limit=2&offset=1")))
        assertEquals(0, list(app.get("/api/articles?offset=100")).articles.size)
    }

    @Test
    fun getArticlesInvalidLimitAndOffsetKeepTheDefaults() {
        val app = newApp()
        val alice = app.register("alice")
        for (n in 1..3) app.createArticle(alice, "Default $n")
        for (q in listOf("limit=abc", "limit=0", "limit=-1", "offset=-1", "offset=x", "limit=")) {
            assertEquals(3, list(app.get("/api/articles?$q")).articles.size, q)
        }
        // Sscanf reads the leading digits, as upstream
        assertEquals(2, list(app.get("/api/articles?limit=2x")).articles.size)
    }

    @Test
    fun getArticlesFilterByTag() {
        val app = newApp()
        val alice = app.register("alice")
        app.createArticle(alice, "Dragons one", listOf("dragons"))
        app.createArticle(alice, "Dragons two", listOf("dragons", "fun"))
        app.createArticle(alice, "Plain", listOf("fun"))
        val l = list(app.get("/api/articles?tag=dragons"))
        assertEquals(2L, l.articlesCount)
        assertEquals(setOf("dragons-one", "dragons-two"), slugs(app.get("/api/articles?tag=dragons")).toSet())
        // the tag list of an article that matches is complete, not only the filtered tag
        assertEquals(listOf("dragons", "fun"), l.articles.first { it.slug == "dragons-two" }.tagList)
        assertEquals(0L, list(app.get("/api/articles?tag=none")).articlesCount)
    }

    @Test
    fun getArticlesFilterByAuthorAndFavorited() {
        val app = newApp()
        val alice = app.register("alice")
        val bob = app.register("bob")
        app.createArticle(alice, "By alice", listOf("x"))
        app.createArticle(bob, "By bob", listOf("x"))
        assertEquals(listOf("by-alice"), slugs(app.get("/api/articles?author=alice")))
        assertEquals(listOf("by-bob"), slugs(app.get("/api/articles?author=bob")))
        assertEquals(0L, list(app.get("/api/articles?author=nobody")).articlesCount)

        assertEquals(200, app.post("/api/articles/by-alice/favorite", null, bob.token).code)
        assertEquals(listOf("by-alice"), slugs(app.get("/api/articles?favorited=bob")))
        assertEquals(0L, list(app.get("/api/articles?favorited=alice")).articlesCount)
        // filters combine with AND, the count follows the filters and ignores the page
        assertEquals(listOf("by-alice"), slugs(app.get("/api/articles?tag=x&author=alice&favorited=bob")))
        assertEquals(0L, list(app.get("/api/articles?tag=x&author=bob&favorited=bob")).articlesCount)
        val paged = list(app.get("/api/articles?tag=x&limit=1"))
        assertEquals(1, paged.articles.size)
        assertEquals(2L, paged.articlesCount)
    }

    @Test
    fun getArticlesAuthenticatedFlags() {
        val app = newApp()
        val alice = app.register("alice")
        val bob = app.register("bob")
        app.createArticle(alice, "Liked")
        app.createArticle(alice, "Not liked")
        app.follow(bob, "alice")
        app.post("/api/articles/liked/favorite", null, bob.token)
        val l = list(app.get("/api/articles", bob.token))
        val liked = l.articles.first { it.slug == "liked" }
        val other = l.articles.first { it.slug == "not-liked" }
        assertEquals(true, liked.favorited)
        assertEquals(1L, liked.favoritesCount)
        assertEquals(false, other.favorited)
        assertEquals(0L, other.favoritesCount)
        assertEquals(true, liked.author.following)
        // anonymous: counts, no flags
        val anon = list(app.get("/api/articles")).articles.first { it.slug == "liked" }
        assertEquals(false, anon.favorited)
        assertEquals(1L, anon.favoritesCount)
        assertEquals(false, anon.author.following)
    }

    // ---- GET /api/articles/feed

    @Test
    fun getArticlesFeedHasTheFollowedAuthorsOnly() {
        val app = newApp()
        val follower = app.register("follower")
        val followed = app.register("followed")
        val stranger = app.register("stranger")
        app.createArticle(followed, "From followed", listOf("t"))
        app.createArticle(stranger, "From stranger")
        app.follow(follower, "followed")
        val rec = app.get("/api/articles/feed", follower.token)
        assertEquals(200, rec.code)
        val l = list(rec)
        assertEquals(1L, l.articlesCount)
        assertEquals(listOf("from-followed"), l.articles.map { it.slug })
        assertEquals(true, l.articles[0].author.following)
        assertEquals(listOf("t"), l.articles[0].tagList)
    }

    @Test
    fun getArticlesFeedEmptyAndUnauthorized() {
        val app = newApp()
        val alice = app.register("alice")
        val rec = app.get("/api/articles/feed", alice.token)
        assertEquals(200, rec.code)
        assertEquals("""{"articles":[],"articlesCount":0}""" + "\n", rec.bodyText())
        val unauthorized = app.get("/api/articles/feed")
        assertEquals(401, unauthorized.code)
        assertEquals(listOf("missing authorization header"), unauthorized.errors())
    }

    @Test
    fun getArticlesFeedPagination() {
        val app = newApp()
        val follower = app.register("follower")
        val followed = app.register("followed")
        app.follow(follower, "followed")
        for (n in 1..5) app.createArticle(followed, "Feed $n")
        val all = slugs(app.get("/api/articles/feed", follower.token))
        assertEquals(5, all.size)
        val page = list(app.get("/api/articles/feed?limit=2&offset=1", follower.token))
        assertEquals(5L, page.articlesCount)
        assertEquals(all.subList(1, 3), page.articles.map { it.slug })
        assertEquals(5, list(app.get("/api/articles/feed?limit=x&offset=y", follower.token)).articles.size)
    }

    // ---- favorites

    @Test
    fun postFavoriteSuccessAndIdempotent() {
        val app = newApp()
        val alice = app.register("alice")
        val bob = app.register("bob")
        val created = app.createArticle(alice, "Favorite me", listOf("t"))
        for (i in 1..2) {
            val rec = app.post("/api/articles/${created.slug}/favorite", null, bob.token)
            assertEquals(200, rec.code)
            val a = article(rec)
            assertEquals(true, a.favorited)
            assertEquals(1L, a.favoritesCount)
            assertEquals(listOf("t"), a.tagList)
            assertEquals(false, a.author.following)
        }
        val second = article(app.post("/api/articles/${created.slug}/favorite", null, alice.token))
        assertEquals(2L, second.favoritesCount)
    }

    @Test
    fun postFavoriteErrors() {
        val app = newApp()
        val alice = app.register("alice")
        val notFound = app.post("/api/articles/nope/favorite", null, alice.token)
        assertEquals(404, notFound.code)
        assertEquals(listOf("article not found"), notFound.errors())
        assertEquals(401, app.post("/api/articles/nope/favorite", null).code)
    }

    @Test
    fun deleteFavoriteSuccessAndIdempotent() {
        val app = newApp()
        val alice = app.register("alice")
        val bob = app.register("bob")
        val created = app.createArticle(alice, "Unfavorite me")
        app.post("/api/articles/${created.slug}/favorite", null, bob.token)
        app.post("/api/articles/${created.slug}/favorite", null, alice.token)
        for (i in 1..2) {
            val rec = app.delete("/api/articles/${created.slug}/favorite", bob.token)
            assertEquals(200, rec.code)
            val a = article(rec)
            assertEquals(false, a.favorited)
            assertEquals(1L, a.favoritesCount)
        }
    }

    @Test
    fun deleteFavoriteErrors() {
        val app = newApp()
        val alice = app.register("alice")
        val notFound = app.delete("/api/articles/nope/favorite", alice.token)
        assertEquals(404, notFound.code)
        assertEquals(listOf("article not found"), notFound.errors())
        assertEquals(401, app.delete("/api/articles/nope/favorite").code)
    }

    @Test
    fun favoriteShowsTheFollowingFlagOfTheAuthor() {
        val app = newApp()
        val alice = app.register("alice")
        val bob = app.register("bob")
        val created = app.createArticle(alice, "Followed author")
        app.follow(bob, "alice")
        assertEquals(true, article(app.post("/api/articles/${created.slug}/favorite", null, bob.token)).author.following)
        assertEquals(true, article(app.delete("/api/articles/${created.slug}/favorite", bob.token)).author.following)
    }

    // ---- query parsing

    @Test
    fun parseInt64ReadsLikeSscanf() {
        val cases = listOf("5", "+5", "-5", "007", " 8", "\t9", "12abc", "3.9", "5 6", "", "abc", "-", "+", "--5", "\n5", "9223372036854775807", "9223372036854775808", "-9223372036854775808", "1_000", "٣")
        for (c in cases) {
            var n = 0L
            val read = try {
                go.fmt.sscanf(c, "%d", ptr(n))
                n
            } catch (e: GoError) {
                null
            }
            assertEquals(read, parseInt64(c), "\"$c\"")
        }
    }
}
