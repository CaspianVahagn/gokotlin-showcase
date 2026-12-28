package eva.hud

import eva.theme.Role
import gokotlin.GoName

/*
 * Style tokens: short, Tailwind-like, written in an element's argument list:
 *
 *     col(gap(4), p(16), bg(Surface), chamfer(12)) { ... }
 *
 * Every token is a typed Kotlin value, so an unknown or misspelt token is a compile error.
 * Sizes are logical pixels (gap(4) is 4 px, not Tailwind's 4 × 4 px). Colours are palette roles.
 */

/** One style token. */
sealed interface Style

class PadToken(val left: Float, val top: Float, val right: Float, val bottom: Float) : Style
class GapToken(val px: Float) : Style
class GrowToken(val weight: Float) : Style
class BasisToken(val px: Float) : Style
class WidthToken(val px: Float) : Style
class HeightToken(val px: Float) : Style
class MinWidthToken(val px: Float) : Style
class MinHeightToken(val px: Float) : Style
class JustifyToken(val kind: Int) : Style
class ItemsToken(val kind: Int) : Style
class BgToken(val role: Role, val alpha: Double) : Style
class FgToken(val role: Role, val alpha: Double) : Style
class BorderToken(val role: Role, val px: Float) : Style
class ChamferFrameToken(val cut: Float) : Style
class BracketFrameToken(val arm: Float) : Style
class FontSizeToken(val px: Float) : Style
class WeightToken(val bold: Boolean) : Style
class TextAlignmentToken(val align: TextAlign) : Style
class GridColsToken(val cols: Cols) : Style
class ColSpanToken(val span: Int) : Style
class HoverToken(val styles: List<Style>) : Style
class TagToken(val name: String) : Style

/** Several tokens as one (what [cond] returns). */
class GroupToken(val styles: List<Style>) : Style

/** Columns of a grid: fixed, or chosen by the width of the grid (the smart reflow). */
class Cols(val narrow: Int, val wide: Int, val breakpoint: Float, val minCell: Float) {
    /** The column count for a grid [width] pixels wide. */
    fun resolve(width: Float): Int {
        if (minCell > 0f) {
            val n = (width / minCell).toInt()
            return if (n < 1) 1 else n
        }
        return if (width >= breakpoint) wide else narrow
    }
}

/** Several tokens as one value, e.g. a group kept in a `val` and used by several elements. */
fun styles(vararg tokens: Style): Style = GroupToken(tokens.toList())

// ---- spacing -----------------------------------------------------------------------------------

fun p(px: Int): Style = PadToken(px.toFloat(), px.toFloat(), px.toFloat(), px.toFloat())
fun px(px: Int): Style = PadToken(px.toFloat(), 0f, px.toFloat(), 0f)
fun py(px: Int): Style = PadToken(0f, px.toFloat(), 0f, px.toFloat())
fun pl(px: Int): Style = PadToken(px.toFloat(), 0f, 0f, 0f)
fun pr(px: Int): Style = PadToken(0f, 0f, px.toFloat(), 0f)
fun pt(px: Int): Style = PadToken(0f, px.toFloat(), 0f, 0f)
fun pb(px: Int): Style = PadToken(0f, 0f, 0f, px.toFloat())
fun gap(px: Int): Style = GapToken(px.toFloat())

// ---- sizing ------------------------------------------------------------------------------------

/** Takes a share of the free space (weight 1). */
val grow: Style = GrowToken(1f)

/** Takes [weight] shares of the free space. */
@GoName("GrowBy")
fun grow(weight: Int): Style = GrowToken(weight.toFloat())

/** Fixed main-axis size in a row / col. */
fun basis(px: Int): Style = BasisToken(px.toFloat())
fun w(px: Int): Style = WidthToken(px.toFloat())
fun h(px: Int): Style = HeightToken(px.toFloat())
fun minW(px: Int): Style = MinWidthToken(px.toFloat())
fun minH(px: Int): Style = MinHeightToken(px.toFloat())

// ---- flex alignment ----------------------------------------------------------------------------

const val ALIGN_START = 0
const val ALIGN_CENTER = 1
const val ALIGN_END = 2
const val ALIGN_BETWEEN = 3
const val ALIGN_EVENLY = 4
const val ALIGN_STRETCH = 5

val justifyStart: Style = JustifyToken(ALIGN_START)
val justifyCenter: Style = JustifyToken(ALIGN_CENTER)
val justifyEnd: Style = JustifyToken(ALIGN_END)
val justifyBetween: Style = JustifyToken(ALIGN_BETWEEN)
val justifyEvenly: Style = JustifyToken(ALIGN_EVENLY)
val itemsStart: Style = ItemsToken(ALIGN_START)
val itemsCenter: Style = ItemsToken(ALIGN_CENTER)
val itemsEnd: Style = ItemsToken(ALIGN_END)
val itemsStretch: Style = ItemsToken(ALIGN_STRETCH)

// ---- grid --------------------------------------------------------------------------------------

fun gridCols(n: Int): Style = GridColsToken(Cols(n, n, 0f, 0f))

/** [narrow] columns below [breakpoint] px of grid width, [wide] above. */
fun byWidth(narrow: Int, wide: Int, breakpoint: Int = 900): Cols = Cols(narrow, wide, breakpoint.toFloat(), 0f)

/** As many columns as cells of at least [minCell] px fit. */
fun autoFit(minCell: Int): Cols = Cols(1, 1, 0f, minCell.toFloat())

@GoName("GridColsOf")
fun gridCols(cols: Cols): Style = GridColsToken(cols)

fun colSpan(n: Int): Style = ColSpanToken(n)

// ---- colour and decoration ---------------------------------------------------------------------

fun bg(role: Role, alpha: Double = 1.0): Style = BgToken(role, alpha)
fun fg(role: Role, alpha: Double = 1.0): Style = FgToken(role, alpha)
fun border(role: Role = Role.Frame, px: Int = 1): Style = BorderToken(role, px.toFloat())

/** A HUD frame with the corners cut at 45° by [cut] px (in the frame colour, or the [border] role). */
fun chamfer(cut: Int): Style = ChamferFrameToken(cut.toFloat())

/** Only corner brackets of length [arm] px. */
fun brackets(arm: Int): Style = BracketFrameToken(arm.toFloat())

// ---- text --------------------------------------------------------------------------------------

val textXs: Style = FontSizeToken(9f)
val textSm: Style = FontSizeToken(10.5f)
val textBase: Style = FontSizeToken(12f)
val textLg: Style = FontSizeToken(14f)
val textXl: Style = FontSizeToken(18f)
val text2xl: Style = FontSizeToken(24f)
val text4xl: Style = FontSizeToken(40f)
fun fontSize(px: Int): Style = FontSizeToken(px.toFloat())
val bold: Style = WeightToken(true)
val textLeft: Style = TextAlignmentToken(TextAlign.LEFT)
val textCenter: Style = TextAlignmentToken(TextAlign.CENTER)
val textRight: Style = TextAlignmentToken(TextAlign.RIGHT)

// ---- state-dependent styling -------------------------------------------------------------------

/** [styles] only when [on] holds: `row(px(8), cond(selected, bg(Accent), fg(Background)))`. */
fun cond(on: Boolean, vararg styles: Style): Style = if (on) GroupToken(styles.toList()) else GroupToken(emptyList())

/** [styles] while the pointer is over the element (colours and borders). */
fun hover(vararg styles: Style): Style = HoverToken(styles.toList())

/** A name for tests and debugging. */
fun tag(name: String): Style = TagToken(name)

/** The resolved tokens of one element. Later tokens win; paddings add up. */
class Spec {
    var padLeft = 0f
    var padTop = 0f
    var padRight = 0f
    var padBottom = 0f
    var gap = 0f
    var grow: Float? = null
    var basis: Float? = null
    var width: Float? = null
    var height: Float? = null
    var minWidth = 0f
    var minHeight = 0f
    var justify = ALIGN_START
    var items = ALIGN_STRETCH
    var bg: Role? = null
    var bgAlpha = 1.0
    var fg: Role? = null
    var fgAlpha = 1.0
    var border: Role? = null
    var borderPx = 1f
    var chamfer = 0f
    var brackets = 0f
    var fontSize = 12f
    var bold = false
    var align = TextAlign.LEFT
    var cols: Cols? = null
    var colSpan = 1
    var hover: List<Style> = emptyList()
    var tag = ""

    fun apply(s: Style) {
        when (s) {
            is PadToken -> {
                padLeft += s.left
                padTop += s.top
                padRight += s.right
                padBottom += s.bottom
            }
            is GapToken -> gap = s.px
            is GrowToken -> grow = s.weight
            is BasisToken -> basis = s.px
            is WidthToken -> width = s.px
            is HeightToken -> height = s.px
            is MinWidthToken -> minWidth = s.px
            is MinHeightToken -> minHeight = s.px
            is JustifyToken -> justify = s.kind
            is ItemsToken -> items = s.kind
            is BgToken -> {
                bg = s.role
                bgAlpha = s.alpha
            }
            is FgToken -> {
                fg = s.role
                fgAlpha = s.alpha
            }
            is BorderToken -> {
                border = s.role
                borderPx = s.px
            }
            is ChamferFrameToken -> chamfer = s.cut
            is BracketFrameToken -> brackets = s.arm
            is FontSizeToken -> fontSize = s.px
            is WeightToken -> bold = s.bold
            is TextAlignmentToken -> align = s.align
            is GridColsToken -> cols = s.cols
            is ColSpanToken -> colSpan = if (s.span < 1) 1 else s.span
            is HoverToken -> hover = s.styles
            is TagToken -> tag = s.name
            is GroupToken -> for (g in s.styles) apply(g)
        }
    }

    /** A copy with [extra] applied on top (the hover state). */
    fun with(extra: List<Style>): Spec {
        val c = Spec()
        c.padLeft = padLeft
        c.padTop = padTop
        c.padRight = padRight
        c.padBottom = padBottom
        c.gap = gap
        c.grow = grow
        c.basis = basis
        c.width = width
        c.height = height
        c.minWidth = minWidth
        c.minHeight = minHeight
        c.justify = justify
        c.items = items
        c.bg = bg
        c.bgAlpha = bgAlpha
        c.fg = fg
        c.fgAlpha = fgAlpha
        c.border = border
        c.borderPx = borderPx
        c.chamfer = chamfer
        c.brackets = brackets
        c.fontSize = fontSize
        c.bold = bold
        c.align = align
        c.cols = cols
        c.colSpan = colSpan
        c.tag = tag
        for (s in extra) c.apply(s)
        return c
    }

    companion object {
        /** The spec of an element's style tokens, applied in order (a later token wins). */
        fun of(vararg style: Style): Spec {
            val s = Spec()
            for (t in style) s.apply(t)
            return s
        }
    }
}
