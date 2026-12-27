@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.compose

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.protocol.FromPage
import io.github.yuroyami.kiteweb.protocol.ToPage
import kotlin.math.min

/**
 * The text of the field that has the focus in the page, for the keyboard of the system. The keyboard changes a copy, and
 * each change goes to the page. The text of the page comes back and counts, but not while the person still types.
 */
internal class Typing(private val send: (ToPage) -> Unit) {
    var value by mutableStateOf(TextFieldValue("")); private set
    private var page: FromPage.Input? = null
    /** When the last change went to the page, in milliseconds. */
    private var changedAt = -10_000L
    var now: () -> Long = { 0L }

    /** The page says what its field holds. False when it has to be looked at again, because the person types. */
    fun take(m: FromPage.Input): Boolean { page = m; return settle() }
    fun settle(): Boolean {
        val m = page ?: return true
        if (!m.isActive) { value = TextFieldValue(""); return true }
        val s = TextRange(m.start.coerceIn(0, m.text.length), m.end.coerceIn(0, m.text.length))
        if (m.text == value.text) { if (value.composition == null && value.selection != s && now() - changedAt > WAIT) value = value.copy(selection = s); return true }
        if (now() - changedAt <= WAIT) return false
        value = TextFieldValue(m.text, s); return true
    }

    /** The keyboard has changed the copy to [new]. */
    fun change(new: TextFieldValue) {
        val old = value; value = new
        if (new.text == old.text && new.composition == old.composition) { if (new.selection != old.selection && new.composition == null) select(new.selection.min, new.selection.max); return }
        changedAt = now()
        val c = new.composition; val o = old.composition
        if (c != null) {
            if (o == null) { val from = min(c.min, old.text.length); val to = (old.text.length - (new.text.length - c.max)).coerceIn(from, old.text.length); if (from != old.selection.min || to != old.selection.max) select(from, to) }
            else if (o.min != c.min) { send(ToPage.Text(old.text.substring(o.min, o.max), false, -1, -1)); select(min(c.min, old.text.length), (old.text.length - (new.text.length - c.max)).coerceIn(min(c.min, old.text.length), old.text.length)) }
            send(ToPage.Text(new.text.substring(c.min, c.max), true, (new.selection.min - c.min).coerceAtLeast(0), (new.selection.max - c.min).coerceAtLeast(0)))
            return
        }
        if (o != null) {
            val after = old.text.length - o.max
            if (new.text.length >= o.min + after && new.text.startsWith(old.text.substring(0, o.min)) && new.text.endsWith(old.text.substring(o.max))) { type(new.text.substring(o.min, new.text.length - after)); return }
            send(ToPage.Text(old.text.substring(o.min, o.max), false, -1, -1))
        }
        val most = min(old.text.length, new.text.length)
        // Text that repeats is ambiguous, and the caret says where the change was.
        var a = 0; val until = min(most, min(old.selection.min, new.selection.min)); while (a < until && old.text[a] == new.text[a]) a++
        var z = 0; while (z < most - a && old.text[old.text.length - 1 - z] == new.text[new.text.length - 1 - z]) z++
        val to = old.text.length - z
        if (a != old.selection.min || to != old.selection.max || o != null) select(a, to)
        val text = new.text.substring(a, new.text.length - z)
        if (text.isEmpty()) { if (to > a) send(ToPage.Edit("delete", "")) } else type(text)
    }
    /** The line break of a keyboard is a key, so that a form can go. */
    private fun type(text: String) {
        if (text == "\n") enter() else send(ToPage.Text(text, false, -1, -1))
    }
    fun enter() { for (d in listOf(true, false)) send(ToPage.Key(d, "Enter", "Enter", 13, 0, false, "")) }
    private fun select(a: Int, b: Int) = send(ToPage.Edit("select", "$a $b"))

    private companion object { const val WAIT = 300L }
}
