// Package renderer renders the given AST to certain formats.
//
// Upstream's types are generic over the writer W and the format's configuration C (`Helper[W, C]`, `Option[C]`, found through
// reflection on a field named Config). This port has one format, HTML, whose writer is always a util.BufWriter: W is fixed to
// BufWriter and C is the open class [Config] that a format's configuration extends (html.Config); an option of a format casts
// the configuration to its own class. The output is the same, the API is not generic.
package goktmark.renderer

import gokotlin.GoName
import goktmark.ast.Node
import goktmark.ast.NodeKind
import goktmark.ast.WalkContinue
import goktmark.ast.WalkStatus
import goktmark.ast.CurrentKindValue
import goktmark.ast.walk
import goktmark.util.BufWriter
import goktmark.util.stringToReadOnlyBytes

/** ContextKey is a key that is used to set arbitrary values to the rendering context. */
value class ContextKey internal constructor(val id: Int)

/** contextKeyMax is a maximum value of the ContextKey. */
private var contextKeyMax = 0

/** NewContextKey returns a new ContextKey value. */
fun newContextKey(): ContextKey {
    contextKeyMax++
    return ContextKey(contextKeyMax)
}

/** A function that renders a node with a Context (upstream: `func(any, []byte, ast.Node, Context) error`; failures throw). */
typealias RenderFunc = (w: Any, source: ByteArray, n: Node, rc: Context) -> Unit

/** A Context interface holds information that is necessary to render Markdown text. */
interface Context {
    /** Get returns a value associated with the given key. */
    fun get(key: ContextKey): Any?

    /** ComputeIfAbsent computes a value if a value associated with the given key is absent and returns the value. */
    fun computeIfAbsent(key: ContextKey, f: () -> Any): Any?

    /** Set sets the given value to the context. */
    fun set(key: ContextKey, value: Any?)

    /** Render renders the given node using the renderer associated with this context. If no rendering function has been set, it is a no-op. */
    fun render(w: Any, source: ByteArray, n: Node)

    /** Clone returns a new Context that is a copy of this context. */
    fun clone(): Context
}

/** ContextOption is a functional option for NewContext. */
typealias ContextOption = (RenderContext) -> Unit

/** WithRenderFunc sets the rendering function used by Context.Render. */
fun withRenderFunc(f: RenderFunc): ContextOption = { c -> c.renderFunc = f }

/** The default Context (upstream's unexported renderContext). */
class RenderContext internal constructor(private val store: Array<Any?>, internal var renderFunc: RenderFunc?) : Context {
    override fun get(key: ContextKey): Any? = if (key.id >= store.size) null else store[key.id]

    override fun computeIfAbsent(key: ContextKey, f: () -> Any): Any? {
        if (key.id >= store.size) return null
        var v = store[key.id]
        if (v == null) {
            v = f()
            store[key.id] = v
        }
        return v
    }

    override fun set(key: ContextKey, value: Any?) {
        if (key.id >= store.size) throw IllegalStateException("context key is out of range")
        store[key.id] = value
    }

    override fun render(w: Any, source: ByteArray, n: Node) {
        val f = renderFunc ?: return
        f(w, source, n, this)
    }

    /** SetRenderFunc sets the rendering function. */
    fun setRenderFunc(f: RenderFunc) {
        renderFunc = f
    }

    override fun clone(): Context = RenderContext(store.copyOf(), renderFunc)
}

/** NewContext returns a new rendering Context. */
fun newContext(vararg opts: ContextOption): Context {
    val c = RenderContext(if (contextKeyMax > 0) arrayOfNulls(contextKeyMax + 1) else arrayOfNulls(0), null)
    for (opt in opts) {
        opt(c)
    }
    return c
}

/** A Renderer interface is used for rendering a given AST node to a certain format. */
interface Renderer {
    fun render(w: go.io.Writer, source: ByteArray, n: Node, vararg opts: RenderOption)

    fun renderStringSource(w: go.io.Writer, source: String, n: Node, vararg opts: RenderOption)
}

/** A NodeRenderer interface is used for rendering a given node (upstream also returns an error: a failing write throws here). */
fun interface NodeRenderer {
    fun render(w: BufWriter, source: ByteArray, n: Node, entering: Boolean, rc: Context): WalkStatus
}

/** A NodeRendererDecorator is a function type used for decorating a NodeRenderer. */
typealias NodeRendererDecorator = (next: NodeRenderer) -> NodeRenderer

/** A Config struct holds configuration for Renderer; the configuration of a format extends it. */
open class Config {
    internal var nodeRenderers: HashMap<NodeKind, NodeRenderer>? = null
    internal var nodeRendererDecorators: HashMap<NodeKind, NodeRendererDecorator>? = null
    internal val extensions = ArrayList<Extension>()

    /** The node renderers, made on first use. */
    internal fun renderers(): HashMap<NodeKind, NodeRenderer> = nodeRenderers ?: HashMap<NodeKind, NodeRenderer>().also { nodeRenderers = it }

    /**
     * The fields of this class copied into [to] (`thisConfig := *cfg`; the maps are shared, as in Go).
     */
    protected fun copyRendererConfigTo(to: Config) {
        to.nodeRenderers = nodeRenderers
        to.nodeRendererDecorators = nodeRendererDecorators
        to.extensions.addAll(extensions)
    }
}

/** Option is a functional option for configuring a Renderer, typically passed to a format-specific constructor (e.g. html.New). */
fun interface Option {
    fun setFormatOption(c: Config)
}

/** WithNodeRenderers sets the node renderers for the Renderer. */
fun withNodeRenderers(nodeRenderers: Map<NodeKind, NodeRenderer>): Option = Option { c ->
    val m = c.renderers()
    for ((k, v) in nodeRenderers) {
        m[k] = v
    }
}

/** WithNodeRenderer sets a node renderer for the given node kind. */
fun withNodeRenderer(kind: NodeKind, nodeRenderer: NodeRenderer): Option = Option { c -> c.renderers()[kind] = nodeRenderer }

private fun addDecorator(c: Config, kind: NodeKind, decorator: NodeRendererDecorator) {
    val m = c.nodeRendererDecorators ?: HashMap<NodeKind, NodeRendererDecorator>().also { c.nodeRendererDecorators = it }
    val existing = m[kind]
    if (existing != null) {
        m[kind] = { next -> decorator(existing(next)) }
    } else {
        m[kind] = decorator
    }
}

/** WithNodeRendererDecorators sets the node renderer decorators. If a decorator is already set for a node kind, the new decorator will be applied to the existing one. */
fun withNodeRendererDecorators(decorators: Map<NodeKind, NodeRendererDecorator>): Option = Option { c ->
    for ((kind, decorator) in decorators) {
        addDecorator(c, kind, decorator)
    }
}

/** WithNodeRendererDecorator sets a node renderer decorator for the given node kind. */
fun withNodeRendererDecorator(kind: NodeKind, decorator: NodeRendererDecorator): Option = Option { c -> addDecorator(c, kind, decorator) }

/** WithExtensions sets the extensions for the Renderer. */
fun withExtensions(vararg ext: Extension): Option = Option { c ->
    for (e in ext) {
        c.extensions.add(e)
    }
}

/** Extension is an interface that represents an extension for Renderer. */
interface Extension {
    /** RendererOptions returns the options for the Renderer. */
    fun rendererOptions(c: Config): List<Option>
}

/** A function called before the rendering starts (upstream's OnBeforeRender callback). */
typealias BeforeRenderFunc = (w: BufWriter, source: ByteArray, n: Node, rc: Context) -> Unit

/**
 * Helper is a helper struct for implementing Renderer. Upstream's HelperBuilder (options, OnBeforeRender, Build) is the constructor.
 * Not safe for concurrent first use (upstream initialises under a sync.Once).
 */
class Helper(private val config: Config, private val options: List<Option>, private val onBeforeRender: BeforeRenderFunc?) {
    private var nodeRenderers: Array<NodeRenderer?> = arrayOfNulls(0)
    private var initialized = false

    /** Config returns the configuration of this Helper. */
    fun config(): Config = config

    private fun init() {
        for (opt in options) {
            opt.setFormatOption(config)
        }
        // maps.Clone(cfg.nodeRenderers): the renderers the options set win over those of the extensions
        val nodeRenderers = config.nodeRenderers?.let { HashMap(it) }
        val exts = ArrayList(config.extensions)
        for (ext in exts) {
            for (opt in ext.rendererOptions(config)) {
                opt.setFormatOption(config)
            }
        }
        if (nodeRenderers != null && nodeRenderers.size != 0) {
            val m = config.renderers()
            for ((k, v) in nodeRenderers) {
                m[k] = v
            }
        }
        val table = arrayOfNulls<NodeRenderer>(CurrentKindValue.id + 1)
        val all = config.nodeRenderers
        if (all != null) {
            for ((kind, nr) in all) {
                val decorator = config.nodeRendererDecorators?.get(kind)
                table[kind.id] = if (decorator != null) decorator(nr) else nr
            }
        }
        this.nodeRenderers = table
        initialized = true
    }

    private fun renderFn(w: BufWriter, source: ByteArray, n: Node, rc: Context) {
        val table = nodeRenderers
        walk(n) { node, entering ->
            val f = table[node.kind.id]
            if (f != null) f.render(w, source, node, entering, rc) else WalkContinue
        }
    }

    /** Render renders the given AST node to the given writer with the given Renderer. */
    fun render(w: BufWriter, source: ByteArray, n: Node, vararg opts: RenderOption) {
        if (!initialized) {
            init()
        }
        var rc: Context? = null
        if (opts.size != 0) {
            val rcfg = RenderConfig()
            for (opt in opts) {
                opt.setRenderOption(rcfg)
            }
            val c = rcfg.context
            if (c != null) {
                if (c is RenderContext) {
                    if (c.renderFunc == null) {
                        c.renderFunc = { a, s, node, ctx -> renderFn(a as BufWriter, s, node, ctx) }
                    }
                }
                rc = c
            }
        }
        if (rc == null) {
            rc = newContext(withRenderFunc { a, s, node, ctx -> renderFn(a as BufWriter, s, node, ctx) })
        }
        val before = onBeforeRender
        if (before != null) {
            before(w, source, n, rc)
        }
        renderFn(w, source, n, rc)
        w.flush()
    }

    /** RenderStringSource renders the given AST node to the given writer with the given Renderer and string source. */
    fun renderStringSource(w: BufWriter, source: String, n: Node, vararg opts: RenderOption) {
        render(w, stringToReadOnlyBytes(source), n, *opts)
    }
}

class RenderConfig {
    internal var context: Context? = null
}

/** RenderOption is an interface that represents an option for rendering. */
fun interface RenderOption {
    fun setRenderOption(c: RenderConfig)
}

/** WithContext sets the context for rendering. */
fun withContext(context: Context): RenderOption = RenderOption { c -> c.context = context }
