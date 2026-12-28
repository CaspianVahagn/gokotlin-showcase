// Package ast defines AST nodes that represent markdown elements.
package goktmark.ast

import go.io.Writer
import goktmark.text.MultiLineValue
import goktmark.text.Segment
import goktmark.text.Value
import goktmark.text.Lines
import goktmark.text.Index
import goktmark.text.newLinesFromSegments
import goktmark.text.newSingleLineValueFromIndex
import goktmark.text.newSingleLineValueFromString
import goktmark.util.newBufWriter

/** NodeKind identifies the concrete type of a Node. */
value class NodeKind internal constructor(val id: Int) {
    override fun toString(): String = kindNames[id]
}

/**
 * CurrentKindValue is the current value of NodeKind.
 *
 * You **MUST NOT** use this value. This value is public for the goldmark internal package to use.
 */
var CurrentKindValue: NodeKind = NodeKind(0)

private val kindNames: ArrayList<String> = arrayListOf("")

/** NewNodeKind returns a new Kind value. */
fun newNodeKind(name: String): NodeKind {
    CurrentKindValue = NodeKind(CurrentKindValue.id + 1)
    kindNames.add(name)
    return CurrentKindValue
}

/** An Attribute is an attribute of the Node. */
class Attribute(val name: String, var value: MultiLineValue)

/** A Node interface defines basic AST node functionalities. */
interface Node {
    /** Kind returns a kind of this node. */
    val kind: NodeKind

    /**
     * Pos returns a position of this node in a source.
     * If this node position is not defined, Pos returns -1.
     */
    fun pos(): Int

    /**
     * SetPos sets a position of this node in a source.
     * Some node may ignore this method. For example, Paragraph node ignores this method because it calculates its position from its lines.
     */
    fun setPos(v: Int)

    /** NextSibling is a next sibling node of this node (null for the last child); SetNextSibling is its setter. */
    var nextSibling: Node?

    /** PreviousSibling is a previous sibling node of this node (null for the first child). */
    var previousSibling: Node?

    /** Parent is a parent node of this node. */
    var parent: Node?

    /** HasChildren returns true if this node has any children, otherwise false. */
    fun hasChildren(): Boolean

    /** ChildCount returns a total number of children. */
    fun childCount(): Int

    /**
     * Children returns a sequence of children of this node.
     * Upstream's iterator reads the next sibling before it yields a child, so the child may be removed while iterating;
     * this one reads it after (generateSequence): walk with firstChild / nextSibling for that.
     */
    fun children(): Sequence<Node>

    /** FirstChild returns a first child of this node. */
    val firstChild: Node?

    /** LastChild returns a last child of this node. */
    val lastChild: Node?

    /** AppendChild append a node child to the tail of the children. */
    fun appendChild(child: Node)

    /**
     * RemoveChild removes a node child from this node.
     * If a node child is not children of this node, RemoveChild nothing to do.
     */
    fun removeChild(child: Node)

    /** RemoveChildren removes all children from this node. */
    fun removeChildren()

    /**
     * ReplaceChild replaces a node target with a node insertee.
     * If target is not a child of this node, ReplaceChild appends insertee to the tail of the children.
     */
    fun replaceChild(target: Node, insertee: Node)

    /**
     * InsertBefore inserts a node insertee before a node target.
     * If target is not a child of this node, InsertBefore appends insertee to the tail of the children.
     */
    fun insertBefore(target: Node?, insertee: Node)

    /**
     * InsertAfter inserts a node insertee after a node target.
     * If target is not a child of this node, InsertAfter appends insertee to the tail of the children.
     */
    fun insertAfter(target: Node, insertee: Node)

    /**
     * OwnerDocument returns this node's owner document.
     * If this node is not a child of the Document node, OwnerDocument returns null.
     */
    fun ownerDocument(): Document?

    /** Dump dumps an AST node. */
    fun dump(source: ByteArray): NodeDump

    /** SetAttribute sets the given value to the attributes. */
    fun setAttribute(name: String, value: MultiLineValue)

    /** Attribute returns the attribute value associated with the given name, or null if there is none. */
    fun attribute(name: String): MultiLineValue?

    /** Attributes returns a list of attributes. This may be null if there are no attributes. */
    fun attributes(): List<Attribute>?

    /** RemoveAttributes removes all attributes from this node. */
    fun removeAttributes()
}

/**
 * A BlockNode interface is a Node that represents a block element.
 * Some block nodes (e.g. Paragraph, Heading) hold source text segments that are later parsed into inline nodes;
 * others (e.g. CodeBlock, HTMLBlock) do not use this mechanism and leave Source empty.
 */
interface BlockNode : Node {
    /** HasBlankPreviousLines returns true if the row before this node is blank, otherwise false. */
    fun hasBlankPreviousLines(): Boolean

    /** SetBlankPreviousLines sets whether the row before this node is blank. */
    fun setBlankPreviousLines(v: Boolean)

    /**
     * Source returns text segments that hold positions in a source.
     * For nodes whose content is parsed into inline nodes, this holds the raw source text used as the input for inline parsing.
     * Nodes that do not parse their content as inline elements return an empty list.
     */
    fun source(): List<Segment>

    /** SetSource sets text segments that hold positions in a source. */
    fun setSource(v: List<Segment>)

    /** AppendSource appends a text segment to the source. */
    fun appendSource(seg: Segment)

    /** `len(n.Source())` without making a list. */
    // Upstream's Source() of a one-segment block is a slice of the `single [1]Segment` field and allocates nothing. Kotlin has no fixed-size
    // array field, so `source()` makes a new list here; callers that need only the size or one segment use these two.
    fun sourceLen(): Int

    /** `n.Source()[i]`. */
    fun sourceAt(i: Int): Segment

    /** `n.Source()[i] = seg`: upstream assigns through the slice that Source returns. */
    fun setSourceAt(i: Int, seg: Segment)
}

/** An InlineNode interface is a Node that represents an inline element. */
interface InlineNode : Node {
    /** FirstRune returns the first visible rune of this node's value and true if the node has a visible rune, otherwise false. */
    fun firstRune(source: ByteArray): Pair<Char, Boolean>

    /** LastRune returns the last visible rune of this node's value and true if the node has a visible rune, otherwise false. */
    fun lastRune(source: ByteArray): Pair<Char, Boolean>
}

/** A NodeBase struct implements the Node interface partially: a node without children (upstream's unexported `node`). */
abstract class NodeBase : Node {
    override var parent: Node? = null
    override var previousSibling: Node? = null
    override var nextSibling: Node? = null
    private var attrs: ArrayList<Attribute>? = null

    override fun hasChildren(): Boolean = false

    override fun childCount(): Int = 0

    override fun children(): Sequence<Node> = emptySequence()

    override val firstChild: Node? get() = null

    override val lastChild: Node? get() = null

    override fun appendChild(child: Node) {}

    override fun removeChild(child: Node) {}

    override fun removeChildren() {}

    override fun replaceChild(target: Node, insertee: Node) {}

    override fun insertBefore(target: Node?, insertee: Node) {}

    override fun insertAfter(target: Node, insertee: Node) {}

    override fun ownerDocument(): Document? = ownerDocumentOf(parent)

    override fun setAttribute(name: String, value: MultiLineValue) {
        var list = attrs
        if (list == null) {
            list = ArrayList(10)
            attrs = list
        } else {
            for (a in list) {
                if (a.name == name) {
                    a.value = value
                    return
                }
            }
        }
        list.add(Attribute(name, value))
    }

    override fun attribute(name: String): MultiLineValue? {
        val list = attrs ?: return null
        for (a in list) {
            if (a.name == name) return a.value
        }
        return null
    }

    override fun attributes(): List<Attribute>? = attrs

    override fun removeAttributes() {
        attrs = null
    }
}

/** The Document at the top of the parent chain that starts at [from], or null (upstream panics when [from] is nil). */
private fun ownerDocumentOf(from: Node?): Document? {
    var d = from ?: return null
    while (true) {
        val p = d.parent
        if (p == null) {
            if (d is Document) return d
            return null
        }
        d = p
    }
}

private fun ensureIsolated(v: Node) {
    val p = v.parent
    if (p != null) {
        p.removeChild(v)
    }
}

/** A BaseNode struct implements the Node interface partially: a node with children. */
abstract class BaseNode : NodeBase() {
    private var first: Node? = null
    private var last: Node? = null
    private var position = -1

    override fun pos(): Int = position

    override fun setPos(v: Int) {
        position = v
    }

    override fun hasChildren(): Boolean = first != null

    override fun removeChild(child: Node) {
        if (child.parent !== this) return
        val prev = child.previousSibling
        val next = child.nextSibling
        if (prev != null) {
            prev.nextSibling = next
        } else {
            first = next
        }
        if (next != null) {
            next.previousSibling = prev
        } else {
            last = prev
        }
        child.parent = null
        child.previousSibling = null
        child.nextSibling = null
    }

    override fun removeChildren() {
        var c = first
        while (c != null) {
            c.parent = null
            c.previousSibling = null
            val next = c.nextSibling
            c.nextSibling = null
            c = next
        }
        first = null
        last = null
    }

    override val firstChild: Node? get() = first

    override val lastChild: Node? get() = last

    override fun childCount(): Int {
        var count = 0
        var c = first
        while (c != null) {
            count++
            c = c.nextSibling
        }
        return count
    }

    override fun children(): Sequence<Node> = generateSequence(first) { it.nextSibling }

    override fun appendChild(child: Node) {
        ensureIsolated(child)
        val f = first
        if (f == null) {
            first = child
        } else {
            val l = last!!
            l.nextSibling = child
            child.previousSibling = l
        }
        child.parent = this
        last = child
    }

    override fun replaceChild(target: Node, insertee: Node) {
        insertBefore(target, insertee)
        removeChild(target)
    }

    override fun insertAfter(target: Node, insertee: Node) {
        insertBefore(target.nextSibling, insertee)
    }

    override fun insertBefore(target: Node?, insertee: Node) {
        if (target == null) {
            appendChild(insertee)
            return
        }
        ensureIsolated(insertee)
        if (target.parent === this) {
            val prev = target.previousSibling
            if (prev != null) {
                prev.nextSibling = insertee
                insertee.previousSibling = prev
            } else {
                first = insertee
            }
            insertee.nextSibling = target
            target.previousSibling = insertee
            insertee.parent = this
        }
    }

    /**
     * ReplaceChildInPlace swaps target with insertee at target's slot in this node's child list without touching target's
     * own parent/prev/next fields.
     */
    fun replaceChildInPlace(target: Node, insertee: Node) {
        val prev = target.previousSibling
        val next = target.nextSibling
        if (prev != null) {
            prev.nextSibling = insertee
        } else {
            first = insertee
        }
        if (next != null) {
            next.previousSibling = insertee
        } else {
            last = insertee
        }
    }
}

/** A DumpMap is a nested map of a [NodeDump] property (upstream's `map[string]any`); [PrettyPrint][NodeDump.prettyPrint] prints it sorted by key. */
class DumpMap(val entries: Map<String, Any?>)

/** A DumpList is a nested list of a [NodeDump] property (upstream's `[]any`). */
class DumpList(val items: List<Any?>)

/** NodeDump is a struct that holds information for dumping a node. */
class NodeDump(
    /** Node is the node to be dumped. */
    val node: Node,
    /**
     * Properties is a map of additional properties to be dumped. Property names should be PascalCase.
     * A value is an Int, a Boolean, a String, a [Value], a [Lines], a [DumpMap], a [DumpList] or anything with a toString.
     */
    val properties: Map<String, Any?>?,
) {
    /** Children returns a sequence of children of this node dump. */
    fun children(source: ByteArray): Sequence<NodeDump> = node.children().map { it.dump(source) }

    /**
     * PrettyPrint pretty prints this node dump to the given writer.
     *
     * PrettyPrint format may change in the future. Do not rely on the format. This method is intended for debugging purpose only.
     * The properties of a node are printed sorted by name (upstream: in map order, that is random).
     */
    fun prettyPrint(w: Writer, source: ByteArray, vararg opts: PrettyPrintOption) {
        val cfg = PrettyPrintConfig()
        for (opt in opts) {
            opt(cfg)
        }
        val ww = newBufWriter(w)
        printTo(ww, source, cfg, opts)
        ww.flush()
    }

    private fun printTo(ww: goktmark.util.BufWriter, source: ByteArray, cfg: PrettyPrintConfig, opts: Array<out PrettyPrintOption>) {
        val l = cfg.level
        val n = node
        val name = n.kind.toString()
        val indent = "    ".repeat(l)
        ww.writeString(indent + name + " {\n")
        val indent2 = "    ".repeat(l + 1)
        val p = HashMap<String, Any?>()
        if (properties != null) {
            for ((k, v) in properties) p[k] = v
        }
        if (n.pos() > -1) {
            p["Pos"] = n.pos()
        }
        if (n is BlockNode) {
            if (cfg.includeSource) {
                if (n.source().size != 0) {
                    p["Source"] = newLinesFromSegments(n.source()).str(source)
                }
            }
            p["HasBlankPreviousLines"] = n.hasBlankPreviousLines()
        }
        for (k in p.keys.sorted()) {
            ww.writeString(indent2 + k + ": ")
            dumpValue(ww, p[k], source, l + 1)
        }
        val attrs = n.attributes()
        if (attrs != null && attrs.size > 0) {
            val ats = ArrayList<Any?>()
            for (attr in attrs) {
                ats.add(DumpMap(mapOf("Name" to attr.name, "Value" to attr.value.value(source))))
            }
            ww.writeString(indent2 + "Attributes: ")
            dumpValue(ww, DumpList(ats), source, l + 1)
        }
        if (n.hasChildren()) {
            ww.writeString(indent2 + "Children: [\n")
            var c = n.firstChild
            while (c != null) {
                val childCfg = PrettyPrintConfig()
                for (opt in opts) {
                    opt(childCfg)
                }
                childCfg.level = l + 2
                c.dump(source).printTo(ww, source, childCfg, opts)
                c = c.nextSibling
            }
            ww.writeString(indent2 + "]\n")
        }
        ww.writeString(indent + "}\n")
    }
}

class PrettyPrintConfig {
    var level = 0
    var includeSource = false
}

/** PrettyPrintOption is a function that modifies the configuration of PrettyPrint. */
typealias PrettyPrintOption = (PrettyPrintConfig) -> Unit

/** WithLevel returns an option that sets the indentation level for PrettyPrint. */
fun withLevel(level: Int): PrettyPrintOption = { cfg -> cfg.level = level }

/** WithSource returns an option that sets whether to include the source text in the PrettyPrint output. */
fun withSource(include: Boolean): PrettyPrintOption = { cfg -> cfg.includeSource = include }

private fun dumpValue(ww: goktmark.util.BufWriter, v: Any?, source: ByteArray, level: Int) {
    val indent = "    ".repeat(level)
    val indent2 = "    ".repeat(level + 1)
    when (v) {
        is DumpMap -> {
            ww.writeString("{\n")
            for (k in v.entries.keys.sorted()) {
                ww.writeString(indent2 + k + ": ")
                dumpValue(ww, v.entries[k], source, level + 1)
            }
            ww.writeString(indent + "}\n")
        }
        is DumpList -> {
            ww.writeString("[\n")
            for (item in v.items) {
                ww.writeString(indent2)
                dumpValue(ww, item, source, level + 1)
            }
            ww.writeString(indent + "]\n")
        }
        is Value -> ww.writeString(v.value(source) + "\n")
        is Lines -> ww.writeString(v.str(source) + "\n")
        else -> ww.writeString("$v\n")
    }
}

/** WalkStatus represents a current status of the Walk function. */
value class WalkStatus(val id: Int)

/** WalkStop indicates no more walking needed. */
val WalkStop = WalkStatus(1)

/** WalkSkipChildren indicates that Walk will not walk on children of the current node. */
val WalkSkipChildren = WalkStatus(2)

/** WalkContinue indicates that Walk can continue to walk. */
val WalkContinue = WalkStatus(3)

/**
 * Walker is a function that will be called when Walk find a new node.
 * entering is set true before walks children, false after walked children.
 * If Walker throws, Walk function immediately stop walking and the exception is the result of Walk (upstream's Walker returns an error).
 */
typealias Walker = (Node, Boolean) -> WalkStatus

/** Walk walks a AST tree by the depth first search algorithm. */
fun walk(n: Node, walker: Walker) {
    walkHelper(n, walker)
}

private fun walkHelper(n: Node, walker: Walker): WalkStatus {
    var status = walker(n, true)
    if (status == WalkStop) return status
    if (status != WalkSkipChildren) {
        var c = n.firstChild
        while (c != null) {
            if (walkHelper(c, walker) == WalkStop) return WalkStop
            c = c.nextSibling
        }
    }
    status = walker(n, false)
    if (status == WalkStop) return WalkStop
    return WalkContinue
}

/**
 * N is a helper function to create a new node with children.
 *
 * Children must be a Node or a string. If a child is a string, N creates a Text node with the string and append it to the children.
 * Given string must be a decoded string:
 *
 * - Good: `N(Paragraph(), "Hello, World!")`
 * - Bad: `N(Paragraph(), "Hello, World&#33;")`
 *
 * N throws if a child is not a Node or a string.
 */
fun N(node: Node, vararg children: Any): Node {
    for (c in children) {
        if (c is Node) {
            node.appendChild(c)
        } else if (c is String) {
            if (c.indexOf('\n') < 0) {
                node.appendChild(Text(newSingleLineValueFromString(c, null)))
            } else {
                val b = c.toByteArray()
                var n = 0
                for (i in 0 until b.size) {
                    if (b[i] == 10.toByte()) {
                        if (n <= i) {
                            node.appendChild(Text(newSingleLineValueFromIndex(Index(n, i + 1), null)))
                            n = i + 1
                        }
                    }
                }
                if (n < b.size) {
                    node.appendChild(Text(newSingleLineValueFromIndex(Index(n, b.size), null)))
                }
            }
        } else {
            throw IllegalArgumentException("unexpected child type")
        }
    }
    return node
}
