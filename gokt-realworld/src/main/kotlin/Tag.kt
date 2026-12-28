import go.database.sql.DB
import go.net.http.Request
import go.net.http.ResponseWriter
import gokotlin.GoTags
import gokotlin.sql.transaction
import sqlite.Queries

@GoTags("json")
class TagsResponseBody(var tags: List<String> = emptyList())

fun handleGetTags(db: DB): (ResponseWriter, Request) -> Unit = { w, r ->
    guarded(w) {
        val tags = db.transaction(r.context()) { Queries(this, r.context()).getAllTags() }
        encodeResponse(200, TagsResponseBody(tags), w)
    }
}
