import go.net.http.Request
import go.net.http.ResponseWriter
import gokotlin.GoTags
import sqlite.Database

@GoTags("json")
class TagsResponseBody(var tags: List<String> = emptyList())

fun handleGetTags(db: Database): (ResponseWriter, Request) -> Unit = { w, r ->
    guarded(w) {
        val tags = db.transaction(r.context()) { it.getAllTags() }
        encodeResponse(200, TagsResponseBody(tags), w)
    }
}
