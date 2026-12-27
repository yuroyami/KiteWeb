@file:OptIn(InternalKiteWebApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package io.github.yuroyami.kiteweb.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.*
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.engine.EnginePages
import io.github.yuroyami.kiteweb.host.*
import io.github.yuroyami.kiteweb.testkit.SystemFonts
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.*

class ViewTest {
    private object Js : KiteWebScripts
    /** What an effect goes on with belongs to the thread of the screen, which is the one of the test. */
    private class Hand : kotlinx.coroutines.CoroutineDispatcher() {
        private val all = java.util.concurrent.ConcurrentLinkedQueue<Runnable>()
        override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) { all.add(block) }
        fun run() { while (true) (all.poll() ?: return).run() }
    }
    private inner class Screen(html: String, val width: Int = 400, val height: Int = 300, density: Float = 1f, options: KiteWebViewOptions = KiteWebViewOptions(), content: KiteWebContent.() -> Unit = {}, around: @Composable (@Composable () -> Unit) -> Unit = { it() }) : AutoCloseable {
        val web = KiteWebEngine(KiteWebStorage.inMemory(), KiteWebConfig(Foreign.Off).apply { scripts(Js); maker = EnginePages(SystemFonts); app("t") { p -> if (p.endsWith("two.html")) "<title>two</title>two".encodeToByteArray() else html.encodeToByteArray() } })
        val state = KiteWebViewState(web.newPage().also { it.load("app://t/index.html") })
        val page get() = state.page
        private val hand = Hand()
        val scene = ImageComposeScene((width * density).toInt(), (height * density).toInt(), Density(density), coroutineContext = hand) { around { KiteWebView(state, Modifier.fillMaxWidth(), options, content) } }
        var time = 0L
        fun pass(ms: Long) { val end = System.nanoTime() + ms * 1_000_000; do { hand.run(); scene.render(time).close(); time += 16_000_000; Thread.sleep(8) } while (System.nanoTime() < end) }
        fun until(what: String, limit: Long = 10_000, f: () -> Boolean) { val end = System.nanoTime() + limit * 1_000_000; while (!f()) { if (System.nanoTime() > end) { shot("failed"); fail("not in time: $what. ${page.state.value} ${js("document.body?.outerHTML?.slice(0, 300)")}") }; pass(16) } }
        fun js(code: String): String? { var r: Result<String?>? = null; val t = Thread { r = runCatching { runBlocking { page.on("app://t").evaluateJson(code) } } }.also { it.start() }; val end = System.nanoTime() + 10_000_000_000; while (r == null && System.nanoTime() < end) pass(16); t.join(100); return r!!.getOrThrow() }
        fun shot(name: String) { System.getenv("KITEWEB_OUT")?.let { save(scene.render(time).toComposeImageBitmap(), File(it, "view-$name.png")) } }
        fun pixel(x: Int, y: Int): Int = scene.render(time).toComposeImageBitmap().toPixelMap()[x, y].toArgb()
        private var clock = 1000L
        fun finger(type: PointerEventType, x: Float, y: Float, id: Long = 1, ms: Long = 16) { clock += ms; scene.sendPointerEvent(type, listOf(ComposeScenePointer(id, x, y, type != PointerEventType.Release)), clock) }
        private fun ImageComposeScene.sendPointerEvent(type: PointerEventType, p: List<ComposeScenePointer>, t: Long) = sendPointerEvent(type, p.map { androidx.compose.ui.scene.ComposeScenePointer(PointerId(it.id), Offset(it.x, it.y), it.pressed, PointerType.Touch) }, timeMillis = t)
        fun tap(x: Float, y: Float) { finger(PointerEventType.Press, x, y, ms = 1000); pass(30); finger(PointerEventType.Release, x, y); pass(60) }
        fun swipe(x: Float, y0: Float, y1: Float, steps: Int = 10, x1: Float = x) { finger(PointerEventType.Press, x, y0, ms = 1000); pass(40); for (i in 1..steps) { finger(PointerEventType.Move, x + (x1 - x) * i / steps, y0 + (y1 - y0) * i / steps); pass(16) }; pass(100); finger(PointerEventType.Move, x1, y1, ms = 200); finger(PointerEventType.Release, x1, y1, ms = 100); pass(60) }
        fun key(k: Key, c: Char? = null) { for (t in listOf(KeyEventType.KeyDown, KeyEventType.KeyUp)) scene.sendKeyEvent(KeyEvent(k, t, c?.code ?: 0)); pass(30) }
        init { until("the page loads") { !page.state.value.isLoading && page.state.value.url.startsWith("app") && state.stage.shown != null } ; pass(100) }
        override fun close() { scene.close(); web.close() }
    }
    private class ComposeScenePointer(val id: Long, val x: Float, val y: Float, val pressed: Boolean)

    private val long = "<!doctype html><body style='margin:0'><div style='height:200px;background:red'></div><div style='height:3000px;background:lime'></div>"

    @Test fun framesOfOthers() = Screen("""<!doctype html><body style='margin:0;background:red'><script>onmessage = e => { window.got = [e.data, e.origin, e.source === f.contentWindow, f.contentDocument] }</script><iframe id=f sandbox=allow-scripts style='position:absolute;left:50px;top:40px;width:200px;height:150px;border:0' srcdoc='<body style=margin:0><div style="width:100px;height:100px;background:lime" onclick="parent.postMessage([innerWidth, innerHeight, event.clientX, origin], String.fromCharCode(42))"></div><div style=height:900px></div>'></iframe>""").use { s ->
        val red = 0xFFFF0000.toInt(); val lime = 0xFF00FF00.toInt()
        s.until("the frame shows") { s.pixel(60, 50) == lime }; s.shot("frame")
        // The page shows through where the frame has no color.
        assertEquals(red, s.pixel(200, 60)); assertEquals(red, s.pixel(20, 20))
        s.tap(70f, 60f); s.until("the message") { s.js("window.got ? 1 : 0") == "1" }
        assertEquals("""[[200,150,20,"null"],"null",true,null]""", s.js("got"))
        // It scrolls for itself.
        s.swipe(100f, 130f, 60f); s.pass(200); assertEquals(red, s.pixel(60, 110)); assertEquals("0", s.js("scrollY"))
        s.js("f.remove()"); s.until("the frame goes") { s.page.frames.value.isEmpty() && s.pixel(60, 45) == red }
    }

    @Test fun fillsTheScreen() = Screen("<!doctype html><body style='margin:0;background:red'><div id=d style='background:lime;width:50px;height:50px' onclick='this.requestFullscreen()'></div><script>window.log = []; onfullscreenchange = document.onfullscreenchange = () => log.push(!!document.fullscreenElement); window.count = 7</script>",
        around = { view -> androidx.compose.foundation.layout.Box(Modifier.padding(top = 100.dp)) { view() } }).use { s ->
        val red = 0xFFFF0000.toInt(); val lime = 0xFF00FF00.toInt()
        assertEquals(red, s.pixel(200, 200)); s.tap(20f, 120f)
        s.until("it fills the screen") { s.pixel(200, 20) == lime && s.pixel(390, 290) == lime }
        assertEquals("[true,300]", s.js("[document.fullscreenElement === d, innerHeight]"))
        s.key(Key.Escape); s.until("it goes back") { s.pixel(200, 200) == red && s.pixel(20, 120) == lime }
        assertEquals("[null,7]", s.js("[document.fullscreenElement, count]"))
    }

    @Test fun windowsAreSheets() = Screen("<!doctype html><body style='margin:0;background:red;height:300px' onclick='window.w = window.open(\"two.html\")'>").use { s ->
        val red = 0xFFFF0000.toInt()
        assertEquals(red, s.pixel(200, 200)); s.tap(200f, 200f)
        s.until("the window opens") { s.page.windows.value.singleOrNull()?.state?.value?.title == "two" }; s.pass(300); s.shot("sheet")
        // The sheet leaves a strip of the page to see. Below is its own line and then the other page.
        assertEquals("false", s.js("w.closed")); assertEquals(0xFF990000.toInt(), s.pixel(200, 5)); assertEquals(0xFFFFFFFF.toInt(), s.pixel(200, 200))
        s.tap(378f, 38f); s.until("the window closes") { s.page.windows.value.isEmpty() && s.js("w.closed") == "true" }
        s.pass(50); assertEquals(red, s.pixel(200, 200))
    }

    @Test fun linksToOtherApps() {
        val opened = ArrayList<String>()
        val hand = object : androidx.compose.ui.platform.UriHandler { override fun openUri(uri: String) { opened += uri } }
        Screen("<!doctype html><body style='margin:0'><a href='mailto:a@b.example' style='display:block;height:200px'>mail</a>", around = { view -> androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalUriHandler provides hand) { view() } }).use { s ->
            s.tap(100f, 100f); s.until("the mail opens") { opened == listOf("mailto:a@b.example") }
        }
        assertFailsWith<IllegalArgumentException> { KiteWebSheet.open("javascript:alert(1)") }
    }

    @Test fun sitesCanBeCleared() {
        fun <T> wait(f: suspend () -> T): T = runBlocking { f() }
        val web = KiteWebEngine(KiteWebStorage.inMemory(), KiteWebConfig(Foreign.Off).apply { for (n in listOf("one", "two")) site("https://$n.example", scripts = false) })
        for (n in listOf("one", "two")) assertTrue(wait { web.setCookie("https://$n.example/", "a=1") })
        var closed = 0; val hand = Hand()
        val scene = ImageComposeScene(500, 600, Density(1f), coroutineContext = hand) { KiteWebSitesPopup(web, withOwn = true) { closed++ } }
        var time = 0L
        fun pass(ms: Long) { val end = System.nanoTime() + ms * 1_000_000; do { hand.run(); androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications(); scene.render(time).close(); time += 16_000_000; Thread.sleep(8) } while (System.nanoTime() < end) }
        fun walk(n: androidx.compose.ui.semantics.SemanticsNode): List<androidx.compose.ui.semantics.SemanticsNode> = listOf(n) + n.children.flatMap { walk(it) }
        fun nodes() = scene.semanticsOwners.flatMap { walk(it.rootSemanticsNode) }
        fun until(what: String, f: () -> Boolean) { val end = System.nanoTime() + 10_000_000_000; while (!f()) { if (System.nanoTime() > end) fail("not in time: $what"); pass(20) } }
        fun press(name: String) { fun find() = nodes().firstOrNull { x -> x.config.any { e -> e.key == androidx.compose.ui.semantics.SemanticsProperties.Text && (e.value as List<*>).any { it.toString() == name } } }
            until(name) { find() != null }; val n = find()!!; n.config.first { it.key == androidx.compose.ui.semantics.SemanticsActions.OnClick }.let { (it.value as androidx.compose.ui.semantics.AccessibilityAction<*>).action!! as () -> Boolean }(); pass(300) }
        until("the list") { nodes().any { n -> n.config.any { "one.example" in it.value.toString() } } }; System.getenv("KITEWEB_OUT")?.let { save(scene.render(time).toComposeImageBitmap(), File(it, "view-sites.png")) }
        press("Delete"); until("one goes") { wait { web.sites() }.size == 1 }
        press("Delete all"); assertEquals(1, wait { web.sites() }.size); press("Really delete all"); until("all go") { wait { web.sites() }.isEmpty() }
        press("Close"); assertEquals(1, closed)
        scene.close(); web.close()
    }

    @Test fun composablesStandInThePage() {
        var taps = 0; var made = 0
        val html = "<!doctype html><body style='margin:0;background:white'><div id=map style='height:100px;margin:20px'>nothing</div><div class=card></div><div style='position:absolute;left:0;top:60px;width:100px;height:20px;background:red' onclick='this.style.background=\"yellow\"'></div><div style='height:3000px;background:lime'></div>"
        Screen(html, content = { on("app://t") {
            element("#map") { DisposableEffect(Unit) { made++; onDispose { } }; Box(Modifier.background(Color.Blue).clickable(null, null) { taps++ }) }
            element(".card") { Box(Modifier.fillMaxWidth().height(50.dp).background(Color.Magenta)) }
        } }).use { s ->
            val blue = 0xFF0000FF.toInt()
            s.until("the card has its height") { s.js("document.querySelector('.card').offsetHeight") == "50" }; s.pass(100); s.shot("slots")
            assertEquals(blue, s.pixel(200, 70)); assertEquals(blue, s.pixel(22, 22)); assertEquals(0xFFFFFFFF.toInt(), s.pixel(10, 30)); assertEquals(0xFFFF00FF.toInt(), s.pixel(200, 160))
            // What the page draws above the map, also takes the taps there.
            assertEquals(0xFFFF0000.toInt(), s.pixel(50, 70))
            s.tap(50f, 70f); s.pass(100); assertEquals(0, taps); assertEquals(0xFFFFFF00.toInt(), s.pixel(50, 70))
            s.tap(200f, 70f); assertEquals(1, taps)
            // A scroll that begins on the map moves the page and the map with it.
            s.swipe(200f, 90f, 40f); val y = s.js("scrollY")!!.toFloat(); assertTrue(y in 30f..51f, "scrolled $y"); assertEquals(1, taps)
            assertEquals(0xFF00FF00.toInt(), s.pixel(200, 200)); assertEquals(blue, s.pixel(200, 60))
            // A script takes the place away and gives it back.
            s.js("map.id = 'x'"); s.pass(100); assertNotEquals(blue, s.pixel(200, 40)); s.js("x.id = 'map'"); s.until("the map is back") { s.pixel(200, 40) == blue }
            assertEquals(2, made)
        }
    }

    @Test fun screenReaders() = Screen("""<!doctype html><html lang=en><body style='margin:0;font:16px Arial'><nav aria-label=Main><a href='#x'>Home <b>page</b></a></nav><h2>A <i>title</i></h2><p>Some <b>bold</b> text<span aria-hidden=true>!</span></p><p style='display:none'>gone</p>
        <img src='data:,' alt='A cat' width=20 height=20><img src='data:,' alt='' width=20 height=20><button id=b onclick='n++; this.textContent="Again"; out.textContent="Saved"'>Buy</button><label><input id=c type=checkbox> Agree</label><label>Name <input id=i></label><input id=r type=range aria-label=Loud max=10 value=3>
        <select id=q aria-label=Size><option>S<option selected>M</select><button aria-expanded=false disabled>More</button><div id=out role=status>Ready</div><div style='height:3000px'></div><p>The end</p><script>var n = 0</script>""").use { s ->
        fun walk(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap { walk(it) }
        fun nodes() = s.scene.semanticsOwners.flatMap { walk(it.rootSemanticsNode) }
        fun SemanticsNode.name() = config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString() ?: config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }
        fun find(name: String) = nodes().firstOrNull { it.name() == name }
        fun node(name: String): SemanticsNode { s.until("'$name' can be read. ${nodes().map { it.name() }}") { find(name) != null }; return find(name)!! }
        node("Ready")
        assertEquals(listOf("Home page", "A title", "Some bold text", "A cat", "Buy", "Agree", "Name", "Loud", "Size", "More", "Ready"), nodes().mapNotNull { it.name() })
        assertTrue(SemanticsProperties.Heading in node("A title").config); assertEquals(Role.Image, node("A cat").config[SemanticsProperties.Role]); assertTrue(node("Home page").config[SemanticsProperties.Text][0].hasLinkAnnotations(0, 9))
        assertTrue(SemanticsProperties.Disabled in node("More").config); assertEquals("M", node("Size").config[SemanticsProperties.StateDescription]); assertEquals(LiveRegionMode.Polite, node("Ready").config[SemanticsProperties.LiveRegion])
        // It stands where the page draws it.
        val b = node("Buy").boundsInRoot; assertEquals(s.js("Math.round(b.getBoundingClientRect().left) + ' ' + Math.round(b.getBoundingClientRect().top)"), "\"${b.left.toInt()} ${b.top.toInt()}\"")
        node("Buy").config[SemanticsActions.OnClick].action!!(); node("Again"); node("Saved"); assertEquals("1", s.js("n"))
        assertEquals(ToggleableState.Off, node("Agree").config[SemanticsProperties.ToggleableState]); node("Agree").config[SemanticsActions.OnClick].action!!()
        s.until("the mark") { node("Agree").config[SemanticsProperties.ToggleableState] == ToggleableState.On }; assertEquals("true", s.js("c.checked"))
        node("Name").config[SemanticsActions.SetText].action!!(AnnotatedString("Ada")); s.until("the text") { node("Name").config[SemanticsProperties.EditableText].text == "Ada" }; assertEquals("\"Ada\"", s.js("i.value"))
        node("Loud").config[SemanticsActions.SetProgress].action!!(7f); s.until("the value") { node("Loud").config[SemanticsProperties.ProgressBarRangeInfo].current == 7f }
        // The page scrolls for a screen reader, which then finds the rest.
        assertNull(find("The end"))
        val page = nodes().first { SemanticsActions.ScrollBy in it.config }; val range = page.config[SemanticsProperties.VerticalScrollAxisRange]; assertTrue(range.maxValue() > 2000)
        page.config[SemanticsActions.ScrollBy].action!!(0f, 2800f); node("The end"); assertTrue(range.value() > 2000); assertNull(find("Again"))
    }

    @Test fun snapsToPages() = Screen("""<!doctype html><body style='margin:0'><div id=c style='width:400px;height:200px;overflow:auto;white-space:nowrap;font-size:0;scroll-snap-type:x mandatory'>${"<div style='display:inline-block;width:400px;height:180px;scroll-snap-align:start;background:lime'></div>".repeat(5)}</div>
        <script>self.ends = 0; c.addEventListener('scrollend', () => ends++)</script>""").use { s ->
        fun left() = s.js("c.scrollLeft")!!.toFloat()
        // A slow drag over less than half of a page goes back, and one over more goes on.
        s.finger(PointerEventType.Press, 300f, 100f, ms = 1000); for (i in 1..10) { s.pass(20); s.finger(PointerEventType.Move, 300f - i * 10, 100f, ms = 60) }; s.pass(20); s.finger(PointerEventType.Move, 200f, 100f, ms = 400); s.finger(PointerEventType.Release, 200f, 100f, ms = 100)
        s.pass(50); s.until("back to the first") { left() == 0f }
        s.finger(PointerEventType.Press, 350f, 100f, ms = 1000); for (i in 1..10) { s.pass(20); s.finger(PointerEventType.Move, 350f - i * 26, 100f, ms = 60) }; s.pass(20); s.finger(PointerEventType.Move, 90f, 100f, ms = 400); s.finger(PointerEventType.Release, 90f, 100f, ms = 100)
        s.until("the second") { left() == 400f }; s.until("one end for each") { s.js("ends")!!.toInt() in 1..2 }
        // A fling goes in its direction, also when it was short.
        s.finger(PointerEventType.Press, 300f, 100f, ms = 1000); for (i in 1..5) { s.pass(16); s.finger(PointerEventType.Move, 300f - i * 14, 100f) }; s.finger(PointerEventType.Release, 230f, 100f, ms = 4); s.until("the next one") { left() >= 800f && left() % 400 == 0f }
        // What a script asks for snaps too, and the box stays with its page when the layout changes.
        s.js("c.scrollTo(790, 0)"); assertEquals(800f, left()); s.js("c.children[0].style.width = '500px'"); s.until("it follows") { left() == 900f }
        s.js("c.scrollTo({ left: 0, behavior: 'smooth' })"); assertTrue(left() > 0); s.until("the glide ends") { left() == 0f }
    }

    @Test fun largerText() {
        val html = "<!doctype html><body style='margin:0;font:16px/20px Arial'><p id=p style='margin:0;width:300px'>One line of text</p><div id=d style='height:1em'></div><svg width=100 height=20><text id=t y=15>drawn</text></svg>"
        fun sizes(scale: Float, scales: Boolean = true) = Screen(html, around = { v -> androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides Density(1f, scale)) { v() } }, options = KiteWebViewOptions(scalesText = scales)).use { s -> s.js("[p.offsetHeight, d.offsetHeight, getComputedStyle(p).fontSize]") }
        assertEquals("[20,16,\"16px\"]", sizes(1f)); assertEquals("[30,16,\"16px\"]", sizes(1.5f)); assertEquals("[20,16,\"16px\"]", sizes(1.5f, false))
    }

    @Test fun keyboardLeavesTheField() { var high by androidx.compose.runtime.mutableStateOf(0)
        Screen("<!doctype html><body style='margin:0;height:300px'><input id=i style='position:absolute;top:260px;height:30px'><p id=p style='position:absolute;margin:0;height:env(keyboard-inset-height)'></p>",
            around = { v -> androidx.compose.runtime.CompositionLocalProvider(LocalKeyboard provides WindowInsets(bottom = high)) { v() } }).use { s ->
        s.tap(50f, 275f); s.until("the field") { s.state.stage.input?.isActive == true }
        // As if a keyboard of 150 pixels came up. The page is not longer than the view, so what is seen of it moves.
        high = 150; s.until("the view moves") { s.state.stage.look.y > 0 }; s.pass(100)
        assertTrue(s.state.stage.look.y >= 140, "${s.state.stage.look}"); assertEquals("[150,true,300,150]", s.js("[visualViewport.height, visualViewport.offsetTop >= 140, innerHeight, p.offsetHeight]"))
        high = 0; s.until("the view moves back") { s.state.stage.look == Offset.Zero }
    } }

    @Test fun showsAndScrolls() = Screen(long).use { s ->
        assertEquals(0xFFFF0000.toInt(), s.pixel(200, 100)); assertEquals(0xFF00FF00.toInt(), s.pixel(200, 250))
        s.swipe(200f, 250f, 100f)
        val y = s.js("scrollY")!!.toFloat()
        assertTrue(y in 130f..151f, "scrolled $y")
        assertEquals(0xFF00FF00.toInt(), s.pixel(200, 100))
        assertEquals("0", s.js("scrollTo(0, 0), new Promise(r => requestAnimationFrame(() => requestAnimationFrame(() => r(scrollY))))"))
        s.pass(100); assertEquals(0xFFFF0000.toInt(), s.pixel(200, 100))
        s.scene.sendPointerEvent(PointerEventType.Scroll, Offset(200f, 100f), Offset(0f, 1f), type = PointerType.Mouse); s.pass(60)
        assertEquals("100", s.js("scrollY"))
    }

    /** A script that calls `preventDefault` keeps the finger, and one that only listens does not. */
    @Test fun scriptsTakeFingers() = Screen("$long<style>#a,#b{position:absolute;left:0;top:0;width:200px;height:300px}#b{left:200px}</style><div id=a></div><div id=b></div><script>self.log=[]; a.addEventListener('touchmove', e => { e.preventDefault(); log.push('a') }, {passive:false}); b.addEventListener('touchmove', e => log.push('b'), {passive:false}); b.addEventListener('touchcancel', () => log.push('cancel'))</script>").use { s ->
        s.swipe(100f, 250f, 150f)
        assertEquals("0", s.js("scrollY")); assertEquals("true", s.js("log.length > 3 && log.every(x => x === 'a')"))
        s.js("log = [], 0"); s.swipe(300f, 250f, 150f)
        assertTrue(s.js("scrollY")!!.toFloat() > 80); assertEquals("\"cancel\"", s.js("log.at(-1)"))
    }

    @Test fun innerBoxesFirst() = Screen("$long<div id=i style='position:absolute;left:0;top:0;width:200px;height:200px;overflow:auto;background:white'><div style='height:260px'>x</div></div>").use { s ->
        s.swipe(100f, 180f, 60f)
        assertEquals("[60,true]", s.js("[i.scrollTop, scrollY > 30]"))
    }

    @Test fun tapsAndTyping() = Screen("<body style='margin:0'><input id=i style='display:block;width:200px;height:40px;font:16px Arial'><button id=b style='width:200px;height:40px'>go</button><script>self.n=0; b.onclick=()=>n++</script>").use { s ->
        s.tap(50f, 60f); assertEquals("1", s.js("n"))
        s.tap(50f, 20f); assertEquals("\"i\"", s.js("document.activeElement.id"))
        s.key(Key.H, 'h'); s.key(Key.I, 'i'); assertEquals("\"hi\"", s.js("i.value"))
        s.key(Key.Backspace); assertEquals("\"h\"", s.js("i.value"))
        assertNotNull(s.state.stage.marks); s.shot("typing")
    }

    @Test fun questionsAndBack() = Screen("<a href=two.html style='display:block;width:200px;height:50px'>two</a><script>self.r = null</script>").use { s ->
        s.tap(50f, 30f); s.until("the second page") { s.state.state.title == "two" && !s.state.state.isLoading }
        assertTrue(s.state.state.canGoBack); s.page.back(); s.until("the first page") { s.state.state.url.endsWith("index.html") && !s.state.state.isLoading }
        s.js("setTimeout(() => { r = confirm('Sure?') }, 0), 0")
        s.until("a question") { s.page.questions.value.isNotEmpty() }
        s.pass(100); s.shot("question")
        (s.page.questions.value[0] as KiteWebQuestion.Dialog).accept(); s.pass(60)
        assertEquals("true", s.js("r"))
    }

    @Test fun asHighAsThePage() = Screen(long, around = { v -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { Spacer(Modifier.height(50.dp)); v() } }).use { s ->
        s.until("the height") { s.state.stage.pageHeight == 3200f }; s.pass(150); s.shot("high")
        assertEquals(0xFFFF0000.toInt(), s.pixel(200, 100))
        s.swipe(200f, 250f, 50f)
        assertEquals("0", s.js("scrollY")); assertEquals(0xFF00FF00.toInt(), s.pixel(200, 100))
        assertEquals("[0,3200]", s.js("scrollTo(0, 500), [scrollY, document.documentElement.scrollHeight]"))
        // The end of the page is there too.
        repeat(20) { s.swipe(200f, 280f, 20f, 4) }; s.pass(200); assertEquals(0xFF00FF00.toInt(), s.pixel(200, 290))
    }

    @Test fun zoom() = Screen(long, density = 2f).use { s ->
        s.state.stage.zoomBy(2f, Offset(400f, 300f)); s.pass(80)
        assertEquals("[2,200,150,100,75]", s.js("[visualViewport.scale, visualViewport.width, visualViewport.height, visualViewport.offsetLeft, visualViewport.offsetTop]"))
    }

    @Test fun choosesFromAList() = Screen("<select id=q style='width:150px;height:40px'><option>one<option>two<option>three</select>").use { s ->
        s.tap(50f, 25f); s.until("the list") { s.page.questions.value.isNotEmpty() }
        s.pass(100); s.shot("select"); val p = s.page.questions.value[0] as KiteWebQuestion.Pick
        assertEquals(listOf("one", "two", "three"), p.entries.map { it.text }); p.accept(p.entries[1]); s.pass(60)
        assertEquals("\"two\"", s.js("q.value"))
    }
}
