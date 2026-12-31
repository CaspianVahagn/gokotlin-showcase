package conduit

import conduit.http.Handler
import conduit.http.json
import conduit.sqlite.Database
import kotlinx.serialization.Serializable

@Serializable
class TagsResponseBody(val tags: List<String>)

fun handleGetTags(db: Database): Handler = guarded {
    val tags = db.readTransaction { getAllTags() }
    json(TagsResponseBody(tags))
}
