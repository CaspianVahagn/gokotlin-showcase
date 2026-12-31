package conduit

import conduit.golang.isSpace
import conduit.http.Handler
import conduit.http.Request
import conduit.http.Response
import conduit.http.json
import conduit.json.JsonStruct
import conduit.sqlite.ArticleRow
import conduit.sqlite.Database
import conduit.sqlite.Queries
import kotlinx.serialization.Serializable

private val notSlugChars = Regex("[^a-z0-9-]+")
private val dashRuns = Regex("-+")

/** `My Title!` becomes `my-title`: lowercase, spaces to hyphens, only `a-z`, `0-9` and `-`, no repeated or outer hyphens. */
fun generateSlug(title: String): String {
    val slug = title.lowercase().replace(" ", "-").replace(notSlugChars, "")
    return slug.replace(dashRuns, "-").trim('-')
}

/**
 * The integer that Go's `fmt.Sscanf(s, "%d", &n)` reads: spaces, an optional sign, digits; text after the digits is ignored.
 * Null where Sscanf fails (no digits, a newline before them, more than 64 bits).
 */
fun parseInt64(s: String): Long? {
    val t = s.trimStart { it != '\n' && isSpace(it) }
    val digits = if (t.startsWith('+') || t.startsWith('-')) 1 else 0
    var end = digits
    while (end < t.length && t[end] in '0'..'9') end++
    if (end == digits) return null
    return t.substring(0, end).removePrefix("+").toLongOrNull()
}

/** SQLite's `2026-01-31 12:00:00` as `2026-01-31T12:00:00.000Z`: it stores whole seconds. */
internal fun articleTime(stored: String): String = stored.replace(' ', 'T') + ".000Z"

// ---- JSON shapes

@Serializable
class AuthorProfile(val username: String, val bio: String, val image: String, val following: Boolean)

@Serializable
class ArticleResponse(
    val slug: String,
    val title: String,
    val description: String,
    val body: String,
    val tagList: List<String>,
    val createdAt: String,
    val updatedAt: String,
    val favorited: Boolean,
    val favoritesCount: Long,
    val author: AuthorProfile,
)

@Serializable
class ArticleResponseBody(val article: ArticleResponse)

@Serializable
class ArticleListResponse(
    val slug: String,
    val title: String,
    val description: String,
    val tagList: List<String>,
    val createdAt: String,
    val updatedAt: String,
    val favorited: Boolean,
    val favoritesCount: Long,
    val author: AuthorProfile,
)

@Serializable
class ArticlesResponseBody(val articles: List<ArticleListResponse>, val articlesCount: Long)

fun ArticleRow.author(following: Boolean) = AuthorProfile(authorUsername, authorBio ?: "", authorImage ?: "", following)

fun ArticleRow.response(tags: List<String>, favorited: Boolean, favoritesCount: Long, following: Boolean) =
    ArticleResponseBody(ArticleResponse(slug, title, description, body, tags, articleTime(createdAt), articleTime(updatedAt),
        favorited, favoritesCount, author(following)))

// ---- POST /api/articles

private class ArticlePostRequest : JsonStruct("main.articlePostRequest") {
    val title by string()
    val description by string()
    val body by string()
    val tagList by stringList()
}

private class ArticlePostRequestBody : JsonStruct("main.articlePostRequestBody") {
    val article by struct(::ArticlePostRequest)

    fun validate(): List<String> = buildList {
        if (article.title.isEmpty()) add("title is required")
        if (article.description.isEmpty()) add("description is required")
        if (article.body.isEmpty()) add("body is required")
    }
}

fun handlePostArticles(db: Database): Handler = guarded { r ->
    val request = r.decodeBody(ArticlePostRequestBody())
    val errs = request.validate()
    if (errs.isNotEmpty()) throw ApiException(422, errs)
    val userId = r.userId ?: apiError(401, "unauthorized")
    val fields = request.article

    val response = db.transaction {
        val article = createArticle(generateSlug(fields.title), fields.title, fields.description, fields.body, userId)
        for (tagName in fields.tagList) {
            val tag = getOrCreateTag(tagName)
            associateArticleTag(article.id, tag.id)
        }
        val author = getUserById(userId) ?: apiError(500, "sql: no rows in result set")
        val tags = getArticleTagsByArticleId(article.id)
        ArticleResponseBody(ArticleResponse(article.slug, article.title, article.description, article.body, tags,
            articleTime(article.createdAt), articleTime(article.updatedAt), false, 0,
            AuthorProfile(author.username, author.bio ?: "", author.image ?: "", false)))
    }
    json(response, 201)
}

// ---- GET /api/articles/{slug}

fun handleGetArticlesSlug(db: Database): Handler = guarded { r ->
    val slug = r.pathValue("slug")
    val userId = r.userId
    val response = db.readTransaction {
        val article = getArticleBySlug(slug) ?: apiError(404, "article not found")
        val tags = getArticleTagsByArticleId(article.id)
        val favoritesCount = getFavoritesCount(article.id)
        val favorited = userId != null && isFavorited(userId, article.id)
        val following = userId != null && isFollowing(userId, article.authorId)
        article.response(tags, favorited, favoritesCount, following)
    }
    json(response)
}

// ---- PUT /api/articles/{slug}

private class ArticlePutRequest : JsonStruct("main.articlePutRequest") {
    val title by stringOrNull()
    val description by stringOrNull()
    val body by stringOrNull()
}

private class ArticlePutRequestBody : JsonStruct("main.articlePutRequestBody") {
    val article by struct(::ArticlePutRequest)
}

fun handlePutArticlesSlug(db: Database): Handler = guarded { r ->
    val slug = r.pathValue("slug")
    val request = r.decodeBody(ArticlePutRequestBody())
    val userId = r.userId ?: apiError(401, "unauthorized")
    val fields = request.article

    val response = db.transaction {
        val existing = getArticleBySlug(slug) ?: apiError(404, "article not found")
        if (existing.authorId != userId) apiError(403, "not authorized to update this article")

        // a new title also renews the slug
        val article = updateArticle(existing.id, fields.title?.let { generateSlug(it) }, fields.title, fields.description, fields.body)
        val author = getUserById(userId) ?: apiError(500, "sql: no rows in result set")
        val tags = getArticleTagsByArticleId(article.id)
        val favoritesCount = getFavoritesCount(article.id)
        ArticleResponseBody(ArticleResponse(article.slug, article.title, article.description, article.body, tags,
            articleTime(article.createdAt), articleTime(article.updatedAt), false, favoritesCount,
            AuthorProfile(author.username, author.bio ?: "", author.image ?: "", false)))
    }
    json(response)
}

// ---- DELETE /api/articles/{slug}

fun handleDeleteArticlesSlug(db: Database): Handler = guarded { r ->
    val slug = r.pathValue("slug")
    val userId = r.userId ?: apiError(401, "unauthorized")
    db.transaction {
        val article = getArticleBySlug(slug) ?: apiError(404, "article not found")
        if (article.authorId != userId) apiError(403, "not authorized to delete this article")
        deleteArticle(article.id)
    }
    Response(200)
}

// ---- GET /api/articles, GET /api/articles/feed

/** `limit` and `offset` of the query: a value that does not parse or is out of range (limit < 1, offset < 0) keeps the default. */
private fun Request.page(): Pair<Long, Long> {
    val limit = query("limit")?.let { parseInt64(it) }?.takeIf { it > 0 } ?: 20L
    val offset = query("offset")?.let { parseInt64(it) }?.takeIf { it >= 0 } ?: 0L
    return Pair(limit, offset)
}

/** The articles of a page as the list shape: favorites, tags and (when [userId] is set) the favorited / following flags in batch queries. */
internal fun Queries.listResponse(articles: List<ArticleRow>, userId: Long?, alwaysFollowing: Boolean): List<ArticleListResponse> {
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
            articleTime(it.createdAt), articleTime(it.updatedAt),
            favoritedMap[it.id] ?: false, favoritesMap[it.id] ?: 0L,
            it.author(alwaysFollowing || (followingMap[it.authorId] ?: false)))
    }
}

fun handleGetArticles(db: Database): Handler = guarded { r ->
    val (limit, offset) = r.page()
    val tag = r.query("tag") ?: ""
    val author = r.query("author") ?: ""
    val favorited = r.query("favorited") ?: ""
    val userId = r.userId

    val response = db.readTransaction {
        val (articles, total) =
            if (tag.isNotEmpty() || author.isNotEmpty() || favorited.isNotEmpty()) listArticlesWithFilters(tag, author, favorited, limit, offset)
            else Pair(listArticles(limit, offset), countArticles())
        ArticlesResponseBody(listResponse(articles, userId, false), total)
    }
    json(response)
}

fun handleGetArticlesFeed(db: Database): Handler = guarded { r ->
    val userId = r.userId ?: apiError(401, "unauthorized")
    val (limit, offset) = r.page()
    val response = db.readTransaction {
        val articles = listArticlesFeed(userId, limit, offset)
        val total = countArticlesFeed(userId)
        // every author of the feed is followed
        ArticlesResponseBody(listResponse(articles, userId, true), total)
    }
    json(response)
}

// ---- POST / DELETE /api/articles/{slug}/favorite

private fun handleFavorite(db: Database, favorite: Boolean): Handler = guarded { r ->
    val slug = r.pathValue("slug")
    val userId = r.userId ?: apiError(401, "unauthorized")
    val response = db.transaction {
        val article = getArticleBySlug(slug) ?: apiError(404, "article not found")
        if (favorite) createFavorite(userId, article.id) else deleteFavorite(userId, article.id)
        val tags = getArticleTagsByArticleId(article.id)
        val favoritesCount = getFavoritesCount(article.id)
        article.response(tags, favorite, favoritesCount, isFollowing(userId, article.authorId))
    }
    json(response)
}

fun handlePostArticlesSlugFavorite(db: Database) = handleFavorite(db, true)

fun handleDeleteArticlesSlugFavorite(db: Database) = handleFavorite(db, false)
