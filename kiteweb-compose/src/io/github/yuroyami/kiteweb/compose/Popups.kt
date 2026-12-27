@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.compose

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.host.KiteWebEngine
import io.github.yuroyami.kiteweb.host.KiteWebQuestion
import io.github.yuroyami.kiteweb.host.SiteData
import io.github.yuroyami.kiteweb.protocol.ToPage
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** The colors of everything that stands around a page. */
private class Ink(val ground: Color, val text: Color, val faint: Color, val line: Color, val accent: Color)
@Composable
private fun ink(): Ink = if (isSystemInDarkTheme()) Ink(Color(0xFF26272B), Color(0xFFECECEE), Color(0xFFA5A6AC), Color(0xFF44454B), Color(0xFF8AB4F8)) else Ink(Color.White, Color(0xFF1B1B1F), Color(0xFF63646B), Color(0xFFDCDDE1), Color(0xFF1A62D6))

@Composable
private fun Words(text: String, color: Color, modifier: Modifier = Modifier, size: TextUnit = 15.sp, weight: FontWeight? = null, lines: Int = Int.MAX_VALUE) =
    BasicText(text, modifier, TextStyle(color = color, fontSize = size, fontWeight = weight), maxLines = lines, overflow = TextOverflow.Ellipsis)

@Composable
private fun Press(text: String, color: Color, isEnabled: Boolean = true, onClick: () -> Unit) =
    Words(text, if (isEnabled) color else color.copy(alpha = 0.4f), Modifier.clip(RoundedCornerShape(8.dp)).clickable(enabled = isEnabled, role = Role.Button, onClick = onClick).padding(horizontal = 14.dp, vertical = 12.dp), weight = FontWeight.Medium)

/** The bar above a page of a stranger. It shows whether the way there is encrypted, and always the host. */
@Composable
public fun KiteWebBar(state: KiteWebViewState, modifier: Modifier = Modifier) {
    val i = ink(); val s = state.state
    Column(modifier.fillMaxWidth().background(i.ground)) {
        Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
            Sign("Back", i.text, s.canGoBack, { state.page.back() }) { moveTo(0.62f, 0.2f); lineTo(0.32f, 0.5f); lineTo(0.62f, 0.8f) }
            Lock(s.isEncrypted, if (s.isEncrypted) i.faint else Color(0xFFD93025))
            Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                // The end of a host says who owns it, so a long one loses its beginning.
                Words(shortHost(s.host), i.text, lines = 1, weight = FontWeight.Medium)
                if (!s.isEncrypted) Words("Not encrypted", Color(0xFFD93025), size = 11.sp, lines = 1)
                else if (state.page.namesAppleRule) Words("Debug: see App Review rule 2.5.6, set foreignOnIos", i.faint, size = 11.sp, lines = 1)
            }
            if (s.isLoading) Sign("Stop", i.text, true, { state.page.stop() }) { moveTo(0.3f, 0.3f); lineTo(0.7f, 0.7f); moveTo(0.7f, 0.3f); lineTo(0.3f, 0.7f) }
            else Sign("Reload", i.text, true, { state.page.reload() }) { addArc(androidx.compose.ui.geometry.Rect(0.24f, 0.24f, 0.76f, 0.76f), -30f, 290f); moveTo(0.76f, 0.2f); lineTo(0.76f, 0.4f); lineTo(0.56f, 0.4f) }
        }
        Spacer(Modifier.fillMaxWidth().height(1.dp).background(i.line))
    }
}

/**
 * A window that a page opened, as a sheet above that page. It has a line of its own to close it, and below that the page with
 * its bar. The two pages can talk to each other, which a sign-in at another site needs.
 */
@Composable
public fun KiteWebWindow(state: KiteWebViewState, modifier: Modifier = Modifier, options: KiteWebViewOptions = KiteWebViewOptions()) {
    val i = ink(); val s = state.state
    PageBack(true) { state.page.close() }
    Column(modifier.fillMaxSize().background(Color(0x66000000)).clickable(null, null) { state.page.close() }.padding(top = 16.dp)) {
        Column(Modifier.fillMaxSize().clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)).background(i.ground).clickable(null, null) {}) {
            Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically) {
                Words(s.title.ifEmpty { shortHost(s.host) }, i.text, Modifier.weight(1f).padding(horizontal = 16.dp), lines = 1, weight = FontWeight.Medium)
                Sign("Close", i.text, true, { state.page.close() }) { moveTo(0.3f, 0.3f); lineTo(0.7f, 0.7f); moveTo(0.7f, 0.3f); lineTo(0.3f, 0.7f) }
            }
            KiteWebView(state, Modifier.fillMaxWidth().weight(1f), options)
        }
    }
}
internal fun shortHost(h: String): String = if (h.length <= 40) h else "…" + h.takeLast(39)

@Composable
private fun Sign(name: String, color: Color, isEnabled: Boolean, onClick: () -> Unit, shape: Path.() -> Unit) = Spacer(
    Modifier.size(44.dp).clip(CircleShape).clickable(enabled = isEnabled, role = Role.Button, onClick = onClick).semantics { contentDescription = name }.drawBehind {
        val p = Path().apply(shape); val m = Matrix(); m.scale(size.width * 0.5f, size.height * 0.5f); p.transform(m); p.translate(Offset(size.width * 0.25f, size.height * 0.25f))
        drawPath(p, if (isEnabled) color else color.copy(alpha = 0.3f), style = androidx.compose.ui.graphics.drawscope.Stroke(1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    },
)
@Composable
private fun Lock(isClosed: Boolean, color: Color) = Spacer(Modifier.size(16.dp).semantics { contentDescription = if (isClosed) "Encrypted" else "Not encrypted" }.drawBehind {
    val w = size.width; drawRoundRect(color, Offset(w * 0.18f, w * 0.45f), androidx.compose.ui.geometry.Size(w * 0.64f, w * 0.47f), androidx.compose.ui.geometry.CornerRadius(w * 0.08f))
    drawArc(color, 180f, if (isClosed) 180f else 130f, false, Offset(w * 0.3f, w * 0.12f), androidx.compose.ui.geometry.Size(w * 0.4f, w * 0.6f), style = androidx.compose.ui.graphics.drawscope.Stroke(w * 0.1f))
})

// ---- Questions ----

/**
 * What KiteWeb shows when a page asks something. An app that shows some questions itself gives the others to this one.
 *
 * [save] takes a file that the page gives, and [files] lets the person choose some. Without them the view can only say no,
 * since only the app knows where its files belong.
 */
@Composable
public fun KiteWebQuestionPopup(question: KiteWebQuestion, save: ((KiteWebQuestion.Download) -> Unit)? = null, files: ((KiteWebQuestion.Files) -> Unit)? = null) {
    when (question) {
        is KiteWebQuestion.Dialog -> {
            var text by remember(question) { mutableStateOf(question.value) }
            val isPrompt = question.kind == KiteWebQuestion.Dialog.Kind.Prompt
            Sheet(question, question.text, "OK", { question.accept(text) }, if (question.kind == KiteWebQuestion.Dialog.Kind.Alert) null else "Cancel") { if (isPrompt) Field(text) { text = it } }
        }
        is KiteWebQuestion.Download -> {
            val size = question.size?.let { " (${sizeText(it)})" }.orEmpty()
            Sheet(question, if (save != null) "Keep the file ${question.name}$size?" else "The file ${question.name}$size cannot be kept, because this app does not take files.", if (save != null) "Keep" else null, { save?.invoke(question) }, if (save != null) "Cancel" else "Close")
        }
        is KiteWebQuestion.NoEncryption -> Sheet(question, "This page has no encryption. Others in the network can read and change what you see and what you enter.", "Open anyway", { question.accept() }, "Go back", isRisky = true)
        is KiteWebQuestion.OtherApp -> Sheet(question, "Open another app for this address?\n${question.url.take(200)}", "Open", { question.accept() }, "Cancel")
        is KiteWebQuestion.TooSlow -> Sheet(question, "This page does not react.", "Stop its scripts", { question.stopScripts() }, "Wait")
        is KiteWebQuestion.Pick -> Pick(question)
        is KiteWebQuestion.Files -> if (files != null) LaunchedEffect(question) { files(question) } else Sheet(question, "This app does not give files to pages.", null, {}, "Close")
    }
}
internal fun sizeText(n: Long): String = when { n < 1000 -> "$n B"; n < 1_000_000 -> "${n / 1000} kB"; n < 1_000_000_000 -> "${n / 100_000 / 10.0} MB"; else -> "${n / 100_000_000 / 10.0} GB" }

@Composable
private fun Card(onDismiss: () -> Unit, content: @Composable ColumnScope.(Ink) -> Unit) {
    val i = ink()
    Dialog(onDismissRequest = onDismiss) { Column(Modifier.widthIn(280.dp, 420.dp).heightIn(max = 520.dp).shadow(12.dp, RoundedCornerShape(16.dp)).background(i.ground, RoundedCornerShape(16.dp)).padding(8.dp)) { content(i) } }
}
@Composable
private fun Sheet(q: KiteWebQuestion, text: String, yes: String?, onYes: () -> Unit, no: String?, isRisky: Boolean = false, content: @Composable () -> Unit = {}) = Card({ q.refuse() }) { i ->
    // The host says who asks, so a page cannot speak for the app.
    Words("${shortHost(q.host)} says", i.faint, Modifier.padding(12.dp, 12.dp, 12.dp, 4.dp), 13.sp)
    Words(text.take(5000), i.text, Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(12.dp, 4.dp))
    content()
    Row(Modifier.align(Alignment.End)) { if (no != null) Press(no, i.accent) { q.refuse() }; if (yes != null) Press(yes, if (isRisky) Color(0xFFD93025) else i.accent, onClick = onYes) }
}
@Composable
private fun Field(value: String, onChange: (String) -> Unit) {
    val i = ink(); val f = remember { FocusRequester() }
    BasicTextField(value, onChange, Modifier.fillMaxWidth().padding(12.dp, 6.dp).border(1.dp, i.line, RoundedCornerShape(8.dp)).padding(10.dp).focusRequester(f), textStyle = TextStyle(color = i.text, fontSize = 15.sp), singleLine = true, cursorBrush = SolidColor(i.accent))
    LaunchedEffect(Unit) { runCatching { f.requestFocus() } }
}

@Composable
private fun Pick(q: KiteWebQuestion.Pick) {
    if (q.kind == "select") { Card({ q.refuse() }) { i ->
        LazyColumn(state = rememberLazyListState((q.entries.indexOfFirst { it.isSelected } - 2).coerceAtLeast(0))) {
            itemsIndexed(q.entries) { n, e ->
                if (e.group != null && q.entries.getOrNull(n - 1)?.group != e.group) Words(e.group!!, i.faint, Modifier.padding(12.dp, 10.dp, 12.dp, 4.dp), 13.sp, FontWeight.Bold)
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).selectable(e.isSelected, enabled = !e.isDisabled, role = Role.RadioButton) { q.accept(e) }.background(if (e.isSelected) i.accent.copy(alpha = 0.15f) else Color.Transparent).padding(if (e.group != null) 24.dp else 12.dp, 12.dp, 12.dp, 12.dp)) {
                    Words(e.text.ifEmpty { " " }, if (e.isDisabled) i.faint else i.text)
                }
            }
        }
    }; return }
    var value by remember(q) { mutableStateOf(q.value) }
    Card({ q.refuse() }) { i ->
        when (q.kind) {
            "date", "datetime-local" -> Calendar(value, i) { d -> value = if (q.kind == "date") d else d + "T" + value.substringAfter('T', "12:00") }
            "color" -> Colors(value, i) { value = it }
        }
        if (q.kind == "datetime-local") Field(value.substringAfter('T', "")) { value = value.substringBefore('T').ifEmpty { "2026-01-01" } + "T" + it } else if (q.kind != "date") Field(value) { value = it }
        val isGood = isGoodValue(q.kind, value)
        Row(Modifier.align(Alignment.End)) { Press("Clear", i.accent, q.kind != "color") { q.accept("") }; Press("Cancel", i.accent) { q.refuse() }; Press("OK", i.accent, isGood) { q.accept(value) } }
    }
}
/** Whether [v] is what a field of this [kind] takes, as HTML writes it. */
internal fun isGoodValue(kind: String, v: String): Boolean {
    fun date(s: String): Boolean { val m = Regex("(\\d{4,6})-(\\d\\d)-(\\d\\d)").matchEntire(s) ?: return false; val (y, mo, d) = m.destructured; return mo.toInt() in 1..12 && d.toInt() in 1..Days.inMonth(y.toInt(), mo.toInt()) }
    fun time(s: String): Boolean { val m = Regex("(\\d\\d):(\\d\\d)(:\\d\\d(\\.\\d{1,3})?)?").matchEntire(s) ?: return false; return m.groupValues[1].toInt() < 24 && m.groupValues[2].toInt() < 60 }
    return when (kind) {
        "date" -> date(v); "time" -> time(v); "datetime-local" -> date(v.substringBefore('T')) && time(v.substringAfter('T', ""))
        "month" -> Regex("\\d{4,6}-(0[1-9]|1[0-2])").matches(v); "week" -> Regex("\\d{4,6}-W(0[1-9]|[1-4]\\d|5[0-3])").matches(v); "color" -> Regex("#[0-9a-fA-F]{6}").matches(v); else -> true
    }
}
internal object Days {
    fun isLeap(y: Int) = y % 4 == 0 && (y % 100 != 0 || y % 400 == 0)
    fun inMonth(y: Int, m: Int) = when (m) { 2 -> if (isLeap(y)) 29 else 28; 4, 6, 9, 11 -> 30; else -> 31 }
    /** Monday is 0. */
    fun weekday(y: Int, m: Int, d: Int): Int { val t = intArrayOf(0, 3, 2, 5, 0, 3, 5, 1, 4, 6, 2, 4); val z = if (m < 3) y - 1 else y; return ((z + z / 4 - z / 100 + z / 400 + t[m - 1] + d) % 7 + 6) % 7 }
}
private val MONTHS = listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")
@Composable
private fun Calendar(value: String, i: Ink, onPick: (String) -> Unit) {
    val chosen = Regex("(\\d{4,6})-(\\d\\d)-(\\d\\d)").find(value)?.destructured?.let { (y, m, d) -> Triple(y.toInt(), m.toInt().coerceIn(1, 12), d.toInt()) }
    var at by remember { mutableStateOf(chosen?.let { it.first * 12 + it.second - 1 } ?: (today() * 12 / 365.2425 + 1970 * 12).toInt()) }
    val y = at / 12; val m = at % 12 + 1
    fun two(n: Int) = n.toString().padStart(2, '0')
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Row { Press("«", i.accent) { at = (at - 12).coerceAtLeast(12) }; Press("‹", i.accent) { at = (at - 1).coerceAtLeast(12) } }
        Words("${MONTHS[m - 1]} $y", i.text, weight = FontWeight.Medium)
        Row { Press("›", i.accent) { at++ }; Press("»", i.accent) { at += 12 } }
    }
    val before = Days.weekday(y, m, 1); val count = Days.inMonth(y, m)
    for (week in 0 until (before + count + 6) / 7) Row(Modifier.fillMaxWidth()) { for (day in 0..6) {
        val d = week * 7 + day - before + 1; val isIn = d in 1..count; val isChosen = chosen == Triple(y, m, d)
        Box(Modifier.weight(1f).height(40.dp).clip(CircleShape).background(if (isChosen) i.accent else Color.Transparent).then(if (isIn) Modifier.clickable { onPick("${y.toString().padStart(4, '0')}-${two(m)}-${two(d)}") } else Modifier), contentAlignment = Alignment.Center) { if (isIn) Words("$d", if (isChosen) i.ground else i.text) }
    } }
}
@OptIn(kotlin.time.ExperimentalTime::class)
private fun today(): Double = kotlin.time.Clock.System.now().epochSeconds / 86400.0
private val SWATCHES = listOf("#000000", "#5f6368", "#9aa0a6", "#dadce0", "#ffffff", "#d93025", "#f29900", "#fdd663", "#1e8e3e", "#81c995", "#1a73e8", "#8ab4f8", "#9334e6", "#d7aefb", "#e52592", "#795548")
@Composable
private fun Colors(value: String, i: Ink, onPick: (String) -> Unit) {
    for (row in SWATCHES.chunked(8)) Row(Modifier.fillMaxWidth().padding(8.dp, 4.dp)) { for (c in row) Box(Modifier.weight(1f).aspectRatio(1f).padding(3.dp).clip(CircleShape).background(Color(0xFF000000 or c.drop(1).toLong(16))).border(if (c.equals(value, true)) 3.dp else 1.dp, if (c.equals(value, true)) i.accent else i.line, CircleShape).clickable(role = Role.Button) { onPick(c) }.semantics { contentDescription = c }) }
}

// ---- What sites keep ----

/**
 * Lists the sites that keep data on this device, the last visited first, and lets the person delete the data of one or of all.
 * It is a dialog, which [onClose] takes away. Pages of the app itself are not in the list unless [withOwn] says so.
 */
@Composable
public fun KiteWebSitesPopup(web: KiteWebEngine, withOwn: Boolean = false, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var sites by remember(web) { mutableStateOf<List<SiteData>?>(null) }
    var asksAll by remember { mutableStateOf(false) }
    suspend fun read() { sites = web.sites().filter { withOwn || it.isForeign } }
    LaunchedEffect(web, withOwn) { read() }
    Card(onClose) { i ->
        val list = sites
        Words("Data of sites", i.text, Modifier.padding(12.dp, 12.dp, 12.dp, 4.dp).semantics { heading() }, 17.sp, FontWeight.Medium)
        if (list != null && list.isEmpty()) Words("No site keeps data here.", i.faint, Modifier.padding(12.dp))
        LazyColumn(Modifier.weight(1f, fill = false)) { items(list.orEmpty(), key = { it.site }) { s ->
            Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Words(shortHost(s.site.substringAfter("://")), i.text, lines = 1)
                    Words(if (s.bytes > 0) sizeText(s.bytes) else "Nothing yet", i.faint, size = 13.sp, lines = 1)
                }
                Box(Modifier.semantics { contentDescription = "Delete the data of ${s.site.substringAfter("://")}" }) { Press("Delete", Color(0xFFD93025)) { scope.launch { web.clear(s.site); read() } } }
            }
        } }
        Row(Modifier.align(Alignment.End)) {
            val isAny = !list.isNullOrEmpty()
            if (isAny) Press(if (asksAll) "Really delete all" else "Delete all", Color(0xFFD93025)) {
                if (!asksAll) asksAll = true else { asksAll = false; scope.launch { if (withOwn) web.clearAll() else for (s in list!!) web.clear(s.site); read() } }
            }
            Press("Close", i.accent, onClick = onClose)
        }
    }
}

// ---- Selection ----

/** The two drops at the ends of a selection, or the one below a caret. */
@Composable
internal fun Handles(stage: Stage) {
    val m = stage.marks ?: return
    if (m.isCaret && !m.isEditable) return
    Handle(stage, false); if (!m.isCaret) Handle(stage, true)
}
@Composable
private fun Handle(stage: Stage, isStart: Boolean) {
    val c = ink().accent; val radius = 9.dp
    val end = { val m = stage.marks; if (m == null) Offset.Zero else if (isStart) placed(stage, m, m.boxes.first()).bottomLeft else placed(stage, m, m.boxes.last()).let { if (m.isCaret) it.bottomLeft else it.bottomRight } }
    Box(Modifier.at { w, _, _, _ -> stage.moves; val p = end(); IntOffset((p.x - w / 2f).roundToInt(), p.y.roundToInt()) }.size(36.dp).pointerInput(stage, isStart) {
        var at = Offset.Zero
        detectDragGestures(onDragStart = { at = end() }) { change, d -> change.consume(); at += d; val p = stage.toCss(at - Offset(0f, 6.dp.toPx())); stage.page.send(ToPage.Edit("handle", "${if (isStart) 0 else 1} ${p.x} ${p.y}")) }
    }.semantics { contentDescription = if (isStart) "Start of the selection" else "End of the selection" }.drawBehind { drawCircle(c, radius.toPx(), Offset(size.width / 2, radius.toPx())) })
}

/** Copy, paste and what can be done with a link. */
@Composable
internal fun PageMenu(stage: Stage, isFinger: Boolean, onCommand: (String) -> Unit) {
    val menu = stage.menu ?: return; val m = stage.marks; val i = ink()
    fun done() { stage.menu = null }
    val hasText = m != null && !m.isCaret
    val list = buildList<Pair<String, () -> Unit>> {
        if (menu.link.isNotEmpty()) { add("Open" to { stage.page.load(menu.link) }); add("Copy address" to { stage.onClipboard(menu.link) }) }
        if (menu.picture.isNotEmpty() && !menu.picture.startsWith("data:")) add("Copy address of picture" to { stage.onClipboard(menu.picture) })
        if (hasText) { if (menu.isEditable) add("Cut" to { onCommand("cut") }); add("Copy" to { onCommand("copy") }) }
        if (menu.isEditable) add("Paste" to { onCommand("paste") })
        add("Select all" to { onCommand("selectAll") })
    }
    val place = Modifier.at { w, h, vw, vh ->
        stage.moves
        val gap = 8; val b = if (hasText && isFinger) placed(stage, m!!, m.boxes.first()) else null
        val p = stage.toView(Offset(menu.x, menu.y))
        val x = if (isFinger) p.x - w / 2f else p.x; val above = (b?.top ?: p.y) - h - gap * 2
        val y = if (!isFinger) (if (p.y + h > vh) p.y - h else p.y) else if (above >= 0) above else (if (hasText) placed(stage, m!!, m.boxes.last()).bottom else p.y) + 48
        IntOffset(x.roundToInt().coerceIn(0, maxOf(0, vw - w)), y.roundToInt().coerceIn(0, maxOf(0, vh - h)))
    }.shadow(6.dp, RoundedCornerShape(10.dp)).background(i.ground, RoundedCornerShape(10.dp))
    if (isFinger && menu.link.isEmpty()) Row(place.horizontalScroll(rememberScrollState())) { for ((n, f) in list) Press(n, i.text) { f(); done() } }
    else Column(place.width(IntrinsicSize.Max)) { for ((n, f) in list) Words(n, i.text, Modifier.fillMaxWidth().clickable { f(); done() }.padding(16.dp, if (isFinger) 13.dp else 8.dp)) }
}
