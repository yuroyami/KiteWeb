package io.github.yuroyami.kiteweb.engine

import kotlin.test.Test
import kotlin.test.assertEquals

/** What scripts hear of sizes, places, scrolling and pictures. */
class GeometryTest {
    private fun quote(t: String) = "`" + t + "`"
    /** Whether [code] gives [text]. A string comes back as JSON. */
    private fun TestPage.says(text: String, code: String) = assertEquals(text, eval("String((0, eval)(${quote(code)}))")!!.removeSurrounding("\"").replace("\\\"", "\""))

    @Test
    fun sizesAndPlaces() = onPage("<!DOCTYPE html><style>body{margin:8px}#a{width:100px;height:50px;padding:5px;border:2px solid;margin-left:10px}</style><div id=a></div><div id=b style='position:absolute;left:30%;top:20px;width:40px;height:30px'></div>") {
        says("114,64,18,8", "var r = a.getBoundingClientRect(); [r.width, r.height, r.left, r.top].join()")
        says("114,64,110,60,2,2,18,8", "[a.offsetWidth, a.offsetHeight, a.clientWidth, a.clientHeight, a.clientLeft, a.clientTop, a.offsetLeft, a.offsetTop].join()")
        says("100px,50px", "[getComputedStyle(a).width, getComputedStyle(a).height].join()")
        says("200", "a.style.width = '186px'; a.offsetWidth + ''")
        says("true", "a.offsetParent === document.body && b.offsetParent === document.body")
        says("{\"x\":1,\"y\":2,\"width\":3,\"height\":4,\"top\":2,\"right\":4,\"bottom\":6,\"left\":1}", "JSON.stringify(new DOMRect(1, 2, 3, 4))")
    }

    @Test
    fun scrolling() = onPage("<!DOCTYPE html><style>body{margin:0}</style><div id=s style='width:100px;height:100px;overflow:auto'><div id=i style='height:500px'></div><p id=p style='height:20px;margin:0'></p></div><div style='height:5000px'></div><script>var said=[]; s.onscroll = () => said.push('s'); document.onscroll = () => said.push('d')</script>") {
        says("520,0,420", "var a = [s.scrollHeight, s.scrollTop]; s.scrollTop = 9999; a.concat(s.scrollTop).join()")
        says("300", "scrollTo({ top: 300 }); scrollY + ''")
        settle()
        says("s,d", "said.join()")
        says("0,true", "s.scrollTop = 0; p.scrollIntoView(); [p.getBoundingClientRect().top | 0, scrollY > 0 || s.scrollTop > 0].join()")
    }

    @Test
    fun observers() = onPage("<!DOCTYPE html><style>body{margin:0}</style><div id=a style='width:100px;height:50px'></div><div id=b style='position:absolute;top:4000px;width:10px;height:10px'></div><script>var log=[]; new ResizeObserver(l => log.push(l[0].contentRect.width + 'x' + l[0].contentRect.height)).observe(a); new IntersectionObserver(l => log.push('seen ' + l.map(x => x.target.id + x.isIntersecting))).observe(b)</script>") {
        settle()
        says("100x50|seen bfalse", "log.join('|')")
        eval("log = []; a.style.width = '70px'; scrollTo(0, 3900)")
        settle()
        says("70x50|seen btrue", "log.join('|')")
    }

    @Test
    fun pictures() = onPage("<!DOCTYPE html><body><script>var said=''; onload = () => said += 'window'</script><img id=i src='data:image/gif;base64,R0lGODlhAwACAIAAAAAAAP///yH5BAAAAAAALAAAAAADAAIAAAICjF8AOw==' onload=\"said += 'load '\"><img id=e src='data:text/plain,x' onerror=\"said += 'error '\">") {
        settle()
        says("load error window", "said")
        says("3,2,3,true", "[i.naturalWidth, i.naturalHeight, i.offsetWidth, i.complete].join()")
    }
}
