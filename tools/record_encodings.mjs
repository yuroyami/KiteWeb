// Records what Chrome decodes from many bytes in each encoding, as hashes, for the tests of kiteweb-base.
// Usage: node record_encodings.mjs <kiteweb-base>/testResources@jvm/chrome
import { createRequire } from 'node:module'
import fs from 'node:fs'
import path from 'node:path'
const { chromium } = createRequire(import.meta.url)('playwright')
const browser = await chromium.launch()
const page = await browser.newPage()
const out = await page.evaluate(() => {
  const names = ('utf-8 ibm866 iso-8859-2 iso-8859-3 iso-8859-4 iso-8859-5 iso-8859-6 iso-8859-7 iso-8859-8 iso-8859-8-i iso-8859-10 iso-8859-13 iso-8859-14 ' +
    'iso-8859-15 iso-8859-16 koi8-r koi8-u macintosh windows-874 windows-1250 windows-1251 windows-1252 windows-1253 windows-1254 windows-1255 windows-1256 ' +
    'windows-1257 windows-1258 x-mac-cyrillic gbk gb18030 big5 euc-jp iso-2022-jp shift_jis euc-kr utf-16be utf-16le x-user-defined').split(' ')
  const hash = s => { let h = 0; for (let i = 0; i < s.length; i++) h = (Math.imul(h, 31) + s.charCodeAt(i)) | 0; return h }
  const result = {}
  for (const name of names) {
    const d = new TextDecoder(name, { ignoreBOM: true }), list = []
    // Every pair of bytes, one hash for each first byte.
    for (let a = 0; a < 256; a++) {
      let h = 0
      for (let b = 0; b < 256; b++) h = (Math.imul(h, 31) + hash(d.decode(new Uint8Array([a, b])))) | 0
      list.push(h)
    }
    // Random runs of bytes, weighted to what starts sequences of three, four and more bytes.
    let seed = 99
    const rnd = n => { seed = (seed * 48271) % 2147483647; return Math.floor(seed / 65536) % n }
    const some = [0x1b, 0x24, 0x28, 0x42, 0x4a, 0x49, 0x40, 0x81, 0x30, 0x39, 0x84, 0x90, 0x8f, 0x8e, 0xe3, 0xf0, 0x9f, 0xff, 0xfe, 0x80, 0xed, 0xa0, 0xd8, 0xdc]
    for (let i = 0; i < 400; i++) {
      const bytes = new Uint8Array(rnd(30))
      for (let k = 0; k < bytes.length; k++) bytes[k] = rnd(2) ? some[rnd(some.length)] : rnd(256)
      list.push(hash(d.decode(bytes)))
    }
    result[name] = list
  }
  return result
})
fs.mkdirSync(process.argv[2], { recursive: true })
fs.writeFileSync(path.join(process.argv[2], 'encodings.json'), JSON.stringify(out).replace(/\],/g, '],\n'))
await browser.close()
