// The part of the prelude for streams, after the Streams Standard. Each object of a page has a plain record here that holds
// its state, and all functions work with the streamRecords. They lie in one map for all windows, as a frame may hand its streams over.

const streamRecords = (() => { const m = H.shared(); if (!m.has('streams')) m.set('streams', new WeakMap()); return m.get('streams'); })();
const { get: mapGet, set: mapSet } = WeakMap.prototype;
const recordOf = (o, kind) => { const r = isObject(o) ? apply(mapGet, streamRecords, [o]) : undefined; if (!r || r.kind !== kind) throw type('Illegal invocation'); return r; };
const hasRecord = (o, kind) => isObject(o) && apply(mapGet, streamRecords, [o])?.kind === kind;
const record = (o, r) => { r.o = o; apply(mapSet, streamRecords, [o, r]); return r; };
const PromiseIn = Promise, promiseThen = Promise.prototype.then, promiseResolve = Promise.resolve;
const settled = v => apply(promiseResolve, PromiseIn, [v]);
const rejected = e => new PromiseIn((_, no) => no(e));
const streamThen = (p, yes, no) => apply(promiseThen, p, [yes, no]);
const nothing = () => {};
const quiet = p => { streamThen(p, undefined, nothing); return p; };
const later = () => { const d = { done: false }; d.promise = new PromiseIn((yes, no) => { d.resolve = v => { d.done = true; yes(v); }; d.reject = e => { d.done = true; no(e); }; }); return d; };
const laterOf = p => ({ promise: p, done: true, resolve: nothing, reject: nothing });
// Runs a function of the page, and what it throws becomes a promise.
const promised = f => { try { return settled(f()); } catch (e) { return rejected(e); } };
const memberOf = (o, name, what) => { const f = o[name]; if (f === undefined) return undefined; if (typeof f !== 'function') throw type(`Failed to construct '${what}': member ${name} is not of type 'Function'.`); return f; };
const strategyOf = (v, what) => { const o = dictionary(v, what), high = o.highWaterMark, size = o.size; if (size !== undefined && typeof size !== 'function') throw type(`Failed to construct '${what}': member size is not of type 'Function'.`); return { high: high === undefined ? undefined : +high, size }; };
const highOf = (s, normal) => { if (s.high === undefined) return normal; if (s.high !== s.high || s.high < 0) throw new RangeError('A high water mark has to be a number that is not negative.'); return s.high; };
const sizeOf = s => { const f = s.size; return f === undefined ? () => 1 : v => +apply(f, undefined, [v]); };
const { transfer: moveBuffer, slice: cutBuffer } = ArrayBuffer.prototype;
const movedBuffer = b => apply(moveBuffer, b, []);

// ---- Queues with sizes ----

const resetQueue = c => { c.queue = []; c.total = 0; };
function enqueueSized(c, v, size) { if (!(size >= 0) || size === Infinity) throw new RangeError('The size of a chunk has to be a finite number that is not negative.'); c.queue.push({ v, size }); c.total += size; }
function dequeue(c) { const x = c.queue.shift(); c.total -= x.size; if (c.total < 0) c.total = 0; return x.v; }

// ---- What can be read ----

let streamKey = {};
const own = (key, what) => { if (key !== streamKey) throw type(what ? `Failed to construct '${what}': Illegal constructor` : 'Illegal constructor'); };
const made = (C, r) => { const o = new C(streamKey); return record(o, r).o; };

class ReadableStream {
  constructor(source, strategy) {
    if (source === streamKey) return;
    if (source === null || source !== undefined && !isObject(source)) throw type("Failed to construct 'ReadableStream': parameter 1 is not of type 'object'.");
    const given = strategyOf(strategy, 'ReadableStream'), src = source ?? {}, what = 'ReadableStream';
    let auto = src.autoAllocateChunkSize; if (auto !== undefined) { auto = Math.trunc(+auto); if (!(auto >= 0) || auto > Number.MAX_SAFE_INTEGER) throw type("Failed to construct 'ReadableStream': autoAllocateChunkSize is out of range."); }
    const cancel = memberOf(src, 'cancel', what), pull = memberOf(src, 'pull', what), start = memberOf(src, 'start', what); let kind = src.type;
    if (kind !== undefined && (kind = str(kind)) !== 'bytes') throw type(`Failed to construct 'ReadableStream': The provided value '${kind}' is not a valid enum value of type ReadableStreamType.`);
    const s = record(this, newReadable());
    const starts = c => start === undefined ? undefined : apply(start, source, [c]);
    const pulls = c => pull === undefined ? settled() : promised(() => apply(pull, source, [c]));
    const cancels = r => cancel === undefined ? settled() : promised(() => apply(cancel, source, [r]));
    if (kind === 'bytes') {
      if (given.size !== undefined) throw new RangeError("Failed to construct 'ReadableStream': The strategy for a byte stream cannot have a size function.");
      const high = highOf(given, 0);
      if (auto === 0) throw type("Failed to construct 'ReadableStream': autoAllocateChunkSize has to be greater than 0.");
      setByteController(s, starts, pulls, cancels, high, auto);
    } else setController(s, starts, pulls, cancels, highOf(given, 1), sizeOf(given));
  }
  get locked() { return recordOf(this, 'readable').reader !== null; }
  cancel(reason) { return promised(() => { const s = recordOf(this, 'readable'); if (s.reader) throw type("Failed to execute 'cancel' on 'ReadableStream': Cannot cancel a locked stream"); return cancelReadable(s, reason); }); }
  getReader(options) {
    const s = recordOf(this, 'readable'), mode = dictionary(options, "getReader' on 'ReadableStream").mode;
    if (mode === undefined) return new ReadableStreamDefaultReader(this);
    if (str(mode) !== 'byob') throw type(`Failed to execute 'getReader' on 'ReadableStream': The provided value '${str(mode)}' is not a valid enum value of type ReadableStreamReaderMode.`);
    return new ReadableStreamBYOBReader(s.o);
  }
  pipeThrough(pair, options) {
    const s = recordOf(this, 'readable'); need(1, arguments, "pipeThrough' on 'ReadableStream");
    if (!isObject(pair)) throw type("Failed to execute 'pipeThrough' on 'ReadableStream': parameter 1 is not of type 'ReadableWritablePair'.");
    const readable = pair.readable; if (!hasRecord(readable, 'readable')) throw type("Failed to execute 'pipeThrough' on 'ReadableStream': member readable is not of type 'ReadableStream'.");
    const writable = pair.writable; if (!hasRecord(writable, 'writable')) throw type("Failed to execute 'pipeThrough' on 'ReadableStream': member writable is not of type 'WritableStream'.");
    const o = pipeOptions(options, 'pipeThrough'), w = recordOf(writable, 'writable');
    if (s.reader) throw type("Failed to execute 'pipeThrough' on 'ReadableStream': Cannot pipe a locked stream");
    if (w.writer) throw type("Failed to execute 'pipeThrough' on 'ReadableStream': parameter 1's 'writable' is locked");
    quiet(pipe(s, w, o)); return readable;
  }
  pipeTo(destination, options) {
    return promised(() => {
      const s = recordOf(this, 'readable'); need(1, arguments, "pipeTo' on 'ReadableStream");
      if (!hasRecord(destination, 'writable')) throw type("Failed to execute 'pipeTo' on 'ReadableStream': parameter 1 is not of type 'WritableStream'.");
      const o = pipeOptions(options, 'pipeTo'), w = recordOf(destination, 'writable');
      if (s.reader) throw type("Failed to execute 'pipeTo' on 'ReadableStream': Cannot pipe a locked stream");
      if (w.writer) throw type("Failed to execute 'pipeTo' on 'ReadableStream': Cannot pipe to a locked stream");
      return pipe(s, w, o);
    });
  }
  tee() { return teeReadable(recordOf(this, 'readable')).map(s => s.o); }
  values(options) { const s = recordOf(this, 'readable'), keeps = !!dictionary(options, "values' on 'ReadableStream").preventCancel; return iterate(newReader(s), keeps); }
  static from(items) {
    need(1, arguments, "from' on 'ReadableStream"); if (!isObject(items)) throw type("Failed to execute 'from' on 'ReadableStream': parameter 1 is not iterable.");
    return readableFrom(items).o;
  }
}
defineProperty(ReadableStream.prototype, Symbol.asyncIterator, { value: ReadableStream.prototype.values, writable: true, configurable: true });
const pipeOptions = (v, what) => {
  const o = dictionary(v, `${what}' on 'ReadableStream`), preventAbort = !!o.preventAbort, preventCancel = !!o.preventCancel, preventClose = !!o.preventClose, signal = o.signal;
  if (signal !== undefined && !isSignal(signal) && !(isObject(signal) && Object.prototype.toString.call(signal) === '[object AbortSignal]')) throw type(`Failed to execute '${what}' on 'ReadableStream': member signal is not of type AbortSignal.`);
  return { preventAbort, preventCancel, preventClose, signal };
};
const newReadable = () => ({ kind: 'readable', state: 'readable', reader: null, error: undefined, disturbed: false, c: null });
// A stream that the prelude itself makes. The functions get the record of the controller and return promises.
function readable(start, pull, cancel, high = 1, size = () => 1) { const s = newReadable(); made(ReadableStream, s); setController(s, start, pull, cancel, high, size); return s; }
function readableBytes(start, pull, cancel) { const s = newReadable(); made(ReadableStream, s); setByteController(s, start, pull, cancel, 0, undefined); return s; }
const isDisturbed = o => recordOf(o, 'readable').disturbed;

const hasDefault = s => s.reader !== null && !s.reader.isByob, hasByob = s => s.reader !== null && s.reader.isByob;
function closeReadable(s) {
  s.state = 'closed'; const r = s.reader; if (!r) return;
  r.closed.resolve(undefined); if (!r.isByob) for (const q of r.asks.splice(0)) q.close();
}
function errorReadable(s, e) {
  s.state = 'errored'; s.error = e; const r = s.reader; if (!r) return;
  r.closed.reject(e); quiet(r.closed.promise); for (const q of r.asks.splice(0)) q.error(e);
}
function cancelReadable(s, reason) {
  s.disturbed = true;
  if (s.state === 'closed') return settled(undefined);
  if (s.state === 'errored') return rejected(s.error);
  closeReadable(s); if (hasByob(s)) for (const q of s.reader.asks.splice(0)) q.close(undefined);
  return streamThen(cancelSource(s.c, reason), nothing);
}

// The two readers.
function attach(o, stream, isByob) {
  const s = stream; if (s.reader) throw type('The stream already has a reader.');
  if (isByob && s.c.kind !== 'byte controller') throw type("Failed to construct 'ReadableStreamBYOBReader': The stream is not a byte stream.");
  const r = record(o, { kind: isByob ? 'byob reader' : 'reader', isByob, s, asks: [], closed: null }); s.reader = r;
  if (s.state === 'readable') r.closed = later(); else if (s.state === 'closed') r.closed = laterOf(settled(undefined)); else r.closed = laterOf(quiet(rejected(s.error)));
  return r;
}
const newReader = s => attach(new ReadableStreamDefaultReader(streamKey), s, false);
const newByobReader = s => attach(new ReadableStreamBYOBReader(streamKey), s, true);
function release(r) {
  const s = r.s, e = type('The reader was released.');
  if (s.state === 'readable') r.closed.reject(e); else r.closed = laterOf(rejected(e));
  quiet(r.closed.promise);
  const c = s.c; if (c.kind === 'byte controller' && c.wants.length) { c.wants[0].type = 'none'; c.wants = [c.wants[0]]; }
  s.reader = null; r.s = null; for (const q of r.asks.splice(0)) q.error(e);
}
function read(r, ask) { const s = r.s; s.disturbed = true; if (s.state === 'closed') ask.close(); else if (s.state === 'errored') ask.error(s.error); else pullChunk(s.c, ask); }
function readInto(r, view, least, ask) { const s = r.s; s.disturbed = true; if (s.state === 'errored') ask.error(s.error); else pullInto(s.c, view, least, ask); }
const askWith = d => ({ chunk: value => d.resolve({ value, done: false }), close: value => d.resolve({ value, done: true }), error: e => d.reject(e) });

class ReadableStreamDefaultReader {
  constructor(stream) { if (stream === streamKey) return; need(1, arguments, 'ReadableStreamDefaultReader'); if (!hasRecord(stream, 'readable')) throw type("Failed to construct 'ReadableStreamDefaultReader': parameter 1 is not of type 'ReadableStream'."); attach(this, recordOf(stream, 'readable'), false); }
  get closed() { try { return recordOf(this, 'reader').closed.promise; } catch (e) { return rejected(e); } }
  cancel(reason) { return promised(() => { const r = recordOf(this, 'reader'); if (!r.s) throw type('The reader was released.'); return cancelReadable(r.s, reason); }); }
  read() { return promised(() => { const r = recordOf(this, 'reader'); if (!r.s) throw type('The reader was released.'); const d = later(); read(r, askWith(d)); return d.promise; }); }
  releaseLock() { const r = recordOf(this, 'reader'); if (r.s) release(r); }
}
class ReadableStreamBYOBReader {
  constructor(stream) { if (stream === streamKey) return; need(1, arguments, 'ReadableStreamBYOBReader'); if (!hasRecord(stream, 'readable')) throw type("Failed to construct 'ReadableStreamBYOBReader': parameter 1 is not of type 'ReadableStream'."); attach(this, recordOf(stream, 'readable'), true); }
  get closed() { try { return recordOf(this, 'byob reader').closed.promise; } catch (e) { return rejected(e); } }
  cancel(reason) { return promised(() => { const r = recordOf(this, 'byob reader'); if (!r.s) throw type('The reader was released.'); return cancelReadable(r.s, reason); }); }
  read(view, options) {
    return promised(() => {
      const r = recordOf(this, 'byob reader'), what = "Failed to execute 'read' on 'ReadableStreamBYOBReader': "; need(1, arguments, "read' on 'ReadableStreamBYOBReader");
      if (!ArrayBuffer.isView(view)) throw type(`${what}parameter 1 is not of type 'ArrayBufferView'.`);
      let least = dictionary(options, "read' on 'ReadableStreamBYOBReader").min; least = least === undefined ? 1 : Math.trunc(+least);
      if (!(least >= 0) || least > Number.MAX_SAFE_INTEGER) throw type(`${what}min is out of range.`);
      if (view.buffer.detached) throw type(`${what}The buffer of the view is detached.`);
      if (view.byteLength === 0) throw type(`${what}The view is empty.`);
      if (view.buffer.byteLength === 0) throw type(`${what}The buffer of the view is empty.`);
      if (least === 0) throw type(`${what}min has to be greater than 0.`);
      if (least > (view instanceof DataView ? view.byteLength : view.length)) throw new RangeError(`${what}min is larger than the view.`);
      if (!r.s) throw type('The reader was released.');
      const d = later(); readInto(r, view, least, askWith(d)); return d.promise;
    });
  }
  releaseLock() { const r = recordOf(this, 'byob reader'); if (r.s) release(r); }
}

// The controller of a stream of values.
class ReadableStreamDefaultController {
  constructor(key) { own(key, 'ReadableStreamDefaultController'); }
  get desiredSize() { return wanted(recordOf(this, 'controller')); }
  close() { const c = recordOf(this, 'controller'); if (!mayEnqueue(c)) throw type("Failed to execute 'close' on 'ReadableStreamDefaultController': Cannot close a closed or errored stream"); closeController(c); }
  enqueue(chunk) { const c = recordOf(this, 'controller'); if (!mayEnqueue(c)) throw type("Failed to execute 'enqueue' on 'ReadableStreamDefaultController': Cannot enqueue a chunk into a closed or errored stream"); enqueue(c, chunk); }
  error(e) { errorController(recordOf(this, 'controller'), e); }
}
function begin(c, start, fail, go) { streamThen(settled(start(c.o)), () => { c.started = true; go(c); }, e => fail(c, e)); }
function setController(s, start, pull, cancel, high, size) {
  const c = { kind: 'controller', s, queue: [], total: 0, started: false, closing: false, pulling: false, again: false, high, size, pull, cancel };
  made(ReadableStreamDefaultController, c); s.c = c; begin(c, start, errorController, maybePull);
}
const wanted = c => c.s.state === 'errored' ? null : c.s.state === 'closed' ? 0 : c.high - c.total;
const mayEnqueue = c => !c.closing && c.s.state === 'readable';
const forget = c => { c.pull = c.cancel = c.size = undefined; };
function maybePull(c) {
  const s = c.s;
  if (!mayEnqueue(c) || !c.started || !(s.reader && s.reader.asks.length || wanted(c) > 0)) return;
  if (c.pulling) { c.again = true; return; }
  c.pulling = true;
  streamThen(c.pull(c.o), () => { c.pulling = false; if (c.again) { c.again = false; maybePull(c); } }, e => (c.kind === 'controller' ? errorController : errorBytes)(c, e));
}
function closeController(c) { if (!mayEnqueue(c)) return; c.closing = true; if (!c.queue.length) { forget(c); closeReadable(c.s); } }
function enqueue(c, chunk) {
  if (!mayEnqueue(c)) return; const s = c.s;
  if (s.reader && s.reader.asks.length) s.reader.asks.shift().chunk(chunk);
  else try { enqueueSized(c, chunk, c.size(chunk)); } catch (e) { errorController(c, e); throw e; }
  maybePull(c);
}
function errorController(c, e) { if (c.s.state !== 'readable') return; resetQueue(c); forget(c); errorReadable(c.s, e); }
function cancelSource(c, reason) { if (c.kind === 'byte controller') dropWants(c); resetQueue(c); const p = c.cancel(reason); forget(c); return p; }
function pullChunk(c, ask) {
  if (c.kind === 'byte controller') { pullBytes(c, ask); return; }
  if (c.queue.length) { const v = dequeue(c); if (c.closing && !c.queue.length) { forget(c); closeReadable(c.s); } else maybePull(c); ask.chunk(v); } else { c.s.reader.asks.push(ask); maybePull(c); }
}

// The controller of a stream of bytes. `wants` are the views that wait to be filled.
class ReadableByteStreamController {
  constructor(key) { own(key, 'ReadableByteStreamController'); }
  get byobRequest() { return requestOf(recordOf(this, 'byte controller')); }
  get desiredSize() { return wanted(recordOf(this, 'byte controller')); }
  close() { const c = recordOf(this, 'byte controller'); if (!mayEnqueue(c)) throw type("Failed to execute 'close' on 'ReadableByteStreamController': Cannot close a closed or errored stream"); closeBytes(c); }
  enqueue(chunk) {
    const c = recordOf(this, 'byte controller'), what = "Failed to execute 'enqueue' on 'ReadableByteStreamController': "; need(1, arguments, "enqueue' on 'ReadableByteStreamController");
    if (!ArrayBuffer.isView(chunk)) throw type(`${what}parameter 1 is not of type 'ArrayBufferView'.`);
    if (chunk.byteLength === 0) throw type(`${what}chunk is empty`); if (chunk.buffer.byteLength === 0) throw type(`${what}the buffer of chunk is empty`);
    if (!mayEnqueue(c)) throw type(`${what}Cannot enqueue a chunk into a closed or errored stream`);
    enqueueBytes(c, chunk);
  }
  error(e) { errorBytes(recordOf(this, 'byte controller'), e); }
}
class ReadableStreamBYOBRequest {
  constructor(key) { own(key, 'ReadableStreamBYOBRequest'); }
  get view() { return recordOf(this, 'request').view; }
  respond(n) {
    const r = recordOf(this, 'request'), what = "Failed to execute 'respond' on 'ReadableStreamBYOBRequest': "; need(1, arguments, "respond' on 'ReadableStreamBYOBRequest");
    n = Math.trunc(+n); if (!(n >= 0) || n > Number.MAX_SAFE_INTEGER) throw type(`${what}bytesWritten is out of range.`);
    if (!r.c) throw type(`${what}This request was answered already.`); if (r.view.buffer.detached) throw type(`${what}The buffer of the view is detached.`);
    respond(r.c, n);
  }
  respondWithNewView(view) {
    const r = recordOf(this, 'request'), what = "Failed to execute 'respondWithNewView' on 'ReadableStreamBYOBRequest': "; need(1, arguments, "respondWithNewView' on 'ReadableStreamBYOBRequest");
    if (!ArrayBuffer.isView(view)) throw type(`${what}parameter 1 is not of type 'ArrayBufferView'.`);
    if (!r.c) throw type(`${what}This request was answered already.`); if (view.buffer.detached) throw type(`${what}The buffer of the view is detached.`);
    respondWithView(r.c, view);
  }
}
function setByteController(s, start, pull, cancel, high, auto) {
  const c = { kind: 'byte controller', s, queue: [], total: 0, started: false, closing: false, pulling: false, again: false, high, auto, pull, cancel, request: null, wants: [] };
  made(ReadableByteStreamController, c); s.c = c; begin(c, start, errorBytes, maybePull);
}
function requestOf(c) {
  if (!c.request && c.wants.length) { const w = c.wants[0], r = { kind: 'request', c, view: new Uint8Array(w.buffer, w.at + w.filled, w.length - w.filled) }; made(ReadableStreamBYOBRequest, r); c.request = r; }
  return c.request ? c.request.o : null;
}
const dropRequest = c => { if (c.request) { c.request.c = undefined; c.request.view = null; c.request = null; } };
const dropWants = c => { dropRequest(c); c.wants = []; };
const nextWant = c => c.wants.shift();
const pushBytes = (c, buffer, at, length) => { c.queue.push({ buffer, at, length }); c.total += length; };
function pushCopy(c, buffer, at, length) { let b; try { b = apply(cutBuffer, buffer, [at, at + length]); } catch (e) { errorBytes(c, e); throw e; } pushBytes(c, b, 0, length); }
function pushLoose(c, w) { if (w.filled > 0) pushCopy(c, w.buffer, w.at, w.filled); nextWant(c); }
function errorBytes(c, e) { if (c.s.state !== 'readable') return; dropWants(c); resetQueue(c); forget(c); errorReadable(c.s, e); }
function closeBytes(c) {
  if (!mayEnqueue(c)) return;
  if (c.total > 0) { c.closing = true; return; }
  if (c.wants.length && c.wants[0].filled % c.wants[0].unit) { const e = type('The stream was closed in the middle of an element.'); errorBytes(c, e); throw e; }
  forget(c); closeReadable(c.s);
}
function drained(c) { if (c.total === 0 && c.closing) { forget(c); closeReadable(c.s); } else maybePull(c); }
const viewOf = w => new w.View(movedBuffer(w.buffer), w.at, w.filled / w.unit);
function commit(s, w) { const v = viewOf(w), ask = s.reader.asks.shift(); if (s.state === 'closed') ask.close(v); else ask.chunk(v); }
function fill(c, w) {
  let n = Math.min(c.total, w.length - w.filled), isReady = false; const most = w.filled + n, whole = most - most % w.unit;
  if (whole >= w.least) { n = whole - w.filled; isReady = true; }
  while (n > 0) {
    const head = c.queue[0], k = Math.min(n, head.length);
    new Uint8Array(w.buffer, w.at + w.filled, k).set(new Uint8Array(head.buffer, head.at, k));
    if (head.length === k) c.queue.shift(); else { head.at += k; head.length -= k; }
    c.total -= k; w.filled += k; n -= k;
  }
  return isReady;
}
function fillWants(c) { const done = []; while (c.wants.length && c.total > 0) { const w = c.wants[0]; if (!fill(c, w)) continue; done.push(nextWant(c)); } return done; }
function takeEntry(c, ask) { const x = c.queue.shift(); c.total -= x.length; drained(c); ask.chunk(new Uint8Array(x.buffer, x.at, x.length)); }
function enqueueBytes(c, chunk) {
  if (!mayEnqueue(c)) return; const s = c.s, { buffer, byteOffset: at, byteLength: length } = chunk;
  if (buffer.detached) throw type('The buffer of the chunk is detached.');
  const b = movedBuffer(buffer);
  if (c.wants.length) { const w = c.wants[0]; if (w.buffer.detached) throw type('The buffer of the request is detached.'); dropRequest(c); w.buffer = movedBuffer(w.buffer); if (w.type === 'none') pushLoose(c, w); }
  if (hasDefault(s)) {
    while (s.reader.asks.length && c.total > 0) takeEntry(c, s.reader.asks.shift());
    if (!s.reader?.asks.length) pushBytes(c, b, at, length); else { if (c.wants.length) nextWant(c); s.reader.asks.shift().chunk(new Uint8Array(b, at, length)); }
  } else if (hasByob(s)) { pushBytes(c, b, at, length); for (const w of fillWants(c)) commit(s, w); } else pushBytes(c, b, at, length);
  maybePull(c);
}
function pullBytes(c, ask) {
  if (c.total > 0) { takeEntry(c, ask); return; }
  if (c.auto !== undefined) { let b; try { b = new ArrayBuffer(c.auto); } catch (e) { ask.error(e); return; } c.wants.push({ buffer: b, size: c.auto, at: 0, length: c.auto, filled: 0, least: 1, unit: 1, View: Uint8Array, type: 'default' }); }
  c.s.reader.asks.push(ask); maybePull(c);
}
const viewClass = v => v instanceof DataView ? DataView : G[apply(getOwnPropertyDescriptor(getPrototypeOf(Uint8Array.prototype), Symbol.toStringTag).get, v, [])];
function pullInto(c, view, least, ask) {
  const s = c.s, View = viewClass(view), unit = View === DataView ? 1 : View.BYTES_PER_ELEMENT, at = view.byteOffset, length = view.byteLength; let b;
  try { b = movedBuffer(view.buffer); } catch (e) { ask.error(e); return; }
  const w = { buffer: b, size: b.byteLength, at, length, filled: 0, least: least * unit, unit, View, type: 'byob' };
  if (c.wants.length) { c.wants.push(w); s.reader.asks.push(ask); return; }
  if (s.state === 'closed') { ask.close(new View(b, at, 0)); return; }
  if (c.total > 0) {
    if (fill(c, w)) { const v = viewOf(w); drained(c); ask.chunk(v); return; }
    if (c.closing) { const e = type('The stream has too few bytes left for an element.'); errorBytes(c, e); ask.error(e); return; }
  }
  c.wants.push(w); s.reader.asks.push(ask); maybePull(c);
}
function respond(c, n) {
  const w = c.wants[0];
  if (c.s.state === 'closed') { if (n !== 0) throw type('bytesWritten has to be 0 when the stream is closed.'); } else { if (n === 0) throw type('bytesWritten has to be greater than 0 when the stream can be read.'); if (w.filled + n > w.length) throw new RangeError('bytesWritten is larger than the view.'); }
  w.buffer = movedBuffer(w.buffer); responded(c, n);
}
function respondWithView(c, view) {
  const w = c.wants[0];
  if (c.s.state === 'closed') { if (view.byteLength !== 0) throw type('The view has to be empty when the stream is closed.'); } else if (view.byteLength === 0) throw type('The view is empty.');
  if (w.at + w.filled !== view.byteOffset) throw new RangeError('The view begins somewhere else than the one of the request.');
  if (w.size !== view.buffer.byteLength) throw new RangeError('The buffer has another size than the one of the request.');
  if (w.filled + view.byteLength > w.length) throw new RangeError('The view is larger than the one of the request.');
  const n = view.byteLength; w.buffer = movedBuffer(view.buffer); responded(c, n);
}
function responded(c, n) {
  const w = c.wants[0], s = c.s; dropRequest(c);
  if (s.state === 'closed') {
    if (w.type === 'none') nextWant(c);
    if (hasByob(s)) { const done = []; while (done.length < s.reader.asks.length) done.push(nextWant(c)); for (const x of done) commit(s, x); }
  } else {
    w.filled += n;
    if (w.type === 'none') { pushLoose(c, w); for (const x of fillWants(c)) commit(s, x); }
    else if (w.filled >= w.least) {
      nextWant(c); const rest = w.filled % w.unit;
      if (rest > 0) pushCopy(c, w.buffer, w.at + w.filled - rest, rest);
      w.filled -= rest; const done = fillWants(c); commit(s, w); for (const x of done) commit(s, x);
    }
  }
  maybePull(c);
}

// ---- One stream becomes two ----

function teeReadable(s, clones = false) { if (s.reader) throw type("Failed to execute 'tee' on 'ReadableStream': Cannot tee a locked stream"); return s.c.kind === 'byte controller' ? teeBytes(s) : teeValues(s, clones); }
function teeValues(s, clones) {
  const reader = newReader(s), gone = [false, false], reasons = [undefined, undefined], done = later(), two = [];
  let reading = false, again = false;
  const pull = () => {
    if (reading) { again = true; return settled(); }
    reading = true;
    read(reader, {
      chunk: v => queueMicrotask(() => {
        again = false; let other = v;
        if (clones && !gone[1]) try { other = clone(v)[0]; } catch (e) { errorController(two[0].c, e); errorController(two[1].c, e); done.resolve(cancelReadable(s, e)); return; }
        if (!gone[0]) enqueue(two[0].c, v); if (!gone[1]) enqueue(two[1].c, other);
        reading = false; if (again) pull();
      }),
      close: () => { reading = false; if (!gone[0]) closeController(two[0].c); if (!gone[1]) closeController(two[1].c); if (!gone[0] || !gone[1]) done.resolve(undefined); },
      error: () => { reading = false; },
    });
    return settled();
  };
  const cancel = i => reason => { gone[i] = true; reasons[i] = reason; if (gone[1 - i]) done.resolve(cancelReadable(s, [...reasons])); return done.promise; };
  for (const i of [0, 1]) two.push(readable(nothing, pull, cancel(i)));
  streamThen(reader.closed.promise, undefined, e => { errorController(two[0].c, e); errorController(two[1].c, e); if (!gone[0] || !gone[1]) done.resolve(undefined); });
  return two;
}
function teeBytes(s) {
  let reader = newReader(s), reading = false; const again = [false, false], gone = [false, false], reasons = [undefined, undefined], done = later(), two = [];
  const follow = r => streamThen(r.closed.promise, undefined, e => { if (r !== reader) return; errorBytes(two[0].c, e); errorBytes(two[1].c, e); if (!gone[0] || !gone[1]) done.resolve(undefined); });
  const next = () => { reading = false; if (again[0]) pull(0); else if (again[1]) pull(1); };
  const copyOf = v => { try { return new Uint8Array(apply(cutBuffer, v.buffer, [v.byteOffset, v.byteOffset + v.byteLength])); } catch (e) { errorBytes(two[0].c, e); errorBytes(two[1].c, e); done.resolve(cancelReadable(s, e)); return null; } };
  const plain = () => {
    if (reader.isByob) { release(reader); reader = newReader(s); follow(reader); }
    read(reader, {
      chunk: v => queueMicrotask(() => { again[0] = again[1] = false; let b = v; if (!gone[0] && !gone[1] && !(b = copyOf(v))) return; if (!gone[0]) enqueueBytes(two[0].c, v); if (!gone[1]) enqueueBytes(two[1].c, b); next(); }),
      close: () => { reading = false; for (const i of [0, 1]) if (!gone[i]) closeBytes(two[i].c); for (const i of [0, 1]) if (two[i].c.wants.length) respond(two[i].c, 0); if (!gone[0] || !gone[1]) done.resolve(undefined); },
      error: () => { reading = false; },
    });
  };
  const into = (view, i) => {
    if (!reader.isByob) { release(reader); reader = newByobReader(s); follow(reader); }
    const mine = two[i].c, others = two[1 - i].c;
    readInto(reader, view, 1, {
      chunk: v => queueMicrotask(() => {
        again[0] = again[1] = false;
        if (!gone[1 - i]) { const b = copyOf(v); if (!b) return; if (!gone[i]) respondWithView(mine, v); enqueueBytes(others, b); } else if (!gone[i]) respondWithView(mine, v);
        next();
      }),
      close: v => { reading = false; if (!gone[i]) closeBytes(mine); if (!gone[1 - i]) closeBytes(others); if (v !== undefined) { if (!gone[i]) respondWithView(mine, v); if (!gone[1 - i] && others.wants.length) respond(others, 0); } if (!gone[0] || !gone[1]) done.resolve(undefined); },
      error: () => { reading = false; },
    });
  };
  const pull = i => { if (reading) { again[i] = true; return settled(); } reading = true; const r = requestOf(two[i].c); if (r === null) plain(); else into(recordOf(r, 'request').view, i); return settled(); };
  const cancel = i => reason => { gone[i] = true; reasons[i] = reason; if (gone[1 - i]) done.resolve(cancelReadable(s, [...reasons])); return done.promise; };
  for (const i of [0, 1]) two.push(readableBytes(nothing, () => pull(i), cancel(i)));
  follow(reader); return two;
}

// ---- Loops over streams, and streams of what a loop goes over ----

const loops = new WeakMap(), AsyncIterator = getPrototypeOf(getPrototypeOf(async function* () {}.prototype));
const loopPrototype = setPrototypeOf({
  next() {
    const l = loops.get(this); if (!l) return rejected(type('Illegal invocation'));
    const go = () => { if (l.done) return settled({ value: undefined, done: true }); const d = later(), r = l.reader; read(r, { chunk: value => d.resolve({ value, done: false }), close: () => { l.done = true; release(r); d.resolve({ value: undefined, done: true }); }, error: e => { l.done = true; release(r); d.reject(e); } }); return d.promise; };
    return l.last = l.last ? streamThen(l.last, go, go) : go();
  },
  return(value) {
    const l = loops.get(this); if (!l) return rejected(type('Illegal invocation'));
    const go = () => { if (l.done) return settled({ value, done: true }); l.done = true; const r = l.reader; let p = settled(undefined); if (!l.keeps) p = cancelReadable(r.s, value); release(r); return streamThen(p, () => ({ value, done: true })); };
    return l.last = l.last ? streamThen(l.last, go, go) : go();
  },
}, AsyncIterator);
defineProperty(loopPrototype, Symbol.toStringTag, { value: 'ReadableStream AsyncIterator', configurable: true });
const iterate = (reader, keeps) => { const o = create(loopPrototype); loops.set(o, { reader, keeps, done: false, last: null }); return o; };
function readableFrom(items) {
  let f = items[Symbol.asyncIterator], isAsync = true; if (f == null) { f = items[iterator]; isAsync = false; }
  if (typeof f !== 'function') throw type("Failed to execute 'from' on 'ReadableStream': parameter 1 is not iterable.");
  const it = apply(f, items, []); if (!isObject(it)) throw type('The iterator is not an object.');
  const next = it.next;
  const s = readable(nothing, () => {
    let r; try { r = settled(apply(next, it, [])); } catch (e) { return rejected(e); }
    return streamThen(r, x => { if (!isObject(x)) throw type('The result of the iterator is not an object.'); if (x.done) { closeController(s.c); return; } const v = x.value; if (isAsync) enqueue(s.c, v); else return streamThen(settled(v), y => enqueue(s.c, y)); });
  }, reason => {
    let r; try { const f = it.return; if (f == null) return settled(undefined); r = settled(apply(f, it, [reason])); } catch (e) { return rejected(e); }
    return streamThen(r, x => { if (!isObject(x)) throw type('The result of the iterator is not an object.'); });
  }, 0);
  return s;
}

// ---- What can be written ----

class WritableStream {
  constructor(sink, strategy) {
    if (sink === streamKey) return;
    if (sink === null || sink !== undefined && !isObject(sink)) throw type("Failed to construct 'WritableStream': parameter 1 is not of type 'object'.");
    const given = strategyOf(strategy, 'WritableStream'), src = sink ?? {}, what = 'WritableStream';
    const abort = memberOf(src, 'abort', what), close = memberOf(src, 'close', what), start = memberOf(src, 'start', what), kind = src.type, write = memberOf(src, 'write', what);
    if (kind !== undefined) throw new RangeError("Failed to construct 'WritableStream': Invalid type is specified");
    const s = record(this, newWritable()), high = highOf(given, 1);
    setWriteController(s, c => start === undefined ? undefined : apply(start, sink, [c]), (v, c) => write === undefined ? settled() : promised(() => apply(write, sink, [v, c])), () => close === undefined ? settled() : promised(() => apply(close, sink, [])), e => abort === undefined ? settled() : promised(() => apply(abort, sink, [e])), high, sizeOf(given));
  }
  get locked() { return recordOf(this, 'writable').writer !== null; }
  abort(reason) { return promised(() => { const s = recordOf(this, 'writable'); if (s.writer) throw type("Failed to execute 'abort' on 'WritableStream': Cannot abort a locked stream"); return abortWritable(s, reason); }); }
  close() { return promised(() => { const s = recordOf(this, 'writable'); if (s.writer) throw type("Failed to execute 'close' on 'WritableStream': Cannot close a locked stream"); if (isClosing(s)) throw type("Failed to execute 'close' on 'WritableStream': Cannot close an already-closing stream"); return closeWritable(s); }); }
  getWriter() { recordOf(this, 'writable'); return new WritableStreamDefaultWriter(this); }
}
const newWritable = () => ({ kind: 'writable', state: 'writable', error: undefined, writer: null, c: null, asks: [], writing: null, close: null, closing: null, abort: null, pressure: false });
function writable(start, write, close, abort, high = 1, size = () => 1) { const s = newWritable(); made(WritableStream, s); setWriteController(s, start, write, close, abort, high, size); return s; }
const isClosing = s => s.close !== null || s.closing !== null;
function abortWritable(s, reason) {
  if (s.state === 'closed' || s.state === 'errored') return settled(undefined);
  abortSignal(s.c.signal, reason === undefined ? err('AbortError', 'The stream was aborted.') : reason);
  if (s.state === 'closed' || s.state === 'errored') return settled(undefined);
  if (s.abort) return s.abort.promise;
  let was = false; if (s.state === 'erroring') { was = true; reason = undefined; }
  const d = later(); s.abort = { ...d, promise: d.promise, reason, was }; if (!was) startErroring(s, reason); return d.promise;
}
function closeWritable(s) {
  if (s.state === 'closed' || s.state === 'errored') return rejected(type(`Cannot close a ${s.state} stream`));
  const d = later(); s.close = d; const w = s.writer; if (w && s.pressure && s.state === 'writable') w.ready.resolve(undefined);
  const c = s.c; enqueueSized(c, CLOSE, 0); advance(c); return d.promise;
}
const CLOSE = {};
function dealWithRejection(s, e) { if (s.state === 'writable') startErroring(s, e); else finishErroring(s); }
function startErroring(s, reason) { s.state = 'erroring'; s.error = reason; if (s.writer) readyRejected(s.writer, reason); if (!s.writing && !s.closing && s.c.started) finishErroring(s); }
function finishErroring(s) {
  s.state = 'errored'; resetQueue(s.c); for (const a of s.asks.splice(0)) a.reject(s.error);
  const a = s.abort; if (!a) { rejectClosed(s); return; } s.abort = null;
  if (a.was) { a.reject(s.error); rejectClosed(s); return; }
  const p = s.c.abort(a.reason); forgetSink(s.c); streamThen(p, () => { a.resolve(undefined); rejectClosed(s); }, e => { a.reject(e); rejectClosed(s); });
}
function rejectClosed(s) { if (s.close) { s.close.reject(s.error); s.close = null; } const w = s.writer; if (w) { w.closed.reject(s.error); quiet(w.closed.promise); } }
function setPressure(s, on) { const w = s.writer; if (w && on !== s.pressure) { if (on) w.ready = later(); else w.ready.resolve(undefined); } s.pressure = on; }
function readyRejected(w, e) { if (!w.ready.done) w.ready.reject(e); else w.ready = laterOf(rejected(e)); quiet(w.ready.promise); }
function closedRejected(w, e) { if (!w.closed.done) w.closed.reject(e); else w.closed = laterOf(rejected(e)); quiet(w.closed.promise); }

class WritableStreamDefaultWriter {
  constructor(stream) { if (stream === streamKey) return; need(1, arguments, 'WritableStreamDefaultWriter'); if (!hasRecord(stream, 'writable')) throw type("Failed to construct 'WritableStreamDefaultWriter': parameter 1 is not of type 'WritableStream'."); attachWriter(this, recordOf(stream, 'writable')); }
  get closed() { try { return recordOf(this, 'writer').closed.promise; } catch (e) { return rejected(e); } }
  get desiredSize() { const w = recordOf(this, 'writer'); if (!w.s) throw type('The writer was released.'); return room(w.s); }
  get ready() { try { return recordOf(this, 'writer').ready.promise; } catch (e) { return rejected(e); } }
  abort(reason) { return promised(() => { const w = recordOf(this, 'writer'); if (!w.s) throw type('The writer was released.'); return abortWritable(w.s, reason); }); }
  close() { return promised(() => { const w = recordOf(this, 'writer'); if (!w.s) throw type('The writer was released.'); if (isClosing(w.s)) throw type("Failed to execute 'close' on 'WritableStreamDefaultWriter': Cannot close an already-closing stream"); return closeWritable(w.s); }); }
  releaseLock() { const w = recordOf(this, 'writer'); if (w.s) releaseWriter(w); }
  write(chunk) { return promised(() => { const w = recordOf(this, 'writer'); if (!w.s) throw type('The writer was released.'); return write(w, chunk); }); }
}
function attachWriter(o, s) {
  if (s.writer) throw type('The stream already has a writer.');
  const w = record(o, { kind: 'writer', s, closed: null, ready: null }); s.writer = w; const e = s.error;
  if (s.state === 'writable') { w.ready = !isClosing(s) && s.pressure ? later() : laterOf(settled(undefined)); w.closed = later(); }
  else if (s.state === 'erroring') { w.ready = laterOf(quiet(rejected(e))); w.closed = later(); }
  else if (s.state === 'closed') { w.ready = laterOf(settled(undefined)); w.closed = laterOf(settled(undefined)); }
  else { w.ready = laterOf(quiet(rejected(e))); w.closed = laterOf(quiet(rejected(e))); }
  return w;
}
const newWriter = s => attachWriter(new WritableStreamDefaultWriter(streamKey), s);
const room = s => s.state === 'errored' || s.state === 'erroring' ? null : s.state === 'closed' ? 0 : s.c.high - s.c.total;
function releaseWriter(w) { const e = type('The writer was released.'); readyRejected(w, e); closedRejected(w, e); w.s.writer = null; w.s = null; }
function write(w, chunk) {
  const s = w.s, c = s.c; let size = 1;
  if (c.size) try { size = c.size(chunk); } catch (e) { errorIfNeeded(c, e); }
  if (s !== w.s) throw type('The writer was released.');
  if (s.state === 'errored') return rejected(s.error);
  if (isClosing(s) || s.state === 'closed') return rejected(type('The stream is closing or closed.'));
  if (s.state === 'erroring') return rejected(s.error);
  const d = later(); s.asks.push(d);
  try { enqueueSized(c, chunk, size); } catch (e) { errorIfNeeded(c, e); return d.promise; }
  if (!isClosing(s) && s.state === 'writable') setPressure(s, c.high - c.total <= 0);
  advance(c); return d.promise;
}

class WritableStreamDefaultController {
  constructor(key) { own(key, 'WritableStreamDefaultController'); }
  get signal() { return recordOf(this, 'write controller').signal; }
  error(e) { const c = recordOf(this, 'write controller'); if (c.s.state === 'writable') errorWrites(c, e); }
}
function setWriteController(s, start, write, close, abort, high, size) {
  const c = { kind: 'write controller', s, queue: [], total: 0, started: false, high, size, write, close, abort, signal: newSignal() };
  made(WritableStreamDefaultController, c); s.c = c; setPressure(s, high <= 0);
  streamThen(settled(start(c.o)), () => { c.started = true; advance(c); }, e => { c.started = true; dealWithRejection(s, e); });
}
const forgetSink = c => { c.write = c.close = c.abort = c.size = undefined; };
function errorWrites(c, e) { forgetSink(c); startErroring(c.s, e); }
function errorIfNeeded(c, e) { if (c.s.state === 'writable') errorWrites(c, e); }
function advance(c) {
  const s = c.s; if (!c.started || s.writing) return;
  if (s.state === 'erroring') { finishErroring(s); return; }
  if (!c.queue.length) return;
  const v = c.queue[0].v;
  if (v === CLOSE) {
    s.closing = s.close; s.close = null; dequeue(c); const p = c.close(); forgetSink(c);
    streamThen(p, () => {
      s.closing.resolve(undefined); s.closing = null;
      if (s.state === 'erroring') { s.error = undefined; if (s.abort) { s.abort.resolve(undefined); s.abort = null; } }
      s.state = 'closed'; if (s.writer) s.writer.closed.resolve(undefined);
    }, e => { s.closing.reject(e); s.closing = null; if (s.abort) { s.abort.reject(e); s.abort = null; } dealWithRejection(s, e); });
  } else {
    s.writing = s.asks.shift();
    streamThen(c.write(v, c.o), () => {
      s.writing.resolve(undefined); s.writing = null; const state = s.state; dequeue(c);
      if (!isClosing(s) && state === 'writable') setPressure(s, c.high - c.total <= 0);
      advance(c);
    }, e => { if (s.state === 'writable') forgetSink(c); s.writing.reject(e); s.writing = null; dealWithRejection(s, e); });
  }
}

// ---- From one into the other ----

function pipe(source, dest, { preventAbort, preventCancel, preventClose, signal }) {
  const reader = newReader(source), writer = newWriter(dest), done = later(); let last = settled(undefined), stopping = false, off = nothing;
  source.disturbed = true;
  const settle = () => { const seen = last; const go = () => seen === last ? undefined : settle(); return streamThen(seen, go, go); };
  const finish = (failed, e) => { releaseWriter(writer); release(reader); off(); if (failed) done.reject(e); else done.resolve(undefined); };
  const stop = (action, failed, e) => {
    if (stopping) return; stopping = true;
    const go = () => action ? streamThen(action(), () => finish(failed, e), x => finish(true, x)) : finish(failed, e);
    if (dest.state === 'writable' && !isClosing(dest)) streamThen(settle(), go); else go();
  };
  if (signal !== undefined) {
    const abort = () => {
      const e = signal.reason, all = [];
      if (!preventAbort) all.push(() => dest.state === 'writable' ? abortWritable(dest, e) : settled(undefined));
      if (!preventCancel) all.push(() => source.state === 'readable' ? cancelReadable(source, e) : settled(undefined));
      stop(() => { const d = later(); let n = all.length; if (!n) d.resolve(undefined); for (const p of all.map(f => f())) streamThen(p, () => { if (!--n) d.resolve(undefined); }, x => d.reject(x)); return d.promise; }, true, e);
    };
    if (signal.aborted) { abort(); return done.promise; }
    off = onAbort(signal, abort);
  }
  const failedSource = e => preventAbort ? stop(null, true, e) : stop(() => abortWritable(dest, e), true, e);
  const failedDest = e => preventCancel ? stop(null, true, e) : stop(() => cancelReadable(source, e), true, e);
  const closedSource = () => preventClose ? stop(null, false) : stop(() => isClosing(dest) || dest.state === 'closed' ? settled(undefined) : dest.state === 'errored' ? rejected(dest.error) : closeWritable(dest), false);
  // What is already so counts before what comes later.
  if (source.state === 'errored') failedSource(source.error); else streamThen(reader.closed.promise, undefined, failedSource);
  if (dest.state === 'errored' || dest.state === 'erroring') failedDest(dest.error); else streamThen(writer.closed.promise, undefined, failedDest);
  if (source.state === 'closed') closedSource(); else streamThen(reader.closed.promise, closedSource, nothing);
  if (isClosing(dest) || dest.state === 'closed') { const e = type('The destination is closed.'); if (preventCancel) stop(null, true, e); else stop(() => cancelReadable(source, e), true, e); }
  const step = () => {
    if (stopping) return;
    streamThen(writer.ready.promise, () => {
      if (stopping) return;
      read(reader, { chunk: v => { queueMicrotask(() => { last = quiet(streamThen(promised(() => write(writer, v)), nothing)); step(); }); }, close: nothing, error: nothing });
    }, nothing);
  };
  step(); return done.promise;
}

// ---- Streams that change what goes through ----

class TransformStream {
  constructor(transformer, writeStrategy, readStrategy) {
    if (transformer === null || transformer !== undefined && !isObject(transformer)) throw type("Failed to construct 'TransformStream': parameter 1 is not of type 'object'.");
    const w = strategyOf(writeStrategy, 'TransformStream'), r = strategyOf(readStrategy, 'TransformStream'), src = transformer ?? {}, what = 'TransformStream';
    const cancel = memberOf(src, 'cancel', what), flush = memberOf(src, 'flush', what), readableType = src.readableType, start = memberOf(src, 'start', what), transform = memberOf(src, 'transform', what), writableType = src.writableType;
    if (readableType !== undefined) throw new RangeError("Failed to construct 'TransformStream': Invalid readableType was specified"); if (writableType !== undefined) throw new RangeError("Failed to construct 'TransformStream': Invalid writableType was specified");
    const readHigh = highOf(r, 0), readSize = sizeOf(r), writeHigh = highOf(w, 1), writeSize = sizeOf(w), begin = later();
    const t = setTransform(this, begin.promise, writeHigh, writeSize, readHigh, readSize,
      transform === undefined ? (v, c) => { try { give(recordOf(c, 'transform controller'), v); return settled(undefined); } catch (e) { return rejected(e); } } : (v, c) => promised(() => apply(transform, transformer, [v, c])),
      flush === undefined ? () => settled(undefined) : c => promised(() => apply(flush, transformer, [c])),
      cancel === undefined ? () => settled(undefined) : e => promised(() => apply(cancel, transformer, [e])));
    begin.resolve(start === undefined ? undefined : apply(start, transformer, [t.c.o]));
  }
  get readable() { return recordOf(this, 'transform').readable.o; }
  get writable() { return recordOf(this, 'transform').writable.o; }
}
class TransformStreamDefaultController {
  constructor(key) { own(key, 'TransformStreamDefaultController'); }
  get desiredSize() { return wanted(recordOf(this, 'transform controller').t.readable.c); }
  enqueue(v) { give(recordOf(this, 'transform controller'), v); }
  error(e) { failTransform(recordOf(this, 'transform controller').t, e); }
  terminate() { const t = recordOf(this, 'transform controller').t; closeController(t.readable.c); failWritable(t, type('The stream was terminated.')); }
}
function setTransform(o, start, writeHigh, writeSize, readHigh, readSize, transform, flush, cancel) {
  const t = record(o, { kind: 'transform', readable: null, writable: null, pressure: undefined, change: null, c: null });
  const c = { kind: 'transform controller', t, transform, flush, cancel, finish: null }; made(TransformStreamDefaultController, c);
  const run = v => streamThen(c.transform(v, c.o), undefined, e => { failTransform(t, e); throw e; });
  const ends = f => { if (c.finish) return c.finish.promise; c.finish = later(); f(c.finish); return c.finish.promise; };
  t.writable = writable(() => start, v => {
    if (!t.pressure) return run(v);
    return streamThen(t.change.promise, () => { if (t.writable.state === 'erroring') throw t.writable.error; return run(v); });
  }, () => ends(d => {
    const p = c.flush(c.o); forgetTransform(c);
    streamThen(p, () => { if (t.readable.state === 'errored') d.reject(t.readable.error); else { closeController(t.readable.c); d.resolve(undefined); } }, e => { errorController(t.readable.c, e); d.reject(e); });
  }), reason => ends(d => {
    const p = c.cancel(reason); forgetTransform(c);
    streamThen(p, () => { if (t.readable.state === 'errored') d.reject(t.readable.error); else { errorController(t.readable.c, reason); d.resolve(undefined); } }, e => { errorController(t.readable.c, e); d.reject(e); });
  }), writeHigh, writeSize);
  t.readable = readable(() => start, () => { setTransformPressure(t, false); return t.change.promise; }, reason => ends(d => {
    const p = c.cancel(reason); forgetTransform(c);
    streamThen(p, () => { if (t.writable.state === 'errored') d.reject(t.writable.error); else { errorIfNeeded(t.writable.c, reason); unblock(t); d.resolve(undefined); } }, e => { errorIfNeeded(t.writable.c, e); unblock(t); d.reject(e); });
  }), readHigh, readSize);
  t.c = c; setTransformPressure(t, true); return t;
}
const forgetTransform = c => { c.transform = c.flush = c.cancel = undefined; };
function setTransformPressure(t, on) { if (t.change) t.change.resolve(undefined); t.change = later(); t.pressure = on; }
const unblock = t => { if (t.pressure) setTransformPressure(t, false); };
function failTransform(t, e) { errorController(t.readable.c, e); failWritable(t, e); }
function failWritable(t, e) { forgetTransform(t.c); errorIfNeeded(t.writable.c, e); unblock(t); }
function give(c, v) {
  const t = c.t, r = t.readable.c; if (!mayEnqueue(r)) throw type("Failed to execute 'enqueue' on 'TransformStreamDefaultController': The readable side is not in a state that permits enqueue");
  try { enqueue(r, v); } catch (e) { failWritable(t, e); throw t.readable.error; }
  const on = !(t.readable.reader && t.readable.reader.asks.length || wanted(r) > 0); if (on !== t.pressure) setTransformPressure(t, true);
}
// A pair that changes chunks with functions of the prelude.
class ThroughStream {
  constructor(o, transform, flush = nothing) { setTransform(o, settled(undefined), 1, () => 1, 0, () => 1, (v, c) => promised(() => transform(v, recordOf(c, 'transform controller'))), c => promised(() => flush(recordOf(c, 'transform controller'))), () => settled(undefined)); }
}
class TextDecoderStream {
  #d;
  constructor(label = 'utf-8', options) { const d = this.#d = new TextDecoder(label, options); new ThroughStream(this, (b, c) => { const t = d.decode(b, { stream: true }); if (t) give(c, t); }, c => { const t = d.decode(); if (t) give(c, t); }); }
  get encoding() { return this.#d.encoding; } get fatal() { return this.#d.fatal; } get ignoreBOM() { return this.#d.ignoreBOM; }
  get readable() { return recordOf(this, 'transform').readable.o; } get writable() { return recordOf(this, 'transform').writable.o; }
}
class TextEncoderStream {
  // Half of a pair of surrogates waits for the next chunk.
  constructor() { let half = ''; new ThroughStream(this, (v, c) => { let t = half + str(v); half = ''; const last = t.charCodeAt(t.length - 1); if (last >= 0xD800 && last < 0xDC00) { half = t.at(-1); t = t.slice(0, -1); } if (t) give(c, encode(t)); }, c => { if (half) give(c, encode('\uFFFD')); }); }
  get encoding() { return 'utf-8'; }
  get readable() { return recordOf(this, 'transform').readable.o; } get writable() { return recordOf(this, 'transform').writable.o; }
}

// ---- Strategies ----

const byteSize = { size(chunk) { return chunk.byteLength; } }.size, oneSize = { size() { return 1; } }.size;
const highIn = (init, args, what) => { need(1, args, what); const o = dictionary(init, what); if (!isObject(init)) throw type(`Failed to construct '${what}': parameter 1 is not an object.`); const h = o.highWaterMark; if (h === undefined) throw type(`Failed to construct '${what}': Required member is undefined.`); return +h; };
class ByteLengthQueuingStrategy { #h; constructor(init) { this.#h = highIn(init, arguments, 'ByteLengthQueuingStrategy'); } get highWaterMark() { return this.#h; } get size() { this.#h; return byteSize; } }
class CountQueuingStrategy { #h; constructor(init) { this.#h = highIn(init, arguments, 'CountQueuingStrategy'); } get highWaterMark() { return this.#h; } get size() { this.#h; return oneSize; } }
for (const C of [ReadableStream, ReadableStreamDefaultReader, ReadableStreamBYOBReader, ReadableStreamDefaultController, ReadableByteStreamController, ReadableStreamBYOBRequest, WritableStream, WritableStreamDefaultWriter, WritableStreamDefaultController, TransformStream, TransformStreamDefaultController, TextDecoderStream, TextEncoderStream, ByteLengthQueuingStrategy, CountQueuingStrategy]) expose(C);

// ---- Streams that go to another window or worker ----

// Both ends talk over a pair of ports: `pull` asks for the next chunk, and `chunk`, `close` and `error` tell what happened.
const streamPorts = new WeakMap();
function sayTo(port, kind, value) { port.postMessage({ type: kind, value }); }
function sayError(port, e) { try { sayTo(port, 'error', e); } catch (x) { sayTo(port, 'error', undefined); return x; } }
function hearPort(port, f, failed) { const s = portState(port); s.fire = data => f(data?.type, data?.value); s.failed = failed; port.start(); }
function readableOver(port) {
  const s = readable(nothing, () => { sayTo(port, 'pull'); return settled(undefined); }, e => { const x = sayError(port, e); port.close(); return x ? rejected(x) : settled(undefined); }, 0);
  hearPort(port, (kind, v) => { if (kind === 'chunk') { if (mayEnqueue(s.c)) enqueue(s.c, v); } else if (kind === 'close') { closeController(s.c); port.close(); } else if (kind === 'error') { errorController(s.c, v); port.close(); } });
  streamPorts.set(s.o, port); return s.o;
}
function writableOver(port) {
  let wait = later();
  const s = writable(nothing, v => { if (!wait) wait = laterOf(settled(undefined)); return streamThen(wait.promise, () => { wait = later(); try { sayTo(port, 'chunk', v); } catch (e) { sayError(port, e); port.close(); throw e; } }); }, () => { sayTo(port, 'close'); port.close(); return settled(undefined); }, e => { const x = sayError(port, e); port.close(); return x ? rejected(x) : settled(undefined); });
  hearPort(port, (kind, v) => { if (kind === 'pull') wait?.resolve(undefined); else if (kind === 'error') { errorIfNeeded(s.c, v); wait?.resolve(undefined); port.close(); } });
  streamPorts.set(s.o, port); return s.o;
}
// The side that stays: it feeds the port from the stream, or the stream from the port.
function sendReadable(o, port) { const s = recordOf(o, 'readable'); if (s.reader) throw err('DataCloneError', 'A locked stream cannot be transferred.'); const w = recordOf(writableOver(port), 'writable'); quiet(pipe(s, w, {})); }
function sendWritable(o, port) { const s = recordOf(o, 'writable'); if (s.writer) throw err('DataCloneError', 'A locked stream cannot be transferred.'); const r = recordOf(readableOver(port), 'readable'); quiet(pipe(r, s, {})); }
const throughOf = (readable, writable) => record(create(TransformStream.prototype), { kind: 'transform', readable: recordOf(readable, 'readable'), writable: recordOf(writable, 'writable'), change: null, c: null }).o;
const portPair = () => { const a = newPort(), b = newPort(); portState(a).other = portState(b); portState(b).other = portState(a); return [a, b]; };
// The stream for the other side, and what binds it to the one that stays.
function moveStream(o, kind) {
  if (kind === 4) { const [a, b] = portPair(); return [readableOver(b), () => sendReadable(o, a)]; }
  if (kind === 5) { const [a, b] = portPair(); return [writableOver(b), () => sendWritable(o, a)]; }
  const t = recordOf(o, 'transform'), r = moveStream(t.readable.o, 4), w = moveStream(t.writable.o, 5);
  return [throughOf(r[0], w[0]), () => { r[1](); w[1](); }];
}
