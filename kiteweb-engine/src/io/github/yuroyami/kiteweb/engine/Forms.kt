@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.*
import io.github.yuroyami.kiteweb.dom.*
import io.github.yuroyami.kiteweb.protocol.*
import io.github.yuroyami.kiteweb.script.*

private val INPUT_TYPES = ("hidden text search tel url email password date month week time datetime-local number range color checkbox radio file submit image reset button").split(' ').toSet()
internal fun typeOfInput(e: KiteElement): String = e.attribute("type")?.lowercaseAscii()?.takeIf { it in INPUT_TYPES } ?: "text"
internal fun isChecked(e: KiteElement): Boolean = e.moreOrNull?.checked ?: (e.attribute("checked") != null)

/** The form that a field belongs to. */
internal fun formOf(e: KiteElement): KiteElement? {
    val id = e.attribute("form")
    if (id != null && e.isConnected) return (e.root as? KiteDocument)?.getElementById(id)?.takeIf { it.isHtml("form") }
    (e.moreOrNull?.resource as? KiteElement)?.takeIf { it.isHtml("form") && it.root === e.root }?.let { return it }
    var x = e.parentElement
    while (x != null && !x.isHtml("form")) x = x.parentElement
    return x
}

internal fun radioGroup(e: KiteElement): List<KiteElement> {
    val name = e.attribute("name")
    if (name.isNullOrEmpty()) return listOf(e)
    val form = formOf(e)
    return e.root.descendants.filter { it is KiteElement && it.isHtml("input") && it.attribute("name") == name && typeOfInput(it) == "radio" && formOf(it) === form }.map { it as KiteElement }.toList()
}

internal fun setChecked(e: KiteElement, on: Boolean) {
    if (on && typeOfInput(e) == "radio") for (o in radioGroup(e)) if (o !== e) o.more.checked = false
    e.more.checked = on
    e.ownerDocument.changed()
}

/** The field that a label is for. */
internal fun labeled(e: KiteElement): KiteElement? {
    val id = e.attribute("for")
    if (id != null) return (e.root as? KiteDocument)?.getElementById(id)?.takeIf(::isLabelable)
    return e.descendants.firstOrNull { it is KiteElement && isLabelable(it) } as KiteElement?
}

private fun isLabelable(e: KiteElement) = e.isHtml && (e.localName in setOf("button", "meter", "output", "progress", "select", "textarea") || e.localName == "input" && typeOfInput(e) != "hidden" || isCustomElementName(e.localName))
private val LISTED = setOf("button", "fieldset", "input", "object", "output", "select", "textarea")
internal fun fieldsOf(form: KiteElement): List<KiteElement> = form.root.descendants.filter { it is KiteElement && it.isHtml && it.localName in LISTED && !(it.localName == "input" && typeOfInput(it) == "image") && formOf(it) === form }.map { it as KiteElement }.toList()

private fun noBreaks(s: String) = s.filter { it != '\n' && it != '\r' }

/** The value of a field after the rules of its type. */
internal fun sanitize(e: KiteElement, value: String): String = when (typeOfInput(e)) {
    "text", "search", "tel", "password" -> noBreaks(value)
    "url" -> noBreaks(value).trim()
    "email" -> if (e.attribute("multiple") != null) noBreaks(value).split(',').joinToString(",") { it.trim() } else noBreaks(value).trim()
    "number" -> if (NUMBER.matches(value)) value else ""
    "range" -> {
        val min = e.attribute("min")?.toDoubleOrNull() ?: 0.0
        val max = maxOf(e.attribute("max")?.toDoubleOrNull() ?: 100.0, min)
        val step = e.attribute("step")?.toDoubleOrNull()?.takeIf { it > 0 } ?: 1.0
        val v = (if (NUMBER.matches(value)) value.toDouble() else min + (max - min) / 2).coerceIn(min, max)
        if (e.attribute("step")?.lowercaseAscii() == "any") numberText(v) else {
            var n = kotlin.math.floor((v - min) / step + 0.5) * step + min
            if (n > max) n -= step
            numberText(n)
        }
    }
    "color" -> if (Regex("#[0-9a-fA-F]{6}").matches(value)) value.lowercaseAscii() else "#000000"
    "date" -> if (Regex("\\d{4,}-(0[1-9]|1[0-2])-(0[1-9]|[12]\\d|3[01])").matches(value)) value else ""
    "month" -> if (Regex("\\d{4,}-(0[1-9]|1[0-2])").matches(value)) value else ""
    "week" -> if (Regex("\\d{4,}-W(0[1-9]|[1-4]\\d|5[0-3])").matches(value)) value else ""
    "time" -> if (Regex("([01]\\d|2[0-3]):[0-5]\\d(:[0-5]\\d(\\.\\d{1,3})?)?").matches(value)) value else ""
    "datetime-local" -> if (Regex("\\d{4,}-\\d\\d-\\d\\d[T ]\\d\\d:\\d\\d(:\\d\\d(\\.\\d{1,3})?)?").matches(value)) value.replace(' ', 'T') else ""
    else -> value
}

private val NUMBER = Regex("-?(\\d+(\\.\\d+)?|\\.\\d+)([eE][+-]?\\d+)?")

internal fun valueOf(e: KiteElement): String = when (e.localName) {
    "input" -> when (typeOfInput(e)) {
        "checkbox", "radio" -> e.attribute("value") ?: "on"
        "hidden", "submit", "image", "reset", "button" -> e.attribute("value") ?: ""
        "file" -> ""
        else -> sanitize(e, e.moreOrNull?.value ?: e.attribute("value") ?: "")
    }
    "textarea" -> (e.moreOrNull?.value ?: Scripts.childText(e)).replace("\r\n", "\n").replace('\r', '\n')
    "select" -> optionsOf(e).firstOrNull { isSelected(it, e) }?.let(::optionValue) ?: ""
    "option" -> optionValue(e)
    "output" -> e.textContent.orEmpty()
    else -> e.attribute("value") ?: ""
}

internal fun setValue(e: KiteElement, v: String) {
    if (e.localName == "input" && typeOfInput(e) in setOf("checkbox", "radio", "hidden", "submit", "image", "reset", "button")) { e.setAttribute("value", v); return }
    val s = e.more
    s.value = if (e.localName == "input") sanitize(e, v) else v.replace("\r\n", "\n").replace('\r', '\n')
    s.selectionStart = s.value!!.length
    s.selectionEnd = s.selectionStart
    e.ownerDocument.changed()
    showAgain(e)
}

/** The text that a control shows is another one now. */
internal fun showAgain(e: KiteElement) { for (l in e.ownerDocument.listeners) (l as? io.github.yuroyami.kiteweb.layout.PageLayout)?.kindChanged(e) }

internal fun optionsOf(select: KiteElement): List<KiteElement> = select.children.filterIsInstance<KiteElement>().flatMap { c -> if (c.isHtml("option")) listOf(c) else if (c.isHtml("optgroup")) c.children.filterIsInstance<KiteElement>().filter { it.isHtml("option") }.toList() else emptyList() }.toList()
internal fun optionText(o: KiteElement): String = o.textContent.orEmpty().split(' ', '\n', '\t', '\r', '\u000C').filter { it.isNotEmpty() }.joinToString(" ")
internal fun optionValue(o: KiteElement): String = o.attribute("value") ?: optionText(o)
internal fun selectOf(o: KiteElement): KiteElement? { val p = o.parentElement; return if (p?.isHtml("select") == true) p else if (p?.isHtml("optgroup") == true) p.parentElement?.takeIf { it.isHtml("select") } else null }

/** Whether an option is chosen. A list for one choice that shows one line always has one. */
internal fun isSelected(o: KiteElement, select: KiteElement? = selectOf(o)): Boolean {
    fun raw(x: KiteElement) = x.moreOrNull?.checked ?: (x.attribute("selected") != null)
    if (select == null || select.attribute("multiple") != null) return raw(o)
    val all = optionsOf(select)
    val chosen = all.lastOrNull(::raw)
    if (chosen != null) return chosen === o
    if ((parseInteger(select.attribute("size")) ?: 1L) > 1 || select.moreOrNull?.checked == false) return false
    return all.firstOrNull { !isDisabled(it) } === o
}

internal fun select(select: KiteElement, option: KiteElement?) {
    for (o in optionsOf(select)) o.more.checked = o === option
    select.more.checked = if (option == null) false else null
    select.ownerDocument.changed()
}

// ---- Validation ----

/** The rules that the value of a field breaks. */
internal fun problems(e: KiteElement): Set<String> {
    val out = LinkedHashSet<String>()
    val v = valueOf(e)
    if (e.moreOrNull?.customError?.isNotEmpty() == true) out.add("customError")
    val type = if (e.localName == "input") typeOfInput(e) else e.localName
    if (e.attribute("required") != null && when (type) { "checkbox" -> !isChecked(e); "radio" -> radioGroup(e).none(::isChecked); "file" -> e.moreOrNull?.files == null; else -> v.isEmpty() }) out.add("valueMissing")
    if (v.isEmpty()) return out
    when (type) {
        "email" -> if (!v.split(if (e.attribute("multiple") != null) "," else "\u0000").all { Regex("[a-zA-Z0-9.!#$%&'*+/=?^_`{|}~-]+@[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?(?:\\.[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?)*").matches(it) }) out.add("typeMismatch")
        "url" -> if (KiteUrl.parse(v) == null) out.add("typeMismatch")
        "number", "range" -> {
            val n = v.toDouble()
            e.attribute("min")?.toDoubleOrNull()?.let { if (n < it) out.add("rangeUnderflow") }
            e.attribute("max")?.toDoubleOrNull()?.let { if (n > it) out.add("rangeOverflow") }
            val step = if (e.attribute("step")?.lowercaseAscii() == "any") null else e.attribute("step")?.toDoubleOrNull()?.takeIf { it > 0 } ?: 1.0
            if (step != null) { val q = (n - (e.attribute("min")?.toDoubleOrNull() ?: 0.0)) / step; if (kotlin.math.abs(q - kotlin.math.round(q)) > 1e-7) out.add("stepMismatch") }
        }
        "date", "month", "week", "time", "datetime-local" -> { e.attribute("min")?.let { if (it.isNotEmpty() && v < it) out.add("rangeUnderflow") }; e.attribute("max")?.let { if (it.isNotEmpty() && v > it) out.add("rangeOverflow") } }
    }
    if (type in setOf("text", "search", "tel", "url", "email", "password", "textarea")) {
        if (e.moreOrNull?.isEdited == true) {
            parseInteger(e.attribute("maxlength"))?.let { if (it >= 0 && v.length > it) out.add("tooLong") }
            parseInteger(e.attribute("minlength"))?.let { if (it >= 0 && v.length < it) out.add("tooShort") }
        }
    }
    return out
}

private val MESSAGES = mapOf("valueMissing" to "Please fill out this field.", "typeMismatch" to "Please enter a valid value.", "patternMismatch" to "Please match the requested format.", "rangeUnderflow" to "The value is too small.",
    "rangeOverflow" to "The value is too large.", "stepMismatch" to "Please enter a valid value.", "tooLong" to "Please shorten this text.", "tooShort" to "Please lengthen this text.")

internal fun willValidate(e: KiteElement): Boolean = when (e.localName) {
    "input" -> typeOfInput(e) !in setOf("hidden", "reset", "button") && e.attribute("readonly") == null
    "button" -> (e.attribute("type")?.lowercaseAscii() ?: "submit") !in setOf("reset", "button")
    "select" -> true
    "textarea" -> e.attribute("readonly") == null
    else -> false
} && !isDisabled(e)

private class Validity(override val owner: KiteElement) : WebObject("ValidityState")

/** `pattern` is an expression of JavaScript, so the script engine answers for it. */
internal fun Window.allProblems(e: KiteElement): Set<String> {
    val found = problems(e)
    val pattern = e.attribute("pattern") ?: return found
    val v = valueOf(e)
    if (v.isEmpty() || e.localName != "input" || typeOfInput(e) !in setOf("text", "search", "tel", "url", "email", "password")) return found
    return if (call("matchesPattern", pattern, v) == false) found + "patternMismatch" else found
}

private fun Window.check(e: KiteElement): Boolean {
    if (!willValidate(e) || allProblems(e).isEmpty()) return true
    fire(e, "invalid", cancelable = true)
    return false
}

// ---- Sending ----

/** The names and values that a form sends. A file is its name here. */
internal fun Window.entries(form: KiteElement, by: KiteElement?): List<Pair<String, Any>> {
    val out = ArrayList<Pair<String, Any>>()
    for (e in form.root.descendants) {
        if (e !is KiteElement || !e.isHtml || e.localName !in LISTED && !(isCustomElementName(e.localName) && e.moreOrNull?.value != null) || formOf(e) !== form || isDisabled(e)) continue
        var p = e.parentElement
        while (p != null && !p.isHtml("datalist")) p = p.parentElement
        if (p != null) continue
        val type = if (e.localName == "input") typeOfInput(e) else e.localName
        val name = e.attribute("name").orEmpty()
        when (type) {
            "fieldset", "object", "output", "reset" -> continue
            "submit", "button" -> if (e === by && name.isNotEmpty()) out.add(name to valueOf(e))
            "image" -> if (e === by) { val n = if (name.isEmpty()) "" else "$name."; out.add("${n}x" to "0"); out.add("${n}y" to "0") }
            "checkbox", "radio" -> if (isChecked(e) && name.isNotEmpty()) out.add(name to valueOf(e))
            "select" -> if (name.isNotEmpty()) for (o in optionsOf(e)) if (isSelected(o, e) && !isDisabled(o)) out.add(name to optionValue(o))
            "file" -> if (name.isNotEmpty()) out.add(name to (e.moreOrNull?.files ?: ""))
            else -> if (name.isNotEmpty()) { if (name.lowercaseAscii() == "_charset_" && type == "hidden") out.add(name to "UTF-8") else out.add(name to valueOf(e)); e.attribute("dirname")?.takeIf { it.isNotEmpty() }?.let { out.add(it to "ltr") } }
        }
    }
    return out
}

internal fun Window.submit(form: KiteElement, by: KiteElement?, quietly: Boolean = false) {
    if (!form.isConnected) return
    if (!quietly) {
        if (form.attribute("novalidate") == null && by?.attribute("formnovalidate") == null) {
            var ok = true
            for (e in fieldsOf(form)) if (!check(e)) ok = false
            if (!ok) return
        }
        if (call("fireSubmit", form, by) == false) return
    }
    val method = (by?.attribute("formmethod") ?: form.attribute("method"))?.lowercaseAscii() ?: "get"
    if (method == "dialog") { var d = form.parentElement; while (d != null && !d.isHtml("dialog")) d = d.parentElement; d?.let { call("closeDialog", it, by?.attribute("value")) }; return }
    val list = entries(form, by)
    if (call("fireFormData", form, list.flatMap { listOf(it.first, it.second) }) == false) return
    val target = by?.attribute("formtarget") ?: form.attribute("target") ?: "_self"
    val address = (by?.attribute("formaction") ?: form.attribute("action")).let { if (it.isNullOrEmpty()) document.url else page.resolve(document, it) } ?: return
    val url = KiteUrl.parse(address) ?: return
    fun crlf(s: String) = s.replace("\r\n", "\n").replace('\r', '\n').replace("\n", "\r\n")
    val texts = list.map { crlf(it.first) to if (it.second is String) crlf(it.second as String) else "" }
    if (!policy.allows("form-action", url.href())) return
    if (method != "post") {
        if (url.scheme == "http" || url.scheme == "https" || url.scheme == "file" || url.scheme == "app") url.query = KiteUrl.serializeForm(texts)
        sendTo(target, url.href(), "GET", null, "", by != null)
        return
    }
    val type = (by?.attribute("formenctype") ?: form.attribute("enctype"))?.lowercaseAscii()
    if (type == "multipart/form-data") { call("sendMultipart", url.href(), target, list.flatMap { listOf(it.first, it.second) }); return }
    val (body, mime) = if (type == "text/plain") texts.joinToString("") { "${it.first}=${it.second}\r\n" } to "text/plain" else KiteUrl.serializeForm(texts) to "application/x-www-form-urlencoded"
    sendTo(target, url.href(), "POST", WebEncoding.utf8Encode(body), mime, by != null)
}

internal fun Window.reset(form: KiteElement) {
    if (!fire(form, "reset", bubbles = true, cancelable = true)) return
    for (e in fieldsOf(form)) {
        if (e.localName == "select") { optionsOf(e).forEach { it.moreOrNull?.checked = null }; e.moreOrNull?.checked = null } else e.moreOrNull?.let { it.value = null; it.checked = null; it.isEdited = false; it.files = null }
    }
    form.ownerDocument.changed()
}

private val TEXTUAL = setOf("text", "search", "tel", "url", "password")

internal fun Behaviours.forms() {
    fun textual(e: KiteElement) = e.localName == "textarea" || typeOfInput(e) in TEXTUAL
    for (i in listOf("Input", "TextArea", "Button", "Select", "FieldSet", "Output", "Object")) {
        get<KiteElement>("HTML${i}Element.willValidate") { willValidate(it) }
        get<KiteElement>("HTML${i}Element.validity") { e -> page.elements.single(e, "validity") { Validity(e) } }
        get<KiteElement>("HTML${i}Element.validationMessage") { e -> if (!willValidate(e)) "" else allProblems(e).firstOrNull()?.let { if (it == "customError") e.more.customError else MESSAGES[it] } ?: "" }
        for (n in listOf("checkValidity", "reportValidity")) on<KiteElement>("HTML${i}Element.$n") { e, _ -> check(e) }
        on<KiteElement>("HTML${i}Element.setCustomValidity") { e, c -> e.more.customError = c.text(0); e.ownerDocument.changed(); Undefined }
    }
    for (n in listOf("valueMissing", "typeMismatch", "patternMismatch", "tooLong", "tooShort", "rangeUnderflow", "rangeOverflow", "stepMismatch", "customError")) get<WebObject>("ValidityState.$n") { v -> n in allProblems(v.owner as KiteElement) }
    get<WebObject>("ValidityState.badInput") { false }
    get<WebObject>("ValidityState.valid") { v -> allProblems(v.owner as KiteElement).isEmpty() }
    for (i in listOf("Input", "TextArea", "Button", "Select", "FieldSet", "Output", "Object", "Label", "Option", "Legend")) get<KiteElement>("HTML${i}Element.form") { e -> when (i) { "Label" -> labeled(e)?.let(::formOf); "Option" -> selectOf(e)?.let(::formOf); "Legend" -> e.parentElement?.takeIf { it.isHtml("fieldset") }?.let(::formOf); else -> formOf(e) } }
    for (i in listOf("Input", "TextArea", "Button", "Select", "Output", "Meter", "Progress")) get<KiteElement>("HTML${i}Element.labels") { e ->
        if (!isLabelable(e)) null else page.elements.single(e, "labels") { NodeListObject(e) { e.root.querySelectorAllFast("label").filter { labeled(it) === e }.toList() } }
    }
    get<KiteElement>("HTMLLabelElement.control") { labeled(it) }

    get<KiteElement>("HTMLInputElement.type") { typeOfInput(it) }
    set<KiteElement>("HTMLInputElement.type") { e, c -> e.setAttribute("type", c.text(0)) }
    get<KiteElement>("HTMLInputElement.value") { valueOf(it) }
    set<KiteElement>("HTMLInputElement.value") { e, c -> setValue(e, c.text(0)) }
    get<KiteElement>("HTMLInputElement.checked") { isChecked(it) }
    set<KiteElement>("HTMLInputElement.checked") { e, c -> setChecked(e, c.flag(0)) }
    get<KiteElement>("HTMLInputElement.indeterminate") { it.moreOrNull?.indeterminate ?: false }
    set<KiteElement>("HTMLInputElement.indeterminate") { e, c -> e.more.indeterminate = c.flag(0); e.ownerDocument.changed() }
    get<KiteElement>("HTMLInputElement.valueAsNumber") { e -> when (typeOfInput(e)) { "number", "range" -> valueOf(e).toDoubleOrNull() ?: Double.NaN; "date" -> dayOf(valueOf(e))?.let { it * 86400000.0 } ?: Double.NaN; else -> Double.NaN } }
    set<KiteElement>("HTMLInputElement.valueAsNumber") { e, c -> val n = c.number(0); if (typeOfInput(e) !in setOf("number", "range")) throw ScriptError("InvalidStateError", "This input element does not support Number values."); setValue(e, if (n.isNaN()) "" else numberText(n)) }
    get<KiteElement>("HTMLInputElement.files") { e -> if (typeOfInput(e) != "file") null else e.more.files ?: (callInside("fileList") as ScriptHandle).also { e.more.files = it } }
    get<KiteElement>("HTMLInputElement.list") { e -> e.attribute("list")?.let { (e.root as? KiteDocument)?.getElementById(it) }?.takeIf { it.isHtml("datalist") } }
    get<KiteElement>("HTMLDataListElement.options") { e -> page.elements.single(e, "options") { ElementList(e, true) { it.isHtml("option") } } }
    fun step(name: String, sign: Int) = on<KiteElement>("HTMLInputElement.$name") { e, c ->
        if (typeOfInput(e) !in setOf("number", "range")) throw ScriptError("InvalidStateError", "This form element is not a number.")
        val step = e.attribute("step")?.toDoubleOrNull()?.takeIf { it > 0 } ?: 1.0
        var v = (valueOf(e).toDoubleOrNull() ?: 0.0) + sign * step * (if (c.has(0)) c.int(0) else 1)
        e.attribute("min")?.toDoubleOrNull()?.let { v = maxOf(v, it) }; e.attribute("max")?.toDoubleOrNull()?.let { v = minOf(v, it) }
        setValue(e, numberText(v)); Undefined
    }
    step("stepUp", 1); step("stepDown", -1)
    for (i in listOf("Input", "TextArea")) {
        for (n in listOf("maxLength" to "maxlength", "minLength" to "minlength")) {
            get<KiteElement>("HTML${i}Element.${n.first}") { e -> parseInteger(e.attribute(n.second))?.takeIf { it in 0..Int.MAX_VALUE }?.toInt() ?: -1 }
            set<KiteElement>("HTML${i}Element.${n.first}") { e, c -> if (c.int(0) < 0) throw ScriptError("IndexSizeError", "The value provided (${c.int(0)}) is negative."); e.setAttribute(n.second, c.int(0).toString()) }
        }
        fun state(e: KiteElement): ElementState { if (!textual(e)) throw ScriptError("InvalidStateError", "The input element's type ('${typeOfInput(e)}') does not support selection."); return e.more.also { val l = valueOf(e).length; it.selectionStart = it.selectionStart.coerceIn(0, l); it.selectionEnd = it.selectionEnd.coerceIn(it.selectionStart, l) } }
        fun choose(w: Window, e: KiteElement, from: Int, to: Int) { val s = state(e); val l = valueOf(e).length; s.selectionEnd = minOf(to, l); s.selectionStart = minOf(from, s.selectionEnd); e.ownerDocument.changed(); w.fire(e, "select", bubbles = true) }
        get<KiteElement>("HTML${i}Element.selectionStart") { e -> if (textual(e)) state(e).selectionStart else null }
        get<KiteElement>("HTML${i}Element.selectionEnd") { e -> if (textual(e)) state(e).selectionEnd else null }
        get<KiteElement>("HTML${i}Element.selectionDirection") { e -> if (textual(e)) "none" else null }
        set<KiteElement>("HTML${i}Element.selectionStart") { e, c -> val v = offset(c, 0); choose(this, e, v, maxOf(v, state(e).selectionEnd)) }
        set<KiteElement>("HTML${i}Element.selectionEnd") { e, c -> choose(this, e, state(e).selectionStart, offset(c, 0)) }
        set<KiteElement>("HTML${i}Element.selectionDirection") { e, _ -> state(e) }
        on<KiteElement>("HTML${i}Element.setSelectionRange") { e, c -> choose(this, e, offset(c, 0), offset(c, 1)); Undefined }
        on<KiteElement>("HTML${i}Element.select") { e, _ -> if (textual(e)) choose(this, e, 0, Int.MAX_VALUE); Undefined }
        on<KiteElement>("HTML${i}Element.setRangeText") { e, c ->
            val s = state(e); val v = valueOf(e); val text = c.text(0)
            val from = (if (c.has(1)) offset(c, 1) else s.selectionStart).coerceAtMost(v.length); val to = (if (c.has(2)) offset(c, 2) else s.selectionEnd).coerceAtMost(v.length)
            if (from > to) throw ScriptError("IndexSizeError", "The provided start value ($from) is larger than the provided end value ($to).")
            setValue(e, v.substring(0, from) + text + v.substring(to)); if (c.has(3) && c.text(3) == "select") choose(this, e, from, from + text.length); Undefined
        }
    }
    get<KiteElement>("HTMLTextAreaElement.type") { "textarea" }
    get<KiteElement>("HTMLTextAreaElement.value") { valueOf(it) }
    set<KiteElement>("HTMLTextAreaElement.value") { e, c -> setValue(e, c.text(0)) }
    get<KiteElement>("HTMLTextAreaElement.defaultValue") { Scripts.childText(it) }
    set<KiteElement>("HTMLTextAreaElement.defaultValue") { e, c -> e.textContent = c.text(0) }
    get<KiteElement>("HTMLTextAreaElement.textLength") { valueOf(it).length }
    for ((n, d) in listOf("cols" to 20, "rows" to 2)) {
        get<KiteElement>("HTMLTextAreaElement.$n") { e -> parseInteger(e.attribute(n))?.takeIf { it in 1..Int.MAX_VALUE }?.toInt() ?: d }
        set<KiteElement>("HTMLTextAreaElement.$n") { e, c -> e.setAttribute(n, (if (unsigned(c, 0) in 1..Int.MAX_VALUE) unsigned(c, 0) else d).toString()) }
    }
    get<KiteElement>("HTMLButtonElement.type") { e -> e.attribute("type")?.lowercaseAscii()?.takeIf { it == "reset" || it == "button" } ?: "submit" }
    get<KiteElement>("HTMLFieldSetElement.type") { "fieldset" }
    get<KiteElement>("HTMLFieldSetElement.elements") { f -> page.elements.single(f, "elements") { ElementList(f, true) { it.isHtml && it.localName in LISTED } } }
    get<KiteElement>("HTMLOutputElement.type") { "output" }
    get<KiteElement>("HTMLOutputElement.value") { it.textContent }
    set<KiteElement>("HTMLOutputElement.value") { e, c -> e.textContent = c.text(0) }

    // Lists of options
    get<KiteElement>("HTMLSelectElement.type") { if (it.attribute("multiple") != null) "select-multiple" else "select-one" }
    get<KiteElement>("HTMLSelectElement.options") { s -> page.elements.single(s, "options") { NodeListObject(s, "HTMLOptionsCollection") { optionsOf(s) } } }
    get<KiteElement>("HTMLSelectElement.selectedOptions") { s -> page.elements.single(s, "selectedOptions") { NodeListObject(s, "HTMLCollection") { optionsOf(s).filter { isSelected(it, s) } } } }
    get<KiteElement>("HTMLSelectElement.length") { optionsOf(it).size }
    get<KiteElement>("HTMLSelectElement.value") { valueOf(it) }
    set<KiteElement>("HTMLSelectElement.value") { s, c -> val v = c.text(0); select(s, optionsOf(s).firstOrNull { optionValue(it) == v }) }
    get<KiteElement>("HTMLSelectElement.selectedIndex") { s -> optionsOf(s).indexOfFirst { isSelected(it, s) } }
    set<KiteElement>("HTMLSelectElement.selectedIndex") { s, c -> select(s, optionsOf(s).getOrNull(c.int(0))) }
    on<KiteElement>("HTMLSelectElement.index-get") { s, c -> optionsOf(s).getOrNull(offset(c, 0)) ?: Undefined }
    on<KiteElement>("HTMLSelectElement.item") { s, c -> optionsOf(s).getOrNull(offset(c, 0)) }
    on<KiteElement>("HTMLSelectElement.namedItem") { s, c -> val n = c.text(0); optionsOf(s).firstOrNull { it.id == n || it.attribute("name") == n } }
    fun add(s: KiteElement, c: CallFrame, w: Window) {
        val e = w.page.objectAt(c.host(0)) as? KiteElement ?: throw ScriptError("TypeError", "parameter 1 is not of type 'HTMLOptionElement'.")
        val before = (w.page.objectAt(c.host(1)) as? KiteElement) ?: (c.any(1) as? Int)?.let { optionsOf(s).getOrNull(it) }
        (before?.parent ?: s).insertBefore(e, before)
    }
    on<KiteElement>("HTMLSelectElement.add") { s, c -> add(s, c, this); Undefined }
    on<NodeListObject>("HTMLOptionsCollection.add") { l, c -> add(l.owner as KiteElement, c, this); Undefined }
    on<KiteElement>("HTMLSelectElement.remove") { s, c -> if (c.has(0)) optionsOf(s).getOrNull(c.int(0))?.remove() else s.remove(); Undefined }
    on<NodeListObject>("HTMLOptionsCollection.remove") { l, c -> l.nodes().getOrNull(c.int(0))?.remove(); Undefined }
    get<NodeListObject>("HTMLOptionsCollection.length") { it.nodes().size }
    set<NodeListObject>("HTMLOptionsCollection.length") { l, c -> resize(l.owner as KiteElement, unsigned(c, 0)) }
    set<KiteElement>("HTMLSelectElement.length") { s, c -> resize(s, unsigned(c, 0)) }
    get<NodeListObject>("HTMLOptionsCollection.selectedIndex") { l -> val s = l.owner as KiteElement; optionsOf(s).indexOfFirst { isSelected(it, s) } }
    set<NodeListObject>("HTMLOptionsCollection.selectedIndex") { l, c -> val s = l.owner as KiteElement; select(s, optionsOf(s).getOrNull(c.int(0))) }
    fun put(s: KiteElement, c: CallFrame, w: Window) { val i = offset(c, 0); val o = w.nodeOrNull(c, 1); val old = optionsOf(s).getOrNull(i); if (o == null) old?.remove() else if (old != null) old.parent!!.replaceChild(o, old) else { resize(s, i.toLong()); s.appendChild(o) } }
    on<KiteElement>("HTMLSelectElement.index-set") { s, c -> put(s, c, this); Undefined }
    on<NodeListObject>("HTMLOptionsCollection.index-set") { l, c -> put(l.owner as KiteElement, c, this); Undefined }
    get<KiteElement>("HTMLOptionElement.selected") { isSelected(it) }
    set<KiteElement>("HTMLOptionElement.selected") { o, c -> val s = selectOf(o); if (c.flag(0) && s != null && s.attribute("multiple") == null) select(s, o) else { o.more.checked = c.flag(0); o.ownerDocument.changed() } }
    get<KiteElement>("HTMLOptionElement.value") { optionValue(it) }
    get<KiteElement>("HTMLOptionElement.text") { optionText(it) }
    set<KiteElement>("HTMLOptionElement.text") { o, c -> o.textContent = c.text(0) }
    get<KiteElement>("HTMLOptionElement.label") { it.attribute("label") ?: optionText(it) }
    get<KiteElement>("HTMLOptionElement.index") { o -> selectOf(o)?.let { optionsOf(it).indexOf(o) } ?: 0 }

    // The form itself
    get<KiteElement>("HTMLFormElement.action") { f -> f.attribute("action").let { if (it.isNullOrEmpty()) f.ownerDocument.url else page.resolve(f.ownerDocument, it) ?: it } }
    for ((n, attribute) in listOf("method" to "method", "enctype" to "enctype", "encoding" to "enctype", "autocomplete" to "autocomplete")) {
        get<KiteElement>("HTMLFormElement.$n") { f -> val v = f.attribute(attribute)?.lowercaseAscii(); when (n) { "method" -> v?.takeIf { it == "post" || it == "dialog" } ?: "get"; "autocomplete" -> if (v == "off") "off" else "on"; else -> v?.takeIf { it == "multipart/form-data" || it == "text/plain" } ?: "application/x-www-form-urlencoded" } }
        set<KiteElement>("HTMLFormElement.$n") { f, c -> f.setAttribute(attribute, c.text(0)) }
    }
    get<KiteElement>("HTMLFormElement.elements") { f -> page.elements.single(f, "elements") { NodeListObject(f, "HTMLFormControlsCollection") { fieldsOf(f) } } }
    get<KiteElement>("HTMLFormElement.length") { fieldsOf(it).size }
    on<KiteElement>("HTMLFormElement.index-get") { f, c -> fieldsOf(f).getOrNull(offset(c, 0)) ?: Undefined }
    fun byName(f: KiteElement, n: String): Any? {
        if (n.isEmpty()) return null
        val l = fieldsOf(f).filter { it.id == n || it.attribute("name") == n }
        return if (l.isEmpty()) null else if (l.size == 1) l[0] else NodeListObject(f, "RadioNodeList") { fieldsOf(f).filter { it.id == n || it.attribute("name") == n } }
    }
    on<KiteElement>("HTMLFormElement.name-get") { f, c -> byName(f, c.text(0)) ?: Undefined }
    on<NodeListObject>("HTMLFormControlsCollection.namedItem") { l, c -> byName(l.owner as KiteElement, c.text(0)) }
    on<NodeListObject>("HTMLFormControlsCollection.name-get") { l, c -> byName(l.owner as KiteElement, c.text(0)) ?: Undefined }
    get<NodeListObject>("RadioNodeList.value") { l -> l.nodes().firstOrNull { it is KiteElement && it.isHtml("input") && typeOfInput(it) == "radio" && isChecked(it) }?.let { valueOf(it as KiteElement) } ?: "" }
    set<NodeListObject>("RadioNodeList.value") { l, c -> val v = c.text(0); l.nodes().firstOrNull { it is KiteElement && it.isHtml("input") && typeOfInput(it) == "radio" && valueOf(it) == v }?.let { setChecked(it as KiteElement, true) } }
    on<KiteElement>("HTMLFormElement.submit") { f, _ -> submit(f, null, quietly = true); Undefined }
    on<KiteElement>("HTMLFormElement.requestSubmit") { f, c ->
        val by = nodeOrNull(c, 0) as KiteElement?
        if (by != null && formOf(by) !== f) throw ScriptError("NotFoundError", "The specified element is not owned by this form element.")
        submit(f, by); Undefined
    }
    on<KiteElement>("HTMLFormElement.reset") { f, _ -> reset(f); Undefined }
    for (n in listOf("checkValidity", "reportValidity")) on<KiteElement>("HTMLFormElement.$n") { f, _ -> var ok = true; for (e in fieldsOf(f)) if (!check(e)) ok = false; ok }
    on<Internals>("KiteInternals.formEntries") { _, c -> entries(element(c, 0), nodeOrNull(c, 1) as KiteElement?).flatMap { listOf(it.first, it.second) } }
}

private fun resize(s: KiteElement, size: Long) {
    val all = optionsOf(s)
    if (size > 100_000) return
    for (i in size.toInt() until all.size) all[i].remove()
    for (i in all.size until size.toInt()) s.appendChild(s.ownerDocument.createElement("option"))
}

/** The day of `2024-02-29`, counted from 1970. */
private fun dayOf(date: String): Long? {
    val (y, m, d) = date.split('-').mapNotNull { it.toLongOrNull() }.takeIf { it.size == 3 } ?: return null
    val a = if (m <= 2) y - 1 else y
    val era = a.floorDiv(400L)
    val inEra = a - era * 400
    val day = (153 * (m + (if (m > 2) -3 else 9)) + 2) / 5 + d - 1
    return era * 146097 + inEra * 365 + inEra / 4 - inEra / 100 + day - 719468
}

// The parts that need styles and boxes come with their step.
internal fun Behaviours.network() {}
