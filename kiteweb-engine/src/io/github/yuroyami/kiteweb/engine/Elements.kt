package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.dom.*
import io.github.yuroyami.kiteweb.script.*

/** What the engine keeps for an element. */
@OptIn(InternalKiteWebApi::class)
internal class ElementState {
    /** Objects that belong to the element, such as `children` and `classList`. */
    var objects: HashMap<String, WebObject>? = null
    var attributes: HashMap<KiteAttribute, AttrObject>? = null

    /** What the policies said about the `on...` attributes with their texts. */
    var judged: HashMap<String, Pair<String, Boolean>>? = null
    /** The nonce, which the markup may no longer show. */
    var nonce: String? = null

    /** The `on...` attributes that the scripts know. */
    var handlers: HashMap<String, String>? = null

    // Custom elements: the number of the definition, and whether the constructor ran, or failed.
    var definition = 0
    var custom = 0
    var builtIn: String? = null

    // Fields of a form.
    var value: String? = null
    var checked: Boolean? = null
    var indeterminate = false
    /** The number by which the view knows the element for screen readers. */
    var reading = 0
    var customError = ""
    var isEdited = false
    /** What a field held before a person changed it. */
    var valueBefore: String? = null
    var selectionStart = 0
    var selectionEnd = 0
    var files: ScriptHandle? = null
    var slotted: List<KiteNode>? = null

    /** The sheet of a `<style>` or a `<link>`, and whether a script turned it on. */
    var sheet: io.github.yuroyami.kiteweb.css.StyleSheet? = null
    var sheetChosen = false
    /** The choice of a picture, whether it is on its way, and whether the `load` event of the window waits for it. */
    var image: Any? = null
    var imageIsBusy = false
    var imageHolds = false
    var imageIsQueued = false
    /** The pixels of a `canvas`. */
    var canvas: CanvasBits? = null
    /** What a `video` or an `audio` element plays. */
    var media: MediaState? = null
    /** The elements that scripts gave in place of names, by attribute. */
    var references: HashMap<String, List<KiteElement>>? = null
    var isPopoverOpen = false
    var isModal = false

    /** What a script loads or a link holds. */
    var resource: Any? = null
}

@OptIn(InternalKiteWebApi::class)
internal val KiteElement.more: ElementState get() = state as ElementState? ?: ElementState().also { state = it }

@OptIn(InternalKiteWebApi::class)
internal val KiteElement.moreOrNull: ElementState? get() = state as ElementState?

/** An attribute as a node. After it left its element it keeps its value itself. */
@OptIn(InternalKiteWebApi::class)
internal class AttrObject(var element: KiteElement?, var attribute: KiteAttribute?, val document: KiteDocument, val namespace: String?, val prefix: String?, val localName: String, private var own: String) : WebObject("Attr") {
    override val owner: KiteNode? get() = element
    val name: String get() = if (prefix == null) localName else "$prefix:$localName"
    var value: String
        get() = attribute?.value ?: own
        set(v) { val e = element; if (e == null) own = v else if (attribute!!.namespace == null && attribute!!.prefix == null) e.setAttributeNS(null, localName, v) else e.setAttributeNS(namespace, name, v) }

    fun detach(old: String) { own = old; element = null; attribute = null }
}

/** A definition of `customElements.define`. */
internal class Definition(val number: Int, val name: String, val extends: String?, val observed: Set<String>, val callbacks: Int)

/** Which interface an element has, the custom elements, and what happens when elements come and go. */
@OptIn(InternalKiteWebApi::class)
internal class Elements(private val page: Page) : TreeListener {
    fun interfaceOf(node: KiteNode): String = when (node) {
        is KiteElement -> if (node.isHtml) HTML[node.localName] ?: if (isCustomElementName(node.localName) || node.localName in PLAIN) "HTMLElement" else "HTMLUnknownElement"
        else if (node.isSvg) svg(node.localName) else "Element"
        is KiteCData -> "CDATASection"
        is KiteText -> "Text"
        is KiteComment -> "Comment"
        is KiteProcessingInstruction -> "ProcessingInstruction"
        is KiteDoctype -> "DocumentType"
        is KiteShadowRoot -> "ShadowRoot"
        is KiteFragment -> "DocumentFragment"
        is KiteDocument -> if (node.isHtml) "HTMLDocument".takeIf { it in page.bindings.numbers } ?: "Document" else "XMLDocument".takeIf { it in page.bindings.numbers } ?: "Document"
    }

    private fun svg(name: String): String {
        val n = SVG[name] ?: ("SVG" + name.replaceFirstChar { it.uppercaseChar() } + "Element")
        return if (n in page.bindings.numbers) n else "SVGElement"
    }

    inline fun objectsOf(node: KiteNode, action: (WebObject) -> Unit) {
        if (node is KiteElement) {
            val s = node.moreOrNull ?: return
            s.objects?.values?.forEach(action)
            s.attributes?.values?.forEach(action)
        } else others[node]?.values?.forEach(action)
    }

    private val others = HashMap<KiteNode, HashMap<String, WebObject>>()

    /** An object that is always the same for [node]. */
    inline fun <reified T : WebObject> single(node: KiteNode, key: String, make: () -> T): T {
        val map = if (node is KiteElement) node.more.let { it.objects ?: HashMap<String, WebObject>().also { m -> it.objects = m } } else others.getOrPut(node) { HashMap() }
        return map.getOrPut(key, make) as T
    }

    fun forget(node: KiteNode) { others.remove(node) }

    fun attr(element: KiteElement, a: KiteAttribute): AttrObject {
        val s = element.more
        val map = s.attributes ?: HashMap<KiteAttribute, AttrObject>().also { s.attributes = it }
        return map.getOrPut(a) { AttrObject(element, a, element.ownerDocument, a.namespace, a.prefix, a.localName, "") }
    }

    // ---- Custom elements ----

    val definitions = HashMap<String, Definition>()
    private val byNumber = HashMap<Int, Definition>()
    private class Reaction(val element: KiteElement, val kind: Int, val a: String?, val b: String?, val c: String?, val d: String?)
    private val queue = ArrayDeque<Reaction>()
    private var isRunning = false

    /** Elements whose constructor runs now. The constructor of HTMLElement takes them from here. */
    private val underConstruction = HashMap<Int, ArrayList<KiteElement?>>()

    fun define(d: Definition) {
        definitions[d.name] = d
        byNumber[d.number] = d
        for (w in page.windows) forEachInclusive(w.document) { if (it is KiteElement && it.localName == (d.extends ?: d.name) && it.isHtml && (d.extends == null || (it.moreOrNull?.builtIn ?: it.attribute("is")) == d.name)) enqueueUpgrade(it, d) }
    }

    fun definitionFor(e: KiteElement): Definition? {
        if (definitions.isEmpty() || !e.isHtml) return null
        val own = definitions[e.localName]
        if (own != null && own.extends == null) return own
        val name = e.moreOrNull?.builtIn ?: e.attribute("is") ?: return null
        return definitions[name]?.takeIf { it.extends == e.localName }
    }

    private fun enqueueUpgrade(e: KiteElement, d: Definition) {
        val s = e.more
        if (s.custom != 0) return
        s.custom = 1
        s.definition = d.number
        queue.addLast(Reaction(e, UPGRADE, null, null, null, null))
    }

    fun tryUpgrade(e: KiteElement) { definitionFor(e)?.let { enqueueUpgrade(e, it) } }

    private fun enqueue(e: KiteElement, kind: Int, a: String? = null, b: String? = null, c: String? = null, d: String? = null) {
        val s = e.moreOrNull ?: return
        val def = byNumber[s.definition] ?: return
        if (s.custom == 0 || s.custom == 3 || def.callbacks and (1 shl kind) == 0) return
        if (kind == ATTRIBUTE && a !in def.observed) return
        queue.addLast(Reaction(e, kind, a, b, c, d))
    }

    /** Runs what custom elements have to hear. A reaction that starts others runs them first. */
    fun runReactions() {
        if (queue.isEmpty()) return
        val own = queue.toList()
        queue.clear()
        for (r in own) {
            val w = page.windows.firstOrNull { it.document === r.element.ownerDocument } ?: page.top ?: return
            if (r.kind == UPGRADE) upgrade(w, r.element) else if (r.element.moreOrNull?.custom == 2) w.call("react", r.element, r.element.more.definition, r.kind, r.a, r.b, r.c, r.d)
            runReactions()
        }
    }

    private fun upgrade(w: Window, e: KiteElement) {
        val s = e.more
        val def = byNumber.getValue(s.definition)
        val stack = underConstruction.getOrPut(def.number) { ArrayList() }
        stack.add(e)
        s.custom = 2
        val ok = w.call("construct", def.number, e) == true
        if (stack.isNotEmpty()) stack.removeAt(stack.size - 1)
        if (!ok) { s.custom = 3; return }
        for (a in e.attributes) if (a.localName in def.observed && def.callbacks and (1 shl ATTRIBUTE) != 0) w.call("react", e, def.number, ATTRIBUTE, a.localName, null, a.value, a.namespace)
        if (e.isConnected && def.callbacks and (1 shl CONNECTED) != 0) w.call("react", e, def.number, CONNECTED, null, null, null, null)
    }

    /** `new HTMLElement()` or the `super()` of a custom element. */
    fun construct(window: Window, c: CallFrame): Any? {
        val target = c.handle(0) ?: throw ScriptError("TypeError", "Illegal constructor")
        val number = (window.callInside("definitionOf", target) as? Number)?.toInt() ?: 0
        val def = byNumber[number] ?: throw ScriptError("TypeError", "Illegal constructor")
        val stack = underConstruction[number]
        if (stack.isNullOrEmpty()) {
            val e = window.document.createElement(def.extends ?: def.name)
            e.more.custom = 2
            e.more.definition = number
            if (def.extends != null) e.more.builtIn = def.name
            return e
        }
        val e = stack[stack.size - 1] ?: throw ScriptError("InvalidStateError", "This instance is already constructed")
        stack[stack.size - 1] = null
        return e
    }

    /** `document.createElement` for a name with a definition runs the constructor at once. */
    fun created(window: Window, e: KiteElement): KiteElement {
        val def = definitionFor(e) ?: return e
        if (def.extends != null) { enqueueUpgrade(e, def); return e }
        val made = window.call("create", def.number)
        val element = (made as? HostObject)?.let { page.objectAt(it.id) } as? KiteElement
        if (element != null && element.localName == def.name) return element
        e.more.custom = 3
        return e
    }

    // ---- What the tree tells ----

    override fun childrenChanged(parent: KiteNode, added: List<KiteNode>, removed: List<KiteNode>, previous: KiteNode?, next: KiteNode?) {
        if (definitions.isNotEmpty()) {
            for (node in removed) forEachShadowIncluding(node) { if (it is KiteElement && it.moreOrNull?.custom == 2 && !it.isConnected) enqueue(it, DISCONNECTED) }
            if (parent.isConnected) for (node in added) forEachShadowIncluding(node) {
                if (it is KiteElement) { if (it.moreOrNull?.custom == 2) enqueue(it, CONNECTED) else if ((it.moreOrNull?.custom ?: 0) == 0) tryUpgrade(it) }
            }
        }
        for (node in removed) { page.input.removed(node); page.frames.removed(node); for (w in page.windows) w.layers.removed(node) }
        if (parent.isConnected) for (node in added) page.windows.firstOrNull { it.document === (parent as? KiteDocument ?: parent.ownerDocument) }?.layers?.inserted(node)
        for (node in added) page.images.inserted(node)
        page.medias.changed(parent, added, removed, previous)
        if (parent is KiteElement && parent.isHtml("picture")) page.images.sourcesChanged(parent)
        if (parent.isConnected) for (node in added) page.scripts.inserted(node)
        if (parent is KiteElement && parent.isHtml("script")) page.scripts.childrenChanged(parent)
        // A reaction that no member of an interface waits for, as from the parser, runs now.
        if (page.loop.depth == 0 && queue.isNotEmpty() && !isRunning) { isRunning = true; try { runReactions() } finally { isRunning = false } }
    }

    override fun attributeChanged(element: KiteElement, attribute: KiteAttribute, old: String?, new: String?) {
        val s = element.moreOrNull
        if (new == null) s?.attributes?.remove(attribute)?.detach(old.orEmpty())
        if (attribute.namespace == null) {
            s?.references?.remove(attribute.localName)
            if (attribute.localName in LAYERS && element.isHtml) page.windows.firstOrNull { it.document === element.ownerDocument }?.layers?.attributeChanged(element, attribute.localName, old, new)
        }
        if (s != null && s.custom == 2) enqueue(element, ATTRIBUTE, attribute.localName, old, new, attribute.namespace)
        if (attribute.namespace == null && element.isFrame) page.frames.attributeChanged(element, attribute.localName, new)
        if (attribute.namespace == null && attribute.localName == "style") io.github.yuroyami.kiteweb.css.StyleTree.styleAttributeChanged(element, new)
        if (attribute.namespace == null && element.isHtml("canvas") && (attribute.localName == "width" || attribute.localName == "height")) canvasResized(element)
        if (attribute.namespace == null && page.images.concerns(element, attribute.localName)) page.images.changed(element)
        if (attribute.namespace == null) page.medias.attributeChanged(element, attribute.localName, new)
        if (attribute.namespace == null) page.scripts.attributeChanged(element, attribute.localName, old, new)
    }

    override fun adopted(node: KiteNode, from: KiteDocument) { if (definitions.isNotEmpty()) forEachShadowIncluding(node) { if (it is KiteElement && it.moreOrNull?.custom == 2) enqueue(it, ADOPTED) } }

    override fun elementCloned(from: KiteElement, copy: KiteElement) {
        val s = from.moreOrNull ?: return
        if (s.builtIn != null) copy.more.builtIn = s.builtIn
        if (s.nonce != null) copy.more.nonce = s.nonce
        if (s.value != null || s.checked != null) { val c = copy.more; c.value = s.value; c.checked = s.checked; c.indeterminate = s.indeterminate }
    }

    internal companion object {
        private val LAYERS = setOf("popover", "open", "name")
        const val CONNECTED = 0
        const val DISCONNECTED = 1
        const val ADOPTED = 2
        const val ATTRIBUTE = 3
        const val UPGRADE = 9

        private val PLAIN = ("abbr acronym address article aside b basefont bdi bdo big center cite code dd dfn dt em figcaption figure footer header hgroup i kbd main mark nav noembed noframes noscript " +
            "nobr plaintext rb rp rt rtc ruby s samp search section small strike strong sub summary sup tt u var wbr").split(' ').toSet()

        private val SVG = mapOf("svg" to "SVGSVGElement", "a" to "SVGAElement", "tspan" to "SVGTSpanElement", "use" to "SVGUseElement", "feColorMatrix" to "SVGFEColorMatrixElement", "mpath" to "SVGMPathElement")

        private val HTML: Map<String, String> = HashMap<String, String>().apply {
            ("a:Anchor area:Area audio:Audio base:Base blockquote:Quote body:Body br:BR button:Button canvas:Canvas caption:TableCaption col:TableCol colgroup:TableCol data:Data datalist:DataList del:Mod details:Details " +
                "dialog:Dialog dir:Directory div:Div dl:DList embed:Embed fieldset:FieldSet font:Font form:Form frame:Frame frameset:FrameSet h1:Heading h2:Heading h3:Heading h4:Heading h5:Heading h6:Heading head:Head hr:HR " +
                "html:Html iframe:IFrame img:Image input:Input ins:Mod label:Label legend:Legend li:LI link:Link listing:Pre map:Map marquee:Marquee menu:Menu meta:Meta meter:Meter object:Object ol:OList optgroup:OptGroup " +
                "option:Option output:Output p:Paragraph param:Param picture:Picture pre:Pre progress:Progress q:Quote script:Script select:Select slot:Slot source:Source span:Span style:Style table:Table tbody:TableSection " +
                "td:TableCell template:Template textarea:TextArea tfoot:TableSection th:TableCell thead:TableSection time:Time title:Title tr:TableRow track:Track ul:UList video:Video xmp:Pre")
                .split(' ').forEach { put(it.substringBefore(':'), "HTML" + it.substringAfter(':') + "Element") }
        }
    }
}

/** Like [forEachInclusive], but without the contents of templates, which are no part of the page. */
@OptIn(InternalKiteWebApi::class)
internal inline fun forEachShadowIncluding(node: KiteNode, action: (KiteNode) -> Unit) {
    val roots = ArrayList<KiteNode>()
    roots.add(node)
    while (roots.isNotEmpty()) {
        val root = roots.removeAt(roots.size - 1)
        var at: KiteNode? = root
        while (at != null) {
            action(at)
            if (at is KiteElement) at.shadowRoot?.let { roots.add(it) }
            at = at.next(root)
        }
    }
}
