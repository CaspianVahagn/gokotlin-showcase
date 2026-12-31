package conduit

import conduit.sqlite.Article
import conduit.sqlite.Database
import conduit.sqlite.Queries
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import kotlinx.serialization.Serializable

@Serializable
class NewArticleRequest(val article: NewArticle = NewArticle())

@Serializable
class NewArticle(val title: String = "", val description: String = "", val body: String = "", val tagList: List<String> = emptyList())

@Serializable
class ArticleUpdateRequest(val article: ArticleUpdate = ArticleUpdate())

@Serializable
class ArticleUpdate(val title: String? = null, val description: String? = null, val body: String? = null)

fun Route.articleRoutes(db: Database) = route("/articles") {
    maybeSignedIn {
        get {
            val (limit, offset) = call.page()
            val tag = call.request.queryParameters["tag"] ?: ""
            val author = call.request.queryParameters["author"] ?: ""
            val favorited = call.request.queryParameters["favorited"] ?: ""
            val viewerId = call.viewerId
            val response = db.readTransaction {
                val (articles, total) =
                    if (tag.isNotEmpty() || author.isNotEmpty() || favorited.isNotEmpty()) {
                        listArticlesWithFilters(tag, author, favorited, limit, offset)
                    } else {
                        Pair(listArticles(limit, offset), countArticles())
                    }
                ArticlesResponseBody(listResponse(articles, viewerId, false), total)
            }
            call.respond(response)
        }
        get("/{slug}") {
            val slug = call.parameters["slug"]!!
            val viewerId = call.viewerId
            val response = db.readTransaction {
                val article = getArticleBySlug(slug) ?: apiError(404, "article not found")
                val tags = getArticleTagsByArticleId(article.id)
                val favoritesCount = getFavoritesCount(article.id)
                val favorited = viewerId != null && isFavorited(viewerId, article.id)
                val following = viewerId != null && isFollowing(viewerId, article.authorId)
                article.response(tags, favorited, favoritesCount, following)
            }
            call.respond(response)
        }
    }
    signedIn {
        get("/feed") {
            val userId = call.userId
            val (limit, offset) = call.page()
            val response = db.readTransaction {
                val articles = listArticlesFeed(userId, limit, offset)
                val total = countArticlesFeed(userId)
                // every author of the feed is followed
                ArticlesResponseBody(listResponse(articles, userId, true), total)
            }
            call.respond(response)
        }
        post {
            val new = call.receive<NewArticleRequest>().article
            validate(
                "title is required" to new.title.isEmpty(),
                "description is required" to new.description.isEmpty(),
                "body is required" to new.body.isEmpty(),
            )
            val userId = call.userId
            val response = db.transaction {
                val article = createArticle(generateSlug(new.title), new.title, new.description, new.body, userId)
                for (name in new.tagList) associateArticleTag(article.id, getOrCreateTag(name).id)
                ownArticle(article, userId, favoritesCount = 0)
            }
            call.respond(HttpStatusCode.Created, response)
        }
        put("/{slug}") {
            val slug = call.parameters["slug"]!!
            val new = call.receive<ArticleUpdateRequest>().article
            val userId = call.userId
            val response = db.transaction {
                val existing = getArticleBySlug(slug) ?: apiError(404, "article not found")
                if (existing.authorId != userId) apiError(403, "not authorized to update this article")
                // a new title also renews the slug
                val article = updateArticle(existing.id, new.title?.let { generateSlug(it) }, new.title, new.description, new.body)
                ownArticle(article, userId, getFavoritesCount(article.id))
            }
            call.respond(response)
        }
        delete("/{slug}") {
            val slug = call.parameters["slug"]!!
            val userId = call.userId
            db.transaction {
                val article = getArticleBySlug(slug) ?: apiError(404, "article not found")
                if (article.authorId != userId) apiError(403, "not authorized to delete this article")
                deleteArticle(article.id)
            }
            call.respond(HttpStatusCode.OK)
        }
        route("/{slug}/favorite") {
            post { favorite(db, call, true) }
            delete { favorite(db, call, false) }
        }
    }
}

private suspend fun favorite(db: Database, call: ApplicationCall, favorite: Boolean) {
    val slug = call.parameters["slug"]!!
    val userId = call.userId
    val response = db.transaction {
        val article = getArticleBySlug(slug) ?: apiError(404, "article not found")
        if (favorite) createFavorite(userId, article.id) else deleteFavorite(userId, article.id)
        val tags = getArticleTagsByArticleId(article.id)
        val favoritesCount = getFavoritesCount(article.id)
        article.response(tags, favorite, favoritesCount, isFollowing(userId, article.authorId))
    }
    call.respond(response)
}

/** The answer to the author who has just written the article. */
private fun Queries.ownArticle(article: Article, userId: Long, favoritesCount: Long): ArticleResponseBody {
    val author = getUserById(userId) ?: apiError(500, "sql: no rows in result set")
    return ArticleResponseBody(ArticleResponse(article.slug, article.title, article.description, article.body,
        getArticleTagsByArticleId(article.id), articleTime(article.createdAt), articleTime(article.updatedAt), false, favoritesCount,
        AuthorProfile(author.username, author.bio ?: "", author.image ?: "", false)))
}

/** `limit` and `offset` of the query: a value that does not parse or is out of range keeps the default. */
private fun ApplicationCall.page(): Pair<Long, Long> {
    val limit = request.queryParameters["limit"]?.let { parseInt64(it) }?.takeIf { it > 0 } ?: 20L
    val offset = request.queryParameters["offset"]?.let { parseInt64(it) }?.takeIf { it >= 0 } ?: 0L
    return Pair(limit, offset)
}
