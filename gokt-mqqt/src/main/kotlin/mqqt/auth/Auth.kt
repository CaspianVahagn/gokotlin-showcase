package mqqt.auth

import go.crypto.subtle.constantTimeCompare
import mqqt.session.ClientInfo
import mqqt.topic.matches

/** `*` is any run of characters, `?` one character; everything else stands for itself (user names and client ids). */
fun globMatches(pattern: String, s: String): Boolean {
    var p = 0
    var i = 0
    var star = -1
    var mark = 0
    while (i < s.length) {
        when {
            p < pattern.length && (pattern[p] == '?' || pattern[p] == s[i]) && pattern[p] != '*' -> { p++; i++ }
            p < pattern.length && pattern[p] == '*' -> { star = p++; mark = i }
            star >= 0 -> { p = star + 1; i = ++mark }
            else -> return false
        }
    }
    while (p < pattern.length && pattern[p] == '*') p++
    return p == pattern.length
}

/** One user of the `auth { }` block: a name or a glob over names, and the password. */
class User(val pattern: String, val password: String)

/** The password check of CONNECT. No users: everyone may connect (anonymous included) unless [allowAnonymous] is false. */
class Authenticator(val users: List<User>, val allowAnonymous: Boolean) {
    val enabled: Boolean get() = users.isNotEmpty() || !allowAnonymous

    /** Whether a client with [username] / [password] may connect ([MQTT-3.1.4-2]); the first user whose pattern matches decides. */
    fun check(username: String?, password: ByteArray?): Boolean {
        if (username == null) return allowAnonymous
        val user = users.firstOrNull { globMatches(it.pattern, username) } ?: return users.isEmpty() && allowAnonymous
        return password != null && constantTimeCompare(password, user.password.encodeToByteArray()) == 1
    }

    companion object {
        val Open = Authenticator(emptyList(), allowAnonymous = true)
    }
}

enum class Access { Allow, Deny }

/**
 * One rule of the `acl { }` block. [who] is a glob over the user name (`null`: every client, anonymous ones included);
 * the filters may hold `%c` (the client id) and `%u` (the user name).
 */
class AclRule(val access: Access, val who: String?, val publish: List<String>, val subscribe: List<String>) {
    fun appliesTo(client: ClientInfo): Boolean = who == null || (client.username?.let { globMatches(who, it) } ?: false)
}

/** The access rules in order; the first rule that names the client, the action and a matching filter decides, else [fallback]. */
class Acl(val rules: List<AclRule>, val fallback: Access) {
    fun canPublish(client: ClientInfo, topic: String): Boolean = decide(client) { rule ->
        rule.publish.any { pattern -> rule.expand(pattern, client)?.let { matches(it, topic) } ?: (rule.access == Access.Deny) }
    }

    fun canSubscribe(client: ClientInfo, filter: String): Boolean = decide(client) { rule ->
        rule.subscribe.any { pattern -> rule.expand(pattern, client)?.let { covers(it, filter) } ?: (rule.access == Access.Deny) }
    }

    private inline fun decide(client: ClientInfo, hit: (AclRule) -> Boolean): Boolean {
        for (rule in rules) {
            if (rule.appliesTo(client) && hit(rule)) return rule.access == Access.Allow
        }
        return fallback == Access.Allow
    }

    companion object {
        val AllowAll = Acl(emptyList(), Access.Allow)
    }
}

/**
 * [pattern] with `%c` and `%u` filled in, or `null` when the client id or user name would change the filter's shape
 * (`/`, `+`, `#` in it, or no user name for `%u`): such a rule matches nothing when it allows and everything when it denies.
 */
private fun AclRule.expand(pattern: String, client: ClientInfo): String? {
    if (pattern.indexOf('%') < 0) return pattern
    val user = client.username
    if (pattern.contains("%u") && (user == null || !user.isSafeLevel())) return null
    if (pattern.contains("%c") && !client.id.isSafeLevel()) return null
    return pattern.replace("%c", client.id).replace("%u", user ?: "")
}

private fun String.isSafeLevel(): Boolean = isNotEmpty() && indexOf('/') < 0 && indexOf('+') < 0 && indexOf('#') < 0

/** Whether every topic that [requested] matches is also matched by [granted] (a subscribe ACL check). */
fun covers(granted: String, requested: String): Boolean {
    val g = granted.split('/')
    val r = requested.split('/')
    for ((i, level) in g.withIndex()) {
        if (level == "#") return !(i == 0 && requested.startsWith('$') && !granted.startsWith('$'))
        if (i >= r.size) return false
        val want = r[i]
        if (want == "#") return false
        if (level == "+") {
            if (i == 0 && want.startsWith('$')) return false
            continue
        }
        if (level != want) return false
    }
    return g.size == r.size
}
