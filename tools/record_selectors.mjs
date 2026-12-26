// Asks Chrome which elements each selector finds, for the selector tests of kiteweb-dom.
// Usage: node record_selectors.mjs <wpt>/dom/nodes <kiteweb-dom>/testResources@jvm/chrome
import { createRequire } from 'node:module'
import fs from 'node:fs'
import path from 'node:path'
const { chromium } = createRequire(import.meta.url)('playwright')
const [, , nodes, out] = process.argv
const page_html = fs.readFileSync(path.join(nodes, 'ParentNode-querySelector-All-content.html'), 'utf8').replace(/<iframe[^]*?<\/iframe>/g, '')
const lists = new Function(fs.readFileSync(path.join(nodes, 'selectors.js'), 'utf8') + ';return [invalidSelectors, validSelectors]')()
const selectors = new Set(lists.flat().map(s => s.selector))
const more = `
div:nth-child(2n+1 of .a)|div:nth-last-child(-n+3)|:nth-child(odd)|:nth-child(even of p)|:nth-child( +3n - 2 )|:nth-child(n)|:nth-child(-n+0)|:nth-child(+ 3n)|:nth-child(3 n)
:nth-child(3n+ -6)|:nth-child(3 of)|:nth-of-type(2n)|:nth-last-of-type(2)|:nth-of-type(2 of p)|:nth-child(0n+4)|:nth-child(-2n+9)|:nth-child(1000000n+1)
p:has(span)|div:has(> p)|p:has(+ p)|p:has(~ p)|div:has(p, ul)|:has(:has(p))|div:has(> p > span)|*:has(~ div p)|:has()|:has(> )|div:not(:has(p))|p:has(+ p span)
:is(p, div) > span|:where(p,div) span|:is()|:is(!!, p)|:not()|:not(p, div)|:not(!!)|:not(:not(p))|:is(div p, ul li)|:not(div p)|:is(::before)|:matches(p)|:-webkit-any(p, a)
[id]|[ID]|[id=""]|[id^=""]|[id*="-p"]|[id$="1"]|[lang|=en]|[class~="a b"]|[type=TEXT]|[type=TEXT s]|[title="X" i]|[title=X I]|[a=b x]|[*|id]|[|id]|[foo|id]|*|p|foo|p|*|*
#attr-presence :link|:any-link|a:not(:link)|:visited|:root|:root > body|:empty|p:empty|:only-child|:only-of-type|:first-of-type|:last-of-type|:target
:enabled|:disabled|:checked|:required|:optional|:read-write|:read-only|:placeholder-shown|:indeterminate|:default|:defined|:open|input:disabled
:lang(en)|:lang("en")|:lang("*-GB")|:lang(en, fr)|:lang()|:lang(fr-*)|:dir(ltr)|:dir(rtl)|:dir(foo)|:DIR(LTR)
.a.b|.\\31 a|#\\#foo\\:bar|a\\ b|\\*|p,|,p|p,,p|p > > p|> p|p >|p + + p|p  ~  p|p>p|p/**/p|p /**/ p|p/**/>/**/p|*p|p*|.|#|#1|##a|.1|:|::|::before|p::before|::foo|:before|p:before:hover|::-webkit-foo|:-webkit-foo
:hover|:active|:focus|:focus-within|:focus-visible|:hover:not(p)|:foo|:foo(p)|:host|:host(p)|::slotted(p)|::part(a)|:scope|:scope > *|:scope p|&|& > p|p &|(p)|p {|p }|"p"|[|]|[id|[id=a|:not(p|:is(p
|  |p:nth-child(2):not(.a)|:nth-child(1 of :nth-child(2))|div>:first-child:last-child|p:nth-child(n+2):nth-child(-n+4)|:is(:is(p))|:not(*)|*:not(#a):not(.b)
:autofill|:fullscreen|:modal|:popover-open|:valid|:invalid|:in-range|:out-of-range|:user-valid|:user-invalid|:playing|:paused|:muted|:local-link|:target-within|:blank|:current|:past|:future`
for (const line of more.split('\n')) for (const s of line.split(/(?<!\*|\[|foo|\[\*)\|(?!=|\*|id\]|\])/)) if (s) selectors.add(s)
const browser = await chromium.launch()
const page = await browser.newPage()
await page.setContent(page_html)
await page.evaluate(() => document.querySelectorAll('script').forEach(s => s.remove()))
const html = await page.evaluate(() => { const c = document.documentElement.outerHTML; return '<!DOCTYPE html>' + c })
await page.setContent(html)
const result = await page.evaluate(list => {
  const all = [...document.querySelectorAll('*')]
  return list.map(s => { try { return [s, [...document.querySelectorAll(s)].map(e => all.indexOf(e))] } catch (e) { return [s, null] } })
}, [...selectors])
const count = await page.evaluate(() => document.querySelectorAll('*').length)
fs.writeFileSync(path.join(out, 'selectors.html'), html)
fs.writeFileSync(path.join(out, 'selectors.json'), JSON.stringify({ chrome: browser.version(), elements: count, cases: result }).replace(/\],\["/g, '],\n["'))
console.log(result.length, 'selectors,', result.filter(r => !r[1]).length, 'invalid, Chrome', browser.version())
await browser.close()
