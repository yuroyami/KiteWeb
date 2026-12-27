package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.protocol.*
import kotlin.test.*

class InputTest {
    private fun TestPage.point(kind: String, x: Int, y: Int, device: String = "mouse", buttons: Int = if (kind == "down") 1 else 0, clicks: Int = 1) { send(ToPage.Pointer(kind, 1, device, x.toFloat(), y.toFloat(), 0, buttons, 0f, 0, clicks)); settle() }
    private fun TestPage.click(x: Int, y: Int, device: String = "mouse", clicks: Int = 1) { point("down", x, y, device, clicks = clicks); point("up", x, y, device, clicks = clicks) }
    private fun TestPage.key(key: String, text: String = if (key.length == 1) key else "", modifiers: Int = 0) { send(ToPage.Key(true, key, "", 0, modifiers, false, text)); send(ToPage.Key(false, key, "", 0, modifiers, false, "")); settle() }

    private val button = "<!doctype html><body style='margin:0'><button id=b style='position:absolute;left:0;top:0;width:100px;height:40px'>Go</button><p style='margin:100px 0 0'>text"
    private val listen = "var log=[];for(const n of ['pointerover','pointerenter','mouseover','mouseenter','pointerdown','mousedown','pointerup','mouseup','click','pointerout','mouseout','touchstart','touchend','mousemove','focus','dblclick'])b.addEventListener(n,e=>log.push(n+(n=='click'?e.detail:'')));1"

    @Test
    fun aMouseClicks() = onPage(button) {
        eval(listen)
        click(20, 20)
        assertEquals("\"pointerover,pointerenter,mouseover,mouseenter,pointerdown,mousedown,focus,pointerup,mouseup,click1\"", eval("log.join()"))
        assertEquals("true", eval("b.matches(':hover') && document.activeElement === b"))
    }

    @Test
    fun aFingerTaps() = onPage(button) {
        eval(listen)
        click(20, 20, "touch")
        assertEquals("\"pointerover,pointerenter,pointerdown,touchstart,pointerup,pointerout,touchend,mouseover,mouseenter,mousemove,mousedown,focus,mouseup,click1\"", eval("log.join()"))
        eval("log=[];b.addEventListener('touchstart',e=>e.preventDefault(),{passive:false});1")
        click(20, 20, "touch")
        assertEquals("\"pointerover,pointerenter,pointerdown,touchstart,pointerup,pointerout,touchend\"", eval("log.join()"))
        assertEquals(true, (messages.last { it is FromPage.Touched } as FromPage.Touched).isTaken)
    }

    @Test
    fun aPersonTypes() = onPage("<!doctype html><form onsubmit='event.preventDefault();window.sent=i.value'><input id=i maxlength=5 style='position:absolute;left:0;top:0;width:200px;height:30px'><textarea id=t></textarea></form>") {
        eval("var log=[];i.addEventListener('beforeinput',e=>{if(e.data=='x')e.preventDefault()});i.addEventListener('input',e=>log.push(e.inputType+':'+e.data));i.addEventListener('change',()=>log.push('change'));1")
        click(20, 15)
        for (c in "abxc") key(c.toString())
        assertEquals("\"abc\"", eval("i.value"))
        key("ArrowLeft"); key("Backspace"); assertEquals("\"ac 1\"", eval("i.value+' '+i.selectionStart"))
        for (c in "12345") key(c.toString()); assertEquals("\"a123c\"", eval("i.value"))
        key("z", modifiers = 2); assertEquals("\"ac\"", eval("i.value"))
        key("a", modifiers = 2); key("c", modifiers = 2); assertEquals("ac", (messages.last { it is FromPage.Clipboard } as FromPage.Clipboard).text)
        send(ToPage.Edit("paste", "pq")); settle(); assertEquals("\"pq\"", eval("i.value"))
        key("Enter"); assertEquals("\"pq\"", eval("window.sent"))
        key("Tab"); assertEquals("\"t change\"", eval("document.activeElement.id+' '+log.at(-1)"))
        key("a"); key("Enter"); key("b"); assertEquals("\"a\\nb\"", eval("t.value"))
        send(ToPage.Text("にほ", true, 2, 2)); send(ToPage.Text("日本", false, 2, 2)); settle(); assertEquals("\"a\\nb日本\"", eval("t.value"))
    }

    @Test
    fun aPersonEditsAnElement() = onPage("<!doctype html><body style='margin:0'><div id=d contenteditable><p>one</p><p>two</p></div>") {
        eval("d.focus();getSelection().collapse(d.children[0].firstChild,3);1")
        key("!"); key("Enter"); key("n"); assertEquals("\"<p>one!</p><p>n</p><p>two</p>\"", eval("d.innerHTML"))
        key("Backspace"); key("Backspace"); assertEquals("\"<p>one!</p><p>two</p>\"", eval("d.innerHTML"))
        eval("getSelection().setBaseAndExtent(d.children[0].firstChild,1,d.children[1].firstChild,1);1")
        key("Delete"); assertEquals("\"<p>owo</p>\"", eval("d.innerHTML"))
        eval("d.normalize();getSelection().setBaseAndExtent(d.children[0].firstChild,0,d.children[0].firstChild,2);document.execCommand('bold')")
        assertEquals("\"<p><b>ow</b>o</p>\"", eval("d.innerHTML")); assertEquals("true", eval("document.queryCommandState('bold')"))
        eval("document.execCommand('bold')"); assertEquals("\"<p>owo</p>\"", eval("d.innerHTML"))
    }

    @Test
    fun theViewScrollsAndGetsPictures() {
        val p = TestPage(emptyMap(), PageOptions(scriptMemory = 128 shl 20))
        p.send(ToPage.Viewport(300f, 200f, 1f, 300f, 200f, "{}"))
        p.send(ToPage.Open("https://test.example/", "<!doctype html><body style='margin:0;height:5000px'><div id=s style='overflow:auto;width:100px;height:100px;background:linear-gradient(red,blue)'><div style='height:900px'></div></div><div style='position:sticky;top:0;touch-action:none;height:20px;background:green'></div>", "", "", true, "{\"paints\":true}"))
        p.settle()
        fun last() = SceneFrame.of((p.messages.last { it is FromPage.Paint } as FromPage.Paint).list)
        val f = last()
        assertEquals(5000f, f.pageHeight); assertTrue(f.to in 500f..700f)
        val inner = f.scene.spaces.filterIsInstance<SceneSpace.Scroll>().single { it.id != 0 }
        assertEquals(800f, inner.maxY); assertEquals(1, f.scene.rules.size); assertEquals(14, f.regions.single().flags)
        val count = p.messages.count { it is FromPage.Paint }
        p.eval("var n=0;addEventListener('scroll',()=>n++);s.onscroll=()=>n+=10;1")
        p.send(ToPage.Scroll(0, 0f, 150f)); p.send(ToPage.Scroll(inner.id, 0f, 40f)); p.settle()
        assertEquals("[11,150,40]", p.eval("[n,scrollY,s.scrollTop]")); assertEquals(count, p.messages.count { it is FromPage.Paint })
        p.send(ToPage.Scroll(0, 0f, 2000f)); p.settle(); assertTrue(last().from in 1500f..1700f); assertEquals(f.scrolls, last().scrolls)
        p.eval("scrollTo(0,300)"); p.settle(); assertTrue(last().scrolls > f.scrolls); assertEquals(300f, last().scene.spaces.filterIsInstance<SceneSpace.Scroll>().first { it.id == 0 }.y)
        p.close()
    }

    @Test
    fun aBrokenSceneThrowsAndNothingElse() {
        val p = TestPage(emptyMap(), PageOptions(scriptMemory = 128 shl 20))
        p.send(ToPage.Open("https://test.example/", "<!doctype html><p style='box-shadow:0 0 4px red;border-radius:4px;opacity:.5;filter:blur(2px)'>text<svg><path d='M0 0L9 9'/></svg>", "", "", true, "{\"paints\":true}")); p.settle()
        val bytes = (p.messages.last { it is FromPage.Paint } as FromPage.Paint).list; p.close()
        assertContentEquals(bytes, SceneFrame.of(bytes).toBytes())
        val r = kotlin.random.Random(5)
        repeat(20_000) { val b = bytes.copyOf(); repeat(1 + r.nextInt(3)) { b[r.nextInt(b.size)] = r.nextInt().toByte() }; try { SceneFrame.of(b) } catch (_: ProtocolException) {} }
    }
}
