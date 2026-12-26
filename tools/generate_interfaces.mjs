// Writes kiteweb-engine/embed/interfaces.txt: the interfaces of the web, as tables.
// Run it in a folder that has the npm packages "@webref/idl" and "webidl2":  node generate_interfaces.mjs <repository>
//
// One line for an interface:  Name:Parent flags     (W window, K worker, n no object, o overrides, h hidden names, g global, N namespace)
// Then one line for each member, with a space before it:
//   a name flags reflect setterType     an attribute (w writable, u unforgeable, s static, l lenient this, r replaceable, c custom element reactions)
//   m name flags required types         a method (s static, u unforgeable, p gives a promise, c custom element reactions)
//   h name                              an on... attribute
//   k name value                        a constant
//   x kind required types               a member without a name: constructor, index get, index set, name get, name set, name delete
//   i kind                              iterable: v values, p pairs
//   t name                              toString gives the attribute with this name
//   e name default                      an attribute of an event with its default, as JSON
import { createRequire } from 'node:module'
import { writeFileSync } from 'node:fs'
import { join } from 'node:path'
const require = createRequire(join(process.cwd(), 'x.js'))
const idl = await require('@webref/idl').parseAll()
const version = require('@webref/idl/package.json').version
const specs = `dom html uievents pointerevents input-events touch-events xhr fetch url FileAPI encoding cssom cssom-view css-conditional css-cascade css-cascade-6
css-animations css-animations-2 css-transitions css-transitions-2 web-animations css-font-loading css-fonts css-counter-styles css-nesting css-contain css-typed-om css-properties-values-api css-images-4
css-pseudo css-masking filter-effects geometry SVG fullscreen selection-api intersection-observer resize-observer hr-time user-timing performance-timeline navigation-timing resource-timing server-timing
paint-timing largest-contentful-paint layout-instability longtasks event-timing requestidlecallback storage clipboard-apis permissions streams compression webcrypto webcrypto-secure-curves websockets compat wai-aria
mediaqueries-5 beacon web-locks screen-orientation screen-wake-lock media-source mediasession picture-in-picture page-lifecycle referrer-policy console webidl css-view-transitions scroll-animations
orientation-event device-memory netinfo badging web-share notifications geolocation gamepad scheduling-apis cookiestore ua-client-hints savedata vibration pointerlock virtual-keyboard edit-context
css-highlight-api css-scroll-snap-2 anchors CSP mathml-core trusted-types observable svg-animations svg-paths service-workers webgl1 webgl2 webaudio mediacapture-streams media-capabilities remote-playback video-rvfc
css-anchor-position gpc webvtt mediastream-recording mst-content-hint mediacapture-fromelement`.split(/\s+/)

const defs = new Map(), partials = [], includes = [], aliases = new Map(), kinds = new Map()
for (const [, ast] of Object.entries(idl)) for (const d of ast) {
  if (d.type === 'typedef') aliases.set(d.name, d.idlType)
  if (d.name) kinds.set(d.name, kinds.get(d.name) ?? d.type)
}
const dictionaries = new Map()
for (const [name, ast] of Object.entries(idl)) for (const d of ast) {
  if (d.type === 'dictionary') { const old = dictionaries.get(d.name); if (old) old.members.push(...d.members), old.inheritance ??= d.inheritance; else dictionaries.set(d.name, { members: [...d.members], inheritance: d.inheritance }) }
  if (!specs.includes(name)) continue
  if (d.type === 'includes') includes.push(d)
  else if (['interface', 'interface mixin', 'namespace', 'callback interface'].includes(d.type)) d.partial ? partials.push(d) : defs.set(d.name, { type: d.type, name: d.name, inheritance: d.inheritance, extAttrs: d.extAttrs, members: [...d.members] })
}
for (const p of partials) defs.get(p.name)?.members.push(...p.members)
for (const i of includes) if (defs.has(i.target) && defs.has(i.includes)) defs.get(i.target).members.push(...defs.get(i.includes).members)

const has = (x, name) => x.extAttrs?.find(a => a.name === name)
const plain = { boolean: 'b', byte: 'j', octet: 'y', short: 'j', 'unsigned short': 'h', long: 'i', 'unsigned long': 'u', 'long long': 'l', 'unsigned long long': 'l', float: 'd', double: 'd', 'unrestricted float': 'f', 'unrestricted double': 'f',
  DOMString: 'S', USVString: 'S', ByteString: 'S', CSSOMString: 'S', any: 'a', object: 'a', undefined: 'a', bigint: 'a' }
const buffers = new Set('ArrayBuffer SharedArrayBuffer DataView Int8Array Uint8Array Uint8ClampedArray Int16Array Uint16Array Int32Array Uint32Array Float16Array Float32Array Float64Array BigInt64Array BigUint64Array ArrayBufferView BufferSource AllowSharedBufferSource'.split(' '))
function type(t, attrs = []) {
  const q = t.nullable ? '?' : ''
  if ([...(t.extAttrs ?? []), ...attrs].some(a => a.name === 'LegacyNullToEmptyString')) return 'N'
  if (t.union) {
    const parts = t.idlType.filter(x => !/^Trusted|^undefined$/.test(x.idlType)).map(x => type(x)), nulls = parts.some(p => p[0] === '?')
    const all = [...new Set(parts.map(p => p.replace('?', '')))], n = q || nulls ? '?' : ''
    if (all.length === 1) return n + all[0]
    if (all.length === 2 && all.includes('S') && all.some(p => p[0] === 'o')) return n + 'w' + all.find(p => p[0] === 'o').slice(1)
    if (all.every(p => p === 'z' || p === 'S')) return n + 'z'
    return 'a'
  }
  if (t.generic) return 'a'
  const name = t.idlType
  if (aliases.has(name)) { const inner = type(aliases.get(name), t.extAttrs); return q && inner[0] !== '?' && inner !== 'a' ? q + inner : inner }
  if (buffers.has(name)) return q + 'z'
  if (plain[name]) return plain[name] === 'a' ? 'a' : q + plain[name]
  switch (kinds.get(name)) {
    case 'enum': return q + 'S'
    case 'callback': return q + 'c'
    case 'callback interface': return q + 'C'
    case 'dictionary': return 'D'
    case 'interface': return defs.has(name) ? `${q}o(${name})` : 'a'
  }
  return 'a'
}
const value = v => v == null ? null : v.type === 'string' ? v.value : v.type === 'number' ? Number(v.value) : v.type === 'boolean' ? v.value : v.type === 'null' ? null : v.type === 'sequence' ? [] : v.type === 'dictionary' ? {} : v.type === 'Infinity' ? null : null
const signature = args => {
  let out = '', required = 0, optional = false
  for (const a of args) {
    if (a.variadic) { out += '*' + type(a.idlType, a.extAttrs); break }
    if (a.optional && !optional) { out += '!'; optional = true }
    if (!optional) required++
    out += type(a.idlType, a.extAttrs)
  }
  return [required, out]
}
const split = s => s.match(/[!*]?\??(?:[ow]\([^)]*\)|[a-zA-Z])/g) ?? []
function merge(list) {
  if (list.length === 1) return signature(list[0].arguments)
  const all = list.map(m => signature(m.arguments)), required = Math.min(...all.map(s => s[0]))
  const parts = all.map(s => split(s[1])), n = Math.max(...parts.map(p => p.length))
  let out = '', star = false
  for (let i = 0; i < n && !star; i++) {
    const here = [...new Set(parts.filter(p => p[i]).map(p => p[i].replace(/^[!*]/, '')))]
    star = parts.some(p => p[i]?.[0] === '*')
    if (star) out += '*'; else if (i === required) out += '!'
    out += here.length === 1 ? here[0] : here.length === 2 && here.includes('S') && here.some(p => p[0] === 'o') ? 'w' + here.find(p => p[0] === 'o').slice(1) : 'a'
  }
  return [required, out]
}
const isEvent = name => { for (let d = defs.get(name); d; d = defs.get(d.inheritance)) if (d.name === 'Event') return true; return false }
function defaults(d) { // the members of the dictionary that the constructor of an event takes
  const out = new Map()
  const init = d.members.find(m => m.type === 'constructor')?.arguments.find(a => kinds.get(a.idlType.idlType) === 'dictionary')
  for (let x = init && dictionaries.get(init.idlType.idlType); x; x = dictionaries.get(x.inheritance)) for (const m of x.members) out.set(m.name, m)
  return out
}
const zero = t => { const c = type(t); return c[0] === '?' || c === 'a' || c[0] === 'o' || c === 'z' ? null : c === 'S' ? '' : c === 'b' ? false : 0 }

const lines = [], done = new Set()
function write(name) {
  const d = defs.get(name)
  if (!d || done.has(name) || d.type === 'interface mixin') return
  done.add(name)
  if (d.type === 'callback interface') { if (d.members.some(m => m.type === 'const')) { lines.push(`${name}: WKN`); for (const m of d.members) if (m.type === 'const') lines.push(` k ${m.name} ${Number(m.value.value)}`) } return }
  if (d.inheritance) write(d.inheritance)
  const exposed = has(d, 'Exposed')?.rhs, list = exposed?.type === '*' ? ['*'] : [exposed?.value].flat().map(v => v?.value ?? v)
  let flags = ''
  if (list.includes('*') || list.includes('Window')) flags += 'W'
  if (list.some(v => v === '*' || /Worker/.test(v))) flags += 'K'
  if (!exposed) flags += 'W'
  if (has(d, 'LegacyNoInterfaceObject')) flags += 'n'
  if (has(d, 'LegacyOverrideBuiltIns')) flags += 'o'
  if (has(d, 'LegacyUnenumerableNamedProperties')) flags += 'h'
  if (has(d, 'Global')) flags += 'g'
  if (d.type === 'namespace') flags += 'N'
  lines.push(`${name}:${d.inheritance ?? ''} ${flags}`)
  if (isEvent(name)) {
    const init = defaults(d)
    for (const m of d.members) if (m.type === 'attribute' && name !== 'Event') lines.push(` e ${m.name} ${JSON.stringify(init.get(m.name)?.default ? value(init.get(m.name).default) : zero(m.idlType))}`)
  }
  const methods = new Map()
  for (const m of d.members) {
    const f = (has(m, 'CEReactions') ? 'c' : '') + (has(m, 'LegacyUnforgeable') || has(d, 'LegacyUnforgeable') ? 'u' : '') + (m.special === 'static' ? 's' : '')
    if (m.type === 'const') lines.push(` k ${m.name} ${Number(m.value.value)}`)
    else if (m.type === 'attribute') {
      const handler = /^(On\w+EventHandler|EventHandler)$/.test(m.idlType.idlType)
      if (handler) { lines.push(` h ${m.name}`); continue }
      const reflect = has(m, 'Reflect') ?? has(m, 'ReflectSetter'), only = !has(m, 'Reflect') && reflect ? '~' : ''
      const url = has(m, 'ReflectURL') ? '@' : '', positive = has(m, 'ReflectPositive') || has(m, 'ReflectNonNegative') || has(m, 'ReflectPositiveWithFallback') ? '+' : ''
      const start = has(m, 'ReflectDefault')?.rhs?.value
      const r = has(m, 'Reflect') || has(m, 'ReflectSetter') || url ? `${only}${url}${positive}${(reflect?.rhs?.value ?? m.name).replace(/"/g, '').toLowerCase()}${start !== undefined ? '=' + start : ''}` : '-'
      const writable = !m.readonly || has(m, 'PutForwards'), replace = has(m, 'Replaceable')
      const t = m.readonly && !replace && !writable ? type(m.idlType, m.extAttrs) : has(m, 'PutForwards') ? 'a' : type(m.idlType, m.extAttrs)
      lines.push(` a ${m.name} ${(writable ? 'w' : '') + f + (has(m, 'LegacyLenientThis') ? 'l' : '') + (replace ? 'r' : '') || '-'} ${r} ${t}`)
      if (m.special === 'stringifier') lines.push(` t ${m.name}`)
    } else if (m.type === 'constructor') (methods.get('*new') ?? methods.set('*new', []).get('*new')).push(m)
    else if (m.type === 'operation') {
      const special = { getter: 'get', setter: 'set', deleter: 'delete', stringifier: 'string' }[m.special]
      if (special && special !== 'string') { const key = `*${m.arguments[0].idlType.idlType === 'unsigned long' ? 'index' : 'name'}-${special}`; methods.set(key, [m]) }
      if (special === 'string') { if (!m.name) lines.push(` m toString - 0 `) }
      if (!m.name) continue
      const key = m.name; if (!methods.has(key)) methods.set(key, []); methods.get(key).push(m); methods.get(key).flags = f + (m.idlType?.generic === 'Promise' ? 'p' : '')
    } else if (m.type === 'iterable') lines.push(` i ${m.idlType.length === 2 ? 'p' : 'v'}`)
    else if (m.type === 'maplike' || m.type === 'setlike') lines.push(` i ${m.type[0]}`)
  }
  for (const [key, list] of methods) {
    const [required, types] = merge(list)
    lines.push(key[0] === '*' ? ` x ${key.slice(1)} ${required} ${types}`.trimEnd() : ` m ${key} ${list.flags || '-'} ${required} ${types}`.trimEnd())
  }
}
for (const name of [...defs.keys()].sort()) write(name)
const text = lines.join('\n')
writeFileSync(join(process.argv[2], 'kiteweb-engine/embed/interfaces.txt'),
  `# Made by tools/generate_interfaces.mjs from @webref/idl ${version}, which W3C extracts from the standards (MIT licence). Do not edit.\n${text}\n`)
console.log(lines.filter(l => l[0] !== ' ').length, 'interfaces', lines.length, 'lines', text.length, 'characters')
