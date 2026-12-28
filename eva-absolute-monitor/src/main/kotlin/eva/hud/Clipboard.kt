package eva.hud

import go.github.com.gogpu.ui.widget.clipboardWrite
import go.time.now as timeNow

/**
 * Copying text to the system clipboard (gogpu/ui's platform clipboard; a no-op without a window,
 * as in screenshot mode and tests). The last copy is remembered for the host's "COPIED" toast and
 * for tests.
 */
object Clipboard {
    /** The text of the last copy. */
    var last: String = ""
        private set

    private var atMs = 0L

    fun copy(text: String) {
        if (text.isEmpty()) return
        clipboardWrite(text)
        last = text
        atMs = timeNow().unixMilli()
    }

    /** Milliseconds since the last copy (a large number when there was none). */
    fun sinceMs(): Long = if (atMs == 0L) Long.MAX_VALUE else timeNow().unixMilli() - atMs
}

/** How long the host shows the "COPIED" toast, ms. */
const val TOAST_MS = 1600L

/**
 * What Ctrl+C copies at ([x], [y]): the lines of the tooltip there if one is shown, otherwise the
 * topmost text drawn there; null when there is neither.
 */
fun copyTextAt(zones: List<Zone>, texts: List<TextZone>, x: Float, y: Float): String? {
    val z = findZone(zones, x, y) { it.tooltip != null }
    if (z != null) {
        val lines = z.tooltip!!()
        if (lines.isNotEmpty()) return lines.joinToString("\n")
    }
    // A modal layer (an overlay's scrim) hides the texts drawn before it.
    var floor = 0
    for (k in zones.indices) if (zones[k].modal && zones[k].area.contains(x, y)) floor = k + 1
    var i = texts.size - 1
    while (i >= 0) {
        val t = texts[i]
        if (t.order >= floor && t.area.contains(x, y) && t.text.isNotEmpty()) return t.text
        i--
    }
    return null
}
