package conduit.sqlite

import androidx.sqlite.SQLiteStatement
import conduit.text

// The queries of gokt-realworld with the same SQL. Times are the text that SQLite stores: `2026-01-31 12:00:00`, in UTC.

class User(
    val id: Long,
    val username: String,
    val email: String,
    val password: String,
    val bio: String?,
    val image: String?,
    val createdAt: String,
    val updatedAt: String,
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
    val createdAt: String,
    val updatedAt: String,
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
    val createdAt: String,
    val updatedAt: String,
)

class Comment(
    val id: Long,
    val body: String,
    val articleId: Long,
    val authorId: Long,
    val createdAt: String,
    val updatedAt: String,
)

class CommentRow(
    val id: Long,
    val body: String,
    val createdAt: String,
    val updatedAt: String,
    val authorId: Long,
    val authorUsername: String,
    val authorBio: String?,
    val authorImage: String?,
)

class ArticleTag(val articleId: Long, val name: String)

class FavoriteCount(val articleId: Long, val count: Long)

private const val USER_COLUMNS = "id, username, email, password, bio, image, created_at, updated_at"
private const val ARTICLE_COLUMNS = "id, slug, title, description, body, author_id, created_at, updated_at"
private const val LIST_COLUMNS = """a.id, a.slug, a.title, a.description, a.created_at, a.updated_at, a.author_id,
    u.username, u.bio, u.image"""

/** `?, ?, ?` for an `IN (...)` list. */
private fun placeholders(n: Int): String = List(n) { "?" }.joinToString(", ")

private fun SQLiteStatement.textOrNull(index: Int): String? = if (isNull(index)) null else text(index)

private fun SQLiteStatement.user() = User(getLong(0), text(1), text(2), text(3), textOrNull(4), textOrNull(5), text(6), text(7))

private fun SQLiteStatement.articleRow() = ArticleRow(getLong(0), text(1), text(2), text(3), text(4), getLong(5), text(6), text(7),
    text(8), textOrNull(9), textOrNull(10))

/** The ten columns of a list: no body. */
private fun SQLiteStatement.listRow() = ArticleRow(getLong(0), text(1), text(2), text(3), "", getLong(6), text(4), text(5),
    text(7), textOrNull(8), textOrNull(9))

private fun SQLiteStatement.article() = Article(getLong(0), text(1), text(2), text(3), text(4), getLong(5), text(6), text(7))

private fun SQLiteStatement.comment() = Comment(getLong(0), text(1), getLong(2), getLong(3), text(4), text(5))

private fun SQLiteStatement.commentRow() = CommentRow(getLong(0), text(1), text(2), text(3), getLong(4), text(5), textOrNull(6), textOrNull(7))

/** The queries of one transaction. A lookup that finds no row is null; an `INSERT` / `UPDATE ... RETURNING` without a row throws. */
class Queries(private val db: Connection) {
    fun createUser(username: String, email: String, password: String): User =
        db.first("INSERT INTO users (username, email, password, bio, image) VALUES (?, ?, ?, ?, ?) RETURNING $USER_COLUMNS",
            username, email, password, null, null) { user() }

    fun getUserByEmail(email: String): User? =
        db.firstOrNull("SELECT $USER_COLUMNS FROM users WHERE email = ?", email) { user() }

    fun getUserById(id: Long): User? =
        db.firstOrNull("SELECT $USER_COLUMNS FROM users WHERE id = ?", id) { user() }

    fun getUserByUsername(username: String): User? =
        db.firstOrNull("SELECT $USER_COLUMNS FROM users WHERE username = ?", username) { user() }

    /** A null argument keeps the column (`COALESCE(?, column)`). */
    fun updateUser(id: Long, email: String?, username: String?, password: String?, bio: String?, image: String?): User =
        db.first("""UPDATE users SET
            email = COALESCE(?, email),
            username = COALESCE(?, username),
            password = COALESCE(?, password),
            bio = COALESCE(?, bio),
            image = COALESCE(?, image)
            WHERE id = ? RETURNING $USER_COLUMNS""", email, username, password, bio, image, id) { user() }

    fun createFollow(followerId: Long, followedId: Long) {
        db.execute("INSERT INTO follows (follower_id, followed_id) VALUES (?, ?) ON CONFLICT (follower_id, followed_id) DO NOTHING", followerId, followedId)
    }

    fun deleteFollow(followerId: Long, followedId: Long) {
        db.execute("DELETE FROM follows WHERE follower_id = ? AND followed_id = ?", followerId, followedId)
    }

    fun isFollowing(followerId: Long, followedId: Long): Boolean =
        db.first("SELECT EXISTS(SELECT 1 FROM follows WHERE follower_id = ? AND followed_id = ?)", followerId, followedId) { getLong(0) } > 0

    fun getFollowingByIds(followerId: Long, followedIds: List<Long>): List<Long> {
        val args = listOf<Any?>(followerId) + followedIds
        return db.all("SELECT followed_id FROM follows WHERE follower_id = ? AND followed_id IN (${placeholders(followedIds.size)})", *args.toTypedArray()) { getLong(0) }
    }

    fun getAllTags(): List<String> =
        db.all("SELECT name FROM tags ORDER BY name") { text(0) }

    fun createArticle(slug: String, title: String, description: String, body: String, authorId: Long): Article =
        db.first("INSERT INTO articles (slug, title, description, body, author_id) VALUES (?, ?, ?, ?, ?) RETURNING $ARTICLE_COLUMNS",
            slug, title, description, body, authorId) { article() }

    /** `DO UPDATE SET name=name` makes `RETURNING` work for the insert and the conflict case. */
    fun getOrCreateTag(name: String): Tag =
        db.first("INSERT INTO tags (name) VALUES (?) ON CONFLICT(name) DO UPDATE SET name=name RETURNING id, name", name) { Tag(getLong(0), text(1)) }

    fun associateArticleTag(articleId: Long, tagId: Long) {
        db.execute("INSERT INTO article_tags (article_id, tag_id) VALUES (?, ?)", articleId, tagId)
    }

    fun getArticleBySlug(slug: String): ArticleRow? =
        db.firstOrNull("""SELECT a.id, a.slug, a.title, a.description, a.body, a.author_id, a.created_at, a.updated_at,
            u.username, u.bio, u.image
            FROM articles a JOIN users u ON a.author_id = u.id WHERE a.slug = ?""", slug) { articleRow() }

    fun getArticleTagsByArticleId(articleId: Long): List<String> =
        db.all("""SELECT t.name FROM tags t JOIN article_tags at ON t.id = at.tag_id
            WHERE at.article_id = ? ORDER BY t.name""", articleId) { text(0) }

    fun getArticleTagsByArticleIds(articleIds: List<Long>): List<ArticleTag> =
        db.all("""SELECT at.article_id, t.name FROM tags t JOIN article_tags at ON t.id = at.tag_id
            WHERE at.article_id IN (${placeholders(articleIds.size)}) ORDER BY at.article_id, t.name""", *articleIds.toTypedArray()) { ArticleTag(getLong(0), text(1)) }

    fun getFavoritesCount(articleId: Long): Long =
        db.first("SELECT COUNT(*) FROM favorites WHERE article_id = ?", articleId) { getLong(0) }

    fun isFavorited(userId: Long, articleId: Long): Boolean =
        db.first("SELECT EXISTS(SELECT 1 FROM favorites WHERE user_id = ? AND article_id = ?)", userId, articleId) { getLong(0) } > 0

    fun createFavorite(userId: Long, articleId: Long) {
        db.execute("INSERT INTO favorites (user_id, article_id) VALUES (?, ?) ON CONFLICT (user_id, article_id) DO NOTHING", userId, articleId)
    }

    fun deleteFavorite(userId: Long, articleId: Long) {
        db.execute("DELETE FROM favorites WHERE user_id = ? AND article_id = ?", userId, articleId)
    }

    /** A null argument keeps the column. */
    fun updateArticle(id: Long, slug: String?, title: String?, description: String?, body: String?): Article =
        db.first("""UPDATE articles SET
            slug = COALESCE(?, slug),
            title = COALESCE(?, title),
            description = COALESCE(?, description),
            body = COALESCE(?, body)
            WHERE id = ? RETURNING $ARTICLE_COLUMNS""", slug, title, description, body, id) { article() }

    fun deleteArticle(id: Long) {
        db.execute("DELETE FROM articles WHERE id = ?", id)
    }

    fun createComment(body: String, articleId: Long, authorId: Long): Comment =
        db.first("INSERT INTO comments (body, article_id, author_id) VALUES (?, ?, ?) RETURNING id, body, article_id, author_id, created_at, updated_at",
            body, articleId, authorId) { comment() }

    fun getCommentWithAuthor(id: Long): CommentRow =
        db.first("""SELECT c.id, c.body, c.created_at, c.updated_at, c.author_id, u.username, u.bio, u.image
            FROM comments c JOIN users u ON c.author_id = u.id WHERE c.id = ?""", id) { commentRow() }

    fun getCommentsByArticleSlug(slug: String): List<CommentRow> =
        db.all("""SELECT c.id, c.body, c.created_at, c.updated_at, c.author_id, u.username, u.bio, u.image
            FROM comments c JOIN articles a ON c.article_id = a.id JOIN users u ON c.author_id = u.id
            WHERE a.slug = ? ORDER BY c.created_at DESC""", slug) { commentRow() }

    fun getCommentById(id: Long): Comment? =
        db.firstOrNull("SELECT id, body, article_id, author_id, created_at, updated_at FROM comments WHERE id = ?", id) { comment() }

    fun deleteComment(id: Long) {
        db.execute("DELETE FROM comments WHERE id = ?", id)
    }

    fun listArticles(limit: Long, offset: Long): List<ArticleRow> =
        db.all("""SELECT $LIST_COLUMNS FROM articles a JOIN users u ON a.author_id = u.id
            ORDER BY a.created_at DESC LIMIT ? OFFSET ?""", limit, offset) { listRow() }

    fun countArticles(): Long = db.first("SELECT COUNT(*) FROM articles") { getLong(0) }

    fun getFavoritesByArticleIds(articleIds: List<Long>): List<FavoriteCount> =
        db.all("""SELECT article_id, COUNT(*) FROM favorites WHERE article_id IN (${placeholders(articleIds.size)})
            GROUP BY article_id""", *articleIds.toTypedArray()) { FavoriteCount(getLong(0), getLong(1)) }

    fun checkFavoritedByUser(userId: Long, articleIds: List<Long>): List<Long> {
        val args = listOf<Any?>(userId) + articleIds
        return db.all("SELECT article_id FROM favorites WHERE user_id = ? AND article_id IN (${placeholders(articleIds.size)})", *args.toTypedArray()) { getLong(0) }
    }

    fun listArticlesFeed(followerId: Long, limit: Long, offset: Long): List<ArticleRow> =
        db.all("""SELECT $LIST_COLUMNS FROM articles a JOIN users u ON a.author_id = u.id
            WHERE a.author_id IN (SELECT followed_id FROM follows WHERE follower_id = ?)
            ORDER BY a.created_at DESC LIMIT ? OFFSET ?""", followerId, limit, offset) { listRow() }

    fun countArticlesFeed(followerId: Long): Long =
        db.first("""SELECT COUNT(*) FROM articles a
            WHERE a.author_id IN (SELECT followed_id FROM follows WHERE follower_id = ?)""", followerId) { getLong(0) }

    /** The filtered list of `GET /api/articles` (tag, author, favorited): the articles and the total count. */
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
        val total = db.first("SELECT COUNT(DISTINCT a.id)$from", *args.toTypedArray()) { getLong(0) }
        args.add(limit)
        args.add(offset)
        val articles = db.all("SELECT DISTINCT $LIST_COLUMNS$from ORDER BY a.created_at DESC LIMIT ? OFFSET ?", *args.toTypedArray()) { listRow() }
        return Pair(articles, total)
    }
}
