package io.github.yuroyami.kiteweb.dom

/** `<selectedcontent>` in the button of a `<select>`: it holds a copy of what the chosen option holds. */
internal object SelectedContent {
    fun optionFinished(option: KiteElement) {
        val select = selectOf(option) ?: return
        if (select.attribute("multiple") != null) return
        val content = select.descendants.firstOrNull { it is KiteElement && it.isHtml("selectedcontent") } as KiteElement? ?: return
        if (chosen(select) === option) copy(option, content)
    }

    /** Fills [content] with a copy of what [option] holds. */
    fun copy(option: KiteElement?, content: KiteElement) {
        val fragment = content.ownerDocument.createFragment()
        option?.children?.forEach { fragment.appendChild(it.cloneNode(deep = true)) }
        content.replaceAll(fragment)
    }

    fun selectOf(option: KiteElement): KiteElement? {
        var up = option.parentElement
        while (up != null) {
            if (up.isHtml("select")) return up
            if (up.isHtml("datalist") || up.isHtml("option") || up.isHtml("hr")) return null
            up = up.parentElement
        }
        return null
    }

    /** The last option with `selected`, else the first that is not disabled. */
    fun chosen(select: KiteElement): KiteElement? {
        val options = select.descendants.filterIsInstance<KiteElement>().filter { it.isHtml("option") }
        return options.lastOrNull { it.attribute("selected") != null } ?: options.firstOrNull { !FormSelectors.isDisabled(it) }
    }
}
