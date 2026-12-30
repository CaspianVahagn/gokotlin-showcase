package conduit.golang

/** The command line is not usable, or only the help was asked for: [output] is printed and the program ends with [code]. */
class FlagExit(val code: Int, val output: String) : Exception(output)

/** The flags of Go's `flag` package that this program needs: `-name value`, `-name=value`, one or two dashes, `-h`. */
class Flags(private val program: String) {
    private class Flag(val name: String, val kind: String, val usage: String, val default: String?, val set: (String) -> String?)

    private val flags = mutableListOf<Flag>()

    fun string(name: String, default: String, usage: String, set: (String) -> Unit) {
        flags += Flag(name, "string", usage, if (default.isEmpty()) null else quote(default)) { set(it); null }
    }

    fun uint(name: String, default: ULong, usage: String, set: (ULong) -> Unit) {
        flags += Flag(name, "uint", usage, if (default == 0uL) null else default.toString()) { text ->
            when (val value = parseUint(text)) {
                is ULong -> { set(value); null }
                else -> value.toString()
            }
        }
    }

    /** Stops at the first argument that is not a flag, as Go does. */
    fun parse(args: List<String>) {
        var rest = args
        while (rest.isNotEmpty()) {
            val arg = rest.first()
            if (arg.length < 2 || arg[0] != '-') return
            if (arg == "--") return
            val body = arg.substring(if (arg[1] == '-') 2 else 1)
            if (body.isEmpty() || body[0] == '-' || body[0] == '=') fail("bad flag syntax: $arg")
            rest = rest.drop(1)

            val equals = body.indexOf('=', 1)
            val name = if (equals < 0) body else body.substring(0, equals)
            val flag = flags.find { it.name == name } ?: when (name) {
                "h", "help" -> throw FlagExit(0, usage())
                else -> fail("flag provided but not defined: -$name")
            }
            val value = when {
                equals >= 0 -> body.substring(equals + 1)
                rest.isNotEmpty() -> rest.first().also { rest = rest.drop(1) }
                else -> fail("flag needs an argument: -$name")
            }
            flag.set(value)?.let { fail("invalid value ${quote(value)} for flag -$name: $it") }
        }
    }

    private fun fail(message: String): Nothing = throw FlagExit(2, "$message\n${usage()}")

    private fun usage() = buildString {
        append("Usage of ").append(program).append(":\n")
        for (flag in flags.sortedBy { it.name }) {
            append("  -").append(flag.name).append(' ').append(flag.kind).append("\n    \t").append(flag.usage)
            if (flag.default != null) append(" (default ").append(flag.default).append(')')
            append('\n')
        }
    }
}

/** `strconv.ParseUint(text, 0, 64)`: decimal, `0x`, `0o`, `0b`, a leading `0` for octal, `_` between digits. The number or the text of the error. */
internal fun parseUint(text: String): Any {
    val lower = text.lowercase()
    val (radix, digits) = when {
        lower.startsWith("0x") -> 16 to lower.substring(2)
        lower.startsWith("0o") -> 8 to lower.substring(2)
        lower.startsWith("0b") -> 2 to lower.substring(2)
        lower.length > 1 && lower[0] == '0' -> 8 to lower.substring(1)
        else -> 10 to lower
    }
    val plain = digits.replace("_", "")
    val underscores = plain.length == digits.length || !digits.endsWith('_') && "__" !in digits && !(radix == 10 && digits.startsWith('_'))
    if (!underscores || plain.isEmpty() || plain.any { it > 'z' || it.digitToIntOrNull(radix) == null }) return "parse error"
    return plain.toULongOrNull(radix) ?: "value out of range"
}
