import go.database.sql.DB
import go.net.http.Request
import go.net.http.ResponseWriter
import gokotlin.GoTags
import gokotlin.sql.transaction
import sqlite.CommentRow
import sqlite.Queries

private const val COMMENT_TIME = "2006-01-02T15:04:05.999Z"

@GoTags("json")
private class CommentPostRequest(var body: String = "")

@GoTags("json")
private class CommentPostRequestBody(var comment: CommentPostRequest? = CommentPostRequest()) {
    fun validate(): List<String> {
        val c = comment ?: CommentPostRequest()
        return buildList { if (c.body.isEmpty()) add("body is required") }
    }
}

@GoTags("json")
class CommentPayload(var id: Long, var createdAt: String, var updatedAt: String, var body: String, val author: AuthorProfile)

@GoTags("json")
class CommentResponseBody(val comment: CommentPayload)

@GoTags("json")
class CommentsResponseBody(var comments: List<CommentPayload>)

private fun CommentRow.payload(following: Boolean) =
    CommentPayload(id, createdAt.format(COMMENT_TIME), updatedAt.format(COMMENT_TIME), body,
        AuthorProfile(authorUsername, authorBio ?: "", authorImage ?: "", following))

fun handlePostArticlesSlugComments(db: DB): (ResponseWriter, Request) -> Unit = { w, r ->
    guarded(w) {
        val request = r.decodeBody(CommentPostRequestBody())
        val errs = request.validate()
        if (errs.isNotEmpty()) throw ApiException(422, errs)
        val userId = r.userId ?: apiError(401, "unauthorized")
        val slug = r.pathValue("slug")

        val response = db.transaction(r.context()) {
            val queries = Queries(this, r.context())
            val article = queries.getArticleBySlug(slug) ?: apiError(404, "article not found")
            val comment = queries.createComment(request.comment!!.body, article.id, userId)
            val withAuthor = queries.getCommentWithAuthor(comment.id)
            val following = userId != withAuthor.authorId && queries.isFollowing(userId, withAuthor.authorId)
            CommentResponseBody(withAuthor.payload(following))
        }
        encodeResponse(201, response, w)
    }
}

fun handleGetArticlesSlugComments(db: DB): (ResponseWriter, Request) -> Unit = { w, r ->
    guarded(w) {
        val slug = r.pathValue("slug")
        val userId = r.userId
        val response = db.transaction(r.context()) {
            val queries = Queries(this, r.context())
            queries.getArticleBySlug(slug) ?: apiError(404, "article not found")
            val comments = queries.getCommentsByArticleSlug(slug)

            // one query for the whole page instead of one per author
            val followed = HashSet<Long>()
            if (userId != null && comments.isNotEmpty()) {
                val authorIds = comments.map { it.authorId }.filter { it != userId }.distinct()
                if (authorIds.isNotEmpty()) followed.addAll(queries.getFollowingByIds(userId, authorIds))
            }
            CommentsResponseBody(comments.map { it.payload(it.authorId in followed) })
        }
        encodeResponse(200, response, w)
    }
}

fun handleDeleteArticlesSlugCommentsID(db: DB): (ResponseWriter, Request) -> Unit = { w, r ->
    guarded(w) {
        val slug = r.pathValue("slug")
        val commentId = parseInt64(r.pathValue("id")) ?: apiError(400, "invalid comment ID")
        val userId = r.userId ?: apiError(401, "unauthorized")
        db.transaction(r.context()) {
            val queries = Queries(this, r.context())
            val article = queries.getArticleBySlug(slug) ?: apiError(404, "article not found")
            val comment = queries.getCommentById(commentId) ?: apiError(404, "comment not found")
            // a comment of another article is not found: the id alone must not reach it
            if (comment.articleId != article.id) apiError(404, "comment not found")
            if (comment.authorId != userId) apiError(403, "not authorized to delete this comment")
            queries.deleteComment(commentId)
        }
        w.writeHeader(204)
    }
}
