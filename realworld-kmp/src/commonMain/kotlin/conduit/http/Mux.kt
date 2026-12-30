package conduit.http

/**
 * Routes with the rules of Go's `http.ServeMux`: a literal segment wins over `{name}`, a pattern that ends in `/` takes everything
 * below it, GET answers HEAD too, a path that is not clean is redirected, and a known path with another method is a 405 with `Allow`.
 */
class Mux(build: Mux.() -> Unit) {
    private class Route(val method: String?, val segments: List<String>, val subtree: Boolean, val handler: Handler)

    private val routes = mutableListOf<Route>()

    init { build() }

    fun get(path: String, handler: Handler) = add("GET", path, handler)
    fun post(path: String, handler: Handler) = add("POST", path, handler)
    fun put(path: String, handler: Handler) = add("PUT", path, handler)
    fun delete(path: String, handler: Handler) = add("DELETE", path, handler)
    fun any(path: String, handler: Handler) = add(null, path, handler)

    private fun add(method: String?, path: String, handler: Handler) {
        val subtree = path.endsWith('/')
        routes += Route(method, path.trim('/').split('/'), subtree, handler)
        // what matchPath tries first comes first: literals before wildcards from the left, whole paths before subtrees
        routes.sortWith(compareBy({ route -> route.segments.joinToString("/") { if (it.startsWith('{')) "1" else "0" } + if (route.subtree) "/2" else "" }))
    }

    suspend fun serve(request: Request): Response {
        if (request.target.escapedPath == "*") return Response(400, if (request.minorVersion > 0) listOf("Connection" to "close") else emptyList())
        val escaped = request.target.escapedPath
        val path = if (request.method == "CONNECT") escaped else cleanPath(escaped)
        val route = find(request.method, path)

        // /tree is redirected to /tree/ when only the latter is a route
        if ((route == null || route.subtree) && !path.endsWith('/')) {
            val below = find(request.method, "$path/")
            if (below != null && below.segments.size == path.count { it == '/' }) return redirect(request, "$path/")
        }
        if (path != escaped) return redirect(request, path)
        if (route == null) {
            val methods = routes.filter { matches(it, path) }.mapNotNullTo(mutableSetOf()) { it.method }
            if (methods.isEmpty()) return textError("404 page not found", 404)
            if ("GET" in methods) methods += "HEAD"
            return textError(statusText(405), 405, "Allow" to methods.sorted().joinToString(", "))
        }
        request.pathValues = buildMap {
            split(path).forEachIndexed { i, segment ->
                route.segments.getOrNull(i)?.takeIf { it.startsWith('{') }?.let { put(it.trim('{', '}'), unescape(segment, plusIsSpace = false) ?: segment) }
            }
        }
        return route.handler(request)
    }

    private fun find(method: String, path: String): Route? =
        routes.find { it.method == method && matches(it, path) }
            ?: (if (method == "HEAD") routes.find { it.method == "GET" && matches(it, path) } else null)
            ?: routes.find { it.method == null && matches(it, path) }

    private fun split(path: String) = path.removePrefix("/").split('/')

    private fun matches(route: Route, path: String): Boolean {
        val segments = split(path)
        // the slash that ends a subtree route needs a segment after the literal ones, possibly an empty one
        if (if (route.subtree) segments.size <= route.segments.size else segments.size != route.segments.size) return false
        return route.segments.indices.all { i ->
            val segment = unescape(segments[i], plusIsSpace = false) ?: segments[i]
            // Go's matcher takes a segment that is only an escaped slash for the end of a subtree
            if (route.segments[i].startsWith('{')) segment.isNotEmpty() && segment != "/" else segment == route.segments[i]
        }
    }
}

/** 307 with the small page that Go's `http.Redirect` sends for GET. */
private fun redirect(request: Request, path: String): Response {
    val location = if (request.target.rawQuery.isEmpty()) path else "$path?${request.target.rawQuery}"
    val ascii = buildString { for (b in location.encodeToByteArray()) if (b >= 0) append(b.toInt().toChar()) else append('%').append((b.toInt() and 0xFF).toString(16)) }
    val headers = listOf("Location" to ascii)
    if (request.method != "GET" && request.method != "HEAD") return Response(307, headers)
    val html = location.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&#34;").replace("'", "&#39;")
    val page = if (request.method == "GET") "<a href=\"$html\">${statusText(307)}</a>.\n\n" else ""
    return Response(307, headers + ("Content-Type" to "text/html; charset=utf-8"), page.encodeToByteArray())
}
