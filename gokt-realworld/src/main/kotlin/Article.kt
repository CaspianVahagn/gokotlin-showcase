import go.database.sql.DB
import go.net.http.Request
import go.net.http.ResponseWriter
import go.regexp.mustCompile
import go.time.Time
import gokotlin.GoTag
import gokotlin.GoTags
import gokotlin.http.query
import gokotlin.sql.transaction
import sqlite.ArticleRow
import sqlite.Queries

const val ARTICLE_TIME = "2006-01-02T15:04:05.000Z"

private val notSlugChars = mustCompile("[^a-z0-9-]+")
private val dashRuns = mustCompile("-+")

/** `My Title!` becomes `my-title`: lowercase, spaces to hyphens, only `a-z`, `0-9` and `-`, no repeated or outer hyphens. */
fun generateSlug(title: String): String {
    val slug = notSlugChars.replaceAllString(title.lowercase().replace(" ", "-"), "")
    return dashRuns.replaceAllString(slug, "-").trim('-')
}

/**
 * The integer that `fmt.Sscanf(s, "%d", &n)` reads: spaces, an optional sign, digits; text after the digits is ignored.
 * Null where Sscanf fails (no digits, a newline before them, more than 64 bits).
 */
fun parseInt64(s: String): Long? {
    val t = s.trimStart { it != '\n' && (it.isWhitespace() || it == '\u0085') } // Go counts U+0085 as a space
    var i = if (t.startsWith('+') || t.startsWith('-')) 1 else 0
    val digits = i
    while (i < t.length && t[i] in '0'..'9') i++
    if (i == digits) return null
    return t.substring(0, i).removePrefix("+").toLongOrNull()
}

// ---- JSON shapes

@GoTags("json")
class AuthorProfile(var username: String, var bio: String, var image: String, var following: Boolean)

@GoTags("json")
class ArticleResponse(
    var slug: String,
    var title: String,
    var description: String,
    var body: String,
    var tagList: List<String>,
    var createdAt: String,
    var updatedAt: String,
    var favorited: Boolean,
    var favoritesCount: Long,
    val author: AuthorProfile,
)

@GoTags("json")
class ArticleResponseBody(val article: ArticleResponse)

@GoTags("json")
class ArticleListResponse(
    var slug: String,
    var title: String,
    var description: String,
    var tagList: List<String>,
    var createdAt: String,
    var updatedAt: String,
    var favorited: Boolean,
    var favoritesCount: Long,
    val author: AuthorProfile,
)

@GoTags("json")
class ArticlesResponseBody(var articles: List<ArticleListResponse>, var articlesCount: Long)

fun ArticleRow.author(following: Boolean) = AuthorProfile(authorUsername, authorBio ?: "", authorImage ?: "", following)

fun ArticleRow.response(tags: List<String>, favorited: Boolean, favoritesCount: Long, following: Boolean) =
    ArticleResponseBody(ArticleResponse(slug, title, description, body, tags, createdAt.format(ARTICLE_TIME), updatedAt.format(ARTICLE_TIME),
        favorited, favoritesCount, author(following)))

// ---- POST /api/articles

@GoTags("json")
private class ArticlePostRequest(var title: String = "", var description: String = "", var body: String = "", var tagList: List<String> = emptyList())

@GoTags("json")
private class ArticlePostRequestBody(var article: ArticlePostRequest? = ArticlePostRequest()) {
    fun validate(): List<String> {
        val a = article ?: ArticlePostRequest()
        return buildList {
            if (a.title.isEmpty()) add("title is required")
            if (a.description.isEmpty()) add("description is required")
            if (a.body.isEmpty()) add("body is required")
        }
    }
}

fun handlePostArticles(db: DB): (ResponseWriter, Request) -> Unit = { w, r ->
    guarded(w) {
        val request = r.decodeBody(ArticlePostRequestBody())
        val errs = request.validate()
        if (errs.isNotEmpty()) throw ApiException(422, errs)
        val userId = r.userId ?: apiError(401, "unauthorized")
        val fields = request.article!!

        val response = db.transaction(r.context()) {
            val queries = Queries(this, r.context())
            val article = queries.createArticle(generateSlug(fields.title), fields.title, fields.description, fields.body, userId)
            for (tagName in fields.tagList) {
                val tag = queries.getOrCreateTag(tagName)
                queries.associateArticleTag(article.id, tag.id)
            }
            val author = queries.getUserById(userId) ?: apiError(500, "sql: no rows in result set")
            val tags = queries.getArticleTagsByArticleId(article.id)
            ArticleResponseBody(ArticleResponse(article.slug, article.title, article.description, article.body, tags,
                article.createdAt.format(ARTICLE_TIME), article.updatedAt.format(ARTICLE_TIME), false, 0,
                AuthorProfile(author.username, author.bio ?: "", author.image ?: "", false)))
        }
        encodeResponse(201, response, w)
    }
}

// ---- GET /api/articles/{slug}

fun handleGetArticlesSlug(db: DB): (ResponseWriter, Request) -> Unit = { w, r ->
    guarded(w) {
        val slug = r.pathValue("slug")
        val userId = r.userId
        val response = db.transaction(r.context()) {
            val queries = Queries(this, r.context())
            val article = queries.getArticleBySlug(slug) ?: apiError(404, "article not found")
            val tags = queries.getArticleTagsByArticleId(article.id)
            val favoritesCount = queries.getFavoritesCount(article.id)
            val favorited = userId != null && queries.isFavorited(userId, article.id)
            val following = userId != null && queries.isFollowing(userId, article.authorId)
            article.response(tags, favorited, favoritesCount, following)
        }
        encodeResponse(200, response, w)
    }
}

// ---- PUT /api/articles/{slug}

@GoTags("json")
private class ArticlePutRequest(var title: String? = null, var description: String? = null, var body: String? = null)

@GoTags("json")
private class ArticlePutRequestBody(var article: ArticlePutRequest? = ArticlePutRequest())

fun handlePutArticlesSlug(db: DB): (ResponseWriter, Request) -> Unit = { w, r ->
    guarded(w) {
        val slug = r.pathValue("slug")
        val request = r.decodeBody(ArticlePutRequestBody())
        val userId = r.userId ?: apiError(401, "unauthorized")
        val fields = request.article ?: ArticlePutRequest()

        val response = db.transaction(r.context()) {
            val queries = Queries(this, r.context())
            val existing = queries.getArticleBySlug(slug) ?: apiError(404, "article not found")
            if (existing.authorId != userId) apiError(403, "not authorized to update this article")

            // a new title also renews the slug
            val article = queries.updateArticle(existing.id, fields.title?.let { generateSlug(it) }, fields.title, fields.description, fields.body)
            val author = queries.getUserById(userId) ?: apiError(500, "sql: no rows in result set")
            val tags = queries.getArticleTagsByArticleId(article.id)
            val favoritesCount = queries.getFavoritesCount(article.id)
            ArticleResponseBody(ArticleResponse(article.slug, article.title, article.description, article.body, tags,
                article.createdAt.format(ARTICLE_TIME), article.updatedAt.format(ARTICLE_TIME), false, favoritesCount,
                AuthorProfile(author.username, author.bio ?: "", author.image ?: "", false)))
        }
        encodeResponse(200, response, w)
    }
}

// ---- DELETE /api/articles/{slug}

fun handleDeleteArticlesSlug(db: DB): (ResponseWriter, Request) -> Unit = { w, r ->
    guarded(w) {
        val slug = r.pathValue("slug")
        val userId = r.userId ?: apiError(401, "unauthorized")
        db.transaction(r.context()) {
            val queries = Queries(this, r.context())
            val article = queries.getArticleBySlug(slug) ?: apiError(404, "article not found")
            if (article.authorId != userId) apiError(403, "not authorized to delete this article")
            queries.deleteArticle(article.id)
        }
        w.writeHeader(200)
    }
}

// ---- GET /api/articles, GET /api/articles/feed

/** `limit` and `offset` of the query: a value that does not parse or is out of range (limit < 1, offset < 0) keeps the default. */
private fun Request.page(): Pair<Long, Long> {
    val limit = query("limit")?.let { parseInt64(it) }?.takeIf { it > 0 } ?: 20L
    val offset = query("offset")?.let { parseInt64(it) }?.takeIf { it >= 0 } ?: 0L
    return Pair(limit, offset)
}

/** The articles of a page as the list shape: favorites, tags and (when [userId] is set) the favorited / following flags in batch queries. */
private fun Queries.listResponse(articles: List<ArticleRow>, userId: Long?, alwaysFollowing: Boolean): List<ArticleListResponse> {
    val articleIds = articles.map { it.id }
    val favoritesMap = HashMap<Long, Long>()
    val favoritedMap = HashMap<Long, Boolean>()
    val followingMap = HashMap<Long, Boolean>()
    val tagsMap = HashMap<Long, MutableList<String>>()
    if (articleIds.isNotEmpty()) {
        for (fc in getFavoritesByArticleIds(articleIds)) favoritesMap[fc.articleId] = fc.count
        if (userId != null) {
            for (id in checkFavoritedByUser(userId, articleIds)) favoritedMap[id] = true
            if (!alwaysFollowing) for (id in getFollowingByIds(userId, articles.map { it.authorId })) followingMap[id] = true
        }
        for (at in getArticleTagsByArticleIds(articleIds)) tagsMap.getOrPut(at.articleId) { mutableListOf() }.add(at.name)
    }
    return articles.map {
        ArticleListResponse(it.slug, it.title, it.description, tagsMap[it.id] ?: emptyList(),
            it.createdAt.format(ARTICLE_TIME), it.updatedAt.format(ARTICLE_TIME),
            favoritedMap[it.id] ?: false, favoritesMap[it.id] ?: 0L,
            it.author(alwaysFollowing || (followingMap[it.authorId] ?: false)))
    }
}

fun handleGetArticles(db: DB): (ResponseWriter, Request) -> Unit = { w, r ->
    guarded(w) {
        val (limit, offset) = r.page()
        val tag = r.query("tag") ?: ""
        val author = r.query("author") ?: ""
        val favorited = r.query("favorited") ?: ""
        val userId = r.userId

        val response = db.transaction(r.context()) {
            val queries = Queries(this, r.context())
            // sqlc cannot generate a dynamic WHERE: with a filter the query is built at run time
            val (articles, total) =
                if (tag.isNotEmpty() || author.isNotEmpty() || favorited.isNotEmpty()) queries.listArticlesWithFilters(tag, author, favorited, limit, offset)
                else Pair(queries.listArticles(limit, offset), queries.countArticles())
            ArticlesResponseBody(queries.listResponse(articles, userId, false), total)
        }
        encodeResponse(200, response, w)
    }
}

fun handleGetArticlesFeed(db: DB): (ResponseWriter, Request) -> Unit = { w, r ->
    guarded(w) {
        val userId = r.userId ?: apiError(401, "unauthorized")
        val (limit, offset) = r.page()
        val response = db.transaction(r.context()) {
            val queries = Queries(this, r.context())
            val articles = queries.listArticlesFeed(userId, limit, offset)
            val total = queries.countArticlesFeed(userId)
            // every author of the feed is followed
            ArticlesResponseBody(queries.listResponse(articles, userId, true), total)
        }
        encodeResponse(200, response, w)
    }
}

// ---- POST / DELETE /api/articles/{slug}/favorite

private fun handleFavorite(db: DB, favorite: Boolean): (ResponseWriter, Request) -> Unit = { w, r ->
    guarded(w) {
        val slug = r.pathValue("slug")
        val userId = r.userId ?: apiError(401, "unauthorized")
        val response = db.transaction(r.context()) {
            val queries = Queries(this, r.context())
            val article = queries.getArticleBySlug(slug) ?: apiError(404, "article not found")
            if (favorite) queries.createFavorite(userId, article.id) else queries.deleteFavorite(userId, article.id)
            val tags = queries.getArticleTagsByArticleId(article.id)
            val favoritesCount = queries.getFavoritesCount(article.id)
            article.response(tags, favorite, favoritesCount, queries.isFollowing(userId, article.authorId))
        }
        encodeResponse(200, response, w)
    }
}

fun handlePostArticlesSlugFavorite(db: DB) = handleFavorite(db, true)

fun handleDeleteArticlesSlugFavorite(db: DB) = handleFavorite(db, false)
