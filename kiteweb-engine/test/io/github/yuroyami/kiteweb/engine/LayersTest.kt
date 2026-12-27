package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.protocol.*
import kotlin.test.*

/** What lies above the page: dialogs, popovers and an element that fills the screen. */
class LayersTest {
    private fun TestPage.click(x: Int, y: Int) { for (k in listOf("down", "up")) send(ToPage.Pointer(k, 1, "mouse", x.toFloat(), y.toFloat(), 0, if (k == "down") 1 else 0, 0.5f, 0, 1)) }
    private fun TestPage.key(key: String) { send(ToPage.Key(true, key, "", 0, 0, false, "")); send(ToPage.Key(false, key, "", 0, 0, false, "")); settle() }
    private val button = "position:absolute;left:0;top:0;width:100px;height:40px"

    @Test
    fun aPopoverOpensAndGoes() = onPage("<!doctype html><button popovertarget=p style='$button'>Open</button><div id=p popover><button id=i>inside</button></div>") {
        eval("window.log=[];p.addEventListener('beforetoggle',e=>log.push(e.newState));1")
        click(20, 20); assertEquals("true", eval("p.matches(':popover-open')"))
        key("Escape"); assertEquals("false", eval("p.matches(':popover-open')"))
        // A press beside it closes it too.
        click(20, 20); click(350, 5); assertEquals("\"open,closed,open,closed\"", eval("log.join()"))
    }

    @Test
    fun aModalDialogKeepsThePageAway() = onPage("<!doctype html><button onclick='window.hit=1' style='$button'>x</button><dialog id=d><form method=dialog><input id=t><button id=ok value=yes>ok</button></form></dialog>") {
        eval("d.showModal();1"); assertEquals("\"t\"", eval("document.activeElement.id"))
        click(20, 20); assertEquals("null", eval("window.hit ?? null"))
        eval("window.log=[];d.onclose=()=>log.push(d.returnValue);ok.click()"); settle()
        assertEquals("[false,[\"yes\"]]", eval("[d.open, log]"))
        click(20, 20); assertEquals("1", eval("window.hit"))
    }

    @Test
    fun oneOfTheDetailsIsOpen() = onPage("<!doctype html><details name=a open id=x><summary>1</summary></details><details name=a id=y><summary>2</summary></details>") {
        eval("y.open=true"); assertEquals("[false,true]", eval("[x.open,y.open]"))
    }

    @Test
    fun onlyAPersonFillsTheScreen() = onPage("<!doctype html><button id=b onclick='this.requestFullscreen().then(() => window.done = document.fullscreenElement === b)' style='$button'>x</button>") {
        assertEquals("\"TypeError\"", eval("b.requestFullscreen().catch(e => e.name)"))
        click(20, 20); settle(); assertEquals("true", eval("window.done"))
        assertEquals(true, (messages.last { it is FromPage.Fullscreen } as FromPage.Fullscreen).isOn)
        key("Escape"); assertEquals("null", eval("document.fullscreenElement")); assertEquals(false, (messages.last { it is FromPage.Fullscreen } as FromPage.Fullscreen).isOn)
    }

    @Test
    fun aLinkInThePageScrolls() = onPage("<!doctype html><body style='margin:0'><a href='#there' id=a>go</a><div style='height:2000px'></div><details id=x><summary>s</summary><p id=there>here</p></details><div style='height:2000px'>") {
        eval("a.click()"); settle(); assertEquals("[true,true,0]", eval("[scrollY > 1900, x.open, Math.round(there.getBoundingClientRect().top)]"))
        assertEquals("[true,\"here\"]", eval("[find('here'), String(getSelection())]"))
    }
}
