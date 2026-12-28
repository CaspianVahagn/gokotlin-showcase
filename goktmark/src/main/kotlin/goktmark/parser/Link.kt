package goktmark.parser

import goktmark.ast.Image
import goktmark.ast.InlineNode
import goktmark.ast.Link
import goktmark.ast.Node
import goktmark.ast.ReferenceLink
import goktmark.ast.ReferenceLinkKind
import goktmark.ast.ReferenceLinkKindCollapsed
import goktmark.ast.ReferenceLinkKindFull
import goktmark.ast.ReferenceLinkKindShortcut
import goktmark.ast.NodeBase
import goktmark.ast.NodeDump
import goktmark.ast.NodeKind
import goktmark.ast.Text
import goktmark.ast.firstRuneOf
import goktmark.ast.lastRuneOf
import goktmark.ast.newNodeKind
import goktmark.text.Decoder
import goktmark.text.MultiLineValue
import goktmark.text.newMultiLineValueFromString
import goktmark.text.Reader
import goktmark.text.Segment
import goktmark.text.SingleLineValue
import goktmark.text.ValueBuilder
import goktmark.text.bytesBetween
import goktmark.util.b
import goktmark.util.isBlank
import goktmark.util.isPunct
import goktmark.util.toLinkReference
import goktmark.util.u
import goktmark.util.isSpace

private const val SIMPLE_LINK_MAX = 512

/** CommonMark spec does not limit the nesting depth of parentheses in link destinations, but cmark limit it to 32. */
private const val MAX_LINK_DESTINATION_NEST = 32

internal val linkLabelStateKey = newContextKey()

/**
 * The state of an open `[` or `![` (upstream embeds an ast.Text, see [Delimiter] for how this port does without).
 */
internal class LinkLabelState(
    var value: SingleLineValue,
    val isImage: Boolean,
    val bottom: Delimiter?,
) : NodeBase(), InlineNode {
    var hasLinkDescendant = false

    override fun pos(): Int = if (value.isOwned()) -1 else value.start

    override fun setPos(v: Int) {}

    override fun firstRune(source: ByteArray): Pair<Char, Boolean> = firstRuneOf(value, source)

    override fun lastRune(source: ByteArray): Pair<Char, Boolean> = lastRuneOf(value, source)

    override fun dump(source: ByteArray): NodeDump = NodeDump(this, mapOf("IsImage" to isImage))

    override val kind: NodeKind get() = kindLinkLabelState

    fun toText() {
        replaceWithText(this, Text(value))
    }
}

private val kindLinkLabelState = newNodeKind("LinkLabelState")

/** The open link labels of a block (upstream also keeps a slab of states to allocate them in chunks; here each state is its own object). */
internal class LinkLabelStateStack {
    val states = ArrayList<LinkLabelState>()
}

private fun linkLabelStateStackFor(pc: Context): LinkLabelStateStack {
    val v = pc.get(linkLabelStateKey)
    if (v != null) return v as LinkLabelStateStack
    val s = LinkLabelStateStack()
    pc.set(linkLabelStateKey, s)
    return s
}

private fun linkLabelSpan(states: List<LinkLabelState>?): Int {
    if (states == null || states.size == 0) return 0
    val v = states[states.size - 1].value
    return v.stop - v.start
}

private fun popLastLinkLabelState(pc: Context): LinkLabelState? {
    val v = pc.get(linkLabelStateKey) ?: return null
    val s = v as LinkLabelStateStack
    val n = s.states.size
    if (n == 0) return null
    return s.states.removeAt(n - 1)
}

private fun openLinkLabelStates(pc: Context): List<LinkLabelState>? {
    val v = pc.get(linkLabelStateKey) ?: return null
    return (v as LinkLabelStateStack).states
}

private class LinkParser : InlineParser, CloseBlocker {
    override fun trigger(): ByteArray = byteArrayOf('!'.b, '['.b, ']'.b)

    override fun parse(parent: Node, block: Reader, pc: Context): Node? {
        val (peeked, segment) = block.peekLine()
        val line = peeked ?: EMPTY_BYTES
        if (line[0] == '!'.b) {
            if (line.size > 1 && line[1] == '['.b) {
                val fast = parseSimpleLink(block, true, pc)
                if (fast != null) return fast
                block.advance(1)
                return processLinkLabelOpen(block, segment.start + 1, true, pc)
            }
            return null
        }
        if (line[0] == '['.b) {
            val fast = parseSimpleLink(block, false, pc)
            if (fast != null) return fast
            return processLinkLabelOpen(block, segment.start, false, pc)
        }

        // line[0] == ']'
        val last = popLastLinkLabelState(pc) ?: return null
        block.advance(1)

        // CommonMark spec says:
        //  > A link label can have at most 999 characters inside the square brackets.
        if (linkLabelSpan(openLinkLabelStates(pc)) > 998) {
            last.toText()
            return null
        }

        if (!last.isImage && last.hasLinkDescendant) { // a link in a link text is not allowed
            last.toText()
            return null
        }

        val c = block.peek()
        val (l, pos) = block.position()
        var link: Link? = null
        if (c == '('.b) {
            link = parseLink(parent, last, block, pc)
        } else if (c == '['.b) {
            val (reference, hasValue) = parseReferenceLink(parent, last, block, pc)
            link = reference
            if (link == null && hasValue) {
                last.toText()
                return null
            }
        }

        if (link == null) {
            // maybe shortcut reference link
            block.setPosition(l, pos)
            link = parseShortcutLinkTail(last.value.stop, segment.start, block, pc)
            if (link == null) {
                last.toText()
                return null
            }
            processLinkLabel(parent, link, last, pc)
        }
        val n: Node
        if (last.isImage) {
            last.parent!!.removeChild(last)
            val img = Image(link.destination, link.title)
            img.reference = link.reference
            var ch = link.firstChild
            while (ch != null) {
                val next = ch.nextSibling
                link.removeChild(ch)
                img.appendChild(ch)
                ch = next
            }
            n = img
        } else {
            last.parent!!.removeChild(last)
            n = link
        }
        n.setPos(last.value.start)
        return n
    }

    /** The fast path for inline and reference links / images whose label is a single run of plain characters. */
    private fun parseSimpleLink(block: Reader, isImage: Boolean, pc: Context): Node? {
        val (peeked, segment) = block.peekLine()
        val line = peeked ?: EMPTY_BYTES
        val contentStart = if (isImage) 2 else 1 // skip `![` or `[`
        if (contentStart >= line.size || line.size > SIMPLE_LINK_MAX) return null

        val pctx = pc as? ParseContext ?: return null
        val parsers = pctx.inlineParsers ?: return null

        var closeBracket = -1
        var i = contentStart
        while (i < line.size) {
            val ch = line[i]
            if (ch == '\\'.b && i + 1 < line.size) {
                i += 2
                continue
            }
            if (ch == '\n'.b) return null
            if (ch == ']'.b) {
                closeBracket = i
                break
            }
            if (ch == '['.b) return null
            if (parsers[ch.u] != null) return null
            i++
        }
        if (closeBracket < 0) return null

        // Commit the reader past `[label]` and delegate the tail to the shared helpers. Anything that fails there rewinds and
        // lets the standard `[…]` state-machine take another swing.
        val labelStart = segment.start + contentStart
        val labelStop = segment.start + closeBracket
        val link: Link
        // the byte after `]` when it is in the source line itself (no padding, not the newline that forceNewline adds)
        val inLine = segment.padding == 0 && closeBracket + 1 < segment.stop - segment.start
        if (inLine && line[closeBracket + 1] != '('.b && line[closeBracket + 1] != '['.b) {
            // A shortcut reference reads only positions, not the reader: look it up first and move past `[label]` only on a hit
            // (upstream moves, looks up and moves back).
            link = parseShortcutLinkTail(labelStart, labelStop, block, pc) ?: return null
            block.advance(closeBracket + 1)
        } else {
            val (savedLine, savedPos) = block.position()
            block.advance(closeBracket + 1) // past `[label]`
            val found = when (block.peek()) {
                '('.b -> parseInlineLinkTail(block)
                '['.b -> {
                    val (reference, _) = parseReferenceLinkTail(block, labelStart, labelStop, pc)
                    reference
                }
                else -> parseShortcutLinkTail(labelStart, labelStop, block, pc)
            }
            if (found == null) {
                block.setPosition(savedLine, savedPos)
                return null
            }
            link = found
        }

        val labelText = Text(SingleLineValue(block.decoder(), "", labelStart, labelStop))
        link.appendChild(labelText)
        link.setPos(segment.start)

        if (!isImage) {
            // CommonMark disallows links inside link text; propagate the descendant marker so any still-open outer `[...]` opener
            // turns into literal text when its closer is reached.
            val states = openLinkLabelStates(pc)
            if (states != null) {
                for (st in states) {
                    st.hasLinkDescendant = true
                }
            }
            return link
        }
        val img = Image(link.destination)
        img.title = link.title
        img.reference = link.reference
        link.removeChild(labelText)
        img.appendChild(labelText)
        img.setPos(segment.start)
        return img
    }

    private fun processLinkLabel(parent: Node, link: Link, last: LinkLabelState, pc: Context) {
        processDelimiters(last.bottom, pc)
        var c = last.nextSibling
        while (c != null) {
            val next = c.nextSibling
            parent.removeChild(c)
            link.appendChild(c)
            c = next
        }
        if (!last.isImage) {
            val states = openLinkLabelStates(pc)
            if (states != null) {
                for (st in states) {
                    st.hasLinkDescendant = true
                }
            }
        }
    }

    private fun parseReferenceLink(parent: Node, last: LinkLabelState, block: Reader, pc: Context): Pair<Link?, Boolean> {
        val (_, orgpos) = block.position()
        val (link, hasValue) = parseReferenceLinkTail(block, last.value.stop, orgpos.start - 1, pc)
        if (link == null) return null to hasValue
        processLinkLabel(parent, link, last, pc)
        return link to true
    }

    private fun parseLink(parent: Node, last: LinkLabelState, block: Reader, pc: Context): Link? {
        val link = parseInlineLinkTail(block) ?: return null
        processLinkLabel(parent, link, last, pc)
        return link
    }

    override fun closeBlock(parent: Node, block: Reader, pc: Context) {
        val v = pc.get(linkLabelStateKey) ?: return
        val stack = v as LinkLabelStateStack
        val states = stack.states
        if (states.size == 0) return
        for (state in states) {
            state.toText()
        }
        states.clear()
    }
}

private val defaultLinkParser: InlineParser = LinkParser()

/** NewLinkParser return a new InlineParser that parses links. */
fun newLinkParser(): InlineParser = defaultLinkParser

private fun processLinkLabelOpen(block: Reader, pos: Int, isImage: Boolean, pc: Context): Node {
    var start = pos
    if (isImage) {
        start--
    }
    val stack = linkLabelStateStackFor(pc)
    val st = LinkLabelState(SingleLineValue(block.decoder(), "", start, pos + 1), isImage, pc.lastDelimiter())
    stack.states.add(st)
    block.advance(1)
    return st
}

private fun parseInlineLinkTail(block: Reader): Link? {
    block.advance(1) // skip '('
    block.skipSpaces()
    var title: MultiLineValue? = null
    var destination: SingleLineValue? = null
    if (block.peek() == ')'.b) {
        block.advance(1)
    } else {
        destination = parseLinkDestination(block) ?: return null
        block.skipSpaces()
        if (block.peek() == ')'.b) {
            block.advance(1)
        } else {
            title = parseLinkTitle(block) ?: return null
            block.skipSpaces()
            if (block.peek() != ')'.b) return null
            block.advance(1)
        }
    }
    return Link(destination ?: SingleLineValue(), title ?: MultiLineValue())
}

/** The link and whether there was a reference value; [labelStart], [labelStop]: upstream's labelIndex. */
private fun parseReferenceLinkTail(block: Reader, labelStart: Int, labelStop: Int, pc: Context): Pair<Link?, Boolean> {
    block.advance(1) // skip '['
    val maybeReferenceValue = findClosure(block, '['.b, ']'.b) ?: return null to false
    var refType = ReferenceLinkKindFull
    var maybeReference = maybeReferenceValue.bytes(block.source())
    if (isBlank(maybeReference)) { // collapsed
        maybeReference = bytesBetween(block, labelStart, labelStop)
        refType = ReferenceLinkKindCollapsed
    }
    if (maybeReference.size > 999) return null to true
    val def = pc.linkDefinition(toLinkReference(maybeReference)) ?: return null to true
    return referenceLink(def, refType, maybeReferenceValue, block.decoder()) to true
}

private fun parseShortcutLinkTail(labelStart: Int, labelStop: Int, block: Reader, pc: Context): Link? {
    // the value only for a link: most labels name no definition
    val maybeReference = bytesBetween(block, labelStart, labelStop)
    if (maybeReference.size == 0 || maybeReference.size > 999) return null
    val def = pc.linkDefinition(toLinkReference(maybeReference)) ?: return null
    return referenceLink(def, ReferenceLinkKindShortcut, block.valueBetween(labelStart, labelStop), block.decoder())
}

private fun referenceLink(def: LinkDefinition, kind: ReferenceLinkKind, refvalue: MultiLineValue, decoder: Decoder): Link {
    val node = linkDefinitionNode(def) ?: return Link(
        SingleLineValue(decoder, def.destination().toGoString(), 0, 0),
        newMultiLineValueFromString(def.title().toGoString(), decoder),
        ReferenceLink(kind, refvalue),
    )
    return Link(node.destination, node.title, ReferenceLink(kind, refvalue))
}

/**
 * The value between [opener] and [closer], the reader after the closer; null (reader unchanged) if there is no closer before
 * another opener or the end (upstream: (MultiLineValue, bool)).
 */
internal fun findClosure(r: Reader, opener: Byte, closer: Byte): MultiLineValue? {
    val (orgLine, orgPos) = r.position()
    var segs: ArrayList<Segment>? = null
    while (true) {
        val (bs, seg) = r.peekLine()
        if (bs == null) break
        var i = 0
        while (i < bs.size) {
            val c = bs[i]
            if (c == '\\'.b && i < bs.size - 1 && isPunct(bs[i + 1])) {
                i += 2
                continue
            }
            if (c == closer) {
                r.advance(i + 1)
                val b = ValueBuilder()
                b.decoder(r.decoder())
                if (segs != null) {
                    for (s in segs) {
                        b.addSegment(s)
                    }
                }
                b.addSegment(seg.withStop(seg.start + i - seg.padding))
                return b.buildMultiLine()
            }
            if (c == opener) {
                r.setPosition(orgLine, orgPos)
                return null
            }
            i++
        }
        r.advanceLine()
        if (segs == null) segs = ArrayList()
        segs.add(seg)
    }
    r.setPosition(orgLine, orgPos)
    return null
}

/** The destination, or null if there is none (upstream: (SingleLineValue, bool)). */
internal fun parseLinkDestination(block: Reader): SingleLineValue? {
    block.skipSpaces()
    val (peeked, segment) = block.peekLine()
    val line = peeked ?: EMPTY_BYTES
    if (block.peek() == '<'.b) {
        var i = 1
        while (i < line.size) {
            val c = line[i]
            if (c == '\\'.b && i < line.size - 1 && isPunct(line[i + 1])) {
                i += 2
                continue
            } else if (c == '<'.b) {
                // A pointy-bracket destination must not contain an unescaped '<'.
                return null
            } else if (c == '>'.b) {
                block.advance(i + 1)
                return SingleLineValue(block.decoder(), "", segment.start + 1, segment.start + i)
            }
            i++
        }
        return null
    }
    var opened = 0
    var i = 0
    while (i < line.size) {
        val c = line[i]
        if (c == '\\'.b && i < line.size - 1 && isPunct(line[i + 1])) {
            i += 2
            continue
        } else if (c == '('.b) {
            opened++
            if (opened > MAX_LINK_DESTINATION_NEST) return null
        } else if (c == ')'.b) {
            opened--
            if (opened < 0) break
        } else if (isSpace(c)) {
            break
        }
        i++
    }
    block.advance(i)
    if (i == 0) return null
    return SingleLineValue(block.decoder(), "", segment.start, segment.start + i)
}

/** The title, or null if there is none (upstream: (MultiLineValue, bool)). */
internal fun parseLinkTitle(block: Reader): MultiLineValue? {
    block.skipSpaces()
    val opener = block.peek()
    if (opener != '"'.b && opener != '\''.b && opener != '('.b) return null
    var closer = opener
    if (opener == '('.b) {
        closer = ')'.b
    }
    block.advance(1)
    return findClosure(block, opener, closer)
}
