package eva.hud

import gokotlin.GoName

/*
 * The markup DSL. A view is a function of the plain model that emits an element tree:
 *
 *     fun Ui.cpuPanel(m: Model) =
 *         panel("REACTOR CORE // CPU", grow(2)) {
 *             row(gap(8), grow) {
 *                 hexCluster(m.cores, grow)
 *                 col(w(220), gap(4)) {
 *                     text("SYNC RATE", textXs, fg(Muted))
 *                     text(pct(m.total), text2xl, fg(Ok), bold)
 *                 }
 *             }
 *         }
 *
 * Elements are lower-case tags; style tokens (Style.kt) go first in the argument list, events are
 * named arguments (onClick, onWheel, tooltip), children are the trailing block. Plain Kotlin `if`,
 * `when` and `for` inside a block decide which children exist. The host rebuilds the tree from the
 * model on every frame it draws, so there is no state system: change the model, ask for a redraw.
 */

@DslMarker
annotation class HudDsl

/** Input handlers of one element. */
class Events(
    val onClick: (() -> Unit)?,
    val onWheel: ((Float) -> Unit)?,
    val tooltip: (() -> List<String>)?,
    val onDrag: ((Float, Float) -> Unit)?,
    val modal: Boolean,
) {
    val isEmpty: Boolean get() = onClick == null && onWheel == null && tooltip == null && onDrag == null && !modal
}

@GoName("EventsOf")
fun events(
    onClick: (() -> Unit)?,
    onWheel: ((Float) -> Unit)?,
    tooltip: (() -> List<String>)?,
): Events? = if (onClick == null && onWheel == null && tooltip == null) null else Events(onClick, onWheel, tooltip, null, false)

/** An element of the tree. Layout writes [area]; drawing reads it. */
sealed class Node(val spec: Spec, val events: Events?) {
    /** Outer box, padding included. */
    var area: Area = Area.ZERO

    /** The box inside the padding. */
    val content: Area get() = area.inset(spec.padLeft, spec.padTop, spec.padRight, spec.padBottom)
}

/** `row` and `col`. */
class FlexNode(spec: Spec, events: Events?, val horizontal: Boolean, val children: List<Node>) : Node(spec, events)

/** `box`: children on top of each other, later on top. */
class StackNode(spec: Spec, events: Events?, val children: List<Node>) : Node(spec, events)

/** `grid`: cells left to right, top to bottom; columns from `gridCols(...)`. */
class GridNode(spec: Spec, events: Events?, val children: List<Node>) : Node(spec, events) {
    var columns: Int = 1
}

/** `flow`: a row when the element is at least [breakpoint] px wide, a column otherwise. */
class FlowNode(spec: Spec, events: Events?, val breakpoint: Float, val children: List<Node>) : Node(spec, events) {
    var horizontal: Boolean = true
}

/** `list`: rows of fixed height, built at layout time for the visible window only. */
class ListNode(
    spec: Spec,
    events: Events?,
    val count: Int,
    val rowHeight: Float,
    val first: Int,
    val onVisible: ((Int) -> Unit)?,
    val build: Ui.(Int) -> Unit,
) : Node(spec, events) {
    var rows: List<Node> = emptyList()
    var visible: Int = 0
}

class TextNode(spec: Spec, events: Events?, val text: String) : Node(spec, events)

/** A custom-drawn leaf (all HUD widgets). */
class CanvasNode(spec: Spec, events: Events?, val draw: Draw.() -> Unit) : Node(spec, events)

/** `split`: two panes and a draggable divider. */
class SplitNode(
    spec: Spec,
    val horizontal: Boolean,
    val ratio: Float,
    val onRatio: (Float) -> Unit,
    val minFirst: Float,
    val minSecond: Float,
    val first: Node,
    val second: Node,
) : Node(spec, null) {
    var divider: Area = Area.ZERO
}

/**
 * The builder that every element block runs in. [viewport] is the window box of this frame, so a
 * view can choose its structure by size with plain Kotlin (`if (wide(1150)) ... else ...`).
 */
@HudDsl
class Ui(val viewport: Area = Area.ZERO) {
    val nodes = mutableListOf<Node>()

    fun add(node: Node) {
        nodes.add(node)
    }
}

/** Builds the element tree of [block]. */
@GoName("BuildUi")
fun ui(block: Ui.() -> Unit): List<Node> {
    val u = Ui()
    u.block()
    return u.nodes
}

/** The nodes of a nested [block], built with the same viewport. */
fun Ui.nested(block: Ui.() -> Unit): List<Node> {
    val u = Ui(viewport)
    u.block()
    return u.nodes
}

/** Whether the window is at least [breakpoint] px wide (true while the size is not known yet). */
fun Ui.wide(breakpoint: Int): Boolean = viewport.w <= 0f || viewport.w >= breakpoint

/** Whether the window is at least [breakpoint] px tall (true while the size is not known yet). */
fun Ui.tall(breakpoint: Int): Boolean = viewport.h <= 0f || viewport.h >= breakpoint

/** One node for the children of [block]: the node itself, or a column around several. */
fun single(nodes: List<Node>): Node = if (nodes.size == 1) nodes[0] else FlexNode(Spec(), null, false, nodes)

fun Ui.row(
    vararg style: Style,
    onClick: (() -> Unit)? = null,
    onWheel: ((Float) -> Unit)? = null,
    tooltip: (() -> List<String>)? = null,
    block: Ui.() -> Unit = {},
) {
    add(FlexNode(Spec.of(*style), events(onClick, onWheel, tooltip), true, nested(block)))
}

fun Ui.col(
    vararg style: Style,
    onClick: (() -> Unit)? = null,
    onWheel: ((Float) -> Unit)? = null,
    tooltip: (() -> List<String>)? = null,
    block: Ui.() -> Unit = {},
) {
    add(FlexNode(Spec.of(*style), events(onClick, onWheel, tooltip), false, nested(block)))
}

fun Ui.box(
    vararg style: Style,
    onClick: (() -> Unit)? = null,
    onWheel: ((Float) -> Unit)? = null,
    tooltip: (() -> List<String>)? = null,
    block: Ui.() -> Unit = {},
) {
    add(StackNode(Spec.of(*style), events(onClick, onWheel, tooltip), nested(block)))
}

fun Ui.grid(
    vararg style: Style,
    onClick: (() -> Unit)? = null,
    onWheel: ((Float) -> Unit)? = null,
    tooltip: (() -> List<String>)? = null,
    block: Ui.() -> Unit = {},
) {
    add(GridNode(Spec.of(*style), events(onClick, onWheel, tooltip), nested(block)))
}

/** A row at [breakpoint] px of width and more, a column below. */
fun Ui.flow(
    breakpoint: Int,
    vararg style: Style,
    block: Ui.() -> Unit = {},
) {
    add(FlowNode(Spec.of(*style), null, breakpoint.toFloat(), nested(block)))
}

fun Ui.text(
    text: String,
    vararg style: Style,
    onClick: (() -> Unit)? = null,
    tooltip: (() -> List<String>)? = null,
) {
    add(TextNode(Spec.of(*style), events(onClick, null, tooltip), text))
}

/** An empty element: `spacer(grow)` pushes its siblings apart, `spacer(h(8))` is a fixed gap. */
fun Ui.spacer(vararg style: Style) {
    add(StackNode(Spec.of(*style), null, emptyList()))
}

fun Ui.canvas(
    vararg style: Style,
    onClick: (() -> Unit)? = null,
    onWheel: ((Float) -> Unit)? = null,
    tooltip: (() -> List<String>)? = null,
    draw: Draw.() -> Unit,
) {
    add(CanvasNode(Spec.of(*style), events(onClick, onWheel, tooltip), draw))
}

/**
 * A virtual list of [items]: only the rows that fit are built, starting at [first].
 * [onVisible] learns how many rows fit (for paging); the wheel goes to [onWheel].
 */
fun <T> Ui.list(
    items: List<T>,
    rowHeight: Int,
    first: Int,
    vararg style: Style,
    onWheel: ((Float) -> Unit)? = null,
    onVisible: ((Int) -> Unit)? = null,
    row: Ui.(T, Int) -> Unit,
) {
    val build: Ui.(Int) -> Unit = { i -> row(items[i], i) }
    add(ListNode(Spec.of(*style), events(null, onWheel, null), items.size, rowHeight.toFloat(), first, onVisible, build))
}

/**
 * Two panes and a draggable divider; [ratio] is the first pane's share, [onRatio] gets the new one
 * while dragging. A pane that emits nothing gives the other all the space.
 */
fun Ui.split(
    ratio: Float,
    onRatio: (Float) -> Unit,
    vararg style: Style,
    horizontal: Boolean = true,
    minFirst: Int = 160,
    minSecond: Int = 160,
    first: Ui.() -> Unit,
    second: Ui.() -> Unit,
) {
    val a = nested(first)
    val b = nested(second)
    if (a.isEmpty() && b.isEmpty()) return
    if (a.isEmpty() || b.isEmpty()) {
        add(StackNode(Spec.of(*style), null, listOf(single(if (a.isEmpty()) b else a))))
        return
    }
    add(SplitNode(Spec.of(*style), horizontal, ratio, onRatio, minFirst.toFloat(), minSecond.toFloat(), single(a), single(b)))
}

/**
 * A modal layer over everything drawn before it (place it last in a `box`): a dimmed scrim that
 * swallows input (a click on it calls [onDismiss]) and a centred body of the given size tokens.
 */
fun Ui.overlay(
    vararg style: Style,
    onDismiss: () -> Unit,
    block: Ui.() -> Unit,
) {
    // The body is modal too, with a no-op click: a click on its empty parts must not reach the scrim.
    val body = FlexNode(Spec.of(*style), Events({}, { _ -> }, null, null, true), false, nested(block))
    val scrimSpec = Spec()
    scrimSpec.bg = eva.theme.Role.Background
    scrimSpec.bgAlpha = 0.72
    scrimSpec.items = ALIGN_CENTER
    add(StackNode(scrimSpec, Events(onDismiss, { _ -> }, null, null, true), listOf(body)))
}
