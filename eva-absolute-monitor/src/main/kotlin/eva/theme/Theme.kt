package eva.theme

/** An sRGB colour with alpha, 0..255 per channel. Pure Kotlin, so palettes and widgets are testable without Go types. */
data class Rgb(val r: Int, val g: Int, val b: Int, val a: Int = 255) {
    /** The same colour with alpha [alpha] (0.0..1.0). */
    fun alpha(alpha: Double): Rgb = Rgb(r, g, b, clamp255((alpha * 255.0 + 0.5).toInt()))

    /** Linear mix with [other]: t = 0 is this colour, t = 1 is [other]. */
    fun mix(other: Rgb, t: Double): Rgb {
        val k = if (t < 0.0) 0.0 else if (t > 1.0) 1.0 else t
        return Rgb(
            lerp(r, other.r, k),
            lerp(g, other.g, k),
            lerp(b, other.b, k),
            lerp(a, other.a, k),
        )
    }

    /** `#RRGGBB`, or `#RRGGBBAA` when not opaque. */
    fun hex(): String {
        val base = "#" + hex2(r) + hex2(g) + hex2(b)
        return if (a == 255) base else base + hex2(a)
    }
}

private fun lerp(a: Int, b: Int, t: Double): Int = clamp255((a + (b - a) * t + 0.5).toInt())

private fun clamp255(v: Int): Int = if (v < 0) 0 else if (v > 255) 255 else v

private const val HEX_DIGITS = "0123456789ABCDEF"

private fun hex2(v: Int): String {
    val c = clamp255(v)
    return HEX_DIGITS.substring(c / 16, c / 16 + 1) + HEX_DIGITS.substring(c % 16, c % 16 + 1)
}

private fun hexValue(c: Char): Int = when (c) {
    in '0'..'9' -> c - '0'
    in 'a'..'f' -> c - 'a' + 10
    in 'A'..'F' -> c - 'A' + 10
    else -> -1
}

/**
 * Parses `#RGB`, `#RRGGBB` or `#RRGGBBAA` (the `#` is optional). Returns null for anything else,
 * so a hand-edited settings file can never crash the app.
 */
fun parseHex(text: String): Rgb? {
    val s = if (text.startsWith("#")) text.substring(1) else text
    val digits = mutableListOf<Int>()
    for (c in s) {
        val v = hexValue(c)
        if (v < 0) return null
        digits.add(v)
    }
    return when (digits.size) {
        3 -> Rgb(digits[0] * 17, digits[1] * 17, digits[2] * 17)
        6 -> Rgb(digits[0] * 16 + digits[1], digits[2] * 16 + digits[3], digits[4] * 16 + digits[5])
        8 -> Rgb(
            digits[0] * 16 + digits[1],
            digits[2] * 16 + digits[3],
            digits[4] * 16 + digits[5],
            digits[6] * 16 + digits[7],
        )
        else -> null
    }
}

private fun hexOf(text: String): Rgb = parseHex(text) ?: Rgb(255, 0, 255)

/**
 * A colour scheme by role. Widgets never name a colour, only a role, so every scheme
 * restyles the whole HUD.
 */
data class Palette(
    val name: String,
    val label: String,
    /** Window background. */
    val background: Rgb,
    /** Background grid lines (hex grid, square grid). */
    val grid: Rgb,
    /** Panel frames and wireframe connectors. */
    val frame: Rgb,
    /** Titles and highlighted readouts. */
    val accent: Rgb,
    /** Free / nominal values. */
    val ok: Rgb,
    /** Busy values. */
    val warn: Rgb,
    /** Used / critical values and alerts. */
    val danger: Rgb,
    /** Body text. */
    val text: Rgb,
    /** Labels and secondary text. */
    val muted: Rgb,
    /** Dark fill behind plots and overlays. */
    val surface: Rgb,
    /** A second data series (network up, disk write). */
    val info: Rgb,
)

object Themes {
    val nominal = Palette(
        name = "default",
        label = "DEFAULT // ORANGE WIRE",
        background = hexOf("#0B0A0A"),
        grid = hexOf("#3A1A08"),
        frame = hexOf("#E8641B"),
        accent = hexOf("#FF8C1A"),
        ok = hexOf("#5BF5B0"),
        warn = hexOf("#F2D21B"),
        danger = hexOf("#D81E2C"),
        text = hexOf("#F5E9D9"),
        muted = hexOf("#8A6A4A"),
        surface = hexOf("#140D0A"),
        info = hexOf("#5BC8F5"),
    )

    val rosePine = Palette(
        name = "rosepine",
        label = "ROSE PINE",
        background = hexOf("#191724"),
        grid = hexOf("#26233a"),
        frame = hexOf("#c4a7e7"),
        accent = hexOf("#ebbcba"),
        ok = hexOf("#9ccfd8"),
        warn = hexOf("#f6c177"),
        danger = hexOf("#eb6f92"),
        text = hexOf("#e0def4"),
        muted = hexOf("#6e6a86"),
        surface = hexOf("#1f1d2e"),
        info = hexOf("#31748f"),
    )

    val kanagawa = Palette(
        name = "kanagawa",
        label = "KANAGAWA WAVE",
        background = hexOf("#1F1F28"),
        grid = hexOf("#363646"),
        frame = hexOf("#FFA066"),
        accent = hexOf("#E6C384"),
        ok = hexOf("#98BB6C"),
        warn = hexOf("#E6C384"),
        danger = hexOf("#C34043"),
        text = hexOf("#DCD7BA"),
        muted = hexOf("#727169"),
        surface = hexOf("#2A2A37"),
        info = hexOf("#7E9CD8"),
    )

    val all: List<Palette> = listOf(nominal, rosePine, kanagawa)

    val names: List<String> = all.map { it.name }

    /** The palette named [name] (case-insensitive, `-`/`_`/space ignored), or null. */
    fun byName(name: String): Palette? {
        val key = normalizeName(name)
        return all.firstOrNull { it.name == key }
    }

    /** The palette named [name], or the default one. */
    fun byNameOrDefault(name: String): Palette = byName(name) ?: nominal

    /** The palette after [current] in [all], wrapping around. */
    fun next(current: String): Palette {
        val i = all.indexOfFirst { it.name == normalizeName(current) }
        return all[(i + 1) % all.size]
    }
}

fun normalizeName(name: String): String {
    val sb = StringBuilder()
    for (c in name.lowercase()) {
        if (c != '-' && c != '_' && c != ' ') sb.append(c)
    }
    return sb.toString()
}

/** A palette role. Views name roles, never colours, so a theme switch restyles everything. */
enum class Role { Background, Grid, Frame, Accent, Ok, Warn, Danger, Text, Muted, Surface, Info }

fun Palette.color(role: Role): Rgb = when (role) {
    Role.Background -> background
    Role.Grid -> grid
    Role.Frame -> frame
    Role.Accent -> accent
    Role.Ok -> ok
    Role.Warn -> warn
    Role.Danger -> danger
    Role.Text -> text
    Role.Muted -> muted
    Role.Surface -> surface
    Role.Info -> info
}

/** ok below [warnAt], warn below [dangerAt], danger above: the colour of a load value 0..1. */
fun Palette.level(v: Double, warnAt: Double = 0.6, dangerAt: Double = 0.85): Rgb =
    if (v >= dangerAt) danger else if (v >= warnAt) warn else ok

/** The role for a load value 0..1: Ok, Warn from [warnAt], Danger from [dangerAt]. */
fun levelRole(v: Double, warnAt: Double = 0.6, dangerAt: Double = 0.85): Role =
    if (v >= dangerAt) Role.Danger else if (v >= warnAt) Role.Warn else Role.Ok
