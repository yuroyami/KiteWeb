@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.compose

import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.Constraints
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.protocol.ToPage
import kotlinx.serialization.json.*
import kotlin.math.max
import kotlin.math.roundToInt

/** What a screen reader can read near the visible part. The boxes are where they were when the page stood at [at]. */
internal class Heard(val at: Offset, val all: List<Item>) {
    @Immutable
    data class Item(val id: Int, val role: String, val name: String, val description: String, val value: String?, val words: Set<String>, val level: Int, val range: List<Float>?, val isFixed: Boolean, val box: Rect)

    companion object {
        fun of(json: String): Heard? = runCatching {
            val o = Json.parseToJsonElement(json).jsonObject
            fun JsonObject.text(n: String) = this[n]?.jsonPrimitive?.content
            Heard(Offset(o["x"]!!.jsonPrimitive.float, o["y"]!!.jsonPrimitive.float), o["all"]!!.jsonArray.map { e ->
                val i = e.jsonObject; val b = i["box"]!!.jsonArray.map { it.jsonPrimitive.float }
                Item(i["id"]!!.jsonPrimitive.int, i.text("role")!!, i.text("name").orEmpty(), i.text("description").orEmpty(), i.text("value"), i.text("is")?.split(' ')?.toSet().orEmpty(), i["level"]?.jsonPrimitive?.int ?: 0,
                    i["range"]?.jsonArray?.map { it.jsonPrimitive.float }, i["fixed"] != null, Rect(b[0], b[1], b[0] + b[2], b[1] + b[3]))
            }.distinctBy { it.id })
        }.getOrNull()
    }
}

/** One light node for each thing that can be read, where the page draws it. */
@Composable
internal fun Readings(stage: Stage) {
    val heard = stage.heard ?: return
    Layout(content = { heard.all.forEachIndexed { n, i -> key(i.id) { Spacer(Modifier.semantics { describe(stage, i, n) }) } } }) { all, c ->
        stage.moves
        val h = stage.heard ?: heard
        val boxes = h.all.map { i -> if (i.isFixed) Rect(stage.toView(i.box.topLeft), stage.toView(i.box.bottomRight)) else { val d = h.at - stage.offsetOf(0); Rect(stage.toView(i.box.topLeft + d), stage.toView(i.box.bottomRight + d)) } }
        // A screen reader passes over what has no size.
        val placed = all.mapIndexed { n, m -> val b = boxes.getOrNull(n) ?: Rect.Zero; m.measure(Constraints.fixed(max(1, b.width.roundToInt()).coerceAtMost(1 shl 15), max(1, b.height.roundToInt()).coerceAtMost(1 shl 15))) }
        layout(c.maxWidth, c.maxHeight) { placed.forEachIndexed { n, p -> val b = boxes.getOrNull(n) ?: return@forEachIndexed; p.place(b.left.roundToInt(), b.top.roundToInt()) } }
    }
}

private fun SemanticsPropertyReceiver.describe(stage: Stage, i: Heard.Item, order: Int) {
    fun act(kind: String, text: String = ""): Boolean { stage.page.send(ToPage.Act(i.id, kind, text)); return true }
    val w = i.words
    traversalIndex = order.toFloat()
    when {
        // Android tells links by what is in their text.
        i.role == "link" || i.role.startsWith("doc-") && i.role.endsWith("ref") -> text = buildAnnotatedString { withLink(LinkAnnotation.Clickable("page") { act("click") }) { append(i.name) } }
        i.role == "text" || i.role == "heading" -> text = AnnotatedString(i.name)
        i.name.isNotEmpty() -> contentDescription = i.name
    }
    if (i.level > 0) heading()
    if ("polite" in w) liveRegion = LiveRegionMode.Polite else if ("assertive" in w) liveRegion = LiveRegionMode.Assertive
    when (i.role) {
        "button" -> role = Role.Button
        "checkbox", "menuitemcheckbox" -> role = Role.Checkbox
        "switch" -> role = Role.Switch
        "radio", "menuitemradio" -> role = Role.RadioButton
        "tab" -> role = Role.Tab
        "image", "math", "graphics-symbol" -> role = Role.Image
        "combobox", "listbox" -> if ("field" !in w) role = Role.DropdownList
        "menuitem", "option", "treeitem" -> role = Role.Button
    }
    val more = listOfNotNull(i.value?.takeIf { it.isNotEmpty() && "field" !in w }, i.description.takeIf { it.isNotEmpty() })
    if (more.isNotEmpty()) stateDescription = more.joinToString(", ")
    if ("disabled" in w) disabled()
    if (i.role == "radio" || i.role == "menuitemradio") selected = "checked" in w
    else if ("checked" in w) toggleableState = ToggleableState.On else if ("unchecked" in w) toggleableState = ToggleableState.Off else if ("mixed" in w) toggleableState = ToggleableState.Indeterminate
    if ("selected" in w) selected = true else if ("unselected" in w) selected = false
    if ("focused" in w) focused = true
    if ("password" in w) password()
    if ("invalid" in w) error(i.description)
    if ("disabled" in w || i.id < 0) return
    if ("collapsed" in w) expand { act("click") } else if ("expanded" in w) collapse { act("click") }
    i.range?.let { r ->
        progressBarRangeInfo = ProgressBarRangeInfo(r[2], r[0]..max(r[0], r[1]))
        if ("moves" in w) setProgress { act("value", it.toString()) }
    }
    if ("field" in w) {
        editableText = AnnotatedString(i.value.orEmpty()); isEditable = "readonly" !in w
        if ("readonly" !in w) setText { act("text", it.text) }
        requestFocus { act("focus") }
    }
    if (i.role !in STILL) onClick { act("click") }
}
private val STILL = setOf("text", "heading", "image", "math", "graphics-symbol", "progressbar", "meter")

/** The page as a whole: it scrolls, and what is in it is read in the order of the page. */
internal fun SemanticsPropertyReceiver.pageSemantics(stage: Stage) {
    isTraversalGroup = true
    verticalScrollAxisRange = ScrollAxisRange({ stage.moves; stage.offsetOf(0).y * stage.scale }, { stage.moves; stage.highest * stage.scale })
    scrollBy { x, y -> stage.scroll(listOf(0), Offset(-x, -y)) != Offset.Zero }
}
