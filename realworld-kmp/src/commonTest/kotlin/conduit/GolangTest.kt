package conduit

import conduit.golang.FlagExit
import conduit.golang.Flags
import conduit.golang.parseUint
import conduit.golang.toGoString
import conduit.sqlite.driverMessage
import conduit.sqlite.splitStatements
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.nanoseconds

class GolangTest {
    @Test
    fun durations() {
        val expected = mapOf(0L to "0s", 999L to "999ns", 1_500L to "1.5µs", 2_000_000L to "2ms", 1_234_567L to "1.234567ms", 3_000_000_000L to "3s",
            61_500_000_000L to "1m1.5s", 3_600_000_000_000L to "1h0m0s")
        for ((nanos, text) in expected) assertEquals(text, nanos.nanoseconds.toGoString())
    }

    @Test
    fun flags() {
        var port = 1uL
        var name = ""
        fun parse(vararg args: String) = Flags("p").run {
            uint("port", 8080uL, "a port") { port = it }
            string("name", "x", "a name") { name = it }
            parse(args.toList())
        }
        parse("-port=0x10", "--name", "-n", "rest", "-bad")
        assertEquals(16uL, port)
        assertEquals("-n", name)
        val usage = "Usage of p:\n  -name string\n    \ta name (default \"x\")\n  -port uint\n    \ta port (default 8080)\n"
        val help = assertFailsWith<FlagExit> { parse("-h") }
        assertEquals(usage, help.output)
        assertEquals(0, help.code)
        assertEquals("invalid value \"a\" for flag -port: parse error\n$usage", assertFailsWith<FlagExit> { parse("-port", "a") }.output)
        assertEquals("flag needs an argument: -name\n$usage", assertFailsWith<FlagExit> { parse("-name") }.output)
        assertEquals(2, assertFailsWith<FlagExit> { parse("-other") }.code)
    }

    @Test
    fun unsignedNumbers() {
        assertEquals(1_000uL, parseUint("1_000"))
        assertEquals(8uL, parseUint("010"))
        assertEquals("parse error", parseUint("-1"))
        assertEquals("parse error", parseUint("_1"))
        assertEquals("value out of range", parseUint("18446744073709551616"))
    }

    @Test
    fun articleHelpers() {
        assertEquals("my-title", generateSlug(" My  Title! -"))
        assertEquals("istanbul-kelvin-k", generateSlug("İSTANBUL ǅ KELVIN K"))
        assertEquals(5L, parseInt64("\t+5x"))
        assertEquals(-5L, parseInt64("\u0085-5"))
        for (text in listOf("", "\n5", "x", "+-5", "9223372036854775808")) assertNull(parseInt64(text))
    }

    @Test
    fun databaseTexts() {
        assertEquals("constraint failed: UNIQUE constraint failed: tags.name (2067)", driverMessage("Error code: 2067, message: UNIQUE constraint failed: tags.name"))
        assertEquals("database is locked (5) (SQLITE_BUSY)", driverMessage("Error code: 5, message: database is locked"))
        assertEquals(listOf("CREATE TABLE a (\n b);\n", "CREATE TRIGGER t\nBEGIN\n UPDATE a;\nEND;\n"),
            splitStatements("-- a\nCREATE TABLE a (\n b);\n\nCREATE TRIGGER t\nBEGIN\n UPDATE a;\nEND;\n"))
    }
}
