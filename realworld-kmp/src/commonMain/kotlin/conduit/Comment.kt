package conduit

import conduit.http.Handler
import conduit.http.Response
import conduit.http.json
import conduit.json.JsonStruct
import conduit.sqlite.CommentRow
import conduit.sqlite.Database
import kotlinx.serialization.Serializable

/** Without a fraction for whole seconds, unlike the time of an article. */
internal fun commentTime(stored: String): String = stored.replace(' ', 'T') + "Z"

private class CommentPostRequest : JsonStruct("main.commentPostRequest") {
    val body by string()
}

private class CommentPostRequestBody : JsonStruct("main.commentPostRequestBody") {
    val comment by struct(::CommentPostRequest)

    fun validate(): List<String> = buildList { if (comment.body.isEmpty()) add("body is required") }
}

@Serializable
class CommentPayload(val id: Long, val createdAt: String, val updatedAt: String, val body: String, val author: AuthorProfile)

@Serializable
class CommentResponseBody(val comment: CommentPayload)

@Serializable
class CommentsResponseBody(val comments: List<CommentPayload>)

internal fun CommentRow.payload(following: Boolean) =
    CommentPayload(id, commentTime(createdAt), commentTime(updatedAt), body,
        AuthorProfile(authorUsername, authorBio ?: "", authorImage ?: "", following))

fun handlePostArticlesSlugComments(db: Database): Handler = guarded { r ->
    val request = r.decodeBody(CommentPostRequestBody())
    val errs = request.validate()
    if (errs.isNotEmpty()) throw ApiException(422, errs)
    val userId = r.userId ?: apiError(401, "unauthorized")
    val slug = r.pathValue("slug")

    val response = db.transaction {
        val article = getArticleBySlug(slug) ?: apiError(404, "article not found")
        val comment = createComment(request.comment.body, article.id, userId)
        val withAuthor = getCommentWithAuthor(comment.id)
        val following = userId != withAuthor.authorId && isFollowing(userId, withAuthor.authorId)
        CommentResponseBody(withAuthor.payload(following))
    }
    json(response, 201)
}

fun handleGetArticlesSlugComments(db: Database): Handler = guarded { r ->
    val slug = r.pathValue("slug")
    val userId = r.userId
    val response = db.readTransaction {
        getArticleBySlug(slug) ?: apiError(404, "article not found")
        val comments = getCommentsByArticleSlug(slug)

        // one query for the whole page instead of one per author
        val followed = HashSet<Long>()
        if (userId != null && comments.isNotEmpty()) {
            val authorIds = comments.map { it.authorId }.filter { it != userId }.distinct()
            if (authorIds.isNotEmpty()) followed.addAll(getFollowingByIds(userId, authorIds))
        }
        CommentsResponseBody(comments.map { it.payload(it.authorId in followed) })
    }
    json(response)
}

fun handleDeleteArticlesSlugCommentsID(db: Database): Handler = guarded { r ->
    val slug = r.pathValue("slug")
    val commentId = parseInt64(r.pathValue("id")) ?: apiError(400, "invalid comment ID")
    val userId = r.userId ?: apiError(401, "unauthorized")
    db.transaction {
        val article = getArticleBySlug(slug) ?: apiError(404, "article not found")
        val comment = getCommentById(commentId) ?: apiError(404, "comment not found")
        // a comment of another article is not found: the id alone must not reach it
        if (comment.articleId != article.id) apiError(404, "comment not found")
        if (comment.authorId != userId) apiError(403, "not authorized to delete this comment")
        deleteComment(commentId)
    }
    Response(204)
}
