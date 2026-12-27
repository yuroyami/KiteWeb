// The second part of the prelude: addresses, bytes, files, the network, messages, custom elements and the console.
// It shares the closure of prelude.js.

const listOf = v => { if (typeof v !== 'object' || v === null || typeof v[iterator] !== 'function') throw type('The object must have a callable @@iterator property.'); return [...v]; };
const pairList = (init, what) => {
  const out = [];
  if (init == null) return out;
  if (!isObject(init)) throw type(`Failed to construct '${what}': The provided value is not of a supported type.`);
  if (typeof init[iterator] === 'function') { for (const p of init) { const l = listOf(p); if (l.length !== 2) throw type(`Failed to construct '${what}': Sequence initializer must only contain pair elements`); out.push([str(l[0]), str(l[1])]); } } else for (const k of ownKeys(init)) { const d = getOwnPropertyDescriptor(init, k); if (d && d.enumerable) out.push([str(k), str(init[k])]); }
  return out;
};
const well = s => str(s).toWellFormed();

// ---- Adopted style sheets ----

const adoptedLists = new WeakMap();
const adoptedOf = node => {
  let a = adoptedLists.get(node);
  if (!a) {
    const tell = () => H.adopt(node, target.filter(() => true));
    const target = [];
    const proxy = new Proxy(target, {
      set(t, k, v) {
        const old = t[k], isIndex = typeof k === 'string' && /^\d+$/.test(k);
        t[k] = v;
        try { if (isIndex || k === 'length') tell(); } catch (e) { if (old === undefined && isIndex) t.length = +k; else t[k] = old; throw e; }
        return true;
      },
      deleteProperty(t, k) { if (+k === t.length - 1) { t.length--; tell(); return true; } return false; },
    });
    adoptedLists.set(node, a = { target, proxy, tell });
  }
  return a;
};
for (const C of [G.Document, G.ShadowRoot]) defineProperty(C.prototype, 'adoptedStyleSheets', {
  get: { get adoptedStyleSheets() { return adoptedOf(this).proxy; } }.__lookupGetter__('adoptedStyleSheets'),
  set: { set adoptedStyleSheets(v) { const list = listOf(v), a = adoptedOf(this); H.adopt(this, list); a.target.length = 0; a.target.push(...list); } }.__lookupSetter__('adoptedStyleSheets'),
  enumerable: true, configurable: true,
});

// ---- CSS ----

{
  // The rules change at once, and the answer comes later.
  const { replace } = { replace(text) {
    need(1, arguments, "replace' on 'CSSStyleSheet");
    try { this.replaceSync(text); } catch (e) { return Promise.reject(e); }
    return Promise.resolve(this);
  } };
  defineProperty(G.CSSStyleSheet.prototype, 'replace', { value: replace, writable: true, enumerable: true, configurable: true });
  const CSS = {
    escape(ident) { need(1, arguments, "escape' on 'CSS"); return H.cssEscape(str(ident)); },
    registerProperty(definition) { need(1, arguments, "registerProperty' on 'CSS"); if (!isObject(definition)) throw type("Failed to execute 'registerProperty' on 'CSS': parameter 1 is not of type 'PropertyDefinition'."); H.cssRegister(definition); },
    supports(property, value) { need(1, arguments, "supports' on 'CSS"); return arguments.length > 1 ? H.cssSupports(str(property), str(value)) : H.cssSupports(str(property)); },
  };
  defineProperty(CSS, Symbol.toStringTag, { value: 'CSS', configurable: true });
  defineProperty(G, 'CSS', { value: CSS, writable: true, configurable: true });
}

// ---- URL ----

let paramsOf, setParams;
class URLSearchParams {
  #list = []; #url = null;
  static { paramsOf = p => p.#list; setParams = (p, list, url) => { p.#list = list; if (url) p.#url = url; }; }
  constructor(init = '') {
    if (isObject(init)) this.#list = init instanceof URLSearchParams ? init.#list.map(p => [...p]) : pairList(init, 'URLSearchParams').map(([k, v]) => [well(k), well(v)]);
    else { init = str(init); this.#list = parseForm(init[0] === '?' ? init.slice(1) : init); }
  }
  #changed() { if (this.#url) urlSearch(this.#url, this.toString()); }
  get size() { return this.#list.length; }
  append(name, value) { need(2, arguments, "append' on 'URLSearchParams"); this.#list.push([well(name), well(value)]); this.#changed(); }
  delete(name, value) { need(1, arguments, "delete' on 'URLSearchParams"); name = well(name); const any = value === undefined; if (!any) value = well(value); this.#list = this.#list.filter(p => p[0] !== name || !any && p[1] !== value); this.#changed(); }
  get(name) { need(1, arguments, "get' on 'URLSearchParams"); name = well(name); const p = this.#list.find(p => p[0] === name); return p ? p[1] : null; }
  getAll(name) { need(1, arguments, "getAll' on 'URLSearchParams"); name = well(name); return this.#list.filter(p => p[0] === name).map(p => p[1]); }
  has(name, value) { need(1, arguments, "has' on 'URLSearchParams"); name = well(name); const any = value === undefined; if (!any) value = well(value); return this.#list.some(p => p[0] === name && (any || p[1] === value)); }
  set(name, value) {
    need(2, arguments, "set' on 'URLSearchParams"); name = well(name); value = well(value);
    let found = false;
    this.#list = this.#list.filter(p => { if (p[0] !== name) return true; if (found) return false; found = true; p[1] = value; return true; });
    if (!found) this.#list.push([name, value]);
    this.#changed();
  }
  sort() { this.#list = this.#list.map((p, i) => [p, i]).sort((a, b) => a[0][0] < b[0][0] ? -1 : a[0][0] > b[0][0] ? 1 : a[1] - b[1]).map(p => p[0]); this.#changed(); }
  toString() { return H.formWrite(JSON.stringify(this.#list.flat())); }
}
const parseForm = text => { const flat = H.formParse(text), out = []; for (let i = 0; i < flat.length; i += 2) out.push([flat[i], flat[i + 1]]); return out; };
expose(URLSearchParams);
pairs(URLSearchParams, p => paramsOf(p));

let urlSearch;
const blobs = new Map();
class URL {
  #p; #params = null;
  static { urlSearch = (u, text) => { u.#p = H.urlSet(u.#p[0], 'search', text); }; }
  constructor(url, base) {
    need(1, arguments, 'URL');
    this.#p = H.url(str(url), base === undefined ? null : str(base));
    if (!this.#p) throw type("Failed to construct 'URL': Invalid URL");
  }
  static parse(url, base) { need(1, arguments, "parse' on 'URL"); try { return new URL(url, base); } catch { return null; } }
  static canParse(url, base) { need(1, arguments, "canParse' on 'URL"); return H.canParse(str(url), base === undefined ? null : str(base)); }
  static createObjectURL(o) {
    if (!(o instanceof Blob)) throw type("Failed to execute 'createObjectURL' on 'URL': Overload resolution failed.");
    const url = `blob:${H.origin()}/${crypto.randomUUID()}`;
    H.blob(url, o.type, bytesOf(o));
    return url;
  }
  static revokeObjectURL(url) { H.dropBlob(str(url)); }
  #set(name, v) { this.#p = H.urlSet(this.#p[0], name, str(v)); if (name === 'search' || name === 'href') this.#sync(); }
  #sync() { if (this.#params) setParams(this.#params, parseForm(this.#p[9].slice(1)), this); }
  get href() { return this.#p[0]; }
  set href(v) { const p = H.url(str(v), null); if (!p) throw type("Failed to set the 'href' property on 'URL': Invalid URL"); this.#p = p; this.#sync(); }
  get origin() { return this.#p[1]; }
  get protocol() { return this.#p[2]; }
  set protocol(v) { this.#set('protocol', v); }
  get username() { return this.#p[3]; }
  set username(v) { this.#set('username', v); }
  get password() { return this.#p[4]; }
  set password(v) { this.#set('password', v); }
  get host() { return this.#p[5]; }
  set host(v) { this.#set('host', v); }
  get hostname() { return this.#p[6]; }
  set hostname(v) { this.#set('hostname', v); }
  get port() { return this.#p[7]; }
  set port(v) { this.#set('port', v); }
  get pathname() { return this.#p[8]; }
  set pathname(v) { this.#set('pathname', v); }
  get search() { return this.#p[9]; }
  set search(v) { this.#set('search', v); }
  get searchParams() { if (!this.#params) { this.#params = new URLSearchParams(); this.#sync(); } return this.#params; }
  get hash() { return this.#p[10]; }
  set hash(v) { this.#set('hash', v); }
  toString() { return this.#p[0]; }
  toJSON() { return this.#p[0]; }
}
expose(URL);
defineProperty(G, 'webkitURL', { value: URL, writable: true, configurable: true });

// ---- Bytes and texts ----

const view = v => v instanceof ArrayBuffer || typeof SharedArrayBuffer === 'function' && v instanceof SharedArrayBuffer ? new Uint8Array(v) : ArrayBuffer.isView(v) ? new Uint8Array(v.buffer, v.byteOffset, v.byteLength) : null;
class TextEncoder {
  get encoding() { return 'utf-8'; }
  encode(text = '') { return new Uint8Array(H.encode(str(text))); }
  encodeInto(source, destination) {
    need(2, arguments, "encodeInto' on 'TextEncoder");
    if (!(destination instanceof Uint8Array)) throw type("Failed to execute 'encodeInto' on 'TextEncoder': parameter 2 is not of type 'Uint8Array'.");
    const [read, bytes] = H.encodeInto(str(source), destination.length), b = new Uint8Array(bytes);
    destination.set(b);
    return { read, written: b.length };
  }
}
expose(TextEncoder);
class TextDecoder {
  #id = -1; #label; #fatal; #ignoreBOM; #name;
  constructor(label = 'utf-8', options) {
    const o = dictionary(options, 'TextDecoder constructor');
    this.#label = str(label); this.#fatal = !!o.fatal; this.#ignoreBOM = !!o.ignoreBOM;
    [this.#id, this.#name] = decoder(this.#label, this.#fatal, this.#ignoreBOM);
    if (this.#name === 'replacement') throw new RangeError(`Failed to construct 'TextDecoder': The encoding label provided ('${label}') is invalid.`);
  }
  get encoding() { return this.#name; }
  get fatal() { return this.#fatal; }
  get ignoreBOM() { return this.#ignoreBOM; }
  decode(input, options) {
    const bytes = input === undefined ? new Uint8Array() : view(input);
    if (!bytes) throw type("Failed to execute 'decode' on 'TextDecoder': parameter 1 is not of type 'ArrayBuffer'.");
    const text = H.decode(this.#id, bytes, !options?.stream);
    if (text === null) throw type("Failed to execute 'decode' on 'TextDecoder': The encoded data was not valid.");
    return text;
  }
}
// Decoders without a stream are the same for each use, so they are made once.
const knownDecoders = new Map();
function decoder(label, fatal, bom) { return H.newDecoder(label, fatal, bom); }
expose(TextDecoder);
const utf8 = (bytes, label = 'utf-8') => { let d = knownDecoders.get(label); if (!d) knownDecoders.set(label, d = decoder(label, false, false)[0]); return H.decode(d, bytes, true); };
const encode = text => new Uint8Array(H.encode(text));

let bytesOf;
class Blob {
  #bytes; #type;
  static { bytesOf = b => b.#bytes; }
  constructor(parts, options) {
    const o = dictionary(options, 'Blob constructor'), list = [];
    let size = 0;
    if (parts !== undefined) {
      if (!isObject(parts) || typeof parts[iterator] !== 'function') throw type("Failed to construct 'Blob': The object must have a callable @@iterator property.");
      for (const p of parts) { const b = p instanceof Blob ? p.#bytes : view(p) ?? encode(o.endings === 'native' ? str(p).replace(/\r\n?/g, '\n') : str(p)); list.push(b); size += b.length; }
    }
    if (list.length === 1) this.#bytes = list[0].slice(); else { this.#bytes = new Uint8Array(size); let at = 0; for (const b of list) { this.#bytes.set(b, at); at += b.length; } }
    const t = o.type === undefined ? '' : str(o.type);
    this.#type = /[^\x20-\x7e]/.test(t) ? '' : t.toLowerCase();
  }
  get size() { return this.#bytes.length; }
  get type() { return this.#type; }
  slice(from = 0, to = this.size, type = '') { return new Blob([this.#bytes.slice(from, to)], { type }); }
  async text() { return utf8(this.#bytes); }
  async arrayBuffer() { return this.#bytes.slice().buffer; }
  async bytes() { return this.#bytes.slice(); }
  stream() { const b = this.#bytes; return new ReadableStream({ type: 'bytes', start(c) { if (b.length) c.enqueue(b.slice()); c.close(); } }); }
}
expose(Blob);
class File extends Blob {
  #name; #time;
  constructor(parts, name, options) { need(2, arguments, 'File'); super(parts, options); this.#name = well(name); this.#time = options?.lastModified === undefined ? Date.now() : Math.trunc(options.lastModified); }
  get name() { return this.#name; }
  get lastModified() { return this.#time; }
  get webkitRelativePath() { return ''; }
}
expose(File);
let makingList = false;
class FileList {
  constructor() { if (!makingList) throw type('Illegal constructor'); }
  get length() { let n = 0; while (n in this) n++; return n; }
  item(i) { return this[i] ?? null; }
}
expose(FileList);
defineProperty(FileList.prototype, iterator, { value: Array.prototype.values, writable: true, configurable: true });
const fileList = files => { makingList = true; try { const l = new FileList(); files.forEach((f, i) => defineProperty(l, i, { value: f, enumerable: true, configurable: true })); return l; } finally { makingList = false; } };

function onProperties(C, names) { for (const n of names) mix(C.prototype, { get ['on' + n]() { return handler(this, 'on' + n); }, set ['on' + n](v) { handler(this, 'on' + n, v); } }); }
const base64 = bytes => { let s = ''; for (let i = 0; i < bytes.length; i += 8192) s += String.fromCharCode.apply(null, bytes.subarray(i, i + 8192)); return btoa(s); };
class FileReader extends G.EventTarget {
  #state = 0; #result = null; #error = null; #run = 0;
  get readyState() { return this.#state; }
  get result() { return this.#result; }
  get error() { return this.#error; }
  #read(blob, make) {
    if (!(blob instanceof Blob)) throw type("Failed to execute 'read' on 'FileReader': parameter 1 is not of type 'Blob'.");
    if (this.#state === 1) throw err('InvalidStateError', 'The object is already busy reading Blobs.');
    this.#state = 1; this.#result = null; this.#error = null;
    const run = ++this.#run, total = blob.size, init = { lengthComputable: true, loaded: total, total };
    setTimeout(() => {
      if (run !== this.#run) return;
      simplePut(this, 'loadstart', { lengthComputable: true, loaded: 0, total });
      this.#state = 2; this.#result = make(bytesOf(blob));
      if (total) simplePut(this, 'progress', init);
      simplePut(this, 'load', init);
      if (this.#state !== 1) simplePut(this, 'loadend', init);
    }, 0);
  }
  readAsArrayBuffer(b) { this.#read(b, x => x.slice().buffer); }
  readAsBinaryString(b) { this.#read(b, x => { let s = ''; for (const c of x) s += String.fromCharCode(c); return s; }); }
  readAsText(b, label = 'utf-8') { this.#read(b, x => utf8(x, label)); }
  readAsDataURL(b) { this.#read(b, x => `data:${b.type || 'application/octet-stream'};base64,${base64(x)}`); }
  abort() { if (this.#state !== 1) return; this.#run++; this.#state = 2; this.#result = null; this.#error = err('AbortError', 'The read was aborted.'); simplePut(this, 'abort', {}); simplePut(this, 'loadend', {}); }
}
constants(FileReader, { EMPTY: 0, LOADING: 1, DONE: 2 });
class FileReaderSync {
  #bytes(b) { if (!(b instanceof Blob)) throw type("Failed to execute 'read' on 'FileReaderSync': parameter 1 is not of type 'Blob'."); return bytesOf(b); }
  readAsArrayBuffer(b) { return this.#bytes(b).slice().buffer; }
  readAsBinaryString(b) { let s = ''; for (const c of this.#bytes(b)) s += String.fromCharCode(c); return s; }
  readAsText(b, label = 'utf-8') { return utf8(this.#bytes(b), label); }
  readAsDataURL(b) { return `data:${b.type || 'application/octet-stream'};base64,${base64(this.#bytes(b))}`; }
}
expose(FileReaderSync);
onProperties(FileReader, ['loadstart', 'progress', 'load', 'abort', 'error', 'loadend']);
expose(FileReader);
const simplePut = (t, name, init) => fireAt(t, new ProgressEvent(name, init));

let formList;
class FormData {
  #list = [];
  static { formList = (f, list) => list ? f.#list = list : f.#list; }
  constructor(form, submitter = null) {
    if (form !== undefined) {
      if (!is(form, 'HTMLFormElement')) throw type("Failed to construct 'FormData': parameter 1 is not of type 'HTMLFormElement'.");
      const flat = H.formEntries(form, submitter);
      this.#list = entriesOf(flat);
      simpleWith(form, 'formdata', FormDataEvent, { formData: this, bubbles: true });
    }
  }
  #value(name, value, file) { if (value instanceof Blob) return [name, value instanceof File && file === undefined ? value : new File([value], file === undefined ? 'blob' : str(file), { type: value.type })]; if (file !== undefined) throw type("parameter 2 is not of type 'Blob'."); return [name, well(value)]; }
  append(name, value, file) { need(2, arguments, "append' on 'FormData"); this.#list.push(this.#value(well(name), value, file)); }
  delete(name) { name = well(name); this.#list = this.#list.filter(p => p[0] !== name); }
  get(name) { name = well(name); const p = this.#list.find(p => p[0] === name); return p ? p[1] : null; }
  getAll(name) { name = well(name); return this.#list.filter(p => p[0] === name).map(p => p[1]); }
  has(name) { name = well(name); return this.#list.some(p => p[0] === name); }
  set(name, value, file) {
    need(2, arguments, "set' on 'FormData");
    const p = this.#value(well(name), value, file); let found = false;
    this.#list = this.#list.flatMap(q => { if (q[0] !== p[0]) return [q]; if (found) return []; found = true; return [p]; });
    if (!found) this.#list.push(p);
  }
}
expose(FormData);
pairs(FormData, f => formList(f));
const entriesOf = flat => { const out = []; for (let i = 0; i < flat.length; i += 2) { const v = flat[i + 1]; if (v instanceof FileList) { if (v.length) for (const f of v) out.push([flat[i], f]); else out.push([flat[i], new File([], '', { type: 'application/octet-stream' })]); } else out.push([flat[i], v]); } return out; };
const simpleWith = (t, name, C, init) => fireAt(t, new C(name, init));
function multipart(list) {
  const boundary = '----KiteWebFormBoundary' + crypto.randomUUID().replaceAll('-', '').slice(0, 16), parts = [], q = s => s.replace(/\r\n|\r|\n/g, '%0D%0A').replaceAll('"', '%22');
  for (const [k, v] of list) {
    parts.push(`--${boundary}\r\nContent-Disposition: form-data; name="${q(k)}"`);
    if (typeof v === 'string') parts.push(`\r\n\r\n${v.replace(/\r\n|\r|\n/g, '\r\n')}\r\n`); else parts.push(`; filename="${q(v.name)}"\r\nContent-Type: ${v.type || 'application/octet-stream'}\r\n\r\n`, v, '\r\n');
  }
  parts.push(`--${boundary}--\r\n`);
  return [bytesOf(new Blob(parts)), `multipart/form-data; boundary=${boundary}`];
}

// ---- Headers, Request, Response, fetch ----

const isToken = s => /^[!#$%&'*+\-.^_`|~0-9A-Za-z]+$/.test(s);
const forbidden = new Set('accept-charset accept-encoding access-control-request-headers access-control-request-method connection content-length cookie cookie2 date dnt expect host keep-alive origin referer set-cookie te trailer transfer-encoding upgrade via'.split(' '));
const isForbidden = n => forbidden.has(n) || n.startsWith('proxy-') || n.startsWith('sec-');
let headerList;
class Headers {
  #list = []; #guard = 'none';
  static { headerList = (h, list, guard) => { if (list) h.#list = list; if (guard) h.#guard = guard; return h.#list; }; }
  constructor(init) { if (init !== undefined) { if (init === null) throw type("Failed to construct 'Headers': The provided value is not of a supported type."); for (const [k, v] of init instanceof Headers ? init.#list : pairList(init, 'Headers')) this.append(k, v); } }
  #check(name, value) {
    name = str(name); if (!isToken(name)) throw type(`Invalid header name: ${name}`);
    if (value !== undefined) { value = str(value).replace(/^[\t\n\r ]+|[\t\n\r ]+$/g, ''); if (/[\0\r\n]|[^\0-\xff]/.test(value)) throw type('Invalid header value'); }
    if (this.#guard === 'immutable') throw type('Headers are immutable');
    name = name.toLowerCase();
    return [name, value, this.#guard === 'request' && isForbidden(name)];
  }
  append(name, value) { need(2, arguments, "append' on 'Headers"); const [n, v, no] = this.#check(name, value); if (!no) this.#list.push([n, v]); }
  delete(name) { const [n, , no] = this.#check(name); if (!no) this.#list = this.#list.filter(p => p[0] !== n); }
  get(name) { name = str(name); if (!isToken(name)) throw type('Invalid name'); name = name.toLowerCase(); const l = this.#list.filter(p => p[0] === name); return l.length ? l.map(p => p[1]).join(', ') : null; }
  getSetCookie() { return this.#list.filter(p => p[0] === 'set-cookie').map(p => p[1]); }
  has(name) { name = str(name); if (!isToken(name)) throw type('Invalid name'); name = name.toLowerCase(); return this.#list.some(p => p[0] === name); }
  set(name, value) { need(2, arguments, "set' on 'Headers"); const [n, v, no] = this.#check(name, value); if (no) return; const i = this.#list.findIndex(p => p[0] === n); this.#list = this.#list.filter((p, k) => p[0] !== n || k === i); if (i < 0) this.#list.push([n, v]); else this.#list[this.#list.findIndex(p => p[0] === n)] = [n, v]; }
}
expose(Headers);
pairs(Headers, h => { const names = [...new Set(headerList(h).map(p => p[0]))].sort(); return names.flatMap(n => n === 'set-cookie' ? headerList(h).filter(p => p[0] === n) : [[n, h.get(n)]]); });

// The bytes and the type of whatever a script sends.
function extract(body) {
  if (body instanceof Blob) return [bytesOf(body), body.type || null];
  if (body instanceof FormData) return multipart(formList(body));
  if (body instanceof URLSearchParams) return [encode(body.toString()), 'application/x-www-form-urlencoded;charset=UTF-8'];
  const v = view(body);
  if (v) return [v.slice(), null];
  return [encode(well(body)), 'text/plain;charset=UTF-8'];
}
const bodyState = new WeakMap();
const mimeOf = o => bodyState.get(o).headers.get('content-type');
async function consume(o) {
  const b = bodyState.get(o);
  if (b.stream ? isDisturbed(b.stream) || b.stream.locked : b.used) throw type('body stream already read');
  if (b.stream) { const r = newReader(recordOf(b.stream, 'readable')), parts = []; for (;;) { const d = later(); read(r, askWith(d)); const { value, done } = await d.promise; if (done) break; if (!(value instanceof Uint8Array)) throw type('Received a chunk that is not a Uint8Array'); parts.push(value); } return bytesOf(new Blob(parts)); }
  b.used = b.bytes !== null;
  if (b.load) return await b.load;
  return b.bytes ?? new Uint8Array();
}
const bodyMembers = {
  get body() { const b = bodyState.get(this); if (b.stream) return b.stream; if (b.bytes === null && !b.load) return null; const { bytes, load, live } = b; b.stream = live ? live() : new ReadableStream({ type: 'bytes', async start(c) { const x = load ? await load : bytes; if (x.length) c.enqueue(x); c.close(); } }); if (b.used) recordOf(b.stream, 'readable').disturbed = true; return b.stream; },
  get bodyUsed() { const b = bodyState.get(this); return b.stream ? isDisturbed(b.stream) : b.used; },
  async arrayBuffer() { const b = await consume(this); return b.buffer.byteLength === b.length ? b.buffer : b.slice().buffer; },
  async bytes() { return consume(this); },
  async blob() { return new Blob([await consume(this)], { type: mimeOf(this) ?? '' }); },
  async text() { return utf8(await consume(this)); },
  async json() { return JSON.parse(utf8(await consume(this))); },
  async formData() {
    const bytes = await consume(this), mime = mimeOf(this) ?? '', f = new FormData();
    if (/^application\/x-www-form-urlencoded/i.test(mime)) { formList(f, parseForm(utf8(bytes))); return f; }
    const m = /boundary="?([^";]+)"?/i.exec(mime);
    if (!m || !/^multipart\/form-data/i.test(mime)) throw type('Failed to fetch');
    let s = ''; for (const c of bytes) s += String.fromCharCode(c);
    for (const part of s.split('--' + m[1]).slice(1, -1)) {
      const i = part.indexOf('\r\n\r\n'), head = utf8(Uint8Array.from(part.slice(0, i), c => c.charCodeAt(0))), data = Uint8Array.from(part.slice(i + 4, -2), c => c.charCodeAt(0));
      const name = / name="([^"]*)"/i.exec(head), file = /filename="([^"]*)"/i.exec(head), t = /content-type:\s*([^\r\n]+)/i.exec(head);
      if (!name) throw type('Failed to fetch');
      const plain = x => x.replaceAll('%22', '"').replaceAll('%0D%0A', '\r\n');
      if (file) f.append(plain(name[1]), new File([data], plain(file[1]), { type: t?.[1] ?? 'text/plain' })); else f.append(plain(name[1]), utf8(data));
    }
    return f;
  },
};
const methodOf = m => { m = str(m); if (!isToken(m)) throw type(`'${m}' is not a valid HTTP method.`); const u = m.toUpperCase(); if (u === 'CONNECT' || u === 'TRACE' || u === 'TRACK') throw type(`'${m}' HTTP method is unsupported.`); return ['DELETE', 'GET', 'HEAD', 'OPTIONS', 'POST', 'PUT'].includes(u) ? u : m; };
const choice = (v, list, what) => { v = str(v); if (!list.includes(v)) throw type(`The provided value '${v}' is not a valid enum value of type ${what}.`); return v; };
class Request {
  #r;
  constructor(input, init) {
    need(1, arguments, 'Request');
    const d = dictionary(init, 'Request constructor'), old = input instanceof Request ? input.#r : null;
    const r = this.#r = old ? { ...old } : { method: 'GET', mode: 'cors', credentials: 'same-origin', cache: 'default', redirect: 'follow', referrer: 'about:client', referrerPolicy: '', integrity: '', keepalive: false, signal: null, url: '' };
    if (!old) { const p = H.url(str(input), H.base()); if (!p) throw type(`Failed to construct 'Request': Failed to parse URL from ${input}`); if (p[3] || p[4]) throw type(`Failed to construct 'Request': Request cannot be constructed from a URL that includes credentials: ${input}`); r.url = p[0]; }
    if (d.method !== undefined) r.method = methodOf(d.method);
    if (d.mode !== undefined) { r.mode = choice(d.mode, ['cors', 'no-cors', 'same-origin', 'navigate'], 'RequestMode'); if (r.mode === 'navigate') throw type("Failed to construct 'Request': Cannot construct a Request with a RequestInit whose mode member is set as 'navigate'."); }
    if (d.credentials !== undefined) r.credentials = choice(d.credentials, ['omit', 'same-origin', 'include'], 'RequestCredentials');
    if (d.cache !== undefined) r.cache = choice(d.cache, ['default', 'no-store', 'reload', 'no-cache', 'force-cache', 'only-if-cached'], 'RequestCache');
    if (d.redirect !== undefined) r.redirect = choice(d.redirect, ['follow', 'error', 'manual'], 'RequestRedirect');
    if (d.referrer !== undefined) r.referrer = str(d.referrer); if (d.referrerPolicy !== undefined) r.referrerPolicy = str(d.referrerPolicy);
    if (d.integrity !== undefined) r.integrity = str(d.integrity); if (d.keepalive !== undefined) r.keepalive = !!d.keepalive;
    const signal = d.signal !== undefined ? d.signal : old ? old.signal : null;
    if (signal != null && !isSignal(signal)) throw type("Failed to construct 'Request': member signal is not of type AbortSignal.");
    r.signal = anySignal(signal ? [signal] : []);
    const headers = r.headers = new Headers();
    headerList(headers, null, 'request');
    if (d.headers !== undefined) for (const [k, v] of new Headers(d.headers)) headers.append(k, v); else if (old) headerList(headers, headerList(old.headers).map(p => [...p]));
    let bytes = null, stream = null;
    if (d.body != null) {
      if (r.method === 'GET' || r.method === 'HEAD') throw type("Failed to construct 'Request': Request with GET/HEAD method cannot have body.");
      if (d.body instanceof ReadableStream) stream = d.body; else { const [b, t] = extract(d.body); bytes = b; if (t && !headers.has('content-type')) headers.append('Content-Type', t); }
    } else if (old) { const b = bodyState.get(input); if (b.used || b.stream && isDisturbed(b.stream)) { if (b.bytes !== null) throw type("Failed to construct 'Request': Cannot construct a Request with a Request object that has already been used."); } bytes = b.bytes; stream = b.stream; b.used = bytes !== null; }
    bodyState.set(this, { headers, bytes, stream, used: false });
  }
  get method() { return this.#r.method; }
  get url() { return this.#r.url; }
  get headers() { return this.#r.headers; }
  get destination() { return ''; }
  get referrer() { return this.#r.referrer; }
  get referrerPolicy() { return this.#r.referrerPolicy; }
  get mode() { return this.#r.mode; }
  get credentials() { return this.#r.credentials; }
  get cache() { return this.#r.cache; }
  get redirect() { return this.#r.redirect; }
  get integrity() { return this.#r.integrity; }
  get keepalive() { return this.#r.keepalive; }
  get signal() { return this.#r.signal; }
  get duplex() { return 'half'; }
  clone() { if (this.bodyUsed) throw type("Failed to execute 'clone' on 'Request': Request body is already used"); const r = new Request(this); bodyState.get(this).used = false; return r; }
}
mix(Request.prototype, bodyMembers);
expose(Request);
let makeResponse;
class Response {
  #r;
  static { makeResponse = (r, body) => { const x = new Response(); x.#r = r; headerList(r.headers, null, 'immutable'); bodyState.set(x, { headers: r.headers, bytes: null, stream: null, used: false, ...body }); return x; }; }
  constructor(body = null, init) {
    const d = dictionary(init, 'Response constructor'), status = d.status === undefined ? 200 : +d.status & 0xffff, statusText = d.statusText === undefined ? '' : str(d.statusText);
    if (status < 200 || status > 599) throw new RangeError(`Failed to construct 'Response': The status provided (${status}) is outside the range [200, 599].`);
    const headers = new Headers(d.headers);
    let bytes = null, stream = null;
    if (body !== null && body !== undefined) {
      if ([204, 205, 304].includes(status)) throw type("Failed to construct 'Response': Response with null body status cannot have body");
      if (body instanceof ReadableStream) stream = body; else { const [b, t] = extract(body); bytes = b; if (t && !headers.has('content-type')) headers.append('Content-Type', t); }
    }
    this.#r = { type: 'default', url: '', redirected: false, status, statusText, headers };
    bodyState.set(this, { headers, bytes, stream, used: false });
  }
  static error() { return makeResponse({ type: 'error', url: '', redirected: false, status: 0, statusText: '', headers: new Headers() }); }
  static redirect(url, status = 302) { const p = H.url(str(url), H.base()); if (!p) throw type('Invalid URL'); if (![301, 302, 303, 307, 308].includes(status)) throw new RangeError('Invalid status code'); return makeResponse({ type: 'default', url: '', redirected: false, status, statusText: '', headers: new Headers({ location: p[0] }) }); }
  static json(data, init) { const t = JSON.stringify(data); if (t === undefined) throw type('The data is not JSON serializable'); const r = new Response(t, init); if (!new Headers(init?.headers).has('content-type')) r.headers.set('Content-Type', 'application/json'); return r; }
  get type() { return this.#r.type; }
  get url() { return this.#r.url; }
  get redirected() { return this.#r.redirected; }
  get status() { return this.#r.status; }
  get ok() { return this.#r.status >= 200 && this.#r.status < 300; }
  get statusText() { return this.#r.statusText; }
  get headers() { return this.#r.headers; }
  clone() {
    if (this.bodyUsed || this.body?.locked) throw type("Failed to execute 'clone' on 'Response': Response body is already used");
    const b = bodyState.get(this), copy = { bytes: b.bytes, used: false };
    if (b.load) copy.load = b.load.then(x => x.slice()); else if (b.stream && b.bytes === null) { const [x, y] = teeReadable(recordOf(b.stream, 'readable'), true); b.stream = x.o; copy.stream = y.o; }
    return makeResponse({ ...this.#r, headers: headerListCopy(this.#r.headers) }, copy);
  }
}
const headerListCopy = h => { const x = new Headers(); headerList(x, headerList(h).map(p => [...p])); return x; };
mix(Response.prototype, bodyMembers);
expose(Response);

const loads = new Map();
const headersOf = flat => { const h = new Headers(), l = []; for (let i = 0; i < flat.length; i += 2) l.push([flat[i].toLowerCase(), flat[i + 1]]); headerList(h, l); return h; };
const join = parts => bytesOf(new Blob(parts));
mix(G, {
  fetch(input, init) {
    need(1, arguments, "fetch' on 'Window");
    let request;
    try { request = new Request(input, init); } catch (e) { return Promise.reject(e); }
    const { promise, resolve, reject } = Promise.withResolvers(), signal = request.signal, body = bodyState.get(request);
    if (signal.aborted) return Promise.reject(signal.reason);
    const send = bytes => {
      const headers = headerList(request.headers).flat();
      if (!request.headers.has('accept')) headers.push('Accept', '*/*');
      const whole = Promise.withResolvers(); whole.promise.catch(() => {});
      let parts = [], live = null, ended = null;
      const id = H.request(request.method, request.url, JSON.stringify(headers), bytes ?? undefined, JSON.stringify([request.mode, request.credentials, request.cache, request.redirect, request.integrity]), '');
      const stop = onAbort(signal, () => { loads.delete(id); H.cancel(id); reject(signal.reason); whole.reject(signal.reason); live?.error(signal.reason); });
      loads.set(id, {
        start(url, status, statusText, flat, kind) {
          const none = [101, 103, 204, 205, 304].includes(status) || request.method === 'HEAD';
          resolve(makeResponse({ type: kind || 'basic', url: kind === 'opaque' ? '' : url.split('#')[0], redirected: url.split('#')[0] !== request.url.split('#')[0], status, statusText, headers: headersOf(flat) },
            none ? {} : { load: whole.promise, live: () => new ReadableStream({ type: 'bytes', start(c) { live = c; for (const p of parts) if (p.length) c.enqueue(p); parts = null; if (ended === true) c.close(); else if (ended) c.error(ended); }, cancel() { H.cancel(id); } }) }));
        },
        data(b) { b = new Uint8Array(b); if (!b.length) return; if (live) { try { live.enqueue(b); } catch {} } else parts.push(b); },
        end(error) {
          loads.delete(id); stop();
          if (error !== null) { const e = type('Failed to fetch'); ended = e; reject(e); whole.reject(e); live?.error(e); } else { ended = true; if (live) { try { live.close(); } catch {} } else { const all = join(parts); parts = [all]; whole.resolve(all); } }
        },
      });
    };
    if (body.stream) consume(request).then(send, reject); else { body.used = body.bytes !== null; send(body.bytes); }
    return promise;
  },
});

// ---- XMLHttpRequest ----

class XMLHttpRequestEventTarget extends G.EventTarget { constructor() { if (new.target === XMLHttpRequestEventTarget) throw type('Illegal constructor'); super(); } }
const loadEvents = ['loadstart', 'progress', 'abort', 'error', 'load', 'timeout', 'loadend'];
onProperties(XMLHttpRequestEventTarget, loadEvents);
expose(XMLHttpRequestEventTarget);
let makingUpload = false;
class XMLHttpRequestUpload extends XMLHttpRequestEventTarget { constructor() { if (!makingUpload) throw type('Illegal constructor'); super(); } }
expose(XMLHttpRequestUpload);
class XMLHttpRequest extends XMLHttpRequestEventTarget {
  #state = 0; #method; #url; #async = true; #headers = new Headers(); #timeout = 0; #credentials = false; #type = ''; #upload; #id = 0; #sent = false; #parts = []; #size = 0; #head = null; #cache; #mime = null; #error = false; #timer = 0; #total = 0; #ended = false;
  constructor() { super(); makingUpload = true; try { this.#upload = new XMLHttpRequestUpload(); } finally { makingUpload = false; } headerList(this.#headers, null, 'request'); }
  get onreadystatechange() { return handler(this, 'onreadystatechange'); }
  set onreadystatechange(v) { handler(this, 'onreadystatechange', v); }
  get readyState() { return this.#state; }
  #go(state) { this.#state = state; simple(this, 'readystatechange'); }
  open(method, url, async = true, user, password) {
    need(2, arguments, "open' on 'XMLHttpRequest");
    method = str(method); if (!isToken(method)) throw err('SyntaxError', `'${method}' is not a valid HTTP method.`);
    try { method = methodOf(method); } catch (e) { throw err('SecurityError', e.message); }
    const p = H.url(str(url), H.base()); if (!p) throw err('SyntaxError', 'Invalid URL');
    if (!async && (this.#timeout || this.#type)) throw err('InvalidAccessError', 'Synchronous requests must not set a timeout or a response type.');
    this.#stop();
    this.#method = method; this.#url = p[0]; this.#async = !!async; this.#headers = new Headers(); headerList(this.#headers, null, 'request'); this.#sent = false; this.#clear();
    if (this.#state !== 1) this.#go(1);
  }
  #clear() { this.#parts = []; this.#size = 0; this.#head = null; this.#cache = undefined; this.#error = false; this.#ended = false; this.#total = 0; }
  #stop() { if (this.#id) { loads.delete(this.#id); H.cancel(this.#id); this.#id = 0; } clearTimeout(this.#timer); }
  setRequestHeader(name, value) { need(2, arguments, "setRequestHeader' on 'XMLHttpRequest"); if (this.#state !== 1 || this.#sent) throw err('InvalidStateError', "The object's state must be OPENED."); value = str(value); if (!isToken(str(name)) || /[\0\r\n]/.test(value)) throw err('SyntaxError', 'Not a valid header.'); const old = this.#headers.get(name); if (old !== null) this.#headers.set(name, `${old}, ${value.trim()}`); else this.#headers.append(name, value); }
  get timeout() { return this.#timeout; }
  set timeout(v) { if (!this.#async && this.#state) throw err('InvalidAccessError', 'Timeouts cannot be set for synchronous requests.'); this.#timeout = v >>> 0; }
  get withCredentials() { return this.#credentials; }
  set withCredentials(v) { if (this.#state > 1 || this.#sent) throw err('InvalidStateError', 'The request was sent.'); this.#credentials = !!v; }
  get upload() { return this.#upload; }
  send(body = null) {
    if (this.#state !== 1 || this.#sent) throw err('InvalidStateError', "The object's state must be OPENED.");
    let bytes = null;
    if (this.#method !== 'GET' && this.#method !== 'HEAD' && body != null) {
      let t;
      if (is(body, 'Document')) { bytes = encode(new XMLSerializer().serializeToString(body)); t = `${body.contentType};charset=UTF-8`; } else [bytes, t] = extract(body);
      if (t && !this.#headers.has('content-type')) this.#headers.append('Content-Type', t);
    }
    if (!this.#headers.has('accept')) this.#headers.append('Accept', '*/*');
    this.#sent = true; this.#clear();
    const headers = JSON.stringify(headerList(this.#headers).flat());
    if (!this.#async) {
      const r = H.syncRequest(this.#method, this.#url, headers, bytes ?? undefined);
      if (!r) { this.#state = 4; this.#error = true; this.#sent = false; throw err('NetworkError', `Failed to load '${this.#url}'.`); }
      this.#head = { url: r[0], status: r[1], statusText: r[2], headers: headersOf(r[3]) }; this.#parts = [new Uint8Array(r[4])]; this.#size = this.#parts[0].length; this.#ended = true; this.#sent = false;
      this.#go(4); this.#progress('load'); this.#progress('loadend');
      return;
    }
    this.#progress('loadstart');
    const up = bytes && this.#upload && heardAnything(this.#upload) ? bytes.length : 0;
    if (up) simplePut(this.#upload, 'loadstart', { lengthComputable: true, loaded: 0, total: up });
    if (this.#state !== 1 || !this.#sent) return;
    const id = this.#id = H.request(this.#method, this.#url, headers, bytes ?? undefined, JSON.stringify(['cors', this.#credentials ? 'include' : 'same-origin', 'default', 'follow', '', 'xhr']), '');
    loads.set(id, {
      start: (url, status, statusText, flat) => {
        if (up) for (const n of ['progress', 'load', 'loadend']) simplePut(this.#upload, n, { lengthComputable: true, loaded: up, total: up });
        this.#head = { url, status, statusText, headers: headersOf(flat) }; this.#total = +(this.#head.headers.get('content-length') ?? 0) || 0; this.#go(2);
      },
      data: b => { b = new Uint8Array(b); this.#parts.push(b); this.#size += b.length; this.#cache = undefined; this.#state = 3; simple(this, 'readystatechange'); if (this.#id === id) this.#progress('progress'); },
      end: error => { loads.delete(id); clearTimeout(this.#timer); this.#id = 0; if (error !== null) return this.#fail('error'); this.#ended = true; this.#sent = false; this.#go(4); if (this.#state === 4) { this.#progress('load'); this.#progress('loadend'); } },
    });
    if (this.#timeout) this.#timer = setTimeout(() => { this.#stop(); this.#fail('timeout'); }, this.#timeout);
  }
  #progress(name) { simplePut(this, name, { lengthComputable: this.#total > 0 && this.#total >= this.#size, loaded: this.#size, total: this.#total >= this.#size ? this.#total : 0 }); }
  #fail(name) { this.#clear(); this.#sent = false; this.#error = true; this.#state = 4; simple(this, 'readystatechange'); simplePut(this, name, {}); simplePut(this, 'loadend', {}); }
  abort() { const was = this.#sent && this.#state >= 1 && this.#state < 4; this.#stop(); if (was) this.#fail('abort'); if (this.#state === 4) { this.#state = 0; this.#clear(); } }
  getResponseHeader(name) { return this.#head?.headers.get(str(name)) ?? null; }
  getAllResponseHeaders() { return this.#head ? [...this.#head.headers].map(([k, v]) => `${k}: ${v}\r\n`).join('') : ''; }
  overrideMimeType(mime) { if (this.#state >= 3) throw err('InvalidStateError', 'MimeType cannot be overridden when the state is LOADING or DONE.'); this.#mime = str(mime); }
  get responseURL() { return this.#head?.url.split('#')[0] ?? ''; }
  get status() { return this.#head?.status ?? 0; }
  get statusText() { return this.#head?.statusText ?? ''; }
  get responseType() { return this.#type; }
  set responseType(v) { if (this.#state >= 3) throw err('InvalidStateError', "The response type cannot be set if the object's state is LOADING or DONE."); if (!this.#async && this.#state) throw err('InvalidAccessError', 'The response type cannot be changed for synchronous requests.'); v = str(v); if (['', 'arraybuffer', 'blob', 'document', 'json', 'text'].includes(v)) this.#type = v; }
  #mimeType() { return this.#mime ?? this.#head?.headers.get('content-type') ?? 'text/xml'; }
  #text() { const c = /charset="?([^";\s]+)/i.exec(this.#mimeType()); try { return utf8(join(this.#parts), c?.[1] ?? 'utf-8'); } catch { return utf8(join(this.#parts)); } }
  get responseText() { if (this.#type !== '' && this.#type !== 'text') throw err('InvalidStateError', "The value is only accessible if the object's 'responseType' is '' or 'text'."); if (this.#state < 3 || this.#error) return ''; return this.#cache ??= this.#text(); }
  get responseXML() { if (this.#type !== '' && this.#type !== 'document') throw err('InvalidStateError', "The value is only accessible if the object's 'responseType' is '' or 'document'."); if (this.#state !== 4 || this.#error) return null; const m = this.#mimeType().split(';')[0].trim().toLowerCase(), html = m === 'text/html'; if (html && this.#type === '' || !html && !/xml$/.test(m)) return null; const d = H.parse(this.#text(), html ? 'text/html' : 'application/xml'); return d.querySelector('parsererror') && !html ? null : d; }
  get response() {
    if (this.#type === '' || this.#type === 'text') return this.responseText;
    if (this.#state !== 4 || this.#error) return null;
    if (this.#cache !== undefined) return this.#cache;
    const b = join(this.#parts);
    switch (this.#type) { case 'arraybuffer': return this.#cache = b.buffer; case 'blob': return this.#cache = new Blob([b], { type: this.#mimeType() }); case 'document': return this.#cache = this.responseXML; default: try { return this.#cache = JSON.parse(utf8(b)); } catch { return this.#cache = null; } }
  }
}
constants(XMLHttpRequest, { UNSENT: 0, OPENED: 1, HEADERS_RECEIVED: 2, LOADING: 3, DONE: 4 });
expose(XMLHttpRequest);

// ---- WebSocket ----

const sockets = new Map();
class WebSocket extends G.EventTarget {
  #id; #url; #state = 0; #protocol = ''; #extensions = ''; #binary = 'blob'; #waits = 0;
  constructor(url, protocols = []) {
    super(); need(1, arguments, 'WebSocket');
    const p = H.url(str(url), H.base()); if (!p) throw err('SyntaxError', `The URL '${url}' is invalid.`);
    let u = p[0].replace(/^http/, 'ws');
    if (!/^wss?:/.test(u)) throw err('SyntaxError', `The URL's scheme must be either 'http', 'https', 'ws', or 'wss'. '${p[2].slice(0, -1)}' is not allowed.`);
    if (p[10]) throw err('SyntaxError', 'The URL contains a fragment identifier. Fragment identifiers are not allowed in WebSocket URLs.');
    // Newer pages pass an object with options.
    if (isObject(protocols) && !protocols[Symbol.iterator]) protocols = protocols.protocols ?? [];
    const list = isObject(protocols) ? [...protocols].map(str) : [str(protocols)];
    if (new Set(list.map(x => x.toLowerCase())).size !== list.length || list.some(x => !isToken(x))) throw err('SyntaxError', 'The subprotocol is invalid.');
    this.#url = u; this.#id = H.mayConnect(u) ? H.socket(u, list.join(', ')) : -1;
    if (this.#id < 0) { task(() => { this.#state = 3; simple(this, 'error'); fireAt(this, new CloseEvent('close', { code: 1006, reason: '', wasClean: false })); }); return; }
    sockets.set(this.#id, {
      open: (protocol, extensions) => { if (this.#state) return; this.#state = 1; this.#protocol = protocol; this.#extensions = extensions; simple(this, 'open'); },
      message: data => { if (this.#state !== 1) return; fireAt(this, new MessageEvent('message', { data: typeof data === 'string' ? data : this.#binary === 'blob' ? new Blob([data]) : data, origin: new URL(u).origin })); },
      closed: (code, reason, wasClean) => { this.#state = 3; sockets.delete(this.#id); if (!wasClean) simple(this, 'error'); fireAt(this, new CloseEvent('close', { code, reason, wasClean })); },
    });
  }
  get url() { return this.#url; }
  get readyState() { return this.#state; }
  get bufferedAmount() { return this.#waits; }
  get protocol() { return this.#protocol; }
  get extensions() { return this.#extensions; }
  get binaryType() { return this.#binary; }
  set binaryType(v) { v = str(v); if (v === 'blob' || v === 'arraybuffer') this.#binary = v; }
  send(data) { need(1, arguments, "send' on 'WebSocket"); if (this.#state === 0) throw err('InvalidStateError', "Failed to execute 'send' on 'WebSocket': Still in CONNECTING state."); const v = data instanceof Blob ? bytesOf(data) : view(data), n = v ? v.length : encode(well(data)).length; this.#waits += n; if (this.#state !== 1) return; task(() => { this.#waits -= n; }); if (v) H.socketSend(this.#id, v.slice()); else H.socketSend(this.#id, well(data)); }
  close(code, reason = '') { if (code !== undefined) { code = +code; code = Number.isNaN(code) ? 0 : Math.round(Math.min(65535, Math.max(0, code))); } if (code !== undefined && code !== 1000 && (code < 3000 || code > 4999)) throw err('InvalidAccessError', `The close code must be either 1000, or between 3000 and 4999. ${code} is neither.`); if (encode(str(reason)).length > 123) throw err('SyntaxError', 'The close reason must not be greater than 123 UTF-8 bytes.'); if (this.#state >= 2) return; this.#state = 2; H.socketClose(this.#id, code ?? 1005, well(reason)); }
}
constants(WebSocket, { CONNECTING: 0, OPEN: 1, CLOSING: 2, CLOSED: 3 });
onProperties(WebSocket, ['open', 'message', 'error', 'close']);
expose(WebSocket);

// ---- Reports ----

const reports = [], watchers = new Set();
class ReportingObserver {
  #f; #types; #isOn = false; #list = []; #waits = false;
  constructor(callback, options) {
    need(1, arguments, 'ReportingObserver'); if (typeof callback !== 'function') throw type("Failed to construct 'ReportingObserver': parameter 1 is not of type 'Function'.");
    const o = dictionary(options, "Failed to construct 'ReportingObserver'"); this.#f = callback; this.#types = o.types === undefined ? null : [...o.types].map(str); this.#buffered = !!o.buffered;
  }
  #buffered;
  #take = r => { if (this.#types && !this.#types.includes(r.type)) return; this.#list.push(r); if (this.#waits) return; this.#waits = true; task(() => { this.#waits = false; if (this.#list.length) apply(this.#f, this, [this.takeRecords(), this]); }); };
  observe() { if (this.#isOn) return; this.#isOn = true; watchers.add(this.#take); if (this.#buffered) { this.#buffered = false; reports.forEach(this.#take); } }
  disconnect() { this.#isOn = false; watchers.delete(this.#take); }
  takeRecords() { const l = this.#list; this.#list = []; return l; }
}
expose(ReportingObserver);
const reportOf = (C, d) => { const o = create(C.prototype), names = Object.keys(d); for (const n of names) defineProperty(o, n, { value: d[n], enumerable: true }); defineProperty(o, 'toJSON', { value: () => { const j = {}; for (const n of names) j[n] = d[n]?.toJSON?.() ?? d[n]; return j; } }); return o; };
class Report { constructor() { throw type('Illegal constructor'); } }
class ReportBody { constructor() { throw type('Illegal constructor'); } }
class CSPViolationReportBody extends ReportBody {}
expose(Report); expose(ReportBody); expose(CSPViolationReportBody);
function reported(kind, url, body) {
  const r = reportOf(Report, { type: kind, url, body: reportOf(CSPViolationReportBody, body) });
  reports.push(r); if (reports.length > 100) reports.shift();
  for (const f of [...watchers]) f(r);
}

// ---- EventSource ----

class EventSource extends G.EventTarget {
  #url; #credentials; #state = 0; #id = 0; #wait = 3000; #last = ''; #timer = 0;
  constructor(url, init) {
    super(); need(1, arguments, 'EventSource');
    const u = H.url(str(url), H.base()); if (!u) throw err('SyntaxError', `Failed to construct 'EventSource': Cannot open an EventSource to '${url}'. The URL is invalid.`);
    this.#url = new URL(url, H.base()).href; this.#credentials = !!dictionary(init, "Failed to construct 'EventSource'").withCredentials;
    if (/^https?:|^app:|^blob:|^data:/.test(this.#url)) this.#open(); else task(() => this.#fail());
  }
  #fail() { if (this.#state === 2) return; this.#state = 2; simple(this, 'error'); }
  #again() { if (this.#state === 2) return; this.#state = 0; simple(this, 'error'); if (this.#state === 0) this.#timer = setTimeout(() => this.#open(), this.#wait); }
  #open() {
    const headers = ['Accept', 'text/event-stream'], decoder = new TextDecoder(); if (this.#last) headers.push('Last-Event-ID', encodeLatin(this.#last));
    let rest = '', data = null, kind = '', last = this.#last, ok = false, origin = '', first = true;
    const line = l => {
      if (l === '') {
        this.#last = last; const d = data, k = kind, lastEventId = last; data = null; kind = '';
        if (d !== null) task(() => { if (this.#state !== 2) fireAt(this, new MessageEvent(k || 'message', { data: d, origin, lastEventId })); });
        return;
      }
      const c = l.indexOf(':'); if (c === 0) return;
      const name = c < 0 ? l : l.slice(0, c); let v = c < 0 ? '' : l.slice(c + 1); if (v[0] === ' ') v = v.slice(1);
      if (name === 'data') data = data === null ? v : `${data}\n${v}`; else if (name === 'event') kind = v; else if (name === 'id') { if (!v.includes('\0')) last = v; } else if (name === 'retry' && /^\d+$/.test(v)) this.#wait = +v;
    };
    const take = text => {
      rest += text;
      for (;;) { const m = /\r\n|\r(?!$)|\n/.exec(rest); if (!m) break; const l = rest.slice(0, m.index); rest = rest.slice(m.index + m[0].length); line(l); }
    };
    const id = this.#id = H.request('GET', this.#url, JSON.stringify(headers), undefined, JSON.stringify(['cors', this.#credentials ? 'include' : 'same-origin', 'no-store', 'follow']), '');
    loads.set(id, {
      start: (url, status, text, flat) => {
        const type = headersOf(flat).get('content-type') ?? '';
        if (status !== 200 || type.split(';')[0].trim().toLowerCase() !== 'text/event-stream') { loads.delete(id); H.cancel(id); this.#fail(); return; }
        ok = true; origin = new URL(url).origin; this.#state = 1; simple(this, 'open');
      },
      data: b => { if (ok) take(decoder.decode(b, { stream: true })); },
      // What was broken by the rules of the web will be broken again.
      end: error => { loads.delete(id); if (ok && rest.endsWith('\r')) take('\n'); task(() => { if (this.#id === id) { if (!ok && error?.[0] === '!') this.#fail(); else this.#again(); } }); },
      stop: () => this.#fail(),
    });
  }
  get url() { return this.#url; }
  get withCredentials() { return this.#credentials; }
  get readyState() { return this.#state; }
  close() { this.#state = 2; clearTimeout(this.#timer); if (loads.delete(this.#id)) H.cancel(this.#id); }
}
const encodeLatin = s => { let o = ''; for (const b of encode(s)) o += String.fromCharCode(b); return o; };
constants(EventSource, { CONNECTING: 0, OPEN: 1, CLOSED: 2 });
onProperties(EventSource, ['open', 'message', 'error']);
expose(EventSource);

// ---- Copies and messages ----

const errorTypes = { Error, EvalError, RangeError, ReferenceError, SyntaxError, TypeError, URIError };
// What an object really is, also when it comes from another window with constructors of its own.
const kindOf = v => {
  const k = apply(Object.prototype.toString, v, []).slice(8, -1);
  switch (k) {
    case 'Array': return Array.isArray(v) ? k : ''; case 'Error': return v instanceof DOMException ? 'DOMException' : k; case 'Date': case 'RegExp': case 'Boolean': case 'Number': case 'String': return Symbol.toStringTag in v ? probe(v) : k;
    case 'Object': return Array.isArray(v) ? 'Array' : 'Object';
    default: return probe(v);
  }
};
const getter = (P, k) => Object.getOwnPropertyDescriptor(P, k).get;
const probes = [['ArrayBuffer', getter(ArrayBuffer.prototype, 'byteLength')], ['Map', getter(Map.prototype, 'size')], ['Set', getter(Set.prototype, 'size')], ['SharedArrayBuffer', G.SharedArrayBuffer && getter(G.SharedArrayBuffer.prototype, 'byteLength')], ['Date', Date.prototype.getTime], ['Boolean', Boolean.prototype.valueOf], ['Number', Number.prototype.valueOf], ['String', String.prototype.valueOf], ['BigInt', BigInt.prototype.valueOf], ['Symbol', Symbol.prototype.valueOf]];
const probe = v => { if (v instanceof DOMException) return 'DOMException'; if (v instanceof Error) return 'Error'; if (v instanceof RegExp) return 'RegExp'; for (const [n, f] of probes) if (f) try { apply(f, v, []); return n; } catch {} return Array.isArray(v) ? 'Array' : 'Object'; };
const viewName = getter(getPrototypeOf(Uint8Array.prototype), Symbol.toStringTag);
function clone(value, transfer = []) {
  const seen = new Map(), moved = new Map(), no = v => { let t; try { t = typeof v === 'function' ? v.toString().slice(0, 60) : Object.prototype.toString.call(v); } catch { t = 'value'; } return err('DataCloneError', `${t} could not be cloned.`); };
  const gone = what => err('DataCloneError', `${what} is detached and could not be cloned.`);
  const check = t => {
    if (kindOf(t) === 'ArrayBuffer') { if (t.detached) throw gone('An ArrayBuffer'); return 0; }
    const s = portState(t); if (s) { if (s.moved || s.closed) throw gone('A MessagePort'); return 1; }
    if (t instanceof OffscreenCanvas) return 2;
    if (t instanceof ImageBitmap) { if (!t.width) throw gone('An ImageBitmap'); return 3; }
    for (const [kind, n, lock] of [['readable', 4, 'reader'], ['writable', 5, 'writer']]) if (hasRecord(t, kind)) { if (recordOf(t, kind)[lock]) throw err('DataCloneError', 'A locked stream cannot be transferred.'); return n; }
    if (hasRecord(t, 'transform')) { const r = recordOf(t, 'transform'); if (r.readable.reader || r.writable.writer) throw err('DataCloneError', 'A locked stream cannot be transferred.'); return 6; }
    throw err('DataCloneError', 'Value could not be transferred.');
  };
  // Each thing gets its place now, and moves when all the rest is copied, because a getter can still throw.
  for (const t of transfer) { if (moved.has(t)) throw err('DataCloneError', 'The transfer list holds an object twice.'); if (!isObject(t)) throw type('The transfer list holds something that is no object.'); const k = check(t); moved.set(t, [k, k === 1 ? newPort() : k === 2 ? H.canvasMove(t) : k === 3 ? H.canvasBitmap(t, '- - - - - - - -') : k > 3 ? moveStream(t, k) : null]); }
  const buffer = b => {
    if (moved.has(b)) { const m = moved.get(b); return m[1] ??= b.byteLength > 1 << 20 ? b.transfer() : copyOf(b); }
    if (b.detached) throw gone('An ArrayBuffer');
    return copyOf(b);
  };
  const copyOf = b => { if (!b.resizable) return b.slice(0); const r = new ArrayBuffer(b.byteLength, { maxByteLength: b.maxByteLength }); new Uint8Array(r).set(new Uint8Array(b)); return r; };
  // Without recursion: what an object holds is copied later from a list.
  const later = [];
  const copy = v => {
    if (!isObject(v)) { if (typeof v === 'symbol') throw no(v); return v; }
    if (seen.has(v)) return seen.get(v);
    let r;
    if (typeof v === 'function') throw no(v);
    const k = idOf(v) ? '' : ArrayBuffer.isView(v) ? 'View' : kindOf(v);
    if (k === 'Array') { r = new Array(v.length); later.push([v, r]); }
    else if (k === 'Date') r = new Date(apply(Date.prototype.getTime, v, []));
    else if (k === 'RegExp') r = new RegExp(v.source, v.flags);
    else if (k === 'Boolean' || k === 'Number' || k === 'String' || k === 'BigInt') r = Object(apply(G[k].prototype.valueOf, v, []));
    else if (k === 'ArrayBuffer') r = buffer(v);
    else if (k === 'View') {
      const b = copy(v.buffer), n = apply(viewName, v, []) ?? 'DataView';
      try { r = n === 'DataView' ? new DataView(b, v.byteOffset, v.byteLength) : new G[n](b, v.byteOffset, v.length); } catch { throw gone('A view'); }
    }
    else if (k === 'Map') { r = new Map(); seen.set(v, r); for (const [k, x] of [...apply(Map.prototype.entries, v, [])]) r.set(copy(k), copy(x)); return r; }
    else if (k === 'Set') { r = new Set(); seen.set(v, r); for (const x of [...apply(Set.prototype.values, v, [])]) r.add(copy(x)); return r; }
    else if (v instanceof File) r = new File([v], v.name, { type: v.type, lastModified: v.lastModified });
    else if (v instanceof Blob) r = new Blob([v], { type: v.type });
    else if (v instanceof FileList) r = fileList([...v]);
    else if (imageDataOf(v)) { const d = imageDataOf(v); r = new ImageData(copy(d.data), d.w, d.h, { colorSpace: v.colorSpace }); }
    else if (v instanceof DOMMatrix) r = DOMMatrix.fromMatrix(v);
    else if (v instanceof DOMMatrixReadOnly) r = DOMMatrixReadOnly.fromMatrix(v);
    else if (v instanceof DOMPoint) r = DOMPoint.fromPoint(v);
    else if (v instanceof DOMPointReadOnly) r = DOMPointReadOnly.fromPoint(v);
    else if (v instanceof DOMQuad) r = DOMQuad.fromQuad(v);
    else if (v instanceof DOMRect) r = DOMRect.fromRect(v);
    else if (v instanceof DOMRectReadOnly) r = DOMRectReadOnly.fromRect(v);
    else if (v instanceof ImageBitmap) { if (!v.width) throw gone('An ImageBitmap'); r = moved.get(v)?.[1] ?? H.canvasBitmap(v, '- - - - - - - -'); }
    else if (k === 'DOMException') { r = v instanceof G.QuotaExceededError ? new QuotaExceededError(v.message, { quota: v.quota ?? undefined, requested: v.requested ?? undefined }) : new DOMException(v.message, v.name); }
    else if (k === 'Error') {
      let name = v.name; name = name === undefined ? 'Error' : str(name);
      const m = getOwnPropertyDescriptor(v, 'message');
      r = m && 'value' in m ? new (errorTypes[name] ?? Error)(str(m.value)) : new (errorTypes[name] ?? Error)();
      const stack = v.stack; if (typeof stack === 'string') defineProperty(r, 'stack', { value: stack, writable: true, configurable: true });
      const c = getOwnPropertyDescriptor(v, 'cause'); if (c) { seen.set(v, r); defineProperty(r, 'cause', { value: copy(v.cause), writable: true, configurable: true }); }
    }
    else if (moved.has(v)) { r = moved.get(v); r = r[0] > 3 ? r[1][0] : r[1]; }
    else if (idOf(v) || k !== 'Object' || portState(v) || v instanceof Promise || v instanceof WeakMap || v instanceof WeakSet || v instanceof G.EventTarget || v instanceof Event || v instanceof WeakRef || isPlatform(v)) throw no(v);
    else { r = {}; later.push([v, r]); }
    seen.set(v, r);
    return r;
  };
  const top = copy(value);
  // In the order in which the objects stand, because getters can tell.
  for (let i = 0; i < later.length; i++) { const [from, to] = later[i]; for (const k of keys(from)) if (apply(Object.prototype.hasOwnProperty, from, [k])) defineProperty(to, k, { value: copy(from[k]), writable: true, enumerable: true, configurable: true }); }
  for (const t of moved.keys()) if (check(t) === 0) {}
  for (const [t, m] of moved) if (m[0] === 0) { if (!t.detached) { m[1] ??= copyOf(t); t.transfer(); } } else if (m[0] === 1) movePort(t, m[1]); else if (m[0] === 3) t.close(); else if (m[0] > 3) m[1][1]();
  return [top, [...moved.values()].filter(m => m[0] === 1).map(m => m[1])];
}
// Objects of classes that the prelude made have the name of an interface in their chain.
const isPlatform = v => { for (let p = getPrototypeOf(v); p && p !== Object.prototype; p = getPrototypeOf(p)) { const c = getOwnPropertyDescriptor(p, 'constructor')?.value; if (typeof c === 'function' && platform.has(c)) return true; } return false; };
const transferOf = o => o === undefined || o === null ? [] : isObject(o) && typeof o[iterator] === 'function' ? [...o] : [...o.transfer ?? []];
let portState, movePort;
const ports = (() => { const m = H.shared(); if (!m.has('ports')) m.set('ports', new WeakMap()); return m.get('ports'); })();
// The value `undefined` stays what it is in a message.
const messageEvent = (data, init = {}, name = 'message') => { if (init.ports) Object.freeze(init.ports); const e = new MessageEvent(name, { ...init, data }); if (data === undefined) valuesOf(e).data = undefined; return e; };
let makingPort = false;
class MessagePort extends G.EventTarget {
  #s = { other: null, queue: [], open: false, port: this, closed: false, run: null };
  static {
    // Ports of all windows of the page are in one map, because a message can bring one from another window.
    portState = p => ports.get(p);
    movePort = (p, n) => { const s = portState(p), t = portState(n); assign(t, { other: s.other, queue: s.queue, mover: s }); s.moved = true; s.queue = []; if (s.other) s.other.other = t; s.other = null; };
  }
  constructor() { if (!makingPort) throw type('Illegal constructor'); super(); this.#s.run = f => task(f); this.#s.fire = (data, ports) => fireAt(this, messageEvent(data, { ports })); ports.set(this, this.#s); }
  postMessage(message, options) { need(1, arguments, "postMessage' on 'MessagePort"); const t = transferOf(options); if (t.includes(this)) throw err('DataCloneError', 'Port at index 0 contains the source port.'); const [data, ports] = clone(message, t), o = this.#s.other; if (o) toPort(o, data, ports); }
  start() { const s = this.#s; if (s.open) return; s.open = true; for (const _ of s.queue) deliver(s); }
  close() { const s = this.#s, o = s.other; s.closed = true; s.other = null; if (o) { o.other = null; closePort(o); } }
  get onmessage() { return handler(this, 'onmessage'); }
  set onmessage(v) { handler(this, 'onmessage', v); this.start(); }
}
onProperties(MessagePort, ['messageerror']);
expose(MessagePort);
const newPort = () => { makingPort = true; try { return new MessagePort(); } finally { makingPort = false; } };
const task = f => { timers.set(H.task(), { f, args: [], repeat: false, level: 1 }); };
function deliver(s) { s.run(() => { if (!s.queue.length || s.moved) return; const [data, ports] = s.queue.shift(); s.fire(data, ports); }); }
class MessageChannel { #a = newPort(); #b = newPort(); constructor() { portState(this.#a).other = portState(this.#b); portState(this.#b).other = portState(this.#a); } get port1() { return this.#a; } get port2() { return this.#b; } }
expose(MessageChannel);
const channels = new Map();
let cast;
class BroadcastChannel extends G.EventTarget {
  #name; #closed = false;
  constructor(name) { super(); need(1, arguments, 'BroadcastChannel'); this.#name = str(name); const l = channels.get(this.#name) ?? []; l.push(this); channels.set(this.#name, l); }
  get name() { return this.#name; }
  postMessage(m) { need(1, arguments, "postMessage' on 'BroadcastChannel"); if (this.#closed) throw err('InvalidStateError', 'Channel is closed'); const [data] = clone(m), [text, bytes] = pack(data); cast(this.#name, () => unpack(text, bytes)[0], this); H.broadcast(this.#name, text, bytes ?? undefined); }
  static { cast = (name, make, from) => { for (const c of channels.get(name) ?? []) if (c !== from) task(() => { if (!c.#closed) fireAt(c, messageEvent(make(), { origin: H.origin() })); }); }; }
  close() { this.#closed = true; channels.set(this.#name, (channels.get(this.#name) ?? []).filter(c => c !== this)); }
}
onProperties(BroadcastChannel, ['message', 'messageerror']);
expose(BroadcastChannel);
// Where a message may arrive: '*' or an origin.
const originOf = target => {
  target = target === undefined ? '/' : str(target);
  if (target === '*') return target;
  if (target === '/') return H.source().origin;
  const p = H.url(target, null); if (!p) throw err('SyntaxError', `Invalid target origin '${target}' in a call to 'postMessage'.`);
  // The addresses of an app have an origin, which the URL Standard does not know.
  return p[2] === 'app:' ? /^app:\/\/[^/?#]*/.exec(p[0])[0] : p[1];
};
mix(G, {
  structuredClone(value, options) { need(1, arguments, 'structuredClone'); return clone(value, transferOf(options))[0]; },
  postMessage(message, target, transfer) {
    need(1, arguments, "postMessage' on 'Window");
    if (isObject(target)) { transfer = target.transfer; target = target.targetOrigin; }
    target = originOf(target);
    const [data, ports] = clone(message, transfer === undefined ? [] : [...transfer]), source = H.source(), origin = source.origin, mine = H.origin();
    task(() => { if (target === '*' || target === mine) fireAt(G, messageEvent(data, { ports, origin, source })); });
  },
});

// ---- History ----

let stateCache = [null, null];
if (G.History) mix(History.prototype, {
  get state() { const j = H.historyState(); if (stateCache[0] !== j) stateCache = [j, j === null ? null : revive(j)]; return stateCache[1]; },
  pushState(state, unused, url) { need(2, arguments, "pushState' on 'History"); H.history(freeze(state), url == null ? null : str(url), false); },
  replaceState(state, unused, url) { need(2, arguments, "replaceState' on 'History"); H.history(freeze(state), url == null ? null : str(url), true); },
});
// A state goes to the host as JSON. What JSON cannot hold stays here under a number.
const kept = new Map();
const freeze = v => { if (v === null || v === undefined) return null; const [c] = clone(v); const id = crypto.randomUUID(); kept.set(id, c); let json; try { json = JSON.stringify(c); } catch { json = 'null'; } return id + json; };
const revive = j => { const id = j.slice(0, 36); return kept.has(id) ? clone(kept.get(id))[0] : JSON.parse(j.slice(36) || 'null'); };

// ---- Custom elements ----

const definitions = [null], byClass = new Map(), byName = new Map(), promises = new Map();
let defining = false;
class CustomElementRegistry {
  constructor(key) { if (key !== H) throw type('Illegal constructor'); }
  define(name, C, options) {
    need(2, arguments, "define' on 'CustomElementRegistry");
    name = str(name);
    if (typeof C !== 'function' || !isConstructor(C)) throw type("Failed to execute 'define' on 'CustomElementRegistry': parameter 2 is not a constructor");
    if (!H.isCustomName(name)) throw err('SyntaxError', `Failed to execute 'define' on 'CustomElementRegistry': "${name}" is not a valid custom element name`);
    if (byName.has(name)) throw err('NotSupportedError', `Failed to execute 'define' on 'CustomElementRegistry': the name "${name}" has already been used with this registry`);
    if (byClass.has(C)) throw err('NotSupportedError', "Failed to execute 'define' on 'CustomElementRegistry': this constructor has already been used with this registry");
    const base = options?.extends === undefined ? null : str(options.extends);
    if (base !== null && H.isCustomName(base)) throw err('NotSupportedError', `"${base}" is a valid custom element name`);
    if (defining) throw err('NotSupportedError', 'A definition is running already.');
    defining = true;
    const f = [], observed = [];
    let P, flags = 0;
    try {
      P = C.prototype; if (!isObject(P)) throw type("Failed to execute 'define' on 'CustomElementRegistry': constructor prototype is not an object");
      ['connectedCallback', 'disconnectedCallback', 'adoptedCallback', 'attributeChangedCallback'].forEach((k, i) => { const g = P[k]; if (g !== undefined) { if (typeof g !== 'function') throw type(`${k} is not a function`); f[i] = g; flags |= 1 << i; } });
      if (f[3]) { const o = C.observedAttributes; if (o !== undefined) for (const x of o) observed.push(str(x)); }
    } finally { defining = false; }
    const id = definitions.length;
    definitions.push({ C, f, name });
    byClass.set(C, id); byName.set(name, id);
    H.define(id, name, base, observed.join(' '), flags);
    promises.get(name)?.resolve(C); promises.delete(name);
  }
  get(name) { return definitions[byName.get(str(name))]?.C; }
  getName(C) { if (typeof C !== 'function') throw type('parameter 1 is not a constructor'); return definitions[byClass.get(C)]?.name ?? null; }
  whenDefined(name) { name = str(name); if (!H.isCustomName(name)) return Promise.reject(err('SyntaxError', `"${name}" is not a valid custom element name`)); if (byName.has(name)) return Promise.resolve(this.get(name)); let p = promises.get(name); if (!p) promises.set(name, p = Promise.withResolvers()); return p.promise; }
  upgrade(root) { if (!is(root, 'Node')) throw type("parameter 1 is not of type 'Node'."); H.upgrade(root); }
}
const isConstructor = f => { try { construct(Object, [], f); return true; } catch { return false; } };
expose(CustomElementRegistry);
const registry = new CustomElementRegistry(H);
defineProperty(G, 'customElements', { get: { get() { return registry; } }.get, enumerable: true, configurable: true });

// The old names of constructors.
const factory = (name, make, of) => { const f = { [name]: function (...a) { if (!new.target) throw type(`Failed to construct '${name}': Please use the 'new' operator`); return make(...a); } }[name]; f.prototype = proto(of); defineProperty(G, name, { value: f, writable: true, configurable: true }); };
const doc = () => G.document;
factory('Image', (w, h) => { const e = doc().createElement('img'); if (w !== undefined) e.width = w; if (h !== undefined) e.height = h; return e; }, 'HTMLImageElement');
factory('Option', (text = '', value, defaultSelected = false, selected = false) => { const e = doc().createElement('option'); if (text !== '') e.append(str(text)); if (value !== undefined) e.setAttribute('value', value); if (defaultSelected) e.setAttribute('selected', ''); e.selected = selected; return e; }, 'HTMLOptionElement');
factory('Audio', src => { const e = doc().createElement('audio'); e.setAttribute('preload', 'auto'); if (src !== undefined) e.setAttribute('src', src); return e; }, 'HTMLAudioElement');

// ---- Console ----

const counts = new Map(), clocks = new Map();
let indent = '';
function show(v, depth = 0, seen = []) {
  if (typeof v === 'string') return depth ? JSON.stringify(v) : v;
  if (typeof v === 'function') return `ƒ ${v.name || 'anonymous'}()`;
  if (typeof v === 'symbol' || typeof v !== 'object' || v === null) return typeof v === 'bigint' ? `${v}n` : Object.is(v, -0) ? '-0' : String(v);
  if (seen.includes(v)) return '[Circular]';
  try {
    if (v instanceof Error || v instanceof DOMException) return v.stack ? `${v.name}: ${v.message}\n${v.stack}` : `${v.name}: ${v.message}`;
    if (is(v, 'Element')) { const s = v.outerHTML; return s.length > 200 ? s.slice(0, 200) + '…' : s; }
    if (is(v, 'Node')) return v.nodeName;
    if (depth > 2) return Array.isArray(v) ? `Array(${v.length})` : '{…}';
    const next = [...seen, v];
    if (Array.isArray(v)) return `[${v.slice(0, 100).map(x => show(x, depth + 1, next)).join(', ')}${v.length > 100 ? ', …' : ''}]`;
    if (v instanceof Map) return `Map(${v.size}) {${[...v].slice(0, 100).map(([k, x]) => `${show(k, depth + 1, next)} => ${show(x, depth + 1, next)}`).join(', ')}}`;
    if (v instanceof Set) return `Set(${v.size}) {${[...v].slice(0, 100).map(x => show(x, depth + 1, next)).join(', ')}}`;
    if (v instanceof Date || v instanceof RegExp) return String(v);
    const name = v.constructor?.name, l = keys(v).slice(0, 100).map(k => { const d = getOwnPropertyDescriptor(v, k); return `${k}: ${d && d.get ? '(...)' : show(v[k], depth + 1, next)}`; });
    return `${name && name !== 'Object' ? name + ' ' : ''}{${l.join(', ')}}`;
  } catch { return '[object]'; }
}
function format(args) {
  if (typeof args[0] === 'string' && args[0].includes('%') && args.length > 1) {
    let i = 1;
    const text = args[0].replace(/%([sdifoOc%])/g, (m, c) => { if (c === '%') return '%'; if (i >= args.length) return m; const v = args[i++]; switch (c) { case 's': return typeof v === 'symbol' ? v.toString() : isObject(v) ? show(v, 1) : String(v); case 'd': case 'i': return String(typeof v === 'symbol' ? NaN : parseInt(v)); case 'f': return String(typeof v === 'symbol' ? NaN : parseFloat(v)); case 'c': return ''; default: return show(v, 1); } });
    args = [text, ...args.slice(i)];
  }
  return indent + args.map(v => show(v)).join(' ');
}
const log = level => (...args) => { H.console(level, format(args)); };
const consoleObject = create(create(Object.prototype));
for (const [name, f] of Object.entries({
  log: log('log'), info: log('info'), debug: log('debug'), warn: log('warn'), error: log('error'), dir: v => log('log')(v), dirxml: log('log'),
  table: v => log('log')(v), trace: (...a) => log('log')(...a, '\n' + (new Error().stack ?? '')), assert: (ok, ...a) => { if (!ok) log('error')('Assertion failed:', ...a); }, clear() {},
  count(l = 'default') { l = str(l); const n = (counts.get(l) ?? 0) + 1; counts.set(l, n); log('log')(`${l}: ${n}`); }, countReset(l = 'default') { counts.delete(str(l)); },
  group(...a) { if (a.length) log('log')(...a); indent += '  '; }, groupCollapsed(...a) { if (a.length) log('log')(...a); indent += '  '; }, groupEnd() { indent = indent.slice(2); },
  time(l = 'default') { clocks.set(str(l), now()); }, timeLog(l = 'default', ...a) { log('log')(`${l}: ${now() - (clocks.get(str(l)) ?? now())} ms`, ...a); }, timeEnd(l = 'default') { log('log')(`${l}: ${now() - (clocks.get(str(l)) ?? now())} ms`); clocks.delete(str(l)); },
  timeStamp() {}, profile() {}, profileEnd() {},
})) defineProperty(consoleObject, name, { value: f, writable: true, configurable: true, enumerable: true });
defineProperty(consoleObject, Symbol.toStringTag, { value: 'console', configurable: true });
defineProperty(G, 'console', { value: consoleObject, writable: true, configurable: true });

// ---- Performance and random numbers ----

const originTime = Date.now() - now(), entries = [], resourceEntries = [];
let performanceKey = {}, resourceLimit = 250, resourcesAreFull = false, waitingResources = [];
const noKey = key => { if (key !== performanceKey) throw type('Illegal constructor'); };
class PerformanceEntry {
  #e;
  constructor(key, e) { noKey(key); this.#e = e; }
  get name() { return this.#e.name; } get entryType() { return this.#e.type; } get startTime() { return this.#e.start; } get duration() { return this.#e.duration; }
  toJSON() { const o = {}; for (let p = getPrototypeOf(this), all = []; p && p !== Object.prototype; p = getPrototypeOf(p)) all.unshift(p), p === PerformanceEntry.prototype && all.forEach(x => { for (const n of Object.keys(x)) { const d = getOwnPropertyDescriptor(x, n); if (d.get) { const v = this[n]; o[n] = v?.toJSON?.() ?? v; } } }); return o; }
}
const timingNames = ['navigationStart', 'unloadEventStart', 'unloadEventEnd', 'redirectStart', 'redirectEnd', 'fetchStart', 'domainLookupStart', 'domainLookupEnd', 'connectStart', 'connectEnd', 'secureConnectionStart', 'requestStart', 'responseStart', 'responseEnd', 'domLoading', 'domInteractive', 'domContentLoadedEventStart', 'domContentLoadedEventEnd', 'domComplete', 'loadEventStart', 'loadEventEnd'];
class PerformanceMark extends PerformanceEntry {
  #d;
  constructor(name, options) {
    need(1, arguments, 'PerformanceMark'); name = str(name);
    const o = dictionary(options, "Failed to construct 'PerformanceMark'"), detail = o.detail, at = o.startTime;
    if (!H.isWorker() && timingNames.includes(name)) throw err('SyntaxError', `'${name}' is part of the PerformanceTiming interface, and cannot be used as a mark name.`);
    const start = at === undefined ? now() : +at;
    if (!Number.isFinite(start)) throw type("Failed to construct 'PerformanceMark': The provided double value is non-finite.");
    if (start < 0) throw type(`'${name}' cannot have a negative start time.`);
    super(performanceKey, { name, type: 'mark', start, duration: 0 }); this.#d = detail == null ? null : clone(detail)[0];
  }
  get detail() { return this.#d; }
}
class PerformanceMeasure extends PerformanceEntry { #d; constructor(key, e, d) { super(key, e); this.#d = d ?? null; } get detail() { return this.#d; } }
class PerformancePaintTiming extends PerformanceEntry { constructor(key, e) { super(key, e); } get paintTime() { return this.startTime; } get presentationTime() { return null; } }
// [name, initiator, start, first byte, end, size, status, type, redirect end, whether the page may see all of it]
class PerformanceResourceTiming extends PerformanceEntry {
  #r;
  constructor(key, r) { noKey(key); super(key, r.n ? { name: r.n, type: r.t ?? 'resource', start: r.s, duration: r.d ?? r.e - r.s } : r); this.#r = r; }
  get initiatorType() { return this.#r.i; } get deliveryType() { return ''; } get nextHopProtocol() { return this.#r.o ? 'http/1.1' : ''; } get workerStart() { return 0; }
  get redirectStart() { return this.#r.o && this.#r.x ? this.#r.s : 0; } get redirectEnd() { return this.#r.o && this.#r.x ? this.#r.x : 0; }
  get fetchStart() { return this.#r.x || this.#r.s; }
  get domainLookupStart() { return this.#r.o ? this.fetchStart : 0; } get domainLookupEnd() { return this.#r.o ? this.fetchStart : 0; }
  get connectStart() { return this.#r.o ? this.fetchStart : 0; } get connectEnd() { return this.#r.o ? this.fetchStart : 0; } get secureConnectionStart() { return this.#r.o && this.name.startsWith('https:') ? this.fetchStart : 0; }
  get requestStart() { return this.#r.o ? this.fetchStart : 0; } get finalResponseHeadersStart() { return this.responseStart; } get firstInterimResponseStart() { return 0; }
  get responseStart() { return this.#r.o ? this.#r.f : 0; } get responseEnd() { return this.#r.e; }
  get transferSize() { return this.#r.o ? this.#r.b + 300 : 0; } get encodedBodySize() { return this.#r.o ? this.#r.b : 0; } get decodedBodySize() { return this.#r.o ? this.#r.b : 0; }
  get responseStatus() { return this.#r.o || this.#r.c ? this.#r.u : 0; } get renderBlockingStatus() { return this.#r.k ? 'blocking' : 'non-blocking'; }
  get contentType() { return this.#r.o || this.#r.c ? this.#r.m : ''; } get contentEncoding() { return ''; } get serverTiming() { return this.#r.v ?? []; }
}
class PerformanceServerTiming { #t; constructor(key, t) { noKey(key); this.#t = t; } get name() { return this.#t[0]; } get duration() { return this.#t[1]; } get description() { return this.#t[2]; } toJSON() { return { name: this.name, duration: this.duration, description: this.description }; } }
const pageTime = i => H.pageTimes()[i] ?? 0;
class PerformanceNavigationTiming extends PerformanceResourceTiming {
  constructor(key, r) { noKey(key); super(key, r); }
  get duration() { return pageTime(5); } get startTime() { return 0; } get fetchStart() { return 0; }
  get responseEnd() { return pageTime(7); }
  get unloadEventStart() { return 0; } get unloadEventEnd() { return 0; } get domInteractive() { return pageTime(0); } get domContentLoadedEventStart() { return pageTime(1); } get domContentLoadedEventEnd() { return pageTime(2); }
  get domComplete() { return pageTime(3); } get loadEventStart() { return pageTime(4); } get loadEventEnd() { return pageTime(5); } get type() { return ['navigate', 'reload', 'back_forward'][pageTime(8)]; } get redirectCount() { return 0; }
}
const serverTimes = h => { const out = []; for (const part of h.match(/(?:[^",]|"(?:[^"\\]|\\.)*")+/g) ?? []) { const [n, ...ps] = part.match(/(?:[^";]|"(?:[^"\\]|\\.)*")+/g) ?? []; const name = n?.trim(); if (!name || !isToken(name)) continue; let d, s; for (const p of ps) { const i = p.indexOf('='); const k = (i < 0 ? p : p.slice(0, i)).trim().toLowerCase(); let v = i < 0 ? '' : p.slice(i + 1).trim(); if (v[0] === '"') v = v.slice(1, v.endsWith('"') ? -1 : undefined).replace(/\\(.)/g, '$1'); if (k === 'dur') d ??= parseFloat(v) || 0; if (k === 'desc') s ??= v; } out.push(new PerformanceServerTiming(performanceKey, [name, d ?? 0, s ?? ''])); } return out; };
const resourceOf = r => { const [n, i, s, f, e, b, u, m, x, flags, v] = r; return { n, i, s, f, e, b, u, m, x, o: !!(flags & 1), c: !!(flags & 2), k: !!(flags & 4), v: flags & 1 && v ? serverTimes(v) : [] }; };
// Takes over what was loaded since the last time.
let navigationEntry = null;
function sync() {
  const list = H.resources();
  if (list) for (const r of JSON.parse(list)) {
    const e = new PerformanceResourceTiming(performanceKey, resourceOf(r)); tellPerformance(e);
    if (resourceEntries.length < resourceLimit && !resourcesAreFull) resourceEntries.push(e);
    else { waitingResources.push(e); if (!resourcesAreFull) { resourcesAreFull = true; task(() => { while (waitingResources.length) { const before = waitingResources.length; if (resourceEntries.length >= resourceLimit) simple(performanceObject, 'resourcetimingbufferfull'); while (waitingResources.length && resourceEntries.length < resourceLimit) resourceEntries.push(waitingResources.shift()); if (waitingResources.length >= before) { waitingResources = []; break; } } resourcesAreFull = false; }); } }
  }
  if (!navigationEntry && !H.isWorker()) { const d = JSON.parse(H.navigationEntry()); navigationEntry = new PerformanceNavigationTiming(performanceKey, { ...resourceOf(d), t: 'navigation', d: 0 }); }
}
let paints = [];
const allEntries = () => { sync(); return [...(navigationEntry ? [navigationEntry] : []), ...paints, ...resourceEntries, ...entries].map((e, i) => [e, i]).sort((a, b) => a[0].startTime - b[0].startTime || a[1] - b[1]).map(e => e[0]); };
class PerformanceTiming { constructor(key) { noKey(key); } toJSON() { const o = {}; for (const n of timingNames) o[n] = this[n]; return o; } }
mix(PerformanceTiming.prototype, Object.defineProperties({}, Object.fromEntries(timingNames.map(n => [n, { get() { sync(); if (n === 'navigationStart' || n === 'domLoading') return Math.floor(originTime) + (n === 'domLoading' ? Math.floor(pageTime(6)) : 0); const v = navigationEntry?.[n] ?? 0; return v ? Math.floor(originTime + v) : /^(fetch|domainLookup|connect|request)/.test(n) ? Math.floor(originTime) : 0; }, enumerable: true, configurable: true }]))));
class PerformanceNavigation { constructor(key) { noKey(key); } get type() { return pageTime(8); } get redirectCount() { return 0; } toJSON() { return { type: this.type, redirectCount: 0 }; } }
constants(PerformanceNavigation, { TYPE_NAVIGATE: 0, TYPE_RELOAD: 1, TYPE_BACK_FORWARD: 2, TYPE_RESERVED: 255 });
let makingPerformance = false, legacyTiming, legacyNavigation;
class Performance extends G.EventTarget {
  constructor() { if (!makingPerformance) throw type('Illegal constructor'); super(); }
  get timeOrigin() { return originTime; }
  now() { return now(); }
  mark(name, o) { need(1, arguments, "mark' on 'Performance"); const m = new PerformanceMark(name, o); entries.push(m); tellPerformance(m); return m; }
  measure(name, a, b) {
    need(1, arguments, "measure' on 'Performance"); name = str(name);
    const time = v => {
      if (typeof v === 'number') { if (!Number.isFinite(v)) throw type('The provided double value is non-finite.'); if (v < 0) throw type(`'${v}' is negative, and a time stamp cannot be.`); return v; }
      v = str(v); const m = entries.findLast(e => e.entryType === 'mark' && e.name === v); if (m) return m.startTime;
      if (!H.isWorker() && timingNames.includes(v)) { if (v === 'navigationStart') return 0; const t = performanceObject.timing[v]; if (!t) throw err('InvalidAccessError', `'${v}' is empty: either the event hasn't happened yet, or it would provide cross-origin timing information.`); return t - Math.floor(originTime); }
      throw err('SyntaxError', `Failed to execute 'measure' on 'Performance': The mark '${v}' does not exist.`);
    };
    let start = 0, end, detail;
    if (isObject(a) && ['start', 'end', 'duration', 'detail'].some(k => a[k] !== undefined)) {
      if (b !== undefined) throw type("Failed to execute 'measure' on 'Performance': If a non-empty PerformanceMeasureOptions object was passed, endMark must not be passed.");
      if (a.start === undefined && a.end === undefined) throw type("Failed to execute 'measure' on 'Performance': If a non-empty PerformanceMeasureOptions object was passed, at least one of its 'start' or 'end' properties must be present.");
      if (a.start !== undefined && a.end !== undefined && a.duration !== undefined) throw type("Failed to execute 'measure' on 'Performance': If a non-empty PerformanceMeasureOptions object was passed, it must not have all of its 'start', 'duration', and 'end' properties defined.");
      const mark = v => typeof v === 'number' ? v : str(v), length = a.duration === undefined ? undefined : time(+a.duration); detail = a.detail;
      end = a.end !== undefined ? time(mark(a.end)) : a.start !== undefined && length !== undefined ? time(mark(a.start)) + length : now();
      start = a.start !== undefined ? time(mark(a.start)) : length !== undefined ? end - length : 0;
    } else { end = b !== undefined ? time(str(b)) : now(); if (a !== undefined && !isObject(a)) start = a === null ? time('null') : time(typeof a === 'number' ? str(a) : a); }
    const m = new PerformanceMeasure(performanceKey, { name, type: 'measure', start, duration: end - start }, detail == null ? null : clone(detail)[0]);
    entries.push(m); tellPerformance(m); return m;
  }
  clearMarks(name) { clearEntries('mark', name); }
  clearMeasures(name) { clearEntries('measure', name); }
  getEntries() { return allEntries(); }
  getEntriesByType(t) { need(1, arguments, "getEntriesByType' on 'Performance"); t = str(t); return allEntries().filter(e => e.entryType === t); }
  getEntriesByName(n, t) { need(1, arguments, "getEntriesByName' on 'Performance"); n = str(n); if (t !== undefined) t = str(t); return allEntries().filter(e => e.name === n && (t === undefined || e.entryType === t)); }
  clearResourceTimings() { sync(); resourceEntries.length = 0; }
  setResourceTimingBufferSize(n) { need(1, arguments, "setResourceTimingBufferSize' on 'Performance"); sync(); resourceLimit = n >>> 0; }
  get timing() { return legacyTiming ??= new PerformanceTiming(performanceKey); }
  get navigation() { return legacyNavigation ??= new PerformanceNavigation(performanceKey); }
  toJSON() { return H.isWorker() ? { timeOrigin: originTime } : { timeOrigin: originTime, timing: this.timing.toJSON(), navigation: this.navigation.toJSON() }; }
}
if (H.isWorker()) { delete Performance.prototype.timing; delete Performance.prototype.navigation; }
onProperties(Performance, ['resourcetimingbufferfull']);
const clearEntries = (t, name) => { if (name !== undefined) name = str(name); for (let i = entries.length - 1; i >= 0; i--) if (entries[i].entryType === t && (name === undefined || entries[i].name === name)) entries.splice(i, 1); };
class PerformanceObserverEntryList {
  #l; constructor(key, l) { noKey(key); this.#l = l; }
  getEntries() { return [...this.#l]; }
  getEntriesByType(t) { need(1, arguments, "getEntriesByType' on 'PerformanceObserverEntryList"); t = str(t); return this.#l.filter(e => e.entryType === t); }
  getEntriesByName(n, t) { need(1, arguments, "getEntriesByName' on 'PerformanceObserverEntryList"); n = str(n); if (t !== undefined) t = str(t); return this.#l.filter(e => e.name === n && (t === undefined || e.entryType === t)); }
}
const performanceObservers = new Map(), observedTypes = Object.freeze(H.isWorker() ? ['mark', 'measure', 'resource'] : ['mark', 'measure', 'navigation', 'paint', 'resource']);
let observersWait = false;
function flushObservers() { if (observersWait) return; observersWait = true; task(() => { observersWait = false; for (const [o, s] of [...performanceObservers]) { const l = s.list.splice(0).sort((a, b) => a.startTime - b.startTime); if (!l.length) continue; const first = s.first; s.first = false; try { apply(s.f, o, [new PerformanceObserverEntryList(performanceKey, l), o, first ? { droppedEntriesCount: 0 } : {}]); } catch (e) { report(e); } } }); }
class PerformanceObserver {
  #s;
  constructor(f) { need(1, arguments, 'PerformanceObserver'); if (typeof f !== 'function') throw type("Failed to construct 'PerformanceObserver': parameter 1 is not of type 'Function'."); this.#s = { f, types: new Set(), list: [], mode: '', first: true }; }
  static get supportedEntryTypes() { return observedTypes; }
  observe(options) {
    const o = dictionary(options, "Failed to execute 'observe' on 'PerformanceObserver'"), s = this.#s;
    if (o.entryTypes === undefined && o.type === undefined) throw type("Failed to execute 'observe' on 'PerformanceObserver': An observe() call must not include neither entryTypes nor type arguments.");
    if (o.entryTypes !== undefined && (o.type !== undefined || o.buffered !== undefined && o.type !== undefined)) throw type("Failed to execute 'observe' on 'PerformanceObserver': An observe() call must not include both entryTypes and type arguments.");
    const mode = o.entryTypes !== undefined ? 'many' : 'one';
    if (s.mode && s.mode !== mode) throw err('InvalidModificationError', `Failed to execute 'observe' on 'PerformanceObserver': This PerformanceObserver has performed observe({${s.mode === 'many' ? 'entryTypes' : 'type'}:...}), therefore it cannot perform observe({${s.mode === 'many' ? 'type' : 'entryTypes'}:...})`);
    sync(); s.mode = mode;
    if (mode === 'many') { const l = [...o.entryTypes].map(str).filter(t => observedTypes.includes(t)); if (!l.length) return; s.types = new Set(l); performanceObservers.set(this, s); }
    else { const t = str(o.type); if (!observedTypes.includes(t)) return; s.types.add(t); performanceObservers.set(this, s); if (o.buffered) { for (const e of allEntries()) if (e.entryType === t) s.list.push(e); if (s.list.length) flushObservers(); } }
    H.hearResources([...performanceObservers.values()].some(x => x.types.has('resource')));
  }
  disconnect() { performanceObservers.delete(this); this.#s.list = []; this.#s.types = new Set(); this.#s.mode = ''; }
  takeRecords() { return this.#s.list.splice(0); }
}
const tellPerformance = e => { let any = false; for (const s of performanceObservers.values()) if (s.types.has(e.entryType)) { s.list.push(e); any = true; } if (any) flushObservers(); };
function painted(at) { for (const name of ['first-paint', 'first-contentful-paint']) { const e = new PerformancePaintTiming(performanceKey, { name, type: 'paint', start: at, duration: 0 }); paints.push(e); tellPerformance(e); } }
for (const C of [PerformanceEntry, PerformanceMark, PerformanceMeasure, PerformanceResourceTiming, PerformanceServerTiming, PerformanceObserverEntryList, Performance, PerformanceObserver]) expose(C);
if (!H.isWorker()) for (const C of [PerformancePaintTiming, PerformanceNavigationTiming, PerformanceTiming, PerformanceNavigation]) expose(C);
makingPerformance = true; const performanceObject = new Performance(); makingPerformance = false;
defineProperty(G, 'performance', { get: { get() { return performanceObject; } }.get, set(v) { defineProperty(G, 'performance', { value: v, writable: true, configurable: true, enumerable: true }); }, enumerable: true, configurable: true });

let cryptoKey = {};
class SubtleCrypto { constructor(k) { if (k !== cryptoKey) throw type('Illegal constructor'); } async digest(algorithm, data) { const v = view(data); if (!v) throw type('parameter 2 is not a buffer'); return H.digest(str(isObject(algorithm) ? algorithm.name : algorithm), v.slice()); } }
class Crypto {
  #subtle;
  constructor(k) { if (k !== cryptoKey) throw type('Illegal constructor'); this.#subtle = new SubtleCrypto(k); }
  get subtle() { return this.#subtle; }
  getRandomValues(a) { if (!ArrayBuffer.isView(a) || a instanceof DataView || a instanceof Float32Array || a instanceof Float64Array) throw err('TypeMismatchError', 'The provided ArrayBufferView is not an integer array type'); if (a.byteLength > 65536) throw new QuotaExceededError(`The ArrayBufferView's byte length (${a.byteLength}) exceeds the number of bytes of entropy available via this API (65536)`); view(a).set(new Uint8Array(H.random(a.byteLength))); return a; }
  randomUUID() { const b = new Uint8Array(H.random(16)); b[6] = b[6] & 15 | 64; b[8] = b[8] & 63 | 128; const h = Array.from(b, x => x.toString(16).padStart(2, '0')).join(''); return `${h.slice(0, 8)}-${h.slice(8, 12)}-${h.slice(12, 16)}-${h.slice(16, 20)}-${h.slice(20)}`; }
}
expose(SubtleCrypto); expose(Crypto);
const crypto = new Crypto(cryptoKey);
defineProperty(G, 'crypto', { get: { get() { return crypto; } }.get, enumerable: true, configurable: true });
const languages = Object.freeze(H.languages());
mix(proto('Navigator'), { get languages() { return languages; }, sendBeacon(url, data) { fetch(url, { method: 'POST', body: data, mode: 'no-cors', credentials: 'include', keepalive: true }).catch(() => {}); return true; }, vibrate() { return false; } });

// ---- The app ----

const calls = new Map(), bridge = {};
defineProperty(bridge, 'postMessage', { value(m) { H.post(JSON.stringify(m) ?? 'null'); }, enumerable: true });

assign(out, {
  stopLoads() { for (const [id, l] of [...loads]) { H.cancel(id); if (l.stop) { loads.delete(id); l.stop(); } else l.end('!stopped'); } },
  responseStart(id, ...a) { loads.get(id)?.start(...a); }, responseData(id, b) { loads.get(id)?.data(b); }, responseEnd(id, e) { loads.get(id)?.end(e); },
  socketOpen(id, ...a) { sockets.get(id)?.open(...a); }, socketMessage(id, d) { sockets.get(id)?.message(d); }, socketClosed(id, ...a) { sockets.get(id)?.closed(...a); },
  bridge() { defineProperty(G, 'kite', { value: bridge, writable: true, configurable: true }); },
  expose(name) { defineProperty(bridge, name, { value: (...args) => new Promise((resolve, reject) => { calls.set(H.exposed(name, JSON.stringify(args.length > 1 ? args : args[0]) ?? 'null'), [resolve, reject]); }), configurable: true, enumerable: true }); },
  exposedResult(id, json, error) { const c = calls.get(id); if (!c) return; calls.delete(id); if (error !== null) c[1](new Error(error)); else c[0](json === null ? undefined : JSON.parse(json)); },
  appMessage(json, origin) { fireAt(G, new MessageEvent('message', { data: JSON.parse(json), origin })); },
  evaluate(id, code) {
    const answer = v => { let j; try { j = JSON.stringify(v); } catch (e) { H.evaluated(id, null, describe(e)); return; } H.evaluated(id, j ?? null, null); }, fail = e => H.evaluated(id, null, describe(e));
    let v;
    try { ours = 1; v = (0, eval)(code); } catch (e) { fail(e); return; }
    if (v instanceof Promise) v.then(answer, fail); else answer(v);
  },
  storageEvent(key, oldValue, newValue, url) { fireAt(G, new StorageEvent('storage', { key, oldValue, newValue, url, storageArea: G.localStorage })); },
  popState(json) { stateCache = [null, null]; fireAt(G, new PopStateEvent('popstate', { state: G.history.state })); },
  definitionOf: C => byClass.get(C) ?? 0,
  construct(id, element) { try { const e = new definitions[id].C(); if (e !== element) throw type('The custom element constructor did not produce the element being upgraded.'); return true; } catch (e) { report(e); return false; } },
  create(id) { try { const e = new definitions[id].C(); if (!is(e, 'HTMLElement')) throw type('The result must implement HTMLElement interface'); if (e.attributes.length) throw err('NotSupportedError', 'The result must not have attributes'); if (e.firstChild) throw err('NotSupportedError', 'The result must not have children'); if (e.parentNode) throw err('NotSupportedError', 'The result must not have a parent'); return e; } catch (e) { report(e); return null; } },
  react(element, id, kind, a, b, c, d) { try { const f = definitions[id].f[kind]; if (kind === 3) apply(f, element, [a, b, c, d]); else apply(f, element, []); } catch (e) { report(e); } },
  click(element) { const x = extra(element, true); if (x.clicking) return; x.clicking = true; try { fireAt(element, new PointerEvent('click', { bubbles: true, cancelable: true, composed: true, view: G, pointerId: -1 }), false); } finally { x.clicking = false; } },
  fireSubmit: (form, submitter) => fireAt(form, new SubmitEvent('submit', { bubbles: true, cancelable: true, submitter })),
  reported, painted, resourcesCame: sync,
  fireFormData(form, flat) { const f = new FormData(); formList(f, entriesOf(flat)); simpleWith(form, 'formdata', FormDataEvent, { formData: f, bubbles: true }); return true; },
  sendMultipart(url, target, flat) { const [b, t] = multipart(entriesOf(flat)); H.navigate(url, target, b, t); },
  matchesPattern(p, v) { try { return new RegExp(`^(?:${p})$`, 'v').test(v); } catch { return true; } },
  fileList: () => fileList([]),
  parseImportMap(text) {
    let m; try { m = JSON.parse(text); } catch (e) { report(e); return null; }
    const lines = [], add = (scope, o) => { for (const k in o) if (typeof o[k] === 'string' && !/[\t\n]/.test(k + o[k])) lines.push(`${scope}\t${k}\t${o[k]}`); };
    add('', m.imports ?? {}); for (const s in m.scopes ?? {}) add(s, m.scopes[s]);
    return lines.join('\n');
  },
  meta(m, base) { m.url = base; m.resolve = name => H.resolveModule(base, str(name)); },
  importFailed: (token, message) => type(message),
  // What a module throws goes the way of all errors, not that of forgotten promises.
  moduleRan(promise) { if (promise instanceof Promise) apply(then, promise, [undefined, report]); },
  importAfter: (promise, space) => promise instanceof Promise ? promise.then(() => space) : space,
  same: (a, b) => a === b,
  rejection(name, promise, reason) {
    const ok = fireAt(G, new PromiseRejectionEvent(name, { promise, reason, cancelable: name === 'unhandledrejection' }));
    if (ok && name === 'unhandledrejection') { const [url, line] = place(reason); H.uncaught(describe(reason).replace('Uncaught ', 'Uncaught (in promise) '), url, line, isObject(reason) && typeof reason.stack === 'string' ? reason.stack : ''); }
  },
});

// ---- Sizes and views ----

const rect = (x, y, w, h) => new DOMRectReadOnly(x, y, w, h);
const rectFrom = C => ({ fromRect(o) { o = dictionary(o, `fromRect' on '${C.name}`); const n = v => v === undefined ? 0 : +v; return new C(n(o.x), n(o.y), n(o.width), n(o.height)); } });
for (const C of [DOMRectReadOnly, DOMRect]) mix(C, rectFrom(C));

const isElement = e => is(e, 'Element');
class ResizeObserverSize { #a; #b; constructor(key, a, b) { if (key !== H) throw type('Illegal constructor'); this.#a = a; this.#b = b; } get inlineSize() { return this.#a; } get blockSize() { return this.#b; } }
class ResizeObserverEntry {
  #e; #r; #b; #c; #d;
  constructor(key, e, s) {
    if (key !== H) throw type('Illegal constructor');
    const [w, h, bw, bh, left, top, vertical] = s, size = (a, b) => Object.freeze([vertical ? new ResizeObserverSize(H, b, a) : new ResizeObserverSize(H, a, b)]), dpr = G.devicePixelRatio;
    this.#e = e; this.#r = rect(left, top, w, h); this.#b = size(bw, bh); this.#c = size(w, h); this.#d = size(Math.round(w * dpr), Math.round(h * dpr));
  }
  get target() { return this.#e; } get contentRect() { return this.#r; } get borderBoxSize() { return this.#b; } get contentBoxSize() { return this.#c; } get devicePixelContentBoxSize() { return this.#d; }
}
const sizeWatchers = new Set();
let sizeQueue, sizeNotify;
class ResizeObserver {
  #f; #all = new Map(); #active = [];
  constructor(f) { need(1, arguments, 'ResizeObserver'); if (typeof f !== 'function') throw type("Failed to construct 'ResizeObserver': parameter 1 is not of type 'Function'."); this.#f = f; }
  observe(e, options) {
    need(1, arguments, "observe' on 'ResizeObserver"); if (!isElement(e)) throw type("Failed to execute 'observe' on 'ResizeObserver': parameter 1 is not of type 'Element'.");
    const box = str(dictionary(options, "observe' on 'ResizeObserver").box ?? 'content-box');
    if (!['content-box', 'border-box', 'device-pixel-content-box'].includes(box)) throw type(`The provided value '${box}' is not a valid enum value of type ResizeObserverBoxOptions.`);
    this.#all.delete(e); this.#all.set(e, { box, a: 0, b: 0 }); sizeWatchers.add(this); H.watch(0, true);
  }
  unobserve(e) { need(1, arguments, "unobserve' on 'ResizeObserver"); if (!isElement(e)) throw type("Failed to execute 'unobserve' on 'ResizeObserver': parameter 1 is not of type 'Element'."); this.#all.delete(e); this.#rest(); }
  disconnect() { this.#all.clear(); this.#active = []; this.#rest(); }
  #rest() { if (!this.#all.size) sizeWatchers.delete(this); if (!sizeWatchers.size) H.watch(0, false); }
  static {
    // Looks for new sizes deeper than `depth`. Gives the smallest depth found, and whether some were left out.
    sizeQueue = (o, depth) => {
      let least = Infinity, skipped = false; o.#active = [];
      for (const [e, w] of o.#all) {
        const s = H.sizes(e), v = s[6]; let a, b;
        if (w.box === 'border-box') { a = s[2]; b = s[3]; } else { a = s[0]; b = s[1]; if (w.box[0] === 'd') { a = Math.round(a * G.devicePixelRatio); b = Math.round(b * G.devicePixelRatio); } }
        if (v) [a, b] = [b, a];
        if (a === w.a && b === w.b) continue;
        const d = H.flatDepth(e);
        if (d > depth) { least = Math.min(least, d); o.#active.push([e, w, s, a, b]); } else skipped = true;
      }
      return [least, skipped];
    };
    sizeNotify = o => {
      if (!o.#active.length) return;
      const list = o.#active.map(([e, w, s, a, b]) => { w.a = a; w.b = b; return new ResizeObserverEntry(H, e, s); }); o.#active = [];
      try { o.#f.call(o, list, o); } catch (x) { report(x); }
    };
  }
}
for (const C of [ResizeObserverSize, ResizeObserverEntry, ResizeObserver]) expose(C);

const viewWatchers = new Set();
let lookAtViews;
class IntersectionObserverEntry {
  #v;
  constructor(v) { const o = dictionary(v, 'IntersectionObserverEntry'); this.#v = o; }
  get time() { return this.#v.time; } get rootBounds() { return this.#v.rootBounds; } get boundingClientRect() { return this.#v.boundingClientRect; } get intersectionRect() { return this.#v.intersectionRect; }
  get isIntersecting() { return this.#v.isIntersecting; } get isVisible() { return false; } get intersectionRatio() { return this.#v.intersectionRatio; } get target() { return this.#v.target; }
}
const margins = (text, what) => {
  const p = str(text).trim().split(/\s+/).filter(Boolean).map(t => { const m = /^([+-]?(?:\d+\.?\d*|\.\d+)(?:e[+-]?\d+)?)(px|%)?$/i.exec(t); if (!m || !m[2] && +m[1] !== 0) throw err('SyntaxError', `Failed to construct 'IntersectionObserver': ${what} must be specified in pixels or percent.`); return `${+m[1]}${m[2]?.toLowerCase() ?? 'px'}`; });
  if (p.length > 4) throw err('SyntaxError', `Failed to construct 'IntersectionObserver': Extra text found at the end of ${what}.`);
  const [a = '0px', b = a, c = a, d = b] = p; return `${a} ${b} ${c} ${d}`;
};
class IntersectionObserver {
  #f; #root = null; #margin; #scroll; #at; #delay; #all = new Map(); #records = []; #due = 0;
  constructor(f, options) {
    need(1, arguments, 'IntersectionObserver'); if (typeof f !== 'function') throw type("Failed to construct 'IntersectionObserver': parameter 1 is not of type 'Function'.");
    const o = dictionary(options, 'IntersectionObserver'); this.#f = f;
    if (o.root != null) { if (!isElement(o.root) && !is(o.root, 'Document')) throw type("Failed to construct 'IntersectionObserver': member root is not of type 'Element'."); this.#root = o.root; }
    this.#margin = margins(o.rootMargin ?? '0px', 'rootMargin'); this.#scroll = margins(o.scrollMargin ?? '0px', 'scrollMargin');
    const t = o.threshold === undefined ? [0] : isObject(o.threshold) ? [...o.threshold].map(Number) : [+o.threshold];
    if (t.some(x => !Number.isFinite(x))) throw type("Failed to construct 'IntersectionObserver': The provided double value is non-finite.");
    if (t.some(x => x < 0 || x > 1)) throw new RangeError("Failed to construct 'IntersectionObserver': Threshold values must be numbers between 0 and 1");
    this.#at = Object.freeze((t.length ? t : [0]).sort((a, b) => a - b)); this.#delay = Math.max(0, o.delay | 0);
  }
  get root() { return this.#root; } get rootMargin() { return this.#margin; } get scrollMargin() { return this.#scroll; } get thresholds() { return this.#at; } get delay() { return this.#delay; } get trackVisibility() { return false; }
  observe(e) { need(1, arguments, "observe' on 'IntersectionObserver"); if (!isElement(e)) throw type("Failed to execute 'observe' on 'IntersectionObserver': parameter 1 is not of type 'Element'."); if (this.#all.has(e)) return; this.#all.set(e, { i: -1, seen: false }); viewWatchers.add(this); H.watch(1, true); }
  unobserve(e) { need(1, arguments, "unobserve' on 'IntersectionObserver"); if (!isElement(e)) throw type("Failed to execute 'unobserve' on 'IntersectionObserver': parameter 1 is not of type 'Element'."); this.#all.delete(e); this.#rest(); }
  disconnect() { this.#all.clear(); this.#rest(); }
  takeRecords() { const r = this.#records; this.#records = []; return r; }
  #rest() { if (!this.#all.size) viewWatchers.delete(this); if (!viewWatchers.size) H.watch(1, false); }
  static {
    lookAtViews = (o, time) => {
      for (const [e, w] of o.#all) {
        const [box, bounds, seen, isIn] = H.view(e, o.#root, o.#margin) ?? [null, null, null, false];
        const b = box ?? [0, 0, 0, 0], s = seen ?? [0, 0, 0, 0], area = b[2] * b[3], ratio = area ? Math.min(1, s[2] * s[3] / area) : isIn ? 1 : 0;
        let i = isIn ? o.#at.findIndex(t => t > ratio) : 0; if (i < 0) i = o.#at.length;
        if (i === w.i && isIn === w.seen) continue;
        w.i = i; w.seen = isIn;
        const v = { time, rootBounds: bounds && rect(...bounds), boundingClientRect: rect(...b), intersectionRect: rect(...s), isIntersecting: isIn && ratio >= o.#at[0], intersectionRatio: ratio, target: e };
        if (!o.#records.length) setTimeout(() => { const list = o.takeRecords(); if (list.length) try { o.#f.call(o, list, o); } catch (x) { report(x); } });
        o.#records.push(new IntersectionObserverEntry(v));
      }
    };
  }
}
expose(IntersectionObserverEntry); expose(IntersectionObserver);

// ---- Fonts ----

const fontObjects = new Map();
let fontObject, fontNumber, fontDone;
const fontNames = { style: 'font-style', weight: 'font-weight', stretch: 'font-stretch', width: 'font-stretch', unicodeRange: 'unicode-range', featureSettings: 'font-feature-settings', variationSettings: 'font-variation-settings', display: 'font-display', ascentOverride: 'ascent-override', descentOverride: 'descent-override', lineGapOverride: 'line-gap-override', sizeAdjust: 'size-adjust' };
const fontDefaults = { style: 'normal', weight: 'normal', stretch: 'normal', width: 'normal', unicodeRange: 'U+0-10FFFF', featureSettings: 'normal', variationSettings: 'normal', display: 'auto', ascentOverride: 'normal', descentOverride: 'normal', lineGapOverride: 'normal', sizeAdjust: '100%' };
const fontValue = (name, v) => { const r = H.cssFont(name, str(v)); if (r == null) throw err('SyntaxError', `Failed to set the '${name}' property on 'FontFace': The value provided ('${v}') could not be parsed.`); return r; };
class FontFace {
  #n = 0; #state = 'unloaded'; #promise; #ok; #no; #early;
  constructor(family, source, d) {
    if (family === H) { this.#n = source; this.#state = H.fontState(source)[0]; }
    else {
      need(2, arguments, 'FontFace'); const list = [];
      const o = dictionary(d, 'FontFace');
      const buffer = source instanceof ArrayBuffer || ArrayBuffer.isView(source);
      let bad = null;
      try {
        list.push('font-family', str(family));
        if (!buffer) list.push('src', fontValue('src', source));
        for (const k in fontNames) if (o[k] !== undefined) list.push(fontNames[k], fontValue(fontNames[k], o[k]));
      } catch (e) { if (!(e instanceof DOMException)) throw e; bad = e; }
      this.#n = H.fontMake(list.join('\0'), buffer ? (ArrayBuffer.isView(source) ? new Uint8Array(source.buffer, source.byteOffset, source.byteLength).slice() : new Uint8Array(source).slice()) : null);
      fontObjects.set(this.#n, this);
      if (bad) { this.#state = 'error'; this.#early = bad; } else if (buffer) this.#start();
    }
  }
  #start() { if (this.#state !== 'unloaded') return; this.#state = 'loading'; H.fontLoad(this.#n); }
  static {
    fontNumber = f => f.#n;
    fontObject = n => { let f = fontObjects.get(n); if (!f) { f = new FontFace(H, n); fontObjects.set(n, f); } return f; };
    fontDone = (n, state) => { const f = fontObjects.get(n); if (!f) return; f.#state = state; if (f.#promise) f.#settle(); };
    for (const k in fontNames) defineProperty(FontFace.prototype, k, { configurable: true, enumerable: true, get() { return H.fontRead(this.#n, fontNames[k]) ?? fontDefaults[k]; }, set(v) { H.fontWrite(this.#n, fontNames[k], fontValue(fontNames[k], v)); } });
  }
  #settle() { if (this.#state === 'loaded') this.#ok(this); else if (this.#state === 'error') this.#no(this.#early ?? err(H.fontState(this.#n)[1] ?? 'NetworkError', 'A network error occurred.')); }
  get family() { return H.fontRead(this.#n, 'font-family') ?? ''; } set family(v) { H.fontWrite(this.#n, 'font-family', str(v)); }
  get status() { return this.#state; }
  get loaded() { if (!this.#promise) { this.#promise = new Promise((a, b) => { this.#ok = a; this.#no = b; }); this.#promise.catch(() => {}); this.#settle(); } return this.#promise; }
  load() { const p = this.loaded; this.#start(); return p; }
}
expose(FontFace);
class FontFaceSetLoadEvent extends Event { #f; constructor(name, o) { super(name, o); this.#f = Object.freeze([...dictionary(o, 'FontFaceSetLoadEvent').fontfaces ?? []]); } get fontfaces() { return this.#f; } }
expose(FontFaceSetLoadEvent);
let fontSet, tellFonts, startFonts;
class FontFaceSet extends G.EventTarget {
  #ready; #ok; #status = 'loaded'; #done = []; #failed = [];
  constructor(key) { if (key !== H) throw type('Illegal constructor'); super(); this.#ready = new Promise(r => this.#ok = r); }
  static {
    startFonts = s => { if (s.#status === 'loading') return; s.#status = 'loading'; if (!s.#ok) s.#ready = new Promise(r => s.#ok = r); fireAt(s, new FontFaceSetLoadEvent('loading')); };
    tellFonts = (s, n, state, left) => {
      if (n) { fontDone(n, state); if (H.fonts().includes(n)) (state === 'loaded' ? s.#done : s.#failed).push(fontObject(n)); }
      if (left || s.#status === 'loaded' && !s.#ok) return;
      const was = s.#status === 'loading'; s.#status = 'loaded';
      const done = s.#done, bad = s.#failed; s.#done = []; s.#failed = [];
      if (was) { fireAt(s, new FontFaceSetLoadEvent('loadingdone', { fontfaces: done })); if (bad.length) fireAt(s, new FontFaceSetLoadEvent('loadingerror', { fontfaces: bad })); }
      s.#ok?.(s); s.#ok = null;
    };
  }
  get ready() { return this.#ready; } get status() { return this.#status; }
  get size() { return H.fonts().length; }
  #check(f) { if (!(f instanceof FontFace)) throw type("parameter 1 is not of type 'FontFace'."); return fontNumber(f); }
  add(f) { const n = this.#check(f), s = H.fontState(n); if (s[2]) throw err('InvalidModificationError', "Failed to execute 'add' on 'FontFaceSet': Cannot add a CSS-connected FontFace."); H.fontPut(n, true); if (f.status === 'loading') startFonts(this); return this; }
  delete(f) { const n = this.#check(f); if (H.fontState(n)[2] || !H.fonts().includes(n)) return false; H.fontPut(n, false); return true; }
  clear() { for (const n of H.fonts()) if (!H.fontState(n)[2]) H.fontPut(n, false); }
  has(f) { return H.fonts().includes(this.#check(f)); }
  load(font, text = ' ') { return new Promise((a, b) => { const l = H.fontMatch(str(font), str(text)); if (l === null) throw err('SyntaxError', `Could not resolve '${font}' as a font.`); Promise.all(l.map(n => fontObject(n).load())).then(a, b); }); }
  check(font, text = ' ') { const l = H.fontMatch(str(font), str(text)); if (l === null) throw err('SyntaxError', `Failed to execute 'check' on 'FontFaceSet': Could not resolve '${font}' as a font.`); return l.every(n => fontObject(n).status === 'loaded'); }
  forEach(f, self) { for (const x of [...this]) f.call(self, x, x, this); }
  *values() { for (const n of H.fonts()) yield fontObject(n); }
  *entries() { for (const n of H.fonts()) yield [fontObject(n), fontObject(n)]; }
  keys() { return this.values(); }
  [iterator]() { return this.values(); }
}
onProperties(FontFaceSet, ['loading', 'loadingdone', 'loadingerror']);
expose(FontFaceSet);
fontSet = new FontFaceSet(H);
mix(proto('Document'), { get fonts() { return fontSet; } });
mix(proto('HTMLImageElement'), { decode() { return new Promise((ok, no) => { const look = () => { const s = H.imageState(this); if (s === 0) setTimeout(look, 10); else if (s === 1) ok(); else no(err('EncodingError', 'The source image cannot be decoded.')); }; look(); }); } });

assign(out, {
  tellSizes() {
    let depth = 0, left = false;
    for (;;) {
      let least = Infinity; left = false;
      const all = [...sizeWatchers];
      for (const o of all) { const [d, s] = sizeQueue(o, depth); if (d < least) least = d; if (s) left = true; }
      if (least === Infinity) break;
      depth = least; for (const o of all) sizeNotify(o);
    }
    if (left) { fireAt(G, new ErrorEvent('error', { message: 'ResizeObserver loop completed with undelivered notifications.', cancelable: true })); H.wantFrame(); }
  },
  tellViews(time) { for (const o of [...viewWatchers]) lookAtViews(o, time); },
  fontsLoading() { startFonts(fontSet); },
  fontSettled(n, state, left) { tellFonts(fontSet, n, state, left); },
  fontsReady() { tellFonts(fontSet, 0, '', 0); },
});

// ---- Animations ----

const motionObjects = new Map(), motionGone = new FinalizationRegistry(n => { if (!motionObjects.get(n)?.deref()) { motionObjects.delete(n); H.motionDrop(n); } }), motionKept = new Set();
const timeOf = (v, what) => { if (v === null || v === undefined) return null; v = +v; if (!Number.isFinite(v)) throw type(`Failed to set '${what}': The provided double value is non-finite.`); return v; };
class AnimationTimeline { constructor(key) { if (key !== H) throw type('Illegal constructor'); } get currentTime() { return null; } get duration() { return null; } }
expose(AnimationTimeline);
class DocumentTimeline extends AnimationTimeline { #origin; constructor(options) { super(H); this.#origin = +(dictionary(options, 'DocumentTimeline').originTime ?? 0); } get currentTime() { return H.motionTime() - this.#origin; } }
expose(DocumentTimeline);
const mainTimeline = new DocumentTimeline();
mix(proto('Document'), { get timeline() { return mainTimeline; } });

const propertyName = k => k.startsWith('--') ? k : k === 'cssFloat' ? 'float' : k === 'cssOffset' ? 'offset' : k.includes('-') || k === 'float' || k === 'offset' ? null : (/^(webkit|moz|ms)[A-Z]/.test(k) ? '-' : '') + k.replace(/[A-Z]/g, c => '-' + c.toLowerCase());
const attributeName = k => k.startsWith('--') ? k : k === 'float' ? 'cssFloat' : k === 'offset' ? 'cssOffset' : k.replace(/^-/, '').replace(/-([a-z])/g, (_, c) => c.toUpperCase());
const composites = ['replace', 'add', 'accumulate'];
const easingOf = v => { v = str(v); const e = H.motionEasing(v); if (e === null) throw type(`'${v}' is not a valid value for easing`); return e; };
const compositeOf = v => { v = str(v); if (v !== 'auto' && !composites.includes(v)) throw type(`The provided value '${v}' is not a valid enum value of type CompositeOperationOrAuto.`); return v; };
const animatedKeys = o => {
  const keys = new Map();
  for (const k of Object.keys(o)) { const n = propertyName(k); if (n !== null) keys.set(n, k); }
  if (!keys.size) return [];
  const known = new Set(H.motionNames([...keys.keys()].join(',')));
  return [...keys].filter(p => known.has(p[0])).sort((a, b) => a[1] < b[1] ? -1 : a[1] > b[1] ? 1 : 0);
};
function readFrames(input) {
  if (input === null || input === undefined) return [];
  if (!isObject(input)) throw type('Keyframes must be an object, or null or undefined');
  const out = [], method = input[iterator];
  const offsetOf = v => { if (v === null || v === undefined) return null; v = +v; if (!Number.isFinite(v)) throw type('The provided double value is non-finite.'); return v; };
  if (method !== null && method !== undefined) {
    const it = method.call(input);
    if (!isObject(it)) throw type('The iterator is not an object.');
    for (;;) {
      const r = it.next();
      if (!isObject(r)) throw type('The iterator result is not an object.');
      if (r.done) break;
      const f = r.value;
      if (f !== null && f !== undefined && !isObject(f)) throw type('Keyframes must be objects.');
      if (f == null) { out.push({ offset: null, easing: 'linear', composite: 'auto', values: [] }); continue; }
      const composite = f.composite, easing = f.easing, offset = f.offset;
      const k = { composite: composite === undefined ? 'auto' : compositeOf(composite), easing: easing === undefined ? 'linear' : str(easing), offset: offsetOf(offset), values: [] };
      for (const [n, a] of animatedKeys(f)) k.values.push([n, str(f[a])]);
      out.push(k);
    }
  } else {
    const list = v => v === undefined ? [] : isObject(v) && v[iterator] != null ? [...v] : [v];
    const composite = list(input.composite).map(compositeOf), easing = list(input.easing).map(str), offset = list(input.offset).map(offsetOf);
    const byOffset = new Map();
    for (const [n, a] of animatedKeys(input)) {
      const v = input[a]; if (v === undefined) continue;
      const values = isObject(v) && v[iterator] != null ? [...v].map(str) : [str(v)];
      values.forEach((x, i) => { const o = values.length === 1 ? 1 : i / (values.length - 1); let k = byOffset.get(o); if (!k) byOffset.set(o, k = { offset: null, computed: o, easing: 'linear', composite: 'auto', values: [] }); k.values.push([n, x]); });
    }
    out.push(...[...byOffset.values()].sort((a, b) => a.computed - b.computed));
    out.forEach((k, i) => { if (i < offset.length) k.offset = offset[i]; if (easing.length) k.easing = easing[i % easing.length]; if (composite.length) k.composite = composite[i % composite.length]; });
    for (const e of easing.slice(out.length)) easingOf(e);
  }
  let last = -Infinity;
  for (const k of out) if (k.offset !== null) { if (k.offset < last) throw type('Offsets must be monotonically non-decreasing.'); last = k.offset; if (k.offset < 0 || k.offset > 1) throw type('Offsets must be null or in the range [0,1].'); }
  for (const k of out) k.easing = easingOf(k.easing);
  return out;
}
const timingFields = ['delay', 'direction', 'duration', 'easing', 'endDelay', 'fill', 'iterationStart', 'iterations'];
function readTiming(o, out = []) {
  const finite = (v, n) => { v = +v; if (!Number.isFinite(v)) throw type(`Failed to read the '${n}' property: The provided double value is non-finite.`); return v; };
  const pick = (v, list, n) => { v = str(v); if (!list.includes(v)) throw type(`The provided value '${v}' is not a valid enum value of type ${n}.`); return v; };
  const x = {}; for (const n of timingFields) { const v = o[n]; if (v !== undefined) x[n] = v; }
  if ('delay' in x) x.delay = finite(x.delay, 'delay');
  if ('direction' in x) x.direction = pick(x.direction, ['normal', 'reverse', 'alternate', 'alternate-reverse'], 'PlaybackDirection');
  if ('duration' in x) { let v = x.duration; if (typeof v !== 'number') { const s = typeof v === 'object' && v !== null ? str(v) : v; v = typeof s === 'string' ? (s === 'auto' ? s : NaN) : +s; } if (v !== 'auto' && !(v >= 0)) throw type(`duration must be non-negative or auto.`); x.duration = v; }
  if ('easing' in x) x.easing = easingOf(x.easing);
  if ('endDelay' in x) x.endDelay = finite(x.endDelay, 'endDelay');
  if ('fill' in x) x.fill = pick(x.fill, ['none', 'forwards', 'backwards', 'both', 'auto'], 'FillMode');
  if ('iterationStart' in x) { x.iterationStart = finite(x.iterationStart, 'iterationStart'); if (x.iterationStart < 0) throw type('iterationStart must be non-negative.'); }
  if ('iterations' in x) { x.iterations = +x.iterations; if (!(x.iterations >= 0)) throw type('iterationCount must be non-negative.'); }
  for (const n of timingFields) if (n in x) out.push(n, String(x[n]));
  return out.join('\0');
}
const framesText = list => list.map(k => [k.offset ?? '', k.easing, k.composite, k.values.length, ...k.values.flat()].join('\0')).join('\0');
const pseudoOf = v => { if (v === null || v === undefined) return null; v = str(v); const p = H.effectPseudo(v); if (p === null) throw err('SyntaxError', `'${v}' is not a valid pseudo-element.`); return p; };
let effectNumber, effectObject; const effectObjects = new Map(), effectGone = new FinalizationRegistry(n => { if (!effectObjects.get(n)?.deref()) effectObjects.delete(n); });
class AnimationEffect {
  #n;
  constructor(key, n) { if (key !== H) throw type('Illegal constructor'); this.#n = n; effectObjects.set(n, new WeakRef(this)); effectGone.register(this, n); }
  static { effectNumber = e => e.#n; }
  getTiming() { return H.effectRead(this.#n, 'timing'); }
  getComputedTiming() { return H.effectRead(this.#n, 'computed'); }
  updateTiming(timing) { H.effectTiming(this.#n, readTiming(dictionary(timing, "updateTiming' on 'AnimationEffect"))); }
}
expose(AnimationEffect);
class KeyframeEffect extends AnimationEffect {
  constructor(target, keyframes, options) {
    if (target === H) { super(H, keyframes); return; }
    need(1, arguments, 'KeyframeEffect');
    super(H, H.effectMake());
    const n = effectNumber(this);
    if (target instanceof KeyframeEffect) {
      const o = effectNumber(target);
      H.effectAim(n, H.effectTarget(o), H.effectRead(o, 'pseudo')?.slice(2) ?? null);
      const t = H.effectRead(o, 'timing'); H.effectTiming(n, timingFields.flatMap(k => [k, String(t[k])]).join('\0'));
      H.effectWrite(n, 'composite=' + target.composite); H.effectWrite(n, 'iterationComposite=' + target.iterationComposite);
      H.effectSet(n, framesText(H.effectFrames(o).map(f => ({ offset: f[0], easing: f[2], composite: f[3], values: Object.entries(f[4]) }))));
      return;
    }
    if (target !== null && !is(target, 'Element')) throw type("Failed to construct 'KeyframeEffect': parameter 1 is not of type 'Element'.");
    setupEffect(n, target, keyframes, options);
  }
  static { effectObject = n => { if (n === null) return null; return effectObjects.get(n)?.deref() ?? new KeyframeEffect(H, n); }; }
  get target() { return H.effectTarget(effectNumber(this)); } set target(v) { if (v != null && !is(v, 'Element')) throw type("Failed to set 'target': The provided value is not of type 'Element'."); H.effectAim(effectNumber(this), v ?? null, this.pseudoElement?.slice(2) ?? null); }
  get pseudoElement() { return H.effectRead(effectNumber(this), 'pseudo'); } set pseudoElement(v) { const p = pseudoOf(v); H.effectAim(effectNumber(this), this.target, p); }
  get composite() { return H.effectRead(effectNumber(this), 'composite'); } set composite(v) { v = str(v); if (composites.includes(v)) H.effectWrite(effectNumber(this), 'composite=' + v); }
  get iterationComposite() { return H.effectRead(effectNumber(this), 'iterationComposite'); } set iterationComposite(v) { v = str(v); if (v === 'replace' || v === 'accumulate') H.effectWrite(effectNumber(this), 'iterationComposite=' + v); }
  getKeyframes() { return H.effectFrames(effectNumber(this)).map(([offset, computedOffset, easing, composite, values]) => { const o = { offset, computedOffset, easing, composite }; for (const k in values) o[attributeName(k)] = values[k]; return o; }); }
  setKeyframes(keyframes) { need(1, arguments, "setKeyframes' on 'KeyframeEffect"); H.effectSet(effectNumber(this), framesText(readFrames(keyframes))); }
}
const setupEffect = (n, target, keyframes, options) => {
  const o = typeof options === 'number' ? { duration: options } : dictionary(options, 'KeyframeEffect');
  let c = o.composite, i = o.iterationComposite;
  if (c !== undefined) { c = str(c); if (!composites.includes(c)) throw type(`The provided value '${c}' is not a valid enum value of type CompositeOperation.`); }
  if (i !== undefined) { i = str(i); if (i !== 'replace' && i !== 'accumulate') throw type(`The provided value '${i}' is not a valid enum value of type IterationCompositeOperation.`); }
  const timing = readTiming(o), pseudo = pseudoOf(o.pseudoElement), frames = framesText(readFrames(keyframes));
  H.effectAim(n, target, pseudo); if (timing) H.effectTiming(n, timing);
  if (c) H.effectWrite(n, 'composite=' + c); if (i) H.effectWrite(n, 'iterationComposite=' + i);
  H.effectSet(n, frames);
};
expose(KeyframeEffect);
let motionNumber, motionObject, motionTold; const motionNews = () => { const l = H.motionNews(); if (l) motionTold(l); };
class Animation extends G.EventTarget {
  #n; #timeline = mainTimeline; #ready; #finished; #isDone = false;
  constructor(effect = null, timeline = mainTimeline) {
    super();
    if (effect === H) this.#n = timeline;
    else {
      if (effect !== null && !(effect instanceof AnimationEffect)) throw type("Failed to construct 'Animation': parameter 1 is not of type 'AnimationEffect'.");
      if (timeline !== null && !(timeline instanceof AnimationTimeline)) throw type("Failed to construct 'Animation': parameter 2 is not of type 'AnimationTimeline'.");
      this.#n = H.motionMake(timeline instanceof DocumentTimeline, false); this.#timeline = timeline;
      if (effect) H.motionDo(this.#n, 'effect', effectNumber(effect));
    }
    motionObjects.set(this.#n, new WeakRef(this)); motionGone.register(this, this.#n);
    this.#renew('ready'); this.#renew('finished');
    if (effect !== H || !H.motionRead(this.#n, 'pending')) this.#ready.resolve(this);
    if (effect === H && H.motionRead(this.#n, 'playState') === 'finished') { this.#isDone = true; this.#finished.resolve(this); }
  }
  #renew(which) { const p = Promise.withResolvers(); p.promise.catch(() => {}); if (which === 'ready') this.#ready = p; else this.#finished = p; }
  static {
    motionNumber = a => a.#n;
    motionObject = n => { if (n === null) return null; let a = motionObjects.get(n)?.deref(); if (!a) { const k = H.motionRead(n, 'kind'); a = new (k === 1 ? CSSAnimation : k === 2 ? CSSTransition : Animation)(H, n); } return a; };
    motionTold = list => {
      for (const [n, what, , current, time] of list) {
        const a = motionObjects.get(n)?.deref(); if (!a) continue;
        const abort = p => p.reject(err('AbortError', 'The user aborted a request.'));
        const later = name => { const e = new AnimationPlaybackEvent(name, { currentTime: current, timelineTime: time }); motionEvents.push(() => fireAt(a, e)); H.wantFrame(); };
        switch (what) {
          case 'wait': motionKept.add(a); if (a.#isReady) { a.#renew('ready'); a.#isReady = false; } break;
          case 'ready': a.#isReady = true; a.#ready.resolve(a); break;
          case 'cancelReady': abort(a.#ready); a.#renew('ready'); a.#isReady = true; a.#ready.resolve(a); break;
          case 'finishNow': a.#end(later); break;
          case 'finish': { const t = a.#ending = {}; motionKept.add(a); microtask(() => { if (a.#ending === t) a.#end(later); }); break; }
          case 'again': a.#ending = null; if (a.#isDone) { a.#isDone = false; a.#renew('finished'); motionKept.add(a); } break;
          case 'cancel': a.#ending = null; abort(a.#finished); a.#renew('finished'); a.#isDone = false; later('cancel'); motionKept.delete(a); break;
          case 'remove': later('remove'); break;
        }
      }
    };
  }
  #isReady = true; #ending = null;
  #end(later) { this.#ending = null; if (!this.#isDone) { this.#isDone = true; this.#finished.resolve(this); later('finish'); } motionKept.delete(this); }
  #do(name, v = null) { const l = H.motionDo(this.#n, name, v); if (l) motionTold(l); }
  #read(name) { return H.motionRead(this.#n, name); }
  get id() { return this.#read('id'); } set id(v) { this.#do('id', str(v)); }
  get effect() { return effectObject(this.#read('effect')); } set effect(v) { if (v != null && !(v instanceof AnimationEffect)) throw type("Failed to set 'effect'"); this.#do('effect', v ? effectNumber(v) : null); }
  get timeline() { return this.#timeline; } set timeline(v) { if (v != null && !(v instanceof AnimationTimeline)) throw type("Failed to set 'timeline'"); this.#timeline = v ?? null; this.#do('timeline', v instanceof DocumentTimeline); }
  get startTime() { return this.#read('startTime'); } set startTime(v) { this.#do('startTime', timeOf(v, 'startTime')); }
  get currentTime() { return this.#read('currentTime'); } set currentTime(v) { this.#do('currentTime', timeOf(v, 'currentTime')); }
  get playbackRate() { return this.#read('playbackRate'); } set playbackRate(v) { v = +v; if (!Number.isFinite(v)) throw type("Failed to set the 'playbackRate' property on 'Animation': The provided double value is non-finite."); this.#do('playbackRate', v); }
  get playState() { return this.#read('playState'); } get replaceState() { return this.#read('replaceState'); } get pending() { return this.#read('pending'); }
  get overallProgress() { const t = this.currentTime, e = this.effect?.getComputedTiming().endTime; if (t === null || e === undefined) return null; return e === 0 ? (t < 0 ? 0 : 1) : e === Infinity ? 0 : Math.min(1, Math.max(0, t / e)); }
  get ready() { motionNews(); return this.#ready.promise; } get finished() { motionNews(); return this.#finished.promise; }
  cancel() { this.#do('cancel'); } finish() { this.#do('finish'); } play() { this.#do('play'); } pause() { this.#do('pause'); } reverse() { this.#do('reverse'); } persist() { this.#do('persist'); }
  updatePlaybackRate(rate) { need(1, arguments, "updatePlaybackRate' on 'Animation"); rate = +rate; if (!Number.isFinite(rate)) throw type('The provided double value is non-finite.'); this.#do('updateRate', rate); }
  commitStyles() { H.motionCommit(this.#n); }
}
onProperties(Animation, ['finish', 'cancel', 'remove']);
expose(Animation);
class CSSAnimation extends Animation { constructor(key, n) { if (key !== H) throw type('Illegal constructor'); super(key, n); } get animationName() { return H.motionRead(motionNumber(this), 'name'); } }
expose(CSSAnimation);
class CSSTransition extends Animation { constructor(key, n) { if (key !== H) throw type('Illegal constructor'); super(key, n); } get transitionProperty() { return H.motionRead(motionNumber(this), 'name'); } }
expose(CSSTransition);
class AnimationPlaybackEvent extends Event { #d; constructor(name, o) { need(1, arguments, 'AnimationPlaybackEvent'); super(name, o); o = dictionary(o, 'AnimationPlaybackEvent'); this.#d = [o.currentTime == null ? null : +o.currentTime, o.timelineTime == null ? null : +o.timelineTime]; } get currentTime() { return this.#d[0]; } get timelineTime() { return this.#d[1]; } }
expose(AnimationPlaybackEvent);
let motionEvents = [];
const deepOf = o => { o = dictionary(o, 'getAnimations'); const p = o.pseudoElement == null ? '' : pseudoOf(o.pseudoElement) ?? ''; return p + ' ' + (o.subtree ? 'deep' : ''); };
mix(proto('Element'), {
  animate(keyframes, options) {
    need(1, arguments, "animate' on 'Element");
    const o = typeof options === 'number' ? {} : dictionary(options, 'animate');
    const timeline = o.timeline === undefined ? mainTimeline : o.timeline;
    if (timeline !== null && !(timeline instanceof AnimationTimeline)) throw type("Failed to read the 'timeline' property.");
    const e = new KeyframeEffect(this, keyframes, options), a = new Animation(e, timeline);
    if (o.id !== undefined) a.id = str(o.id);
    a.play();
    return a;
  },
  getAnimations(options) { return H.motionList(this, deepOf(options), this).map(motionObject); },
});
for (const C of ['Document', 'ShadowRoot']) mix(proto(C), { getAnimations() { return H.motionList(null, null, this).map(motionObject); } });
assign(out, {
  motionTold,
  motionEvent(target, name, n, what, elapsedTime, pseudoElement, kind) {
    const init = { bubbles: true, cancelable: kind === 1, elapsedTime, pseudoElement, animation: motionObject(n) };
    fireAt(target, kind === 1 ? new G.AnimationEvent(name, { ...init, animationName: what }) : new G.TransitionEvent(name, { ...init, propertyName: what }));
  },
  motionEvents() { const list = motionEvents; motionEvents = []; for (const f of list) f(); },
});

// ---- Fingers, keys and the clipboard ----

class Touch {
  #d;
  constructor(o) { need(1, arguments, 'Touch'); o = dictionary(o, 'Touch'); if (o.identifier === undefined || !o.target) throw type("Failed to construct 'Touch': the identifier and the target are needed."); this.#d = o; }
  static {
    for (const n of ['identifier', 'target']) defineProperty(this.prototype, n, { get() { return this.#d[n]; }, enumerable: true, configurable: true });
    for (const n of ['screenX', 'screenY', 'clientX', 'clientY', 'pageX', 'pageY', 'radiusX', 'radiusY', 'rotationAngle', 'force', 'altitudeAngle', 'azimuthAngle']) defineProperty(this.prototype, n, { get() { return +this.#d[n] || 0; }, enumerable: true, configurable: true });
  }
}
let makingTouches = false;
class TouchList {
  constructor() { if (!makingTouches) throw type('Illegal constructor'); }
  get length() { return keys(this).length; }
  item(i) { return this[i >>> 0] ?? null; }
}
defineProperty(TouchList.prototype, iterator, { value: Array.prototype.values, writable: true, configurable: true });
const touchList = all => { makingTouches = true; try { const l = new TouchList(); all.forEach((t, i) => defineProperty(l, i, { value: t, enumerable: true, configurable: true })); return l; } finally { makingTouches = false; } };
expose(Touch); expose(TouchList);
const fingers = new Map();
assign(out, {
  pointed(target, kind, name, init, related) { init.view = G; if (related) init.relatedTarget = related; return fireAt(target, new G[kind](name, init)); },
  touch(name, target, id, x, y, sx, sy, force, init, fires) {
    const t = new Touch({ identifier: id, target, clientX: x, clientY: y, pageX: x + G.scrollX, pageY: y + G.scrollY, screenX: sx, screenY: sy, force, radiusX: 10, radiusY: 10 });
    const ends = name === 'touchend' || name === 'touchcancel';
    if (ends) fingers.delete(id); else fingers.set(id, t);
    if (!fires && name !== 'touchcancel') return true;
    const all = [...fingers.values()];
    init.touches = touchList(all); init.targetTouches = touchList(all.filter(f => f.target === target)); init.changedTouches = touchList([t]);
    init.bubbles = init.composed = true; init.cancelable = name !== 'touchcancel'; init.view = G;
    return fireAt(target, new TouchEvent(name, init));
  },
  // A copy that a script fills comes back as the two texts. For a paste, false when a script did it itself.
  clipboard(target, name, text) {
    const data = new DataTransfer();
    if (text !== null) data.setData('text/plain', text);
    const free = fireAt(target, new ClipboardEvent(name, { bubbles: true, cancelable: true, composed: true, clipboardData: data }));
    if (name === 'paste') return free;
    return free ? null : JSON.stringify([data.getData('text/plain'), data.getData('text/html')]);
  },
  choseFiles(e, ...all) {
    const files = [];
    for (let i = 0; i < all.length; i += 3) files.push(new File([all[i + 2]], all[i], { type: all[i + 1] }));
    e.files = fileList(files);
    simple(e, 'input', { bubbles: true, composed: true }); simple(e, 'change', { bubbles: true });
  },
  toggled(e, name, oldState, newState, cancelable, source) { return fireAt(e, new ToggleEvent(name, { oldState, newState, cancelable, source })); },
  commands(e, command, source) { return fireAt(e, new CommandEvent('command', { command, source, cancelable: true })); },
  closeWatched(id, mayStop) { closeWatchers.get(id)?.(mayStop); },
});
// Ranges that nothing moves, and looking for text
if (G.NodeRange && G.Selection) {
  const need4 = ['startContainer', 'startOffset', 'endContainer', 'endOffset'];
  class StaticRange {
    #d;
    constructor(init) {
      if (init === undefined) throw type("Failed to construct 'StaticRange': 1 argument required, but only 0 present.");
      if (!isObject(init)) throw type("Failed to construct 'StaticRange': The provided value is not of type 'StaticRangeInit'.");
      const d = {};
      for (const n of need4) { const v = init[n]; if (v === undefined) throw type(`Failed to construct 'StaticRange': Failed to read the '${n}' property from 'StaticRangeInit': Required member is undefined.`); if (n.endsWith('Offset')) d[n] = v >>> 0; else { if (!is(v, 'Node')) throw type(`Failed to construct 'StaticRange': Failed to read the '${n}' property from 'StaticRangeInit': Failed to convert value to 'Node'.`); if (v.nodeType === 10 || v.nodeType === 2) throw new DOMException('The node provided is of an invalid type.', 'InvalidNodeTypeError'); d[n] = v; } }
      this.#d = d;
    }
    get startContainer() { return this.#d.startContainer; } get startOffset() { return this.#d.startOffset; }
    get endContainer() { return this.#d.endContainer; } get endOffset() { return this.#d.endOffset; }
    get collapsed() { return this.#d.startContainer === this.#d.endContainer && this.#d.startOffset === this.#d.endOffset; }
  }
  Object.setPrototypeOf(StaticRange, G.AbstractRange); Object.setPrototypeOf(StaticRange.prototype, G.AbstractRange.prototype);
  expose(StaticRange);
  mix(Selection.prototype, { getComposedRanges(options) {
    if (options != null) for (const r of options.shadowRoots ?? []) if (!is(r, 'ShadowRoot')) throw type("Failed to execute 'getComposedRanges' on 'Selection': Failed to convert value to 'ShadowRoot'.");
    if (!this.rangeCount) return [];
    return [new StaticRange(this.getRangeAt(0))];
  } });
  defineProperty(G, 'find', { value: function find(text = '', exact = false, back = false, wrap = false) { return H.find(str(text), !!exact, !!back, !!wrap); }, writable: true, enumerable: true, configurable: true });
}
// Fullscreen
const fullWaits = new Map(); let lastFull = 0;
const fullFails = (e, no) => { fireAt(e.isConnected ? e : G.document, new Event('fullscreenerror', { bubbles: true, composed: true })); return type(no); };
Object.assign(out, { fullDone(id, no) { const w = fullWaits.get(id); fullWaits.delete(id); if (no === null) w?.yes(); else w?.no(fullFails(w.e, no)); } });
if (G.Element) {
  mix(Element.prototype, { requestFullscreen(options) {
    if (!is(this, 'Element')) return rejected(type('Illegal invocation'));
    if (options != null && !isObject(options)) return rejected(type("Failed to execute 'requestFullscreen' on 'Element': The provided value is not of type 'FullscreenOptions'."));
    try { const n = options?.navigationUI; if (n !== undefined && !['auto', 'show', 'hide'].includes(str(n))) throw type(`Failed to execute 'requestFullscreen' on 'Element': Failed to read the 'navigationUI' property from 'FullscreenOptions': The provided value '${n}' is not a valid enum value of type FullscreenNavigationUI.`); } catch (e) { return rejected(e); }
    const id = ++lastFull, no = H.goFull(this, id);
    return new Promise((yes, fail) => {
      if (no === null) fullWaits.set(id, { yes, no: fail, e: this });
      else requestAnimationFrame(() => fail(fullFails(this, no)));
    });
  } });
  mix(Document.prototype, { exitFullscreen() {
    if (!this.fullscreen) return rejected(type('Document not active'));
    const id = ++lastFull; H.leaveFull(id); return new Promise((yes, no) => { fullWaits.set(id, { yes, no, e: this }); });
  } });
  for (const [C, a, b] of [[Element, 'webkitRequestFullscreen', 'requestFullscreen'], [Element, 'webkitRequestFullScreen', 'requestFullscreen'], [Document, 'webkitExitFullscreen', 'exitFullscreen'], [Document, 'webkitCancelFullScreen', 'exitFullscreen']])
    defineProperty(C.prototype, a, { value: { [a]() { this[b]().catch(() => {}); } }[a], writable: true, enumerable: true, configurable: true });
  for (const [a, b] of [['webkitFullscreenElement', 'fullscreenElement'], ['webkitCurrentFullScreenElement', 'fullscreenElement'], ['webkitIsFullScreen', 'fullscreen'], ['webkitFullscreenEnabled', 'fullscreenEnabled']]) defineProperty(Document.prototype, a, { get() { return this[b]; }, enumerable: true, configurable: true });
  defineProperty(G, 'HTMLDocument', { value: Document, writable: true, configurable: true });
}
// What a person did.
class UserActivation {
  constructor(key) { if (key !== H) throw type('Illegal constructor'); }
  get isActive() { return H.activation(false); }
  get hasBeenActive() { return H.activation(true); }
}
if (G.document && G.Navigator) {
  expose(UserActivation); const own = new UserActivation(H);
  defineProperty(Navigator.prototype, 'userActivation', { get() { return own; }, enumerable: true, configurable: true });
}
// CloseWatcher
const closeWatchers = new Map(); let lastWatcher = 0;
class CloseWatcher extends EventTarget {
  #id = ++lastWatcher; #isBusy = false;
  constructor(options = {}) {
    super();
    const signal = options?.signal; if (signal?.aborted) return;
    closeWatchers.set(this.#id, m => this.#ask(m)); H.watchClose(this.#id);
    signal?.addEventListener('abort', () => this.destroy(), { once: true });
  }
  #ask(mayStop) {
    if (!closeWatchers.has(this.#id) || this.#isBusy) return;
    this.#isBusy = true;
    try { if (fireAt(this, new Event('cancel', { cancelable: mayStop }))) this.close(); } finally { this.#isBusy = false; }
  }
  requestClose() { this.#ask(true); }
  close() { if (!closeWatchers.has(this.#id)) return; this.destroy(); fireAt(this, new Event('close')); }
  destroy() { if (closeWatchers.delete(this.#id)) H.unwatchClose(this.#id); }
  get oncancel() { return handler(this, 'oncancel'); } set oncancel(v) { handler(this, 'oncancel', v); }
  get onclose() { return handler(this, 'onclose'); } set onclose(v) { handler(this, 'onclose', v); }
}
if (G.document) expose(CloseWatcher);
class DataTransferItem {
  #k; #t; #v; constructor(k, t, v) { this.#k = k; this.#t = t; this.#v = v; }
  get kind() { return this.#k; } get type() { return this.#t; }
  getAsString(f) { if (f && this.#k === 'string') { const v = this.#v; setTimeout(() => f(v)); } }
  getAsFile() { return this.#k === 'file' ? this.#v : null; }
}
class DataTransfer {
  #d = new Map(); #f = []; dropEffect = 'none'; effectAllowed = 'uninitialized';
  static #name(t) { t = str(t).toLowerCase(); return t === 'text' ? 'text/plain' : t === 'url' ? 'text/uri-list' : t; }
  get types() { return Object.freeze([...this.#d.keys(), ...this.#f.length ? ['Files'] : []]); }
  get files() { return fileList(this.#f); }
  get items() { return [...[...this.#d].map(([t, v]) => new DataTransferItem('string', t, v)), ...this.#f.map(f => new DataTransferItem('file', f.type, f))]; }
  getData(t) { return this.#d.get(DataTransfer.#name(t)) ?? ''; }
  setData(t, v) { need(2, arguments, 'DataTransfer', 'setData'); this.#d.set(DataTransfer.#name(t), str(v)); }
  clearData(t) { if (t === undefined) this.#d.clear(); else this.#d.delete(DataTransfer.#name(t)); }
  setDragImage() {}
}
expose(DataTransferItem); expose(DataTransfer);
if (!G.ClipboardEvent) {
  class ClipboardEvent extends Event { #d; constructor(name, o) { super(name, o); this.#d = dictionary(o, 'ClipboardEvent').clipboardData ?? null; } get clipboardData() { return this.#d; } }
  expose(ClipboardEvent);
}
