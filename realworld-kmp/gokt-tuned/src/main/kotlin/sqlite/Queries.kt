package sqlite

import go.context.Context
import go.database.sql.Conn
import go.database.sql.Rows
import go.time.Time
import gokotlin.sql.queryAll
import gokotlin.sql.queryFirst
import gokotlin.sql.queryFirstOrNull
import gokotlin.sql.queryValue

// The queries of `internal/sqlite/query.sql`, written with the gokotlin.sql DSL instead of sqlc's generated Go.

class User(
    val id: Long,
    val username: String,
    val email: String,
    val password: String,
    val bio: String?,
    val image: String?,
    val createdAt: Time,
    val updatedAt: Time,
)

class Tag(val id: Long, val name: String)

/** An article with its author's profile columns (`articles` joined with `users`), as `GetArticleBySlug` and `ListArticles` return it. */
class ArticleRow(
    val id: Long,
    val slug: String,
    val title: String,
    val description: String,
    val body: String,
    val authorId: Long,
    val createdAt: Time,
    val updatedAt: Time,
    val authorUsername: String,
    val authorBio: String?,
    val authorImage: String?,
)

class Article(
    val id: Long,
    val slug: String,
    val title: String,
    val description: String,
    val body: String,
    val authorId: Long,
    val createdAt: Time,
    val updatedAt: Time,
)

class Comment(
    val id: Long,
    val body: String,
    val articleId: Long,
    val authorId: Long,
    val createdAt: Time,
    val updatedAt: Time,
)

class CommentRow(
    val id: Long,
    val body: String,
    val createdAt: Time,
    val updatedAt: Time,
    val authorId: Long,
    val authorUsername: String,
    val authorBio: String?,
    val authorImage: String?,
)

class ArticleTag(val articleId: Long, val name: String)

class FavoriteCount(val articleId: Long, val count: Long)

// All columns of the table, as sqlc selects them. Not only for the fields: modernc.org/sqlite v1.40.1 maps and unmaps a page of memory
// for every query of 5, 6 or 7 columns, which costs a login about 15 of 120 microseconds.
private const val USER_COLUMNS = "id, username, email, password, bio, image, created_at, updated_at"
private const val ARTICLE_COLUMNS = "id, slug, title, description, body, author_id, created_at, updated_at"
private const val LIST_COLUMNS = """a.id, a.slug, a.title, a.description, a.created_at, a.updated_at, a.author_id,
    u.username, u.bio, u.image"""

/** `?, ?, ?` for an `IN (...)` list (sqlc.slice). */
fun placeholders(n: Int): String = List(n) { "?" }.joinToString(", ")

fun Rows.user(): User {
    var id = 0L
    var username = ""
    var email = ""
    var password = ""
    var bio: String? = null
    var image: String? = null
    var createdAt = Time()
    var updatedAt = Time()
    scan(ptr(id), ptr(username), ptr(email), ptr(password), ptr(bio), ptr(image), ptr(createdAt), ptr(updatedAt))
    return User(id, username, email, password, bio, image, createdAt, updatedAt)
}

fun Rows.articleRow(): ArticleRow {
    var id = 0L
    var slug = ""
    var title = ""
    var description = ""
    var body = ""
    var authorId = 0L
    var createdAt = Time()
    var updatedAt = Time()
    var username = ""
    var bio: String? = null
    var image: String? = null
    scan(ptr(id), ptr(slug), ptr(title), ptr(description), ptr(body), ptr(authorId), ptr(createdAt), ptr(updatedAt), ptr(username), ptr(bio), ptr(image))
    return ArticleRow(id, slug, title, description, body, authorId, createdAt, updatedAt, username, bio, image)
}

/** The ten columns of `ListArticles`: no body. */
fun Rows.listRow(): ArticleRow {
    var id = 0L
    var slug = ""
    var title = ""
    var description = ""
    var authorId = 0L
    var createdAt = Time()
    var updatedAt = Time()
    var username = ""
    var bio: String? = null
    var image: String? = null
    scan(ptr(id), ptr(slug), ptr(title), ptr(description), ptr(createdAt), ptr(updatedAt), ptr(authorId), ptr(username), ptr(bio), ptr(image))
    return ArticleRow(id, slug, title, description, "", authorId, createdAt, updatedAt, username, bio, image)
}

fun Rows.article(): Article {
    var id = 0L
    var slug = ""
    var title = ""
    var description = ""
    var body = ""
    var authorId = 0L
    var createdAt = Time()
    var updatedAt = Time()
    scan(ptr(id), ptr(slug), ptr(title), ptr(description), ptr(body), ptr(authorId), ptr(createdAt), ptr(updatedAt))
    return Article(id, slug, title, description, body, authorId, createdAt, updatedAt)
}

fun Rows.comment(): Comment {
    var id = 0L
    var body = ""
    var articleId = 0L
    var authorId = 0L
    var createdAt = Time()
    var updatedAt = Time()
    scan(ptr(id), ptr(body), ptr(articleId), ptr(authorId), ptr(createdAt), ptr(updatedAt))
    return Comment(id, body, articleId, authorId, createdAt, updatedAt)
}

fun Rows.commentRow(): CommentRow {
    var id = 0L
    var body = ""
    var createdAt = Time()
    var updatedAt = Time()
    var authorId = 0L
    var username = ""
    var bio: String? = null
    var image: String? = null
    scan(ptr(id), ptr(body), ptr(createdAt), ptr(updatedAt), ptr(authorId), ptr(username), ptr(bio), ptr(image))
    return CommentRow(id, body, createdAt, updatedAt, authorId, username, bio, image)
}

fun Rows.long(): Long {
    var v = 0L
    scan(ptr(v))
    return v
}

/** Every query of `query.sql` as a method, on the connection [conn], whose transaction [Database] has begun. A lookup that finds no row is null; an `INSERT` / `UPDATE ... RETURNING` that returns none throws the `GoError` of `sql.ErrNoRows`. */
class Queries(private val conn: Conn, private val ctx: Context) {
    fun createUser(username: String, email: String, password: String): User =
        conn.queryFirst(ctx, "INSERT INTO users (username, email, password, bio, image) VALUES (?, ?, ?, ?, ?) RETURNING $USER_COLUMNS",
            username, email, password, null, null) { user() }

    fun getUserByEmail(email: String): User? =
        conn.queryFirstOrNull(ctx, "SELECT $USER_COLUMNS FROM users WHERE email = ?", email) { user() }

    fun getUserById(id: Long): User? =
        conn.queryFirstOrNull(ctx, "SELECT $USER_COLUMNS FROM users WHERE id = ?", id) { user() }

    fun getUserByUsername(username: String): User? =
        conn.queryFirstOrNull(ctx, "SELECT $USER_COLUMNS FROM users WHERE username = ?", username) { user() }

    /** A null argument keeps the column (`COALESCE(?, column)`). */
    fun updateUser(id: Long, email: String?, username: String?, password: String?, bio: String?, image: String?): User =
        conn.queryFirst(ctx, """UPDATE users SET
            email = COALESCE(?, email),
            username = COALESCE(?, username),
            password = COALESCE(?, password),
            bio = COALESCE(?, bio),
            image = COALESCE(?, image)
            WHERE id = ? RETURNING $USER_COLUMNS""", email, username, password, bio, image, id) { user() }

    fun createFollow(followerId: Long, followedId: Long) {
        conn.execContext(ctx, "INSERT INTO follows (follower_id, followed_id) VALUES (?, ?) ON CONFLICT (follower_id, followed_id) DO NOTHING", followerId, followedId)
    }

    fun deleteFollow(followerId: Long, followedId: Long) {
        conn.execContext(ctx, "DELETE FROM follows WHERE follower_id = ? AND followed_id = ?", followerId, followedId)
    }

    fun isFollowing(followerId: Long, followedId: Long): Boolean =
        conn.queryValue<Long>(ctx, "SELECT EXISTS(SELECT 1 FROM follows WHERE follower_id = ? AND followed_id = ?)", followerId, followedId) > 0

    fun getFollowingByIds(followerId: Long, followedIds: List<Long>): List<Long> {
        val args = listOf<Any?>(followerId) + followedIds
        return conn.queryAll(ctx, "SELECT followed_id FROM follows WHERE follower_id = ? AND followed_id IN (${placeholders(followedIds.size)})", *args.toTypedArray()) { long() }
    }

    fun getAllTags(): List<String> =
        conn.queryAll(ctx, "SELECT name FROM tags ORDER BY name") {
            var name = ""
            scan(ptr(name))
            name
        }

    fun createArticle(slug: String, title: String, description: String, body: String, authorId: Long): Article =
        conn.queryFirst(ctx, "INSERT INTO articles (slug, title, description, body, author_id) VALUES (?, ?, ?, ?, ?) RETURNING $ARTICLE_COLUMNS",
            slug, title, description, body, authorId) { article() }

    /** `DO UPDATE SET name=name` makes `RETURNING` work for the insert and the conflict case. */
    fun getOrCreateTag(name: String): Tag =
        conn.queryFirst(ctx, "INSERT INTO tags (name) VALUES (?) ON CONFLICT(name) DO UPDATE SET name=name RETURNING id, name", name) {
            var id = 0L
            var tagName = ""
            scan(ptr(id), ptr(tagName))
            Tag(id, tagName)
        }

    fun associateArticleTag(articleId: Long, tagId: Long) {
        conn.execContext(ctx, "INSERT INTO article_tags (article_id, tag_id) VALUES (?, ?)", articleId, tagId)
    }

    fun getArticleBySlug(slug: String): ArticleRow? =
        conn.queryFirstOrNull(ctx, """SELECT a.id, a.slug, a.title, a.description, a.body, a.author_id, a.created_at, a.updated_at,
            u.username, u.bio, u.image
            FROM articles a JOIN users u ON a.author_id = u.id WHERE a.slug = ?""", slug) { articleRow() }

    fun getArticleTagsByArticleId(articleId: Long): List<String> =
        conn.queryAll(ctx, """SELECT t.name FROM tags t JOIN article_tags at ON t.id = at.tag_id
            WHERE at.article_id = ? ORDER BY t.name""", articleId) {
            var name = ""
            scan(ptr(name))
            name
        }

    fun getArticleTagsByArticleIds(articleIds: List<Long>): List<ArticleTag> =
        conn.queryAll(ctx, """SELECT at.article_id, t.name FROM tags t JOIN article_tags at ON t.id = at.tag_id
            WHERE at.article_id IN (${placeholders(articleIds.size)}) ORDER BY at.article_id, t.name""", *articleIds.toTypedArray()) {
            var articleId = 0L
            var name = ""
            scan(ptr(articleId), ptr(name))
            ArticleTag(articleId, name)
        }

    fun getFavoritesCount(articleId: Long): Long =
        conn.queryValue<Long>(ctx, "SELECT COUNT(*) FROM favorites WHERE article_id = ?", articleId)

    fun isFavorited(userId: Long, articleId: Long): Boolean =
        conn.queryValue<Long>(ctx, "SELECT EXISTS(SELECT 1 FROM favorites WHERE user_id = ? AND article_id = ?)", userId, articleId) > 0

    fun createFavorite(userId: Long, articleId: Long) {
        conn.execContext(ctx, "INSERT INTO favorites (user_id, article_id) VALUES (?, ?) ON CONFLICT (user_id, article_id) DO NOTHING", userId, articleId)
    }

    fun deleteFavorite(userId: Long, articleId: Long) {
        conn.execContext(ctx, "DELETE FROM favorites WHERE user_id = ? AND article_id = ?", userId, articleId)
    }

    /** A null argument keeps the column. */
    fun updateArticle(id: Long, slug: String?, title: String?, description: String?, body: String?): Article =
        conn.queryFirst(ctx, """UPDATE articles SET
            slug = COALESCE(?, slug),
            title = COALESCE(?, title),
            description = COALESCE(?, description),
            body = COALESCE(?, body)
            WHERE id = ? RETURNING $ARTICLE_COLUMNS""", slug, title, description, body, id) { article() }

    fun deleteArticle(id: Long) {
        conn.execContext(ctx, "DELETE FROM articles WHERE id = ?", id)
    }

    fun createComment(body: String, articleId: Long, authorId: Long): Comment =
        conn.queryFirst(ctx, "INSERT INTO comments (body, article_id, author_id) VALUES (?, ?, ?) RETURNING id, body, article_id, author_id, created_at, updated_at",
            body, articleId, authorId) { comment() }

    fun getCommentWithAuthor(id: Long): CommentRow =
        conn.queryFirst(ctx, """SELECT c.id, c.body, c.created_at, c.updated_at, c.author_id, u.username, u.bio, u.image
            FROM comments c JOIN users u ON c.author_id = u.id WHERE c.id = ?""", id) { commentRow() }

    fun getCommentsByArticleSlug(slug: String): List<CommentRow> =
        conn.queryAll(ctx, """SELECT c.id, c.body, c.created_at, c.updated_at, c.author_id, u.username, u.bio, u.image
            FROM comments c JOIN articles a ON c.article_id = a.id JOIN users u ON c.author_id = u.id
            WHERE a.slug = ? ORDER BY c.created_at DESC""", slug) { commentRow() }

    fun getCommentById(id: Long): Comment? =
        conn.queryFirstOrNull(ctx, "SELECT id, body, article_id, author_id, created_at, updated_at FROM comments WHERE id = ?", id) { comment() }

    fun deleteComment(id: Long) {
        conn.execContext(ctx, "DELETE FROM comments WHERE id = ?", id)
    }

    fun listArticles(limit: Long, offset: Long): List<ArticleRow> =
        conn.queryAll(ctx, """SELECT $LIST_COLUMNS FROM articles a JOIN users u ON a.author_id = u.id
            ORDER BY a.created_at DESC LIMIT ? OFFSET ?""", limit, offset) { listRow() }

    fun countArticles(): Long = conn.queryValue<Long>(ctx, "SELECT COUNT(*) FROM articles")

    fun getFavoritesByArticleIds(articleIds: List<Long>): List<FavoriteCount> =
        conn.queryAll(ctx, """SELECT article_id, COUNT(*) FROM favorites WHERE article_id IN (${placeholders(articleIds.size)})
            GROUP BY article_id""", *articleIds.toTypedArray()) {
            var articleId = 0L
            var count = 0L
            scan(ptr(articleId), ptr(count))
            FavoriteCount(articleId, count)
        }

    fun checkFavoritedByUser(userId: Long, articleIds: List<Long>): List<Long> {
        val args = listOf<Any?>(userId) + articleIds
        return conn.queryAll(ctx, "SELECT article_id FROM favorites WHERE user_id = ? AND article_id IN (${placeholders(articleIds.size)})", *args.toTypedArray()) { long() }
    }

    fun listArticlesFeed(followerId: Long, limit: Long, offset: Long): List<ArticleRow> =
        conn.queryAll(ctx, """SELECT $LIST_COLUMNS FROM articles a JOIN users u ON a.author_id = u.id
            WHERE a.author_id IN (SELECT followed_id FROM follows WHERE follower_id = ?)
            ORDER BY a.created_at DESC LIMIT ? OFFSET ?""", followerId, limit, offset) { listRow() }

    fun countArticlesFeed(followerId: Long): Long =
        conn.queryValue<Long>(ctx, """SELECT COUNT(*) FROM articles a
            WHERE a.author_id IN (SELECT followed_id FROM follows WHERE follower_id = ?)""", followerId)

    /** The filtered list of `GET /api/articles` (tag, author, favorited), a dynamic query that sqlc cannot generate: the articles and the total count. */
    fun listArticlesWithFilters(tag: String, author: String, favorited: String, limit: Long, offset: Long): Pair<List<ArticleRow>, Long> {
        var joins = ""
        val where = mutableListOf<String>()
        val args = mutableListOf<Any?>()
        if (tag.isNotEmpty()) {
            joins += " JOIN article_tags at ON a.id = at.article_id JOIN tags t ON at.tag_id = t.id"
            where.add("t.name = ?")
            args.add(tag)
        }
        if (author.isNotEmpty()) {
            where.add("u.username = ?")
            args.add(author)
        }
        if (favorited.isNotEmpty()) {
            joins += " JOIN favorites f ON a.id = f.article_id JOIN users fu ON f.user_id = fu.id"
            where.add("fu.username = ?")
            args.add(favorited)
        }
        val from = buildString {
            append(" FROM articles a JOIN users u ON a.author_id = u.id")
            append(joins)
            if (where.isNotEmpty()) append(" WHERE ").append(where.joinToString(" AND "))
        }
        val total = conn.queryValue<Long>(ctx, "SELECT COUNT(DISTINCT a.id)$from", *args.toTypedArray())
        args.add(limit)
        args.add(offset)
        val articles = conn.queryAll(ctx, "SELECT DISTINCT $LIST_COLUMNS$from ORDER BY a.created_at DESC LIMIT ? OFFSET ?", *args.toTypedArray()) { listRow() }
        return Pair(articles, total)
    }
}
