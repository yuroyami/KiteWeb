// The fourth part of the prelude: values as bytes, workers and what a worker has in place of a window.

// ---- Values as text and bytes ----

// A value goes from one script engine to another as JSON, with its bytes beside it. Primitive values stand for themselves,
// `[n]` is the object with that number, and `{...}` holds what JSON cannot say. `link` tells where ports go.
const matrixParts = ['a', 'b', 'c', 'd', 'e', 'f'], matrixAll = [1, 2, 3, 4].flatMap(i => [1, 2, 3, 4].map(k => `m${i}${k}`));
function pack(value, ports = [], link = null) {
  const nodes = [], numbers = new Map(), later = [], parts = [];
  let size = 0;
  const put = b => { const at = size; parts.push(b); size += b.byteLength; return [at, b.byteLength]; };
  const plain = v => {
    if (v === null || typeof v === 'string' || typeof v === 'boolean') return v;
    if (typeof v === 'number') return Number.isFinite(v) && !Object.is(v, -0) ? v : { n: Object.is(v, -0) ? '-0' : `${v}` };
    if (v === undefined) return { u: 1 };
    if (typeof v === 'bigint') return { b: `${v}` };
    let i = numbers.get(v);
    if (i === undefined) { numbers.set(v, i = nodes.length); nodes.push(null); later.push(v); }
    return [i];
  };
  const tell = v => {
    if (Array.isArray(v)) { const k = keys(v); return k.length === v.length ? { t: 'a', v: v.map(plain) } : { t: 'a', n: v.length, k, v: k.map(x => plain(v[x])) }; }
    if (v instanceof Date) return { t: 'd', v: plain(v.getTime()) };
    if (v instanceof RegExp) return { t: 'r', s: v.source, f: v.flags };
    if (v instanceof Boolean || v instanceof Number || v instanceof String || v instanceof BigInt) return { t: 'x', v: plain(v.valueOf()) };
    if (v instanceof ArrayBuffer) return { t: 'b', at: put(new Uint8Array(v)), m: v.resizable ? v.maxByteLength : undefined };
    if (ArrayBuffer.isView(v)) return { t: 'v', k: v[Symbol.toStringTag], b: plain(v.buffer), o: v.byteOffset, n: v.length ?? v.byteLength };
    if (v instanceof Map) return { t: 'm', v: [...v].flat().map(plain) };
    if (v instanceof Set) return { t: 's', v: [...v].map(plain) };
    if (v instanceof File) return { t: 'f', at: put(bytesOf(v)), k: v.type, name: v.name, m: v.lastModified };
    if (v instanceof Blob) return { t: 'l', at: put(bytesOf(v)), k: v.type };
    if (v instanceof FileList) return { t: 'L', v: [...v].map(plain) };
    if (imageDataOf(v)) { const d = imageDataOf(v); return { t: 'i', v: plain(d.data), w: d.w, h: d.h, c: v.colorSpace }; }
    if (v instanceof DOMMatrixReadOnly) return { t: 'M', k: v instanceof DOMMatrix, v: (v.is2D ? matrixParts : matrixAll).map(k => plain(v[k])) };
    if (v instanceof DOMPointReadOnly) return { t: 'P', k: v instanceof DOMPoint, v: [v.x, v.y, v.z, v.w].map(plain) };
    if (v instanceof DOMRectReadOnly) return { t: 'R', k: v instanceof DOMRect, v: [v.x, v.y, v.width, v.height].map(plain) };
    if (v instanceof DOMQuad) return { t: 'Q', v: [v.p1, v.p2, v.p3, v.p4].map(plain) };
    if (v instanceof ImageBitmap) { const [w, h, foreign, b] = H.bitmapOut(v); return { t: 'I', w, h, foreign, at: put(new Uint8Array(b)) }; }
    if (v instanceof OffscreenCanvas) { if (!link) throw err('DataCloneError', 'An OffscreenCanvas cannot be stored.'); return { t: 'O', v: H.canvasOut(v) }; }
    if (v instanceof MessagePort) return { t: 'p', v: portOut(link, v) };
    if (streamPorts.has(v)) return { t: 'S', k: hasRecord(v, 'readable') ? 1 : 2, v: portOut(link, streamPorts.get(v)) };
    if (hasRecord(v, 'transform')) return { t: 'T', v: [plain(v.readable), plain(v.writable)] };
    if (v instanceof DOMException) return { t: 'D', k: v.name, s: v.message, q: v instanceof G.QuotaExceededError ? [v.quota, v.requested] : undefined };
    if (v instanceof Error) return { t: 'e', k: v.name, s: getOwnPropertyDescriptor(v, 'message') ? v.message : undefined, stack: str(v.stack ?? ''), c: 'cause' in v ? plain(v.cause) : undefined };
    const k = keys(v); return { t: 'o', k, v: k.map(x => plain(v[x])) };
  };
  const top = plain(value), list = ports.map(plain);
  for (let i = 0; i < later.length; i++) nodes[i] = tell(later[i]);
  let bytes = null;
  if (size) { bytes = new Uint8Array(size); let at = 0; for (const p of parts) { bytes.set(p, at); at += p.byteLength; } }
  return [JSON.stringify({ v: top, n: nodes, p: list }), bytes];
}
function unpack(text, buffer, link = null) {
  const { v: top, n: nodes, p: ports } = JSON.parse(text), made = new Array(nodes.length), all = buffer ? new Uint8Array(buffer) : null;
  const cut = ([at, n]) => all ? all.slice(at, at + n) : new Uint8Array(0);
  const plain = v => v === null || typeof v !== 'object' ? v : Array.isArray(v) ? object(v[0]) : 'n' in v ? (v.n === '-0' ? -0 : Number(v.n)) : 'b' in v ? BigInt(v.b) : undefined;
  // Only things that hold a few known others are made from the inside, so this never goes deep.
  const object = i => made[i] ??= make(nodes[i]);
  const make = d => {
    switch (d.t) {
      case 'a': return new Array(d.n ?? d.v.length);
      case 'd': return new Date(plain(d.v));
      case 'r': return new RegExp(d.s, d.f);
      case 'x': return Object(plain(d.v));
      case 'b': { const b = cut(d.at); if (d.m === undefined) return b.buffer; const r = new ArrayBuffer(b.length, { maxByteLength: d.m }); new Uint8Array(r).set(b); return r; }
      case 'v': return new ({ DataView }[d.k] ?? G[d.k])(plain(d.b), d.o, d.n);
      case 'm': return new Map();
      case 's': return new Set();
      case 'f': return new File([cut(d.at)], d.name, { type: d.k, lastModified: d.m });
      case 'l': return new Blob([cut(d.at)], { type: d.k });
      case 'L': return fileList(d.v.map(plain));
      case 'i': return new ImageData(plain(d.v), d.w, d.h, { colorSpace: d.c });
      case 'M': return new (d.k ? DOMMatrix : DOMMatrixReadOnly)(d.v.map(plain));
      case 'P': return new (d.k ? DOMPoint : DOMPointReadOnly)(...d.v.map(plain));
      case 'R': return new (d.k ? DOMRect : DOMRectReadOnly)(...d.v.map(plain));
      case 'Q': return new DOMQuad(...d.v.map(plain));
      case 'I': return H.bitmapIn(d.w, d.h, d.foreign, cut(d.at));
      case 'O': return H.canvasIn(...d.v);
      case 'p': return portIn(link, d.v);
      case 'S': return (d.k === 1 ? readableOver : writableOver)(portIn(link, d.v));
      case 'T': return throughOf(...d.v.map(plain));
      case 'D': return d.q ? new QuotaExceededError(d.s, { quota: d.q[0] ?? undefined, requested: d.q[1] ?? undefined }) : new DOMException(d.s, d.k);
      case 'e': { const e = new (errorTypes[d.k] ?? Error)(d.s); defineProperty(e, 'stack', { value: d.stack, writable: true, configurable: true }); return e; }
      default: return {};
    }
  };
  for (let i = 0; i < nodes.length; i++) object(i);
  const own = (o, k, value) => defineProperty(o, k, { value, writable: true, enumerable: true, configurable: true });
  for (let i = 0; i < nodes.length; i++) {
    const d = nodes[i], o = made[i];
    if (d.t === 'o' || d.t === 'a' && d.k) d.k.forEach((k, j) => own(o, k, plain(d.v[j])));
    else if (d.t === 'a') d.v.forEach((v, j) => own(o, j, plain(v)));
    else if (d.t === 'm') for (let j = 0; j < d.v.length; j += 2) o.set(plain(d.v[j]), plain(d.v[j + 1]));
    else if (d.t === 's') for (const v of d.v) o.add(plain(v));
    else if (d.t === 'e' && d.c !== undefined) defineProperty(o, 'cause', { value: plain(d.c), writable: true, configurable: true });
  }
  return [plain(top), ports.map(plain)];
}

// ---- Links to other script engines ----

// A port whose other end is in another engine has a state here that only carries messages over the link.
const links = new Map();
const newLink = (id, said) => { const l = { id, ports: new Map(), said, send(kind, text = '', bytes = null) { H.link(id, kind, text, bytes ?? undefined); } }; links.set(id, l); return l; };
function portOut(link, port) {
  if (!link) throw err('DataCloneError', 'A MessagePort cannot be stored.');
  const c = crypto.randomUUID(), s = portState(port);
  s.remote = { link, c }; link.ports.set(c, s);
  for (const [data, ports] of s.queue.splice(0)) toPort(s, data, ports);
  return c;
}
function portIn(link, c) {
  const port = newPort(), s = portState(port), stub = { other: s, queue: [], remote: { link, c }, closed: false };
  s.other = stub; link.ports.set(c, stub);
  return port;
}
// Gives a message to the port with the state `s`.
function toPort(s, data, ports) {
  if (s.remote) { const [text, bytes] = pack(data, ports, s.remote.link); s.remote.link.send('port', s.remote.c + text, bytes); return; }
  s.queue.push([data, ports]); if (s.open) deliver(s);
}
function closePort(s) {
  if (s.remote) { s.remote.link.send('shut', s.remote.c); s.remote.link.ports.delete(s.remote.c); return; }
}
assign(out, {
  remoteFrame: id => remoteWindow(id, true),
  link(id, kind, text, bytes) {
    const l = links.get(id) ?? (id >= 0 ? null : H.isWorker() ? newLink(id, () => {}) : (remoteWindow(id), links.get(id)));
    if (!l) return;
    if (kind === 'port') { const s = l.ports.get(text.slice(0, 36))?.other; if (s) { const [data, ports] = unpack(text.slice(36), bytes, l); toPort(s, data, ports); } }
    else if (kind === 'shut') { const s = l.ports.get(text)?.other; l.ports.delete(text); if (s) { s.other = null; closePort(s); } }
    else l.said(kind, text, bytes);
  },
  broadcast(name, text, bytes) { cast(name, () => unpack(text, bytes)[0], null); },
});

// ---- Windows that other pages show ----

// Another page has a script engine of its own, so its window is an object that knows the few things which the web allows
// between origins, also when the origin is the same.
const closed = () => { throw err('SecurityError', 'Failed to read a property from a window of another page: only messages go between them.'); };
const QUIET = new Set(['then', Symbol.toStringTag, Symbol.hasInstance, Symbol.isConcatSpreadable]);
const guarded = own => new Proxy(create(null), {
  get(_, k) { if (k in own) return own[k]; if (QUIET.has(k)) return undefined; closed(); },
  set(_, k, v) { const d = getOwnPropertyDescriptor(own, k); if (!d?.set) closed(); own[k] = v; return true; },
  has(_, k) { if (k in own) return true; if (QUIET.has(k)) return false; closed(); },
  deleteProperty: closed, defineProperty: closed, getPrototypeOf: () => null, setPrototypeOf: (_, p) => p === null, preventExtensions: () => false,
  ownKeys: () => [], getOwnPropertyDescriptor: (_, k) => { if (k in own || !QUIET.has(k)) closed(); },
});
const remotes = new WeakSet();
function remoteWindow(id, isFrame) {
  let gone = false;
  const go = v => { const p = H.url(str(v), H.base()); if (!p) throw err('SyntaxError', `'${v}' is not a valid URL.`); link.send('go', p[0]); };
  const link = newLink(id, (kind, text, bytes) => {
    if (kind === 'closed') { gone = true; links.delete(id); return; }
    if (kind !== 'post') return;
    const i = text.indexOf('\n'), origin = text.slice(0, i);
    let data, ports;
    try { [data, ports] = unpack(text.slice(i + 1), bytes, link); } catch { fireAt(G, new MessageEvent('messageerror', { origin })); return; }
    fireAt(G, messageEvent(data, { ports, origin, source: self }));
  });
  const location = guarded({ replace: v => go(v), get href() { return closed(); }, set href(v) { go(v); } });
  const own = {
    postMessage(message, target, transfer) {
      need(1, arguments, "postMessage' on 'Window");
      if (isObject(target)) { transfer = target.transfer; target = target.targetOrigin; }
      const [text, bytes] = messageOf('Window', message, transfer === undefined ? undefined : [...transfer], link), mine = H.source().origin;
      if (!gone) link.send('post', `${originOf(target)}\n${mine}\n${text}`, bytes);
    },
    close() { if (id > 0 && !isFrame) { gone = true; link.send('end'); } }, focus() {}, blur() {},
    get closed() { return gone; }, get location() { return location; }, set location(v) { go(v); },
    length: 0, opener: null, get self() { return self; }, get window() { return self; }, get frames() { return self; },
    get top() { return isFrame ? G.top : self; }, get parent() { return isFrame ? G : self; },
  };
  const self = guarded(own);
  remotes.add(self);
  return self;
}
if (!H.isWorker()) {
  let opener = H.hasOpener() ? remoteWindow(0) : null;
  const depth = H.isFramed();
  if (depth) { const around = remoteWindow(0); H.setOuter(around, depth > 1 ? remoteWindow(-1) : around); }
  const named = new Map();
  mix(G, {
    get opener() { return opener; },
    set opener(v) { if (v === null) opener = null; else defineProperty(G, 'opener', { value: v, writable: true, enumerable: true, configurable: true }); },
    open(url = '', target = '_blank', features = '') {
      url = well(url); target = well(target) || '_blank'; features = well(features);
      const p = url === '' ? null : H.url(url, H.base());
      if (url !== '' && !p) throw err('SyntaxError', `Unable to open a window with invalid URL '${url}'.`);
      const words = new Map(features.toLowerCase().split(/[\s,]+/).filter(x => x).map(x => { const [k, v = ''] = x.split('='); return [k, !['0', 'no', 'false'].includes(v)]; }));
      const isAlone = !!(words.get('noopener') || words.get('noreferrer'));
      if (depth && /^_(parent|top)$/i.test(target)) { const w = /top/i.test(target) ? G.top : G.parent; if (p) w.location = p[0]; return w; }
      const here = H.frameNamed(target);
      if (here) { if (p) here.location = p[0]; return isAlone ? null : here; }
      const old = named.get(target);
      if (old && !old.closed && !isAlone) { if (p) old.location = p[0]; return old; }
      const free = H.mayOpen(), id = isAlone || !free ? 0 : H.newLink(), w = id ? remoteWindow(id) : null;
      H.openWindow(p ? p[0] : 'about:blank', target, features, id);
      if (w && !/^_blank$/i.test(target)) named.set(target, w);
      return w;
    },
  });
}

// ---- Workers ----

const messageOf = (what, message, options, link) => { const t = transferOf(options), [data, ports] = clone(message, t); return pack(data, ports, link); };
function startWorker(target, url, options, kind, said) {
  let name = '', of = 'classic';
  if (options !== undefined && options !== null && !isObject(options)) name = well(options); else { options = dictionary(options, kind); if (options.name !== undefined) name = well(options.name); if (options.type !== undefined) { of = str(options.type); if (of !== 'classic' && of !== 'module') throw type(`Failed to construct '${kind}': The provided value '${of}' is not a valid enum value of type WorkerType.`); } }
  const parts = H.url(str(url), H.base());
  if (!parts) throw err('SyntaxError', `Failed to construct '${kind}': '${url}' is not a valid URL.`);
  const l = newLink(H.newLink(), said);
  H.workerStart(l.id, new URL(url, H.base()).href, name, kind === 'SharedWorker' ? `shared ${of}` : of);
  return l;
}
class Worker extends G.EventTarget {
  #link; #over = false;
  constructor(url, options) {
    super(); need(1, arguments, 'Worker');
    this.#link = startWorker(this, url, options, 'Worker', (kind, text, bytes) => {
      if (this.#over) return;
      if (kind === 'post') { let data, ports; try { [data, ports] = unpack(text, bytes, this.#link); } catch { fireAt(this, new MessageEvent('messageerror')); return; } fireAt(this, messageEvent(data, { ports })); }
      else if (kind === 'failed') simple(this, 'error');
      else if (kind === 'error') {
        const [message, filename, lineno, colno] = JSON.parse(text);
        if (!fireAt(this, new ErrorEvent('error', { message, filename, lineno, colno, error: null, cancelable: true }))) return;
        if (!fireAt(G, new ErrorEvent('error', { message, filename, lineno, colno, error: null, cancelable: true }))) return;
        uncaught(message, filename, lineno, colno, '');
      }
    });
  }
  postMessage(message, options) { need(1, arguments, "postMessage' on 'Worker"); const [text, bytes] = messageOf('Worker', message, options, this.#link); if (!this.#over) this.#link.send('post', text, bytes); }
  terminate() { if (this.#over) return; this.#over = true; this.#link.send('stop'); links.delete(this.#link.id); }
}
onProperties(Worker, ['message', 'messageerror', 'error']);
expose(Worker);

if (!H.isWorker()) {
  class SharedWorker extends G.EventTarget {
    #port;
    constructor(url, options) {
      super(); need(1, arguments, 'SharedWorker');
      const link = startWorker(this, url, options, 'SharedWorker', kind => { if (kind === 'failed') simple(this, 'error'); });
      const { port1, port2 } = new MessageChannel();
      this.#port = port1;
      link.send('connect', ...pack(null, [port2], link));
    }
    get port() { return this.#port; }
  }
  onProperties(SharedWorker, ['error']);
  expose(SharedWorker);
}

// ---- The inside of a worker ----

const kindOfWorker = H.isWorker();
if (kindOfWorker) {
  const isShared = kindOfWorker.startsWith('shared'), isModule = kindOfWorker.endsWith('module');
  for (const n of ['ServiceWorkerGlobalScope', isShared ? 'DedicatedWorkerGlobalScope' : 'SharedWorkerGlobalScope']) delete G[n];
  const S = WorkerGlobalScope.prototype, D = (isShared ? SharedWorkerGlobalScope : DedicatedWorkerGlobalScope).prototype;
  const address = new URL(H.address());
  const location = create(WorkerLocation.prototype), name = H.workerName();
  const move = (to, names) => { for (const n of names) { const d = getOwnPropertyDescriptor(G, n); if (!d) continue; delete G[n]; defineProperty(to, n, d); } };
  mix(WorkerLocation.prototype, { get href() { return address.href; }, get origin() { return address.origin; }, get protocol() { return address.protocol; }, get host() { return address.host; }, get hostname() { return address.hostname; }, get port() { return address.port; }, get pathname() { return address.pathname; }, get search() { return address.search; }, get hash() { return address.hash; }, toString() { return address.href; } });
  mix(WorkerNavigator.prototype, { get languages() { return languages; } });
  const own = (o, f) => function () { if (this !== undefined && this !== null && this !== G) throw type('Illegal invocation'); return f(); };
  const readers = { self: () => G, location: () => location, isSecureContext: () => H.isSecure(), crossOriginIsolated: () => false, origin: () => H.origin() };
  for (const k in readers) defineProperty(S, k, { get: defineProperty(own(k, readers[k]), 'name', { value: `get ${k}` }), set: k === 'origin' ? defineProperty(function (v) { defineProperty(G, k, { value: v, writable: true, enumerable: true, configurable: true }); }, 'name', { value: `set ${k}` }) : undefined, enumerable: true, configurable: true });
  mix(S, {
    importScripts(...urls) {
      if (isModule) throw type("Failed to execute 'importScripts' on 'WorkerGlobalScope': Module scripts don't support importScripts().");
      const list = urls.map(u => { const p = H.url(str(u), H.address()); if (!p) throw err('SyntaxError', `Failed to execute 'importScripts' on 'WorkerGlobalScope': The URL '${u}' is invalid.`); return new URL(u, H.address()).href; });
      for (const u of list) if (!H.importScript(u)) throw err('NetworkError', `Failed to execute 'importScripts' on 'WorkerGlobalScope': The script at '${u}' failed to load.`);
    },
  });
  move(S, ['performance', 'crypto', 'reportError', 'setTimeout', 'setInterval', 'clearTimeout', 'clearInterval', 'queueMicrotask', 'btoa', 'atob', 'structuredClone', 'fetch', 'createImageBitmap', 'fonts']);
  delete G.postMessage; delete G.name;
  defineProperty(D, 'name', { get: { get name() { return name; } }.__lookupGetter__('name'), set: { set name(v) { defineProperty(G, 'name', { value: v, writable: true, enumerable: true, configurable: true }); } }.__lookupSetter__('name'), enumerable: true, configurable: true });
  mix(D, { close() { H.workerClose(); } });
  if (isShared) { for (const n of ['requestAnimationFrame', 'cancelAnimationFrame']) delete G[n]; }
  else {
    const owner = newLink(0, (kind, text, bytes) => {
      if (kind !== 'post') return;
      let data, ports;
      try { [data, ports] = unpack(text, bytes, owner); } catch { fireAt(G, new MessageEvent('messageerror')); return; }
      fireAt(G, messageEvent(data, { ports }));
    });
    mix(D, { postMessage(message, options) { need(1, arguments, "postMessage' on 'DedicatedWorkerGlobalScope"); owner.send('post', ...messageOf('DedicatedWorkerGlobalScope', message, options, owner)); } });
    move(D, ['requestAnimationFrame', 'cancelAnimationFrame']);
    uncaught = (...a) => owner.send('error', JSON.stringify(a.slice(0, 4)));
  }
  out.connect = (id, text, bytes) => { const l = links.get(id) ?? newLink(id, () => {}), [, ports] = unpack(text, bytes, l); fireAt(G, new MessageEvent('connect', { data: '', ports, source: ports[0] })); };
  for (const n of ['Image', 'Option', 'Audio', 'requestIdleCallback', 'cancelIdleCallback', 'customElements', 'event', 'webkitURL', 'WebKitCSSMatrix', 'SVGMatrix', 'SVGPoint']) delete G[n];
}
for (const n of H.hidden()) if (getOwnPropertyDescriptor(G, n)?.configurable) delete G[n];
