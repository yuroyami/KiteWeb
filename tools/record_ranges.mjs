// Makes random changes to a page in Chrome and records them with the tree and the range after each one, for the tests
// of kiteweb-dom. Usage: node record_ranges.mjs <kiteweb-dom>/testResources@jvm/chrome
import { createRequire } from 'node:module'
import fs from 'node:fs'
import path from 'node:path'
const { chromium } = createRequire(import.meta.url)('playwright')
const browser = await chromium.launch()
const page = await browser.newPage()
await page.setContent('<!doctype html><div id=x></div>')
const cases = await page.evaluate(() => {
  let seed = 12345
  const rnd = n => { seed = (seed * 1103515245 + 12345) % 2147483648; return Math.floor(seed / 65536) % n }
  const start = '<p>one<b>two</b><i></i>three</p>four<ul><li>five</li><li>six<b>se<u>v</u>en</b></li></ul><!--eight-->nine'
  const out = []
  for (let c = 0; c < 300; c++) {
    const x = document.createElement('div')
    x.innerHTML = start
    const all = () => { const l = [x]; const w = document.createTreeWalker(x, NodeFilter.SHOW_ALL); while (w.nextNode()) l.push(w.currentNode); return l }
    const len = n => n.nodeType === 1 ? n.childNodes.length : n.data.length
    const range = document.createRange()
    range.selectNodeContents(x)
    const steps = []
    for (let s = 0; s < 12; s++) {
      const l = all(), i = rnd(l.length), n = l[i], o = rnd(len(n) + 1), j = rnd(l.length)
      const op = ['setStart', 'setEnd', 'setStart', 'setEnd', 'delete', 'extract', 'clone', 'insertText', 'splitText', 'replaceData', 'normalize', 'move', 'remove', 'selectNode', 'collapse', 'insertElement'][rnd(16)]
      const step = [op, i, o, j]
      let text = ''
      try {
        if (op === 'setStart') range.setStart(n, o)
        else if (op === 'setEnd') range.setEnd(n, o)
        else if (op === 'delete') range.deleteContents()
        else if (op === 'extract' || op === 'clone') { const d = document.createElement('div'); d.append(op === 'clone' ? range.cloneContents() : range.extractContents()); text = d.innerHTML }
        else if (op === 'insertText') range.insertNode(document.createTextNode('new'))
        else if (op === 'insertElement') range.insertNode(document.createElement('q'))
        else if (op === 'splitText') { if (n.nodeType === 3) n.splitText(o); else continue }
        else if (op === 'replaceData') { if (n.nodeType !== 1) n.replaceData(o, j, 'xy'); else continue }
        else if (op === 'normalize') n.normalize()
        else if (op === 'move') { if (n === x) continue; l[j].insertBefore(n, l[j].childNodes[o] || null) }
        else if (op === 'remove') { if (i < 3) continue; n.remove() }
        else if (op === 'selectNode') { if (n === x) continue; range.selectNode(n) }
        else range.collapse(o % 2 === 0)
      } catch (e) { text = '!' + e.name }
      const after = all()
      steps.push([step, text, after.map(n => n.nodeType === 1 ? '<' + n.localName + ' ' + n.childNodes.length : n.nodeType === 3 ? n.data : '<!--' + n.data).join('|'),
        [after.indexOf(range.startContainer), range.startOffset, after.indexOf(range.endContainer), range.endOffset], range.toString()])
    }
    out.push(steps)
  }
  return { start, cases: out }
})
fs.writeFileSync(path.join(process.argv[2], 'ranges.json'), JSON.stringify(cases))
await browser.close()
