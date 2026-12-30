package conduit

import conduit.json.JsonException
import conduit.json.JsonStruct
import conduit.json.encodeGoJson
import kotlinx.serialization.builtins.serializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

private class Inner : JsonStruct("main.Inner") {
    val name by string()
    val note by stringOrNull()
    val tags by stringList()
}

private class Outer : JsonStruct("main.outer") {
    val item by struct(::Inner)
}

class JsonTest {
    private fun read(text: String, endError: String? = null) = Outer().also { it.decode(text.encodeToByteArray(), endError) }.item

    private fun errorOf(text: String, endError: String? = null) = assertFailsWith<JsonException> { read(text, endError) }.message

    @Test
    fun readsAnObjectAsGoDoes() {
        val item = read("""{"x":[1,{"y":null}],"ITEM":{"Name":"a","note":"n","tags":["b",null]},"item":{"name":"c\n\u00e9\ud83d\ude00"}} trailing""")
        assertEquals("c\né😀", item.name)
        assertEquals("n", item.note)
        assertEquals(listOf("b", ""), item.tags)
        assertEquals("", read("""{"item":{"name":"a"},"item":null}""").name)
        assertEquals("a", read("""{"item":{"name":"a","name":null}}""").name)
        assertEquals("\uFFFD", read("""{"item":{"name":"\ud800"}}""").name)
    }

    @Test
    fun invalidBytesBecomeReplacementCharacters() {
        val outer = Outer()
        outer.decode("""{"item":{"name":"a""".encodeToByteArray() + byteArrayOf(0xFF.toByte(), 0xE2.toByte(), 0x82.toByte()) + "b\"}}".encodeToByteArray())
        assertEquals("a\uFFFD\uFFFD\uFFFDb", outer.item.name)
    }

    @Test
    fun syntaxErrorsHaveTheTextOfGo() {
        val expected = mapOf(
            "" to "EOF",
            "  " to "EOF",
            "{" to "unexpected EOF",
            "x" to "invalid character 'x' looking for beginning of value",
            "{x" to "invalid character 'x' looking for beginning of object key string",
            """{"a" 1""" to "invalid character '1' after object key",
            """{"a":1 "b"""" to "invalid character '\"' after object key:value pair",
            "[1 2]" to "invalid character '2' after array element",
            "nul " to "invalid character ' ' in literal null (expecting 'l')",
            "-x" to "invalid character 'x' in numeric literal",
            "\"a\nb\"" to "invalid character '\\n' in string",
            """"\q"""" to "invalid escape sequence `\\q` in string",
            "[".repeat(10_001) to "exceeded max depth",
        )
        for ((text, message) in expected) assertEquals(message, errorOf(text), "for ${text.take(20)}")
        assertEquals("malformed chunked encoding", errorOf("{\"item\":", "malformed chunked encoding"))
    }

    @Test
    fun typeErrorsNameTheField() {
        assertEquals("json: cannot unmarshal array into Go value of type main.outer", errorOf("[]"))
        assertEquals("json: cannot unmarshal number into Go struct field outer.item of type main.Inner", errorOf("""{"item":5}"""))
        assertEquals("json: cannot unmarshal bool into Go struct field outer.item.name of type string", errorOf("""{"item":{"name":true}}"""))
        assertEquals("json: cannot unmarshal string into Go struct field outer.item.tags of type []string", errorOf("""{"item":{"tags":"a"}}"""))
        assertEquals("json: cannot unmarshal number into outer.item.tags.1 of type string", errorOf("""{"item":{"tags":["a",1]}}"""))
    }

    @Test
    fun writesTheEscapesOfGo() {
        val text = encodeGoJson(String.serializer(), "<a href=\"x\">&\u2028\u0001\n\u007F</a>").decodeToString()
        assertEquals("\"\\u003ca href=\\\"x\\\"\\u003e\\u0026\\u2028\\u0001\\n\u007F\\u003c/a\\u003e\"\n", text)
    }
}
