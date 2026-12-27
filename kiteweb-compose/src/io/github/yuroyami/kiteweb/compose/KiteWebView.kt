@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.compose

import androidx.compose.animation.rememberSplineBasedDecay
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollDispatcher
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.host.*
import io.github.yuroyami.kiteweb.protocol.FromPage
import io.github.yuroyami.kiteweb.protocol.SceneItem
import io.github.yuroyami.kiteweb.protocol.ToPage
import kotlinx.coroutines.delay
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.time.TimeSource

/**
 * A page together with where its view stands. The [page] has all that an app can do with it: `load`, `back`, `on(address)`
 * for functions and scripts, `onNavigate`, `questions` and more.
 */
@Stable
public class KiteWebViewState(public val page: KiteWebPage) {
    internal val stage = Stage(page)
    private val shownState = mutableStateOf(page.state.value)
    /** Address, title, progress and history of the page. Reading it in a composable draws that again after a change. */
    public val state: PageState get() = shownState.value
    internal suspend fun follow() { page.state.collect { shownState.value = it } }
}

/**
 * A page of [web] that opens [url], and closes when it leaves the composition. [prepare] runs once before the page loads.
 * That is the place for `on("app://shop") { expose(...) }` and `onNavigate`.
 */
@Composable
public fun rememberKiteWebViewState(web: KiteWebEngine, url: String? = null, prepare: KiteWebPage.() -> Unit = {}): KiteWebViewState {
    val state = remember(web) { KiteWebViewState(web.newPage().apply(prepare)) }
    DisposableEffect(state) { onDispose { state.page.close() } }
    LaunchedEffect(state, url) { if (url != null) state.page.load(url) }
    return state
}

/** What a [KiteWebView] does around its page. */
@Immutable
public class KiteWebViewOptions(
    /** Whether the back gesture goes back in the page while that has a history. */
    public val takesBack: Boolean = true,
    /** Whether the text size that the person has chosen for the phone counts for the text of pages too. */
    public val scalesText: Boolean = true,
    /** Shows something that the page asks, such as an alert or a list to choose from. [KiteWebQuestionPopup] is what KiteWeb has for all of them. */
    public val question: @Composable (KiteWebQuestion) -> Unit = { KiteWebQuestionPopup(it) },
    /** Stands above a page of a stranger, and has to show its host. */
    public val bar: @Composable (KiteWebViewState) -> Unit = { KiteWebBar(it) },
    /** Shows a window that the page opened after a tap, for a payment or a sign-in, above the page. `page.close()` ends it. */
    public val window: @Composable (KiteWebViewState) -> Unit = { KiteWebWindow(it) },
    /** Shows the page, which is the second value, while an element of it fills the screen, such as a video. [KiteWebFullscreen] is what KiteWeb has. */
    public val fullscreen: @Composable (KiteWebViewState, @Composable () -> Unit) -> Unit = { state, page -> KiteWebFullscreen(state, page) },
)

/**
 * Shows the page of [state].
 *
 * One CSS pixel is one dp. Where the parent gives no limit to the height, as in a column that scrolls, the view is as high
 * as its page. A page that belongs to a stranger has a bar with its host above it, which an app can replace but not leave out.
 *
 * [content] puts composables of the app into its own pages:
 * ```
 * KiteWebView(state) { on("app://shop") { element("#map") { StoreMap() } } }
 * ```
 */
@Composable
public fun KiteWebView(state: KiteWebViewState, modifier: Modifier = Modifier, options: KiteWebViewOptions = remember { KiteWebViewOptions() }, content: KiteWebContent.() -> Unit = {}) {
    LaunchedEffect(state) { state.follow() }
    val fills = KiteWebContent().apply(content).fills
    val chosen = fills.map { it.address to it.selector }
    LaunchedEffect(state, chosen) { state.page.fill(chosen) }
    val isForeign = state.state.isForeign
    val windows by state.page.windows.collectAsState()
    val highest = LocalWindowInfo.current.containerSize.height
    val latest = rememberUpdatedState(fills); val chosenOptions = rememberUpdatedState(options)
    // The page moves to the window that fills the screen and back with all that it holds.
    val body = remember(state) { movableContentOf { Page(state, Modifier, chosenOptions.value, latest.value) } }
    val isFull = state.stage.isFull; val room = remember(state) { intArrayOf(0, 0) }
    // The bar first, and the page takes what is left. A column cannot do that when nothing limits its height.
    Layout(contents = listOf({ if (isForeign) options.bar(state) }, { if (!isFull) body() }, { for (w in windows) key(w) { options.window(remember { KiteWebViewState(w) }) } }), modifier = modifier) { (bar, page, sheets), c ->
        val top = bar.map { it.measure(c.copy(minHeight = 0)) }; val h = top.sumOf { it.height }
        val body = page.map { it.measure(Constraints(c.minWidth, c.maxWidth, (c.minHeight - h).coerceAtLeast(0), if (c.hasBoundedHeight) (c.maxHeight - h).coerceAtLeast(0) else Constraints.Infinity)) }
        // Its place stays while it is away.
        if (body.isNotEmpty()) { room[0] = body.maxOf { it.width }; room[1] = body.sumOf { it.height } }
        val width = c.constrainWidth(room[0]); val height = h + room[1]
        val over = sheets.map { it.measure(Constraints.fixed(width, if (c.hasBoundedHeight || highest <= 0) height else minOf(height, highest))) }
        layout(width, height) { var y = 0; for (p in top + body) { p.place(0, y); y += p.height }; for (p in over) p.place(0, 0) }
    }
    if (isFull) options.fullscreen(state, body)
    val questions by state.page.questions.collectAsState()
    questions.firstOrNull()?.let { q -> key(q) { options.question(q) } }
}

/**
 * A window as large as the screen for a page of which an element wants that. The back gesture and Escape leave it. The page
 * of a stranger says at the beginning whose it is, so that it cannot pass for something else.
 */
@Composable
public fun KiteWebFullscreen(state: KiteWebViewState, page: @Composable () -> Unit) {
    fun leave() = state.page.send(ToPage.Edit("leaveFullscreen", ""))
    Dialog(::leave, DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = false, usePlatformDefaultWidth = false)) {
        HideSystemBars()
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            page()
            if (state.state.isForeign) {
                var isNew by remember { mutableStateOf(true) }
                LaunchedEffect(Unit) { delay(4000); isNew = false }
                if (isNew) KiteWebBar(state)
            }
        }
    }
}

/** The page in a frame. What it asks stands on its own, with its host. */
@Composable
private fun Frame(state: KiteWebViewState, options: KiteWebViewOptions) {
    LaunchedEffect(state) { state.follow() }
    val latest = rememberUpdatedState(options); val body = remember(state) { movableContentOf { Page(state, Modifier, latest.value, emptyList()) } }
    if (state.stage.isFull) options.fullscreen(state, body) else body()
    val questions by state.page.questions.collectAsState()
    questions.firstOrNull()?.let { q -> key(q) { options.question(q) } }
}

@Composable
private fun Page(state: KiteWebViewState, modifier: Modifier, options: KiteWebViewOptions, contents: List<KiteWebContent.Fill>) {
    val stage = state.stage
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val dispatcher = remember { NestedScrollDispatcher() }
    val hands = remember(stage) { Hands(stage, scope, dispatcher) }
    val decay = rememberSplineBasedDecay<Float>()
    val slop = LocalViewConfiguration.current.touchSlop
    val focusManager = LocalFocusManager.current
    @Suppress("DEPRECATION") val clipboard = LocalClipboardManager.current
    val opener = LocalUriHandler.current
    val self = remember { FocusRequester() }
    val fieldFocus = remember { FocusRequester() }
    val clock = remember { TimeSource.Monotonic.markNow() }
    val typing = remember(stage) { Typing { stage.page.send(it) }.also { t -> t.now = { clock.elapsedNow().inWholeMilliseconds } } }
    var hasFocus by remember { mutableStateOf(false) }
    /** The composable of the app that has the focus. The keys belong to it then. */
    var focusedFill by remember(stage) { mutableStateOf<Int?>(null) }

    DisposableEffect(stage, opener) {
        // The page asks on a thread of the engine, and only the thread of the screen may open something.
        val way: (String, Boolean) -> Unit = { u, isSheet -> stage.inbox.trySend { if (isSheet) KiteWebSheet.open(u) else runCatching { opener.openUri(u) } } }
        stage.page.viewOpens = way; onDispose { if (stage.page.viewOpens === way) stage.page.viewOpens = null }
    }
    SideEffect {
        hands.decay = decay; hands.slop = slop; hands.near = with(density) { 24.dp.toPx() }
        hands.onDown = { stage.menu = null; if (!hasFocus) self.requestFocus() }
        stage.onTouched = hands::touched
        stage.onClipboard = { clipboard.setText(AnnotatedString(it)) }
        stage.onPaste = { clipboard.getText()?.let { stage.page.send(ToPage.Edit("paste", it.text)) } }
        stage.onLeave = { forward -> focusManager.moveFocus(if (forward) FocusDirection.Next else FocusDirection.Previous) }
    }
    DisposableEffect(stage) { stage.page.attach(stage); stage.attached(); onDispose { hands.cancel(); stage.page.detach(stage) } }
    LaunchedEffect(stage) { for (f in stage.inbox) f() }
    // A frame for the page is due with the next one of the screen, when the page wants to draw.
    LaunchedEffect(stage) { for (w in stage.wants) { withFrameNanos { }; stage.page.frame() } }

    // What the platform prefers.
    val isDark = isSystemInDarkTheme(); val isCalm = platformPrefersReducedMotion(); val isRead = platformReadsScreen(); val direction = LocalLayoutDirection.current
    val safe = WindowInsets.systemBars.union(WindowInsets.displayCutout); val keys = LocalKeyboard.current ?: WindowInsets.ime
    val text = if (options.scalesText) density.fontScale else 1f
    val window = LocalWindowInfo.current.containerSize
    val settings = remember(isDark, isCalm, isRead, density, text, keys) { { w: IntSize, bounds: Rect, isWhole: Boolean ->
        // Only what covers the view itself counts.
        val l = max(0f, safe.getLeft(density, direction) - bounds.left); val t = max(0f, safe.getTop(density) - bounds.top)
        val r = max(0f, safe.getRight(density, direction) - (w.width - bounds.right)); val b = max(0f, safe.getBottom(density) - (w.height - bounds.bottom))
        val s = if (w.width <= 0 || bounds == Rect.Zero) "0,0,0,0" else listOf(t, r, b, l).joinToString(",") { (it / density.density).roundToInt().toString() }
        "{\"dark\":$isDark,\"touch\":$isPhone,\"calm\":$isCalm,\"reads\":$isRead,\"whole\":$isWhole,\"safe\":[$s],\"text\":$text,\"keys\":${if (bounds == Rect.Zero) 0 else (max(0f, keys.getBottom(density) - (w.height - bounds.bottom)) / density.density).roundToInt()}}"
    } }

    PageBack(options.takesBack && state.state.canGoBack) { stage.page.back() }

    // The keys go with the page when it fills the screen.
    LaunchedEffect(stage.isFull) { if (stage.isFull || hasFocus) { withFrameNanos { }; runCatching { self.requestFocus() } } }
    val input = stage.input
    LaunchedEffect(input, hasFocus) {
        if (input == null) return@LaunchedEffect
        if (hasFocus && focusedFill == null) { if (input.isActive && input.kind != "none" && hasSoftKeyboard) runCatching { fieldFocus.requestFocus() } else runCatching { self.requestFocus() } }
        while (!typing.take(input)) delay(100)
    }

    var bounds by remember { mutableStateOf(Rect.Zero) }
    Layout(
        modifier = modifier.clipToBounds().semantics { pageSemantics(stage) }
            .onFocusChanged { if (it.hasFocus != hasFocus) { hasFocus = it.hasFocus; stage.page.send(ToPage.Focus(it.hasFocus)) } }
            .onPreviewKeyEvent { e ->
                if (focusedFill != null) return@onPreviewKeyEvent false
                val m = Keys.message(e) ?: return@onPreviewKeyEvent false
                // Android sends its back key as Escape on some devices, and the page does not need keys that nothing hears.
                stage.page.send(m); true
            }
            .focusRequester(self).focusable()
            .nestedScroll(NONE, dispatcher)
            .onPlaced { c -> hands.place = { if (c.isAttached) c.localToWindow(Offset.Zero) else Offset.Zero } }
            .pointerHoverIcon(iconOf(stage.cursor))
            .pointerInput(stage) {
                awaitPointerEventScope { try { while (true) {
                    // The page comes before the composables that it covers, and after those that it does not.
                    val early = awaitPointerEvent(PointerEventPass.Initial)
                    if (stage.fills.isNotEmpty() && hands.isPages(early)) { hands.event(early); for (c in early.changes) c.consume() } else hands.event(awaitPointerEvent())
                } } finally { hands.cancel() } }
            }
            .drawBehind {
                stage.moves
                val s = stage.shown ?: return@drawBehind
                val f = s.frame
                drawRect(Color(f.background))
                drawIntoCanvas { c -> c.save(); s.painter.draw(c, f.scene, stage.matrix, Rect(Offset.Zero, size), stage::place, stage.slotPlaces(size).map { it.id }, 0); c.restore() }
                val marks = stage.marks
                if (marks != null && !marks.isCaret) for (b in marks.boxes) drawRect(SELECTED, placed(stage, marks, b).topLeft, placed(stage, marks, b).size)
            },
        content = {
            val sessions by state.page.mediaSessions.collectAsState(); val frames by state.page.frames.collectAsState()
            for (f in stage.fills) key(f.id, f.rule, f.media) {
                val c = contents.getOrNull(f.rule)
                // A frame of another origin is a page of its own. The bar of the page around it says who that is.
                val inner = if (f.rule == -2) frames[f.media] else null
                if (inner != null) key(inner) {
                    Box(Modifier.layoutId(f).onFocusChanged { if (it.hasFocus) focusedFill = f.id else if (focusedFill == f.id) focusedFill = null }, propagateMinConstraints = true) { Frame(remember { KiteWebViewState(inner) }, options) }
                }
                val film = if (f.rule == -1) sessions[f.media] as? KiteWebVideo else null
                if (film != null) Box(Modifier.layoutId(f).onFocusChanged { if (it.hasFocus) focusedFill = f.id else if (focusedFill == f.id) focusedFill = null }, propagateMinConstraints = true) { film.Show(f.hasPicture, f.hasControls, f.fit) }
                if (c != null) Box(Modifier.layoutId(f).onFocusChanged { if (it.hasFocus) focusedFill = f.id else if (focusedFill == f.id) focusedFill = null }, propagateMinConstraints = true) { c.content() }
                DisposableEffect(Unit) { onDispose { if (focusedFill == f.id) focusedFill = null } }
            }
            // What the page draws above each of them.
            for (n in stage.fills.indices) key("above", n) {
                Spacer(Modifier.layoutId(Above(n)).drawBehind {
                    stage.moves
                    val s = stage.shown ?: return@drawBehind; val cuts = stage.slotPlaces(size).map { it.id }
                    if (n < cuts.size) drawIntoCanvas { c -> c.save(); s.painter.draw(c, s.frame.scene, stage.matrix, Rect(Offset.Zero, size), stage::place, cuts, n + 1); c.restore() }
                })
            }
            if (isRead) Readings(stage)
            if (hasSoftKeyboard) SystemField(input, typing, fieldFocus)
            Caret(stage, hasFocus)
            if (hands.isFinger) Handles(stage)
            PageMenu(stage, hands.isFinger) { command ->
                when (command) { "paste" -> stage.onPaste(); else -> stage.page.send(ToPage.Edit(command, "")) }
            }
        },
    ) { measurables, constraints ->
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else 360.dp.roundToPx()
        val isAsHigh = !constraints.hasBoundedHeight
        if (isAsHigh) stage.shown
        val height = if (isAsHigh) max(stage.pageHeight.roundToInt(), 1).coerceIn(constraints.minHeight, 1 shl 20) else constraints.maxHeight
        val placeables = measurables.filter { it.layoutId == null }.map { it.measure(Constraints(0, width, 0, height.coerceAtLeast(1))) to (it.parentData as? Place) }
        val boxes = if (stage.fills.isEmpty()) emptyMap() else stage.shown?.frame?.scene?.chunks?.flatMap { c -> c.items.filterIsInstance<SceneItem.Slot>() }.orEmpty().associate { it.id to it.box }
        val filled = measurables.mapNotNull { m ->
            val f = m.layoutId as? Stage.Fill ?: return@mapNotNull null
            val b = boxes[f.id]
            // Some composables cannot tell a size before they are measured. The style sheet has to give them one.
            if (f.rule >= 0) runCatching { val w = m.maxIntrinsicWidth(Constraints.Infinity); f to Size(w / density.density, m.maxIntrinsicHeight(b?.let { (it.width * density.density).roundToInt() } ?: width) / density.density) }.getOrNull()?.let { (_, s) -> stage.want(f, s) }
            f.id to m.measure(if (b == null) Constraints(0, width, 0, height.coerceAtLeast(1)) else Constraints.fixed((b.width * density.density).roundToInt().coerceIn(0, 1 shl 15), (b.height * density.density).roundToInt().coerceIn(0, 1 shl 15)))
        }.toMap()
        val above = measurables.filter { it.layoutId is Above }.map { it.measure(Constraints.fixed(width, height)) }
        layout(width, height) {
            val at = coordinates?.let { c -> val p = c.localToWindow2(); Rect(p, Size(width.toFloat(), height.toFloat())) } ?: Rect.Zero
            if (at != bounds) bounds = at
            val w = IntSize(window.width, window.height)
            stage.resize(Size(width.toFloat(), height.toFloat()), density.density, if (isAsHigh) (w.height.takeIf { it > 0 } ?: 800).toFloat() else null, if (w.width > 0) Size(w.width.toFloat(), w.height.toFloat()) else Size(width.toFloat(), height.toFloat()), settings(w, at, isAsHigh))
            // A page that is as high as its content moves with the app, which has to make the room.
            if (!isAsHigh) stage.cover(if (at == Rect.Zero) 0f else max(0f, keys.getBottom(density) - (w.height - at.bottom)))
            if (filled.isNotEmpty()) {
                stage.moves
                stage.slotPlaces(Size(width.toFloat(), height.toFloat())).forEachIndexed { i, s ->
                    filled[s.id]?.placeWithLayer(IntOffset.Zero, i * 2f) {
                        transformOrigin = TransformOrigin(0f, 0f); translationX = s.origin.x; translationY = s.origin.y
                        rotationZ = s.turn * 180f / kotlin.math.PI.toFloat(); scaleX = s.scaleX / density.density; scaleY = s.scaleY / density.density
                        alpha = s.opacity; clip = true; shape = s.shape()
                    }
                    above.getOrNull(i)?.place(0, 0, i * 2f + 1)
                }
            }
            for ((p, place) in placeables) { val o = place?.at?.invoke(p.width, p.height, width, height) ?: IntOffset.Zero; p.place(o, 1e6f) }
        }
    }
}

/** A keyboard for tests, where the system has none. */
internal val LocalKeyboard = staticCompositionLocalOf<WindowInsets?> { null }

/** Names the picture of what the page draws above its composable number [n]. */
private data class Above(val n: Int)

private fun androidx.compose.ui.layout.LayoutCoordinates.localToWindow2(): Offset = if (isAttached) localToWindow(Offset.Zero) else Offset.Zero

/** Where a child of the page stands: a function of its size and that of the view. */
internal class Place(val at: (Int, Int, Int, Int) -> IntOffset)
internal fun Modifier.at(place: (width: Int, height: Int, viewWidth: Int, viewHeight: Int) -> IntOffset): Modifier = this.then(PlaceData(Place(place)))
private class PlaceData(val place: Place) : androidx.compose.ui.layout.ParentDataModifier { override fun Density.modifyParentData(parentData: Any?): Any = place }

/** Where a box of the selection is now. It moves with the page until the page tells a new place. */
internal fun placed(stage: Stage, m: Marks, b: Rect): Rect { val d = m.at - stage.offsetOf(0); return Rect(stage.toView(b.topLeft + d), stage.toView(b.bottomRight + d)) }

private val NONE = object : NestedScrollConnection {}
private val SELECTED = Color(0x553B82F6)

/** The field that the keyboard of the system writes into. Nobody sees it. */
@Composable
private fun SystemField(input: FromPage.Input?, typing: Typing, focus: FocusRequester) {
    if (input == null || !input.isActive || input.kind == "none") return
    val isLines = input.kind == "lines"
    val type = when (input.kind) { "number", "numeric" -> KeyboardType.Number; "decimal" -> KeyboardType.Decimal; "tel" -> KeyboardType.Phone; "email" -> KeyboardType.Email; "url" -> KeyboardType.Uri; "password" -> KeyboardType.Password; else -> KeyboardType.Text }
    val action = when (input.hint) { "go" -> ImeAction.Go; "search" -> ImeAction.Search; "send" -> ImeAction.Send; "next" -> ImeAction.Next; "previous" -> ImeAction.Previous; "done" -> ImeAction.Done; else -> if (isLines) ImeAction.Default else if (input.kind == "search") ImeAction.Search else ImeAction.Done }
    key(input.kind, input.hint) {
        BasicTextField(
            typing.value, typing::change, Modifier.size(1.dp).alpha(0f).focusRequester(focus).clearAndSetSemantics { }.at { _, _, w, h -> IntOffset(input.x.roundToInt().coerceIn(0, w - 1), (input.y + input.height).roundToInt().coerceIn(0, h - 1)) },
            singleLine = !isLines, cursorBrush = SolidColor(Color.Transparent),
            keyboardOptions = KeyboardOptions(keyboardType = type, imeAction = action), keyboardActions = KeyboardActions(onAny = { typing.enter() }),
        )
        LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    }
}

@Composable
private fun Caret(stage: Stage, hasFocus: Boolean) {
    val m = stage.marks ?: return
    if (!m.isCaret || !hasFocus) return
    var isOn by remember(m) { mutableStateOf(true) }
    LaunchedEffect(m) { while (true) { delay(530); isOn = !isOn } }
    Spacer(Modifier.fillMaxSize().drawBehind {
        stage.moves
        if (!isOn) return@drawBehind
        val b = placed(stage, m, m.boxes[0]); drawRect(if (m.color == 0) Color.Black else Color(m.color), b.topLeft, Size(max(1f, 1.dp.toPx()), b.height))
    })
}

private fun iconOf(name: String): PointerIcon = when (name) {
    "pointer", "grab", "grabbing" -> PointerIcon.Hand
    "text", "vertical-text" -> PointerIcon.Text
    "crosshair", "cell" -> PointerIcon.Crosshair
    else -> PointerIcon.Default
}
