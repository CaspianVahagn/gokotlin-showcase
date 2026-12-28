package eva.hud

import gokotlin.GoEmbed
import gokotlin.embedded

/*
 * Vector art drawn as filled paths, never through the text renderer. The HUD has one font (Overpass Mono,
 * no CJK), so 警告 is an icon: the outlines of the two glyphs of Source Han Mono Bold 1.002 (Adobe, SIL OFL
 * 1.1, src/main/resources/icons/LICENSE-SourceHanMono.md), written once by scripts/extract-keikoku.sh.
 */

@GoEmbed("icons/keikoku.svg")
val keikokuSvg: ByteArray = embedded()

/**
 * A filled vector icon: SVG path data [d] (any commands gg's ParseSVGPath reads) in a viewBox of [w] x [h]
 * units from (0, 0), filled with the even-odd rule. [name] keys the painters' caches of rasterised icons.
 */
class Icon(val name: String, val d: String, val w: Float, val h: Float)

private var keikokuIcon: Icon? = null

/** 警告 (warning), two em boxes wide: 2000 x 1000 units. Parsed once. */
fun keikoku(): Icon {
    val known = keikokuIcon
    if (known != null) return known
    val icon = parseIcon(keikokuSvg.decodeToString(), "keikoku.svg")
    keikokuIcon = icon
    return icon
}

/**
 * The icon of an SVG file as scripts write them: one root `viewBox="0 0 w h"` and the `d` of every `<path>`
 * (comments skipped), joined into one path. Anything else in the file (fill, transform) is not read.
 */
fun parseIcon(svg: String, name: String): Icon {
    val text = withoutComments(svg)
    val vb = attribute(text, "viewBox", 0) ?: error(name + ": no viewBox")
    val nums = vb.split(' ').filter { it.isNotEmpty() }
    if (nums.size != 4 || nums[0] != "0" || nums[1] != "0") error(name + ": viewBox must be \"0 0 w h\": " + vb)
    val d = StringBuilder()
    var at = text.indexOf("<path")
    while (at >= 0) {
        val v = attribute(text, "d", at) ?: error(name + ": <path> without d")
        d.append(v)
        at = text.indexOf("<path", at + 5)
    }
    if (d.isEmpty()) error(name + ": no <path>")
    return Icon(name, d.toString(), nums[2].toFloat(), nums[3].toFloat())
}

/** The value of attribute [key] of the first tag at or after [from]. */
private fun attribute(text: String, key: String, from: Int): String? {
    val end = text.indexOf('>', from)
    if (end < 0) return null
    val tag = text.substring(from, end)
    val k = tag.indexOf(" " + key + "=\"")
    if (k < 0) return null
    val start = k + key.length + 3
    val stop = tag.indexOf('"', start)
    if (stop < 0) return null
    return tag.substring(start, stop)
}

private fun withoutComments(s: String): String {
    val sb = StringBuilder()
    var i = 0
    while (i < s.length) {
        val c = s.indexOf("<!--", i)
        if (c < 0) {
            sb.append(s.substring(i))
            break
        }
        sb.append(s.substring(i, c))
        val e = s.indexOf("-->", c + 4)
        if (e < 0) break
        i = e + 3
    }
    return sb.toString()
}

/** The box of [icon] drawn [height] px tall, centred in [a], on whole pixels so it stays crisp. */
fun iconBox(icon: Icon, a: Area, height: Float): Area {
    val h = roundF(height)
    val w = roundF(h * icon.w / icon.h)
    return Area(roundF(a.cx - w / 2f), roundF(a.cy - h / 2f), w, h)
}
