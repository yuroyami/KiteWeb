package io.github.yuroyami.kiteweb.dom

/** Decides whether an element matches a selector. */
internal object SelectorMatcher {
    /** Whether [element] fits compound [index] of [selector] and everything left of it. */
    fun matchFrom(selector: ComplexSelector, index: Int, element: KiteElement, context: MatchContext): Boolean {
        if (!selector.compounds[index].matches(element, context)) return false
        if (index == selector.compounds.size - 1) return true
        when (selector.combinators[index]) {
            Combinator.DESCENDANT -> {
                var up = parentOf(element, context)
                while (up != null) {
                    if (matchFrom(selector, index + 1, up, context)) return true
                    up = parentOf(up, context)
                }
                return false
            }
            Combinator.CHILD -> return matchFrom(selector, index + 1, parentOf(element, context) ?: return false, context)
            Combinator.NEXT_SIBLING -> return matchFrom(selector, index + 1, element.previousElement ?: return false, context)
            Combinator.LATER_SIBLING -> {
                var before = element.previousElement
                while (before != null) {
                    if (matchFrom(selector, index + 1, before, context)) return true
                    before = before.previousElement
                }
                return false
            }
        }
    }

    /** The parent. From the top of a shadow tree, `:host` rules see the host too. */
    private fun parentOf(element: KiteElement, context: MatchContext): KiteElement? {
        val parent = element.parent
        if (parent is KiteElement) return parent
        if (parent is KiteShadowRoot && context.host === parent.host) return parent.host
        return null
    }

    /**
     * From inside of its shadow tree the host has no features: only `:host` can match it. Null says that a selector cannot speak about the host
     * at all, so `:not()` around it does not match either.
     */
    fun matchesHost(compound: CompoundSelector, element: KiteElement, context: MatchContext): Boolean? {
        var result = true
        var speaks = false
        for (part in compound.parts) {
            val r = when (part) {
                is SimpleSelector.Host -> host(part, element, context).also { speaks = true }
                is SimpleSelector.AnyOf -> (listMatchesHost(part.list, element, context) ?: return null).also { speaks = true }
                is SimpleSelector.Not -> !(listMatchesHost(part.list, element, context) ?: return null).also { speaks = true }
                is SimpleSelector.Has, is SimpleSelector.Pseudo -> matches(part, element, context)
                else -> return null
            }
            if (!r) result = false
        }
        return if (speaks) result else null
    }
    private fun listMatchesHost(list: SelectorList, element: KiteElement, context: MatchContext): Boolean? {
        var result: Boolean? = null
        for (s in list.selectors) {
            val r = matchesHost(s.compounds[0], element, context) ?: continue
            if (r && (s.compounds.size == 1 || matchFrom(s, 0, element, context))) return true
            result = false
        }
        return result
    }

    fun matches(part: SimpleSelector, element: KiteElement, context: MatchContext): Boolean {
        return when (part) {
            is SimpleSelector.Type -> (if (element.isHtml && element.ownerDocument.isHtml) part.lower == element.localName else part.name == element.localName) &&
                (part.anyNamespace || part.namespace == element.namespace)
            is SimpleSelector.Universal -> part.anyNamespace || part.namespace == element.namespace
            is SimpleSelector.Id -> element.attribute("id").let { it != null && if (context.quirks) it.equalsIgnoreAsciiCase(part.id) else it == part.id }
            is SimpleSelector.Class -> if (context.quirks) element.classes.any { it.equalsIgnoreAsciiCase(part.name) } else part.name in element.classes
            is SimpleSelector.Attribute -> attribute(part, element)
            is SimpleSelector.Nth -> nth(part, element, context)
            is SimpleSelector.AnyOf -> part.list.matches(element, context)
            is SimpleSelector.Not -> !part.list.matches(element, context)
            is SimpleSelector.Has -> has(part.list, element, context)
            is SimpleSelector.Host -> host(part, element, context)
            is SimpleSelector.Lang -> languageOf(element).let { lang -> part.ranges.any { languageMatches(it, lang) } }
            is SimpleSelector.Dir -> part.rtl != null && Directionality.isRtl(element) == part.rtl
            is SimpleSelector.Pseudo -> pseudo(part, element, context)
        }
    }

    private fun host(part: SimpleSelector.Host, element: KiteElement, context: MatchContext): Boolean {
        val host = context.host ?: return false
        if (element !== host) return false
        val list = part.list ?: return true
        val outside = MatchContext(context.scope, context.quirks, null, context.states, context.memory)
        if (!part.outer) return list.matches(host, outside)
        var up: KiteElement? = host
        while (up != null) {
            if (list.matches(up, outside)) return true
            up = up.parentElement ?: (up.parent as? KiteShadowRoot)?.host
        }
        return false
    }

    private fun attribute(part: SimpleSelector.Attribute, element: KiteElement): Boolean {
        val html = element.isHtml && element.ownerDocument.isHtml
        val name = if (html) part.lower else part.name
        for (a in element.attributes) {
            if (a.localName != name || !part.anyNamespace && a.namespace != part.namespace) continue
            if (part.operator == ' ') return true
            val ignoreCase = part.ignoreCase ?: (html && a.namespace == null && part.lower in CASELESS_ATTRIBUTES)
            if (compare(part.operator, a.value, part.value, ignoreCase)) return true
        }
        return false
    }

    private fun compare(operator: Char, actual: String, wanted: String, ignoreCase: Boolean): Boolean {
        val a = if (ignoreCase) actual.lowercaseAscii() else actual
        val w = if (ignoreCase) wanted.lowercaseAscii() else wanted
        return when (operator) {
            '=' -> a == w
            '~' -> w.isNotEmpty() && w.none { isAsciiSpace(it) } && w in splitWords(a)
            '|' -> a == w || a.startsWith(w) && a[w.length] == '-'
            '^' -> w.isNotEmpty() && a.startsWith(w)
            '$' -> w.isNotEmpty() && a.endsWith(w)
            '*' -> w.isNotEmpty() && w in a
            else -> false
        }
    }

    private fun nth(part: SimpleSelector.Nth, element: KiteElement, context: MatchContext): Boolean {
        if (part.of != null && !part.of.matches(element, context)) return false
        // The first or the last one needs no count.
        if (part.a == 0 && part.b == 1) return siblings(element, part, context, limit = 1) == 0
        val position = place(element, part, context)
        val n = position - part.b
        return if (part.a == 0) n == 0 else n % part.a == 0 && n / part.a >= 0
    }

    /** Counts from the nearest sibling whose place is known. */
    private fun place(element: KiteElement, part: SimpleSelector.Nth, context: MatchContext): Int {
        val known = context.memory.places.getOrPut(part) { HashMap() }
        known[element]?.let { return it }
        var count = 1
        var other = if (part.last) element.nextElement else element.previousElement
        while (other != null) {
            if (!part.ofType || other.localName == element.localName && other.namespace == element.namespace) {
                val at = known[other]
                if (at != null) { count += at; break }
                if (part.of == null || part.of.matches(other, context)) count++
            }
            other = if (part.last) other.nextElement else other.previousElement
        }
        known[element] = count
        return count
    }

    private fun siblings(element: KiteElement, part: SimpleSelector.Nth, context: MatchContext, limit: Int): Int {
        var count = 0
        var other = if (part.last) element.nextElement else element.previousElement
        while (other != null) {
            if ((!part.ofType || other.localName == element.localName && other.namespace == element.namespace) && (part.of == null || part.of.matches(other, context))) {
                if (++count >= limit) return count
            }
            other = if (part.last) other.nextElement else other.previousElement
        }
        return count
    }

    /** `:has()`: looks below or after [anchor] for an element that fits and whose chain ends at the anchor. */
    private fun has(list: SelectorList, anchor: KiteElement, context: MatchContext): Boolean {
        for (selector in list.selectors) {
            when (selector.leading ?: Combinator.DESCENDANT) {
                Combinator.DESCENDANT if selector.compounds.size == 1 -> if (below(selector, anchor, context)) return true
                Combinator.CHILD if selector.compounds.size == 1 -> {
                    var child = anchor.firstChild
                    while (child != null) { if (child is KiteElement && selector.compounds[0].matches(child, context)) return true; child = child.nextSibling }
                }
                Combinator.CHILD, Combinator.DESCENDANT -> {
                    var node = anchor.next(anchor)
                    while (node != null) {
                        if (node is KiteElement && matchesRelative(selector, 0, node, anchor, context)) return true
                        node = node.next(anchor)
                    }
                }
                else -> {
                    var sibling = anchor.nextElement
                    while (sibling != null) {
                        if (matchesRelative(selector, 0, sibling, anchor, context)) return true
                        if (selector.compounds.size > 1) {
                            var node = sibling.next(sibling)
                            while (node != null) {
                                if (node is KiteElement && matchesRelative(selector, 0, node, anchor, context)) return true
                                node = node.next(sibling)
                            }
                        }
                        sibling = sibling.nextElement
                    }
                }
            }
        }
        return false
    }

    /** Whether something below [anchor] fits. What was searched before is not searched again. */
    private fun below(selector: ComplexSelector, anchor: KiteElement, context: MatchContext): Boolean {
        val known = context.memory.has.getOrPut(selector) { HashMap() }
        known[anchor]?.let { return it }
        var found = false
        var node = anchor.next(anchor)
        while (node != null) {
            if (node is KiteElement) {
                if (selector.compounds[0].matches(node, context)) { found = true; break }
                when (known[node]) { true -> { found = true; break }; false -> { node = node.nextSkippingChildren(anchor); continue }; null -> Unit }
            }
            node = node.next(anchor)
        }
        known[anchor] = found
        // All that stand around a find have it too, up to the anchor.
        if (found) { var up = node?.parentElement; while (up != null && up !== anchor) { known[up] = true; up = up.parentElement } }
        return found
    }

    private fun matchesRelative(selector: ComplexSelector, index: Int, element: KiteElement, anchor: KiteElement, context: MatchContext): Boolean {
        if (!selector.compounds[index].matches(element, context)) return false
        val leftmost = index == selector.compounds.size - 1
        val combinator = if (leftmost) selector.leading ?: Combinator.DESCENDANT else selector.combinators[index]
        when (combinator) {
            Combinator.CHILD -> {
                val parent = element.parentElement ?: return false
                return if (leftmost) parent === anchor else matchesRelative(selector, index + 1, parent, anchor, context)
            }
            Combinator.DESCENDANT -> {
                var up = element.parentElement
                while (up != null) {
                    if (leftmost) { if (up === anchor) return true } else if (matchesRelative(selector, index + 1, up, anchor, context)) return true
                    up = up.parentElement
                }
                return false
            }
            Combinator.NEXT_SIBLING -> {
                val before = element.previousElement ?: return false
                return if (leftmost) before === anchor else matchesRelative(selector, index + 1, before, anchor, context)
            }
            Combinator.LATER_SIBLING -> {
                var before = element.previousElement
                while (before != null) {
                    if (leftmost) { if (before === anchor) return true } else if (matchesRelative(selector, index + 1, before, anchor, context)) return true
                    before = before.previousElement
                }
                return false
            }
        }
    }

    /** The language of [element]: the nearest `lang`, or the empty text. */
    fun languageOf(element: KiteElement): String {
        var e: KiteElement? = element
        while (e != null) {
            (e.getAttributeNS(Namespaces.XML, "lang") ?: if (e.isHtml || e.isSvg) e.attribute("lang") else null)?.let { return it.lowercaseAscii() }
            e = e.parentElement ?: (e.parent as? KiteShadowRoot)?.host
        }
        return ""
    }

    /** Extended filtering of RFC 4647. */
    private fun languageMatches(range: String, language: String): Boolean {
        if (range.isEmpty()) return language.isEmpty()
        if (language.isEmpty()) return false
        val wanted = range.split('-')
        val have = language.split('-')
        if (wanted[0] != "*" && wanted[0] != have[0]) return false
        var h = 1
        var w = 1
        while (w < wanted.size) {
            when {
                wanted[w] == "*" -> w++
                h >= have.size -> return false
                have[h] == wanted[w] -> { h++; w++ }
                have[h].length == 1 -> return false
                else -> h++
            }
        }
        return true
    }

    /** The level of a heading: that of its tag and what `headingoffset` adds around it, or 0. */
    fun headingLevel(e: KiteElement): Int {
        if (!e.isHtml || e.localName.length != 2 || e.localName[0] != 'h' || e.localName[1] !in '1'..'6') return 0
        var level = e.localName[1] - '0'
        var x: KiteElement? = e
        while (x != null) {
            if (x.isHtml) {
                x.attribute("headingoffset")?.trim()?.toIntOrNull()?.let { if (it > 0) level += minOf(it, 8) }
                if (x.attribute("headingreset") != null) break
            }
            x = x.parentElement ?: (x.parent as? KiteShadowRoot)?.host
        }
        return minOf(level, 9)
    }

    private fun pseudo(part: SimpleSelector.Pseudo, element: KiteElement, context: MatchContext): Boolean {
        if (part.name == "heading") return headingLevel(element).let { l -> l > 0 && (part.argument == null || part.argument.split(", ").any { it == l.toString() }) }
        context.states?.matches(element, if (part.argument == null) part.name else "${part.name}(${part.argument})")?.let { return it }
        return when (part.name) {
            "root" -> element.parent is KiteDocument
            "scope" -> when (val scope = context.scope) {
                null, is KiteDocument -> element.parent is KiteDocument
                is KiteFragment -> false
                else -> element === scope
            }
            "empty" -> element.children.none { it is KiteElement || it is KiteText && it.data.isNotEmpty() }
            "only-child" -> element.previousElement == null && element.nextElement == null
            "only-of-type" -> matches(FIRST_OF_TYPE, element, context) && matches(LAST_OF_TYPE, element, context)
            else -> FormSelectors.matches(part.name, element)
        }
    }

    private val FIRST_OF_TYPE = SimpleSelector.Nth(0, 1, last = false, ofType = true, of = null)
    private val LAST_OF_TYPE = SimpleSelector.Nth(0, 1, last = true, ofType = true, of = null)

    /** The attributes of HTML whose values a selector compares without regard to case. */
    private val CASELESS_ATTRIBUTES = (
        "accept accept-charset align alink axis bgcolor charset checked clear codetype color compact declare defer dir direction disabled enctype " +
            "face frame hreflang http-equiv lang language link media method multiple nohref noresize noshade nowrap readonly rel rev rules scope " +
            "scrolling selected shape target text type valign valuetype vlink"
        ).split(' ').toSet()
}

internal val KiteNode.previousElement: KiteElement?
    get() {
        var n = previousSibling
        while (n != null && n !is KiteElement) n = n.previousSibling
        return n as KiteElement?
    }

internal val KiteNode.nextElement: KiteElement?
    get() {
        var n = nextSibling
        while (n != null && n !is KiteElement) n = n.nextSibling
        return n as KiteElement?
    }

/** The pseudo-classes that the markup alone decides. */
internal object FormSelectors {
    private val LINKS = setOf("a", "area")
    private val DISABLEABLE = setOf("button", "input", "select", "textarea", "optgroup", "option", "fieldset")
    private val CHECK_TYPES = setOf("checkbox", "radio")
    private val TEXT_TYPES = setOf("text", "search", "url", "tel", "email", "password", "date", "month", "week", "time", "datetime-local", "number")

    fun isLink(e: KiteElement): Boolean =
        e.isHtml && e.localName in LINKS && e.attribute("href") != null ||
            e.isSvg && e.localName == "a" && (e.attribute("href") != null || e.getAttributeNS(Namespaces.XLINK, "href") != null)

    fun isDisabled(e: KiteElement): Boolean {
        if (!e.isHtml || e.localName !in DISABLEABLE) return false
        if (e.attribute("disabled") != null) return true
        if (e.localName == "option") return e.parentElement?.let { it.isHtml("optgroup") && it.attribute("disabled") != null } == true
        if (e.localName == "optgroup") return false
        var up = e.parentElement
        var below: KiteElement = e
        while (up != null) {
            if (up.isHtml("fieldset") && up.attribute("disabled") != null && !(below.isHtml("legend") && up.childElements.firstOrNull { it.isHtml("legend") } === below)) return true
            below = up
            up = up.parentElement
        }
        return false
    }

    private fun inputType(e: KiteElement) = e.attribute("type")?.lowercaseAscii().orEmpty().ifEmpty { "text" }

    fun matches(name: String, e: KiteElement): Boolean = when (name) {
        "any-link", "link" -> isLink(e)
        "disabled" -> isDisabled(e)
        "enabled" -> e.isHtml && e.localName in DISABLEABLE && !isDisabled(e)
        "checked" -> e.isHtml("input") && inputType(e) in CHECK_TYPES && e.attribute("checked") != null || e.isHtml("option") && isChosen(e)
        "default" -> e.isHtml && (e.localName == "input" && inputType(e) in CHECK_TYPES && e.attribute("checked") != null || e.localName == "option" && e.attribute("selected") != null)
        "required" -> isRequired(e)
        "optional" -> e.isHtml && (e.localName == "button" || e.localName == "input" || e.localName == "select" || e.localName == "textarea") && !isRequired(e)
        "read-write" -> isWritable(e)
        "read-only" -> !isWritable(e)
        "placeholder-shown" -> e.isHtml && (e.localName == "input" || e.localName == "textarea") && e.attribute("placeholder") != null &&
            (if (e.localName == "input") e.attribute("value").isNullOrEmpty() else e.textContent.isNullOrEmpty())
        "indeterminate" -> e.isHtml("progress") && e.attribute("value") == null || e.isHtml("input") && inputType(e) == "radio" && !groupHasChecked(e)
        "defined" -> !e.isHtml || !isCustomElementName(e.localName)
        "open" -> e.isHtml && (e.localName == "details" || e.localName == "dialog") && e.attribute("open") != null
        "closed" -> e.isHtml && (e.localName == "details" || e.localName == "dialog") && e.attribute("open") == null
        else -> false
    }

    private fun isRequired(e: KiteElement) = e.attribute("required") != null &&
        (e.isHtml("select") || e.isHtml("textarea") || e.isHtml("input") && inputType(e) !in NEVER_REQUIRED)

    /** Whether [option] is the one that its `<select>` shows, or one of several. */
    private fun isChosen(option: KiteElement): Boolean {
        if (option.attribute("selected") != null) return true
        val select = SelectedContent.selectOf(option) ?: return false
        val rows = select.attribute("size")?.toIntOrNull() ?: 1
        return select.attribute("multiple") == null && rows <= 1 && SelectedContent.chosen(select) === option
    }

    private fun groupHasChecked(radio: KiteElement): Boolean {
        if (radio.attribute("checked") != null) return true
        val name = radio.attribute("name")?.ifEmpty { null } ?: return false
        val top = radio.closest("form") ?: radio.root
        return top.descendants.any { it is KiteElement && it.isHtml("input") && inputType(it) == "radio" && it.attribute("name") == name && it.attribute("checked") != null }
    }

    private fun isWritable(e: KiteElement): Boolean {
        if (e.isHtml("input")) return inputType(e).let { it in TEXT_TYPES || it !in KNOWN_TYPES } && e.attribute("readonly") == null && !isDisabled(e)
        if (e.isHtml("textarea")) return e.attribute("readonly") == null && !isDisabled(e)
        var up: KiteElement? = e
        while (up != null) {
            when (up.takeIf { it.isHtml }?.attribute("contenteditable")?.lowercaseAscii()) {
                "", "true", "plaintext-only" -> return true
                "false" -> return false
            }
            up = up.parentElement
        }
        return false
    }

    private val NEVER_REQUIRED = setOf("hidden", "range", "color", "submit", "image", "reset", "button")
    private val KNOWN_TYPES = TEXT_TYPES + CHECK_TYPES + setOf("hidden", "range", "color", "file", "submit", "image", "reset", "button")
}

/** The direction of an element by its `dir` attribute. */
internal object Directionality {
    fun isRtl(element: KiteElement): Boolean {
        var e: KiteElement? = element
        while (e != null) {
            if (e.isHtml) when (e.attribute("dir")?.lowercaseAscii()) {
                "rtl" -> return true
                "ltr" -> return false
                "auto" -> return auto(e) ?: false
                else -> if (e.localName == "bdi") return auto(e) ?: false else if (e.localName == "input" && e.attribute("type")?.lowercaseAscii() == "tel") return false
            }
            e = e.parentElement ?: (e.parent as? KiteShadowRoot)?.host
        }
        return false
    }

    /** The direction of the first strong letter, or null without one. */
    private fun auto(e: KiteElement): Boolean? {
        if (e.localName == "input") return ofText(e.attribute("value").orEmpty())
        var node = e.next(e)
        while (node != null) {
            if (node is KiteElement && node.isHtml && (node.localName == "bdi" || node.localName == "script" || node.localName == "style" || node.localName == "textarea" ||
                    node.attribute("dir")?.lowercaseAscii().let { it == "ltr" || it == "rtl" || it == "auto" })
            ) { node = node.nextSkippingChildren(e); continue }
            if (node is KiteText) ofText(node.data)?.let { return it }
            node = node.next(e)
        }
        return null
    }

    fun ofText(text: String): Boolean? {
        var i = 0
        while (i < text.length) {
            var cp = text[i].code
            if (cp in 0xD800..0xDBFF && i + 1 < text.length) { cp = 0x10000 + ((cp - 0xD800) shl 10) + (text[i + 1].code - 0xDC00); i++ }
            when (io.github.yuroyami.kiteweb.base.Bidi.classify(cp)) {
                io.github.yuroyami.kiteweb.base.Bidi.L -> return false
                io.github.yuroyami.kiteweb.base.Bidi.R, io.github.yuroyami.kiteweb.base.Bidi.AL -> return true
            }
            i++
        }
        return null
    }
}
