package conduit.json

import kotlin.properties.PropertyDelegateProvider
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/**
 * An object of a request body, filled the way Go fills a struct: keys match in any case, a repeated key overwrites (an object is
 * merged), unknown members are skipped. [goType] is the name that error messages show.
 */
abstract class JsonStruct(private val goType: String) {
    private val members = mutableMapOf<String, Member<*>>()

    /** `""` when missing; null changes nothing. */
    protected fun string() = member("") { path, old -> if (accepts("string", "string", path)) string() else old }

    /** Null when missing or null. */
    protected fun stringOrNull() = member<String?>(null) { path, _ -> if (accepts("string", "string", path)) string() else null }

    /** Empty when missing or null; a null element is `""`. */
    protected fun stringList() = member(emptyList<String>()) { path, _ ->
        buildList {
            if (accepts("array", "[]string", path)) elements { i -> add(if (accepts("string", "string", path + i.toString())) string() else "") }
        }
    }

    /** An empty object when missing or null. */
    protected fun <T : JsonStruct> struct(create: () -> T) = member(create()) { path, old ->
        if (kind() == "null") { skip(); create() } else old.also { it.read(this, path) }
    }

    private fun <T> member(initial: T, read: JsonScanner.(JsonPath, T) -> T) =
        PropertyDelegateProvider<JsonStruct, ReadWriteProperty<JsonStruct, T>> { owner, property ->
            Member(initial, read).also { owner.members[property.name] = it }
        }

    private class Member<T>(private var value: T, private val read: JsonScanner.(JsonPath, T) -> T) : ReadWriteProperty<JsonStruct, T> {
        override fun getValue(thisRef: JsonStruct, property: KProperty<*>): T = value

        override fun setValue(thisRef: JsonStruct, property: KProperty<*>, value: T) { this.value = value }

        fun read(input: JsonScanner, path: JsonPath) { value = input.read(path, value) }
    }

    private fun read(input: JsonScanner, path: JsonPath) {
        if (!input.accepts("object", goType, path)) return
        input.members { key ->
            val name = members.keys.find { foldEquals(it, key) }
            if (name == null) input.skip() else members.getValue(name).read(input, path + key)
        }
    }

    /** Fills this object from the first JSON value of the input; a [JsonException] says in Go's words why that is not possible. */
    fun decode(bytes: ByteArray, endError: String? = null) {
        val input = JsonScanner(bytes, endError)
        input.check()
        read(input, JsonPath(goType.substringAfterLast('.')))
    }
}

/** Whether a value of the wanted kind comes next. Skips a null and returns false; throws on another kind. */
private fun JsonScanner.accepts(kind: String, goType: String, path: JsonPath): Boolean = when (val actual = kind()) {
    kind -> true
    "null" -> { skip(); false }
    else -> throw path.mismatch(actual, goType)
}

/** Equal but for upper and lower case, by the simple case folding of Unicode; there the Turkish `İ` and `ı` do not match `i`. */
private fun foldEquals(name: String, key: String): Boolean =
    name.equals(key, ignoreCase = true) && key.none { it == '\u0130' || it == '\u0131' }

/** Where a value is in the body, for error messages: the type of the body and the keys down to the value. */
private class JsonPath(private val root: String, private val keys: List<String> = emptyList()) {
    operator fun plus(key: String) = JsonPath(root, keys + key)

    fun mismatch(kind: String, goType: String): JsonException {
        if (keys.isEmpty()) return JsonException("json: cannot unmarshal $kind into Go value of type $goType")
        val field = if (keys.last().all { it in '0'..'9' }) "" else "Go struct field "
        return JsonException("json: cannot unmarshal $kind into $field$root.${keys.joinToString(".")} of type $goType")
    }
}
