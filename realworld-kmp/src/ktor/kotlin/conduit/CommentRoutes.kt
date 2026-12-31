package conduit

import conduit.sqlite.Database
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.serialization.Serializable

@Serializable
class NewCommentRequest(val comment: NewComment = NewComment())

@Serializable
class NewComment(val body: String = "")

fun Route.commentRoutes(db: Database) = route("/articles/{slug}/comments") {
    maybeSignedIn {
        get {
            val slug = call.parameters["slug"]!!
            val viewerId = call.viewerId
            val response = db.readTransaction {
                getArticleBySlug(slug) ?: apiError(404, "article not found")
                val comments = getCommentsByArticleSlug(slug)
                // one query for the whole page instead of one per author
                val authorIds = comments.map { it.authorId }.filter { it != viewerId }.distinct()
                val followed =
                    if (viewerId != null && authorIds.isNotEmpty()) getFollowingByIds(viewerId, authorIds).toSet() else emptySet()
                CommentsResponseBody(comments.map { it.payload(it.authorId in followed) })
            }
            call.respond(response)
        }
    }
    signedIn {
        post {
            val new = call.receive<NewCommentRequest>().comment
            validate("body is required" to new.body.isEmpty())
            val slug = call.parameters["slug"]!!
            val userId = call.userId
            val response = db.transaction {
                val article = getArticleBySlug(slug) ?: apiError(404, "article not found")
                val comment = createComment(new.body, article.id, userId)
                val withAuthor = getCommentWithAuthor(comment.id)
                val following = userId != withAuthor.authorId && isFollowing(userId, withAuthor.authorId)
                CommentResponseBody(withAuthor.payload(following))
            }
            call.respond(HttpStatusCode.Created, response)
        }
        delete("/{id}") {
            val slug = call.parameters["slug"]!!
            val commentId = parseInt64(call.parameters["id"]!!) ?: apiError(400, "invalid comment ID")
            val userId = call.userId
            db.transaction {
                val article = getArticleBySlug(slug) ?: apiError(404, "article not found")
                val comment = getCommentById(commentId) ?: apiError(404, "comment not found")
                // a comment of another article is not found: the id alone must not reach it
                if (comment.articleId != article.id) apiError(404, "comment not found")
                if (comment.authorId != userId) apiError(403, "not authorized to delete this comment")
                deleteComment(commentId)
            }
            call.respond(HttpStatusCode.NoContent)
        }
    }
}
