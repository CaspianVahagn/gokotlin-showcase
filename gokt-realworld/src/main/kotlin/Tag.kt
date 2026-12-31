import go.database.sql.DB
import go.net.http.Request
import go.net.http.ResponseWriter
import gokotlin.GoTags
import sqlite.read

@GoTags("json")
class TagsResponseBody(var tags: List<String> = emptyList())

fun handleGetTags(db: DB): (ResponseWriter, Request) -> Unit = { w, r ->
    guarded(w) {
        val tags = db.read(r.context()) { it.getAllTags() }
        encodeResponse(200, TagsResponseBody(tags), w)
    }
}
