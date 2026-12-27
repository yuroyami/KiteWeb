@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.compose

import androidx.compose.ui.input.key.*
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.protocol.ToPage

/** The names of the keys in `KeyboardEvent`. */
internal object Keys {
    private class Name(val key: String, val code: String, val number: Int)
    private val named: Map<Key, Name> = buildMap {
        fun k(k: Key, key: String, number: Int, code: String = key) { put(k, Name(key, code, number)) }
        k(Key.Enter, "Enter", 13); k(Key.NumPadEnter, "Enter", 13, "NumpadEnter"); k(Key.Tab, "Tab", 9); k(Key.Backspace, "Backspace", 8); k(Key.Delete, "Delete", 46); k(Key.Escape, "Escape", 27)
        k(Key.DirectionLeft, "ArrowLeft", 37); k(Key.DirectionUp, "ArrowUp", 38); k(Key.DirectionRight, "ArrowRight", 39); k(Key.DirectionDown, "ArrowDown", 40)
        k(Key.MoveHome, "Home", 36); k(Key.MoveEnd, "End", 35); k(Key.PageUp, "PageUp", 33); k(Key.PageDown, "PageDown", 34); k(Key.Insert, "Insert", 45); k(Key.CapsLock, "CapsLock", 20)
        k(Key.ShiftLeft, "Shift", 16, "ShiftLeft"); k(Key.ShiftRight, "Shift", 16, "ShiftRight"); k(Key.CtrlLeft, "Control", 17, "ControlLeft"); k(Key.CtrlRight, "Control", 17, "ControlRight")
        k(Key.AltLeft, "Alt", 18, "AltLeft"); k(Key.AltRight, "Alt", 18, "AltRight"); k(Key.MetaLeft, "Meta", 91, "MetaLeft"); k(Key.MetaRight, "Meta", 92, "MetaRight")
        for ((i, f) in listOf(Key.F1, Key.F2, Key.F3, Key.F4, Key.F5, Key.F6, Key.F7, Key.F8, Key.F9, Key.F10, Key.F11, Key.F12).withIndex()) k(f, "F${i + 1}", 112 + i)
    }
    private val codes: Map<Key, Pair<String, Int>> = buildMap {
        val letters = listOf(Key.A, Key.B, Key.C, Key.D, Key.E, Key.F, Key.G, Key.H, Key.I, Key.J, Key.K, Key.L, Key.M, Key.N, Key.O, Key.P, Key.Q, Key.R, Key.S, Key.T, Key.U, Key.V, Key.W, Key.X, Key.Y, Key.Z)
        for ((i, l) in letters.withIndex()) put(l, "Key${'A' + i}" to 65 + i)
        for ((i, d) in listOf(Key.Zero, Key.One, Key.Two, Key.Three, Key.Four, Key.Five, Key.Six, Key.Seven, Key.Eight, Key.Nine).withIndex()) put(d, "Digit$i" to 48 + i)
        for ((i, d) in listOf(Key.NumPad0, Key.NumPad1, Key.NumPad2, Key.NumPad3, Key.NumPad4, Key.NumPad5, Key.NumPad6, Key.NumPad7, Key.NumPad8, Key.NumPad9).withIndex()) put(d, "Numpad$i" to 96 + i)
        put(Key.Spacebar, "Space" to 32); put(Key.Minus, "Minus" to 189); put(Key.Equals, "Equal" to 187); put(Key.LeftBracket, "BracketLeft" to 219); put(Key.RightBracket, "BracketRight" to 221)
        put(Key.Backslash, "Backslash" to 220); put(Key.Semicolon, "Semicolon" to 186); put(Key.Apostrophe, "Quote" to 222); put(Key.Grave, "Backquote" to 192); put(Key.Comma, "Comma" to 188); put(Key.Period, "Period" to 190); put(Key.Slash, "Slash" to 191)
        put(Key.NumPadAdd, "NumpadAdd" to 107); put(Key.NumPadSubtract, "NumpadSubtract" to 109); put(Key.NumPadMultiply, "NumpadMultiply" to 106); put(Key.NumPadDivide, "NumpadDivide" to 111); put(Key.NumPadDot, "NumpadDecimal" to 110)
    }
    private val held = HashSet<Key>()

    /** What the page hears of [e], or null for a key that belongs to the system. */
    fun message(e: KeyEvent): ToPage.Key? {
        val isDown = when (e.type) { KeyEventType.KeyDown -> true; KeyEventType.KeyUp -> false; else -> return null }
        val m = (if (e.isShiftPressed) 1 else 0) or (if (e.isCtrlPressed) 2 else 0) or (if (e.isAltPressed) 4 else 0) or (if (e.isMetaPressed) 8 else 0)
        val repeats = if (isDown) !held.add(e.key) else { held.remove(e.key); false }
        named[e.key]?.let { return ToPage.Key(isDown, it.key, it.code, it.number, m, repeats, "") }
        val c = codes[e.key]
        val u = e.utf16CodePoint
        val typed = if (u in 32..0x10FFFF && u != 127 && u !in 0xD800..0xF8FF && u != 0xFFFF) text(u) else null
        if (c == null && typed == null) return null
        // With a command key the character can be a control one, so the name comes from the key.
        val plain = when { c == null -> null; c.first.startsWith("Key") -> c.first.last().let { if (e.isShiftPressed) it else it.lowercaseChar() }.toString(); c.first.startsWith("Digit") || c.first == "Space" -> if (c.first == "Space") " " else c.first.last().toString(); else -> null }
        val key = typed ?: plain ?: return null
        val types = isDown && typed != null && (!e.isCtrlPressed || e.isAltPressed) && !e.isMetaPressed
        return ToPage.Key(isDown, key, c?.first.orEmpty(), c?.second ?: 0, m, repeats, if (types) typed else "")
    }
    private fun text(u: Int): String = if (u < 0x10000) u.toChar().toString() else { val v = u - 0x10000; charArrayOf((0xD800 + (v shr 10)).toChar(), (0xDC00 + (v and 1023)).toChar()).concatToString() }
}
