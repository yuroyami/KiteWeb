// The fifth part of the prelude: IndexedDB. The records live in the host. A key is a text whose characters stand in the order
// of the keys, and a value is what `pack` made of it.

if (H.origin() !== undefined) {
  // All windows of a page share the states, because a method of one takes the objects of another.
  const all = H.shared(); if (!all.has('databases')) all.set('databases', new WeakMap());
  const states = all.get('databases');
  const kind = o => states.get(o)?.C;
  const of = (o, C) => { const s = states.get(o); if (!s || C && s.C !== C) throw type('Illegal invocation'); return s; };
  let making = false;
  const make = (C, state) => { making = true; let o; try { o = new C(); } finally { making = false; } state.C = C.name; states.set(o, state); return o; };
  const hidden = () => { if (!making) throw type('Illegal constructor'); };
  const hasOwn = (o, k) => apply(Object.prototype.hasOwnProperty, o, [k]);

  // ---- Keys ----

  const NUMBER = '\x10', DATE = '\x20', TEXT = '\x30', BINARY = '\x40', ARRAY = '\x50', END = '\0';
  const number = new DataView(new ArrayBuffer(8)), chr = String.fromCharCode;
  const encodeNumber = v => { number.setFloat64(0, v + 0); const a = number.getUint16(0), m = a & 0x8000 ? 0xffff : 0; return chr(m ? a ^ 0xffff : a | 0x8000, number.getUint16(2) ^ m, number.getUint16(4) ^ m, number.getUint16(6) ^ m); };
  const decodeNumber = (s, i) => { const a = s.charCodeAt(i), m = a & 0x8000 ? 0 : 0xffff; number.setUint16(0, m ? a ^ 0xffff : a & 0x7fff); for (let k = 1; k < 4; k++) number.setUint16(k * 2, s.charCodeAt(i + k) ^ m); return number.getFloat64(0); };
  // Null when the value is no key.
  function toKey(v, open = []) {
    if (typeof v === 'number') return v !== v ? null : NUMBER + encodeNumber(v);
    if (typeof v === 'string') return TEXT + v.replace(/[\0\x01]/g, c => c === '\0' ? '\x01\x01' : '\x01\x02') + END;
    if (!isObject(v) || typeof v === 'function') return null;
    if (ArrayBuffer.isView(v) || kindOf(v) === 'ArrayBuffer') {
      const b = ArrayBuffer.isView(v) ? v.buffer : v; if (b.detached) return null;
      const u = b === v ? new Uint8Array(v) : new Uint8Array(b, v.byteOffset, v.byteLength), out = [BINARY];
      for (let i = 0; i < u.length; i += 4096) out.push(apply(chr, null, u.subarray(i, i + 4096).length ? Array.from(u.subarray(i, i + 4096), x => x + 1) : []));
      return out.join('') + END;
    }
    if (Array.isArray(v)) {
      if (open.includes(v)) return null;
      open.push(v);
      let out = ARRAY; const n = v.length;
      for (let i = 0; i < n; i++) { if (!hasOwn(v, i)) return null; const k = toKey(v[i], open); if (k === null) return null; out += k; }
      open.pop();
      return out + END;
    }
    if (kindOf(v) === 'Date') { const t = apply(Date.prototype.getTime, v, []); return t !== t ? null : DATE + encodeNumber(t); }
    return null;
  }
  const needKey = v => { const k = toKey(v); if (k === null) throw err('DataError', 'The parameter is not a valid key.'); return k; };
  function fromKey(s) {
    let i = 0;
    const read = () => {
      const t = s[i++];
      if (t === NUMBER || t === DATE) { const n = decodeNumber(s, i); i += 4; return t === DATE ? new Date(n) : n; }
      if (t === ARRAY) { const a = []; while (s[i] !== END) defineProperty(a, a.length, { value: read(), writable: true, enumerable: true, configurable: true }); i++; return a; }
      const e = s.indexOf(END, i), b = s.slice(i, e); i = e + 1;
      if (t === TEXT) return b.replace(/\x01([\x01\x02])/g, (_, c) => c === '\x01' ? '\0' : '\x01');
      const u = new Uint8Array(b.length); for (let k = 0; k < b.length; k++) u[k] = b.charCodeAt(k) - 1; return u.buffer;
    };
    return read();
  }

  // ---- Key paths ----

  const PATH = /^(?:[$_\p{ID_Start}][$\u200c\u200d\p{ID_Continue}]*(?:\.[$_\p{ID_Start}][$\u200c\u200d\p{ID_Continue}]*)*)?$/u;
  const pathOf = p => p === null || p === undefined ? null : isObject(p) && typeof p[iterator] === 'function' ? Array.from(p, str) : str(p);
  const isPath = p => Array.isArray(p) ? p.length > 0 && p.every(x => PATH.test(x)) : PATH.test(p);
  const NONE = {};
  function valueAt(v, path) {
    if (Array.isArray(path)) { const out = []; for (const p of path) { const x = valueAt(v, p); if (x === NONE) return NONE; defineProperty(out, out.length, { value: x, writable: true, enumerable: true, configurable: true }); } return out; }
    if (path === '') return v;
    for (const n of path.split('.')) {
      if (typeof v === 'string' && n === 'length') v = v.length;
      else if (Array.isArray(v) && n === 'length') v = v.length;
      else if (v instanceof Blob && (n === 'size' || n === 'type' || v instanceof File && (n === 'name' || n === 'lastModified'))) v = v[n];
      else { if (!isObject(v) || !hasOwn(v, n)) return NONE; v = v[n]; if (v === undefined) return NONE; }
    }
    return v;
  }
  const canPut = (v, path) => { const l = path.split('.'); l.pop(); for (const n of l) { if (!isObject(v)) return false; if (!hasOwn(v, n)) return true; v = v[n]; } return isObject(v); };
  const putAt = (v, path, x) => { const l = path.split('.'), last = l.pop(), set = (o, k, value) => defineProperty(o, k, { value, writable: true, enumerable: true, configurable: true }); for (const n of l) { if (!hasOwn(v, n)) set(v, n, {}); v = v[n]; } set(v, last, x); };
  // The keys of a value in an index. An empty text stands for the key that the store will make.
  function marksOf(v, index, store, missing) {
    if (missing && index.keyPath === store.keyPath) return [''];
    // A list with the key that is to come: the places where it belongs, and the rest.
    if (missing && Array.isArray(index.keyPath) && index.keyPath.includes(store.keyPath)) {
      let out = ARRAY; const places = [];
      for (const p of index.keyPath) { if (p === store.keyPath) { places.push(out.length); continue; } const x = valueAt(v, p), k = x === NONE ? null : toKey(x); if (k === null) return []; out += k; }
      return [`\x01${places}:${out}${END}`];
    }
    const x = valueAt(v, index.keyPath); if (x === NONE) return [];
    if (index.multi && Array.isArray(x)) { const out = new Set(); for (let i = 0; i < x.length; i++) { const k = hasOwn(x, i) ? toKey(x[i]) : null; if (k !== null) out.add(k); } return [...out]; }
    const k = toKey(x); return k === null ? [] : [k];
  }

  // ---- Lists of names ----

  class DOMStringList {
    constructor() { hidden(); }
    get length() { return of(this).length; }
    item(i) { need(1, arguments, "item' on 'DOMStringList"); return of(this)[i >>> 0] ?? null; }
    contains(s) { need(1, arguments, "contains' on 'DOMStringList"); return of(this).includes(str(s)); }
  }
  expose(DOMStringList);
  defineProperty(DOMStringList.prototype, iterator, { value: Array.prototype[iterator], writable: true, configurable: true });
  const names = l => { const all = [...l].sort((a, b) => a < b ? -1 : a > b ? 1 : 0), o = make(DOMStringList, all); all.forEach((v, i) => defineProperty(o, i, { value: v, enumerable: true, configurable: true })); return o; };

  // ---- Ranges ----

  class IDBKeyRange {
    constructor() { hidden(); }
    get lower() { const s = of(this); return s.low === '' ? undefined : s.lowValue ??= fromKey(s.low); }
    get upper() { const s = of(this); return s.high === '' ? undefined : s.highValue ??= fromKey(s.high); }
    get lowerOpen() { return of(this).lowOpen; }
    get upperOpen() { return of(this).highOpen; }
    includes(key) { need(1, arguments, "includes' on 'IDBKeyRange"); const k = needKey(key), s = of(this); return (s.low === '' || (s.lowOpen ? k > s.low : k >= s.low)) && (s.high === '' || (s.highOpen ? k < s.high : k <= s.high)); }
    static only(v) { need(1, arguments, "only' on 'IDBKeyRange"); const k = needKey(v); return range(k, k, false, false); }
    static lowerBound(v, open = false) { need(1, arguments, "lowerBound' on 'IDBKeyRange"); return range(needKey(v), '', !!open, true); }
    static upperBound(v, open = false) { need(1, arguments, "upperBound' on 'IDBKeyRange"); return range('', needKey(v), true, !!open); }
    static bound(a, b, aOpen = false, bOpen = false) { need(2, arguments, "bound' on 'IDBKeyRange"); const x = needKey(a), y = needKey(b); if (x > y || x === y && (aOpen || bOpen)) throw err('DataError', 'The lower key is greater than the upper key.'); return range(x, y, !!aOpen, !!bOpen); }
  }
  const range = (low, high, lowOpen, highOpen) => make(IDBKeyRange, { low, high, lowOpen, highOpen });
  expose(IDBKeyRange);
  const words4 = (q, needed = false) => {
    if (q === undefined || q === null) { if (needed) throw err('DataError', 'No key or key range specified.'); return ['', '', '', '']; }
    if (isObject(q) && kind(q) === 'IDBKeyRange') { const s = of(q); return [s.low, s.high, s.lowOpen ? '1' : '', s.highOpen ? '1' : '']; }
    const k = needKey(q); return [k, k, '', ''];
  };
  const DIRECTIONS = ['next', 'nextunique', 'prev', 'prevunique'];
  const directionOf = d => { d = d === undefined ? 'next' : str(d); if (!DIRECTIONS.includes(d)) throw type(`The provided value '${d}' is not a valid enum value of type IDBCursorDirection.`); return d; };
  const whole = (v, most, least = 0) => { const n = +v; if (!Number.isFinite(n)) throw type('The value is not a finite number.'); const t = Math.trunc(n); if (t < least || t > most) throw type('The value is outside the range.'); return t; };

  // ---- Requests ----

  const calls = new Map(), links = new Map(), works = new Map();
  const send = (id, kind, words, bytes) => H.database(id, kind, JSON.stringify(words), bytes ?? undefined);
  const ask = (kind, words, bytes, answer) => { const id = H.databaseCall(); calls.set(id, answer); send(id, kind, words, bytes); return id; };
  class IDBRequest extends G.EventTarget {
    constructor() { hidden(); super(); }
    get result() { const s = of(this); if (s.ready === 'pending') throw err('InvalidStateError', "Failed to read the 'result' property from 'IDBRequest': The request has not finished."); return s.result; }
    get error() { const s = of(this); if (s.ready === 'pending') throw err('InvalidStateError', "Failed to read the 'error' property from 'IDBRequest': The request has not finished."); return s.error; }
    get source() { return of(this).source; }
    get transaction() { return of(this).tx; }
    get readyState() { return of(this).ready; }
  }
  onProperties(IDBRequest, ['success', 'error']); expose(IDBRequest);
  class IDBOpenDBRequest extends IDBRequest {}
  onProperties(IDBOpenDBRequest, ['blocked', 'upgradeneeded']); expose(IDBOpenDBRequest);
  const newRequest = (C, source, tx) => make(C, { ready: 'pending', result: undefined, error: null, source, tx });
  // The jobs of promises run between two listeners, as after every event that comes from outside.
  const eventAt = (target, event, parents = []) => { stateOf(event).trusted = true; fromHost++; try { return dispatch(target, event, undefined, parents); } finally { fromHost--; } };
  const version = (name, old, now) => new IDBVersionChangeEvent(name, { oldVersion: old, newVersion: now });

  // Runs listeners while the transaction takes requests. What a listener throws ends it.
  function inside(tx, fire) {
    const t = of(tx), before = thrown;
    t.active = true;
    let go = true;
    try { go = fire(); } finally { t.active = false; }
    if (thrown !== before && t.over !== 'committing') end(tx, err('AbortError', 'The transaction was aborted due to an exception in a listener.')); else return go;
    return null;
  }
  const settle = tx => { const t = of(tx); if (t.pending.size || t.sent || t.over && t.over !== 'committing') return; t.sent = true; t.over = 'committing'; send(0, 'commit', [`${t.number}`]); };
  function finish(r, result, error) {
    const s = of(r), tx = s.tx, t = of(tx);
    if (t.over === 'aborted' || !t.pending.delete(r)) return;
    s.ready = 'done'; s.result = error ? undefined : result; s.error = error ?? null;
    if (!error) inside(tx, () => eventAt(r, new Event('success'), [tx, t.db]));
    else if (inside(tx, () => eventAt(r, new Event('error', { bubbles: true, cancelable: true }), [tx, t.db])) === true) end(tx, error);
    settle(tx);
  }
  // Ends a transaction without effect.
  function end(tx, error) {
    const t = of(tx); if (t.over && t.over !== 'committing' || t.sent) return;
    t.over = 'aborted'; t.error = error; t.queue = null;
    for (const u of t.undo.reverse()) u(); t.undo = [];
    send(0, 'abort', [`${t.number}`]);
    const open = [...t.pending]; t.pending.clear();
    task(() => {
      for (const r of open) { if (typeof r === 'string') continue; const s = of(r); s.ready = 'done'; s.result = undefined; s.error = err('AbortError', 'The transaction was aborted, so the request cannot be fulfilled.'); eventAt(r, new Event('error', { bubbles: true, cancelable: true }), [tx, t.db]); }
      works.delete(t.number); t.gone = true;
      if (t.mode === 'versionchange') { of(t.db).upgrade = null; of(t.db).closed = true; }
      eventAt(tx, new Event('abort', { bubbles: true }), [t.db]);
      if (t.open) of(t.open).tx = null;
    });
  }
  // While a new index is filled, later requests wait here.
  const pass = (t, kind, words, bytes, answer) => { if (t.queue) t.queue.push([kind, words, bytes, answer]); else if (answer) ask(kind, words, bytes, answer); else send(0, kind, words, bytes); };
  const request = (tx, ...rest) => of(tx).home(tx, ...rest);
  function requestHere(tx, source, kind, words, bytes, convert, again) {
    const t = of(tx), r = again ?? newRequest(IDBRequest, source, tx);
    if (again) of(again).ready = 'pending';
    t.pending.add(r);
    pass(t, kind, [`${t.number}`, ...words], bytes, (k, w, b) => {
      if (k === 'error') { finish(r, undefined, w[0] === 'QuotaExceededError' ? new QuotaExceededError(w[1]) : err(w[0], w[1])); return; }
      let v; try { v = convert(w, b); } catch (e) { finish(r, undefined, err('DataError', 'The value cannot be read.')); return; }
      finish(r, v);
    });
    return r;
  }

  // ---- Transactions ----

  const isActive = t => !t.over && !t.frozen && (t.active || t.turn === H.turn());
  const needActive = t => { if (!isActive(t)) throw err('TransactionInactiveError', 'The transaction is not active.'); };
  class IDBTransaction extends G.EventTarget {
    constructor() { hidden(); super(); }
    get objectStoreNames() { const t = of(this); return names(t.mode === 'versionchange' ? of(t.db).stores.keys() : t.scope); }
    get mode() { return of(this).mode; }
    get durability() { return of(this).durability; }
    get db() { return of(this).db; }
    get error() { return of(this).error; }
    objectStore(name) {
      need(1, arguments, "objectStore' on 'IDBTransaction"); const t = of(this); name = str(name);
      if (t.over === 'aborted' || t.gone) throw err('InvalidStateError', "Failed to execute 'objectStore' on 'IDBTransaction': The transaction has finished.");
      const m = of(t.db).stores.get(name);
      if (!m || t.mode !== 'versionchange' && !t.scope.includes(name)) throw err('NotFoundError', "Failed to execute 'objectStore' on 'IDBTransaction': The specified object store was not found.");
      return storeOf(this, m);
    }
    commit() { const t = of(this); if (!isActive(t)) throw err('InvalidStateError', "Failed to execute 'commit' on 'IDBTransaction': The transaction is not active."); t.over = 'committing'; if (!t.pending.size) { t.sent = true; send(0, 'commit', [`${t.number}`]); } }
    abort() { const t = of(this); if (t.over) throw err('InvalidStateError', "Failed to execute 'abort' on 'IDBTransaction': The transaction has already been committed or aborted."); end(this, null); }
  }
  onProperties(IDBTransaction, ['abort', 'complete', 'error']); expose(IDBTransaction);
  const storeOf = (tx, m) => { const t = of(tx); let s = t.handles.get(m); if (!s) t.handles.set(m, s = make(IDBObjectStore, { tx, m, indexes: new Map() })); return s; };
  const newWork = (db, number, mode, scope, durability = 'default') => { const tx = make(IDBTransaction, { home: requestHere, homeCursor: (isKey, s) => make(isKey ? IDBCursor : IDBCursorWithValue, s), db, number, mode, scope, durability, error: null, pending: new Set(), handles: new Map(), undo: [], queue: null, over: '', sent: false, active: false, frozen: false, gone: false, turn: mode === 'versionchange' ? -1 : H.turn() }); works.set(number, tx); return tx; };

  // ---- Databases ----

  const parsePlan = text => {
    let i = 0; const word = () => { const c = text.indexOf(':', i), n = +text.slice(i, c); i = c + 1 + n; return text.slice(c + 1, i); }, out = new Map();
    while (i < text.length) {
      const name = word(), [keyPath, auto] = JSON.parse(word()), n = +word(), indexes = new Map();
      for (let k = 0; k < n; k++) { const name = word(), [keyPath, unique, multi] = JSON.parse(word()); indexes.set(name, { name, keyPath, unique, multi, gone: false }); }
      out.set(name, { name, keyPath, auto, indexes, gone: false });
    }
    return out;
  };
  class IDBDatabase extends G.EventTarget {
    constructor() { hidden(); super(); }
    get name() { return of(this).name; }
    get version() { return of(this).version; }
    get objectStoreNames() { return names(of(this).stores.keys()); }
    transaction(scope, mode = 'readonly', options) {
      need(1, arguments, "transaction' on 'IDBDatabase"); const d = of(this);
      const list = isObject(scope) && typeof scope[iterator] === 'function' ? Array.from(scope, str) : [str(scope)]; mode = str(mode);
      const durability = dictionary(options, "transaction' on 'IDBDatabase").durability ?? 'default'; if (!['default', 'strict', 'relaxed'].includes(str(durability))) throw type(`The provided value '${durability}' is not a valid enum value of type IDBTransactionDurability.`);
      if (!['readonly', 'readwrite', 'versionchange'].includes(mode)) throw type(`Failed to execute 'transaction' on 'IDBDatabase': The provided value '${mode}' is not a valid enum value of type IDBTransactionMode.`);
      if (d.upgrade) throw err('InvalidStateError', "Failed to execute 'transaction' on 'IDBDatabase': A version change transaction is running.");
      if (d.closed) throw err('InvalidStateError', "Failed to execute 'transaction' on 'IDBDatabase': The database connection is closing.");
      const all = [...new Set(list)];
      for (const n of all) if (!d.stores.has(n)) throw err('NotFoundError', "Failed to execute 'transaction' on 'IDBDatabase': One of the specified object stores was not found.");
      if (!all.length) throw err('InvalidAccessError', "Failed to execute 'transaction' on 'IDBDatabase': The storeNames parameter was empty.");
      if (mode === 'versionchange') throw type("Failed to execute 'transaction' on 'IDBDatabase': The mode provided ('versionchange') is not one of 'readonly' or 'readwrite'.");
      const id = H.databaseCall(), tx = newWork(this, id, mode, all, str(durability));
      send(0, 'begin', [`${d.link}`, `${id}`, mode, ...all]);
      task(() => settle(tx));
      return tx;
    }
    close() { const d = of(this); if (d.closed) return; d.closed = true; send(0, 'close', [`${d.link}`]); if (!d.upgrade) links.delete(d.link); }
    #upgrade(what) { const d = of(this); if (!d.upgrade || of(d.upgrade).gone) throw err('InvalidStateError', `Failed to execute '${what}' on 'IDBDatabase': The database is not running a version change transaction.`); needActive(of(d.upgrade)); return [d, d.upgrade, of(d.upgrade)]; }
    createObjectStore(name, options) {
      need(1, arguments, "createObjectStore' on 'IDBDatabase"); name = str(name); options = dictionary(options, "createObjectStore' on 'IDBDatabase");
      const auto = !!options.autoIncrement, keyPath = pathOf(options.keyPath), [d, tx, t] = this.#upgrade('createObjectStore');
      if (keyPath !== null && !isPath(keyPath)) throw err('SyntaxError', "Failed to execute 'createObjectStore' on 'IDBDatabase': The keyPath option is not a valid key path.");
      if (d.stores.has(name)) throw err('ConstraintError', "Failed to execute 'createObjectStore' on 'IDBDatabase': An object store with the specified name already exists.");
      if (auto && (keyPath === '' || Array.isArray(keyPath))) throw err('InvalidAccessError', "Failed to execute 'createObjectStore' on 'IDBDatabase': The autoIncrement option was set but the keyPath option was empty or an array.");
      const m = { name, keyPath, auto, indexes: new Map(), gone: false, born: tx };
      d.stores.set(name, m); t.undo.push(() => { d.stores.delete(name); m.gone = true; m.indexes.clear(); });
      pass(t, 'createStore', [`${t.number}`, name, JSON.stringify([keyPath, auto])]);
      return storeOf(tx, m);
    }
    deleteObjectStore(name) {
      need(1, arguments, "deleteObjectStore' on 'IDBDatabase"); name = str(name);
      const [d, , t] = this.#upgrade('deleteObjectStore'), m = d.stores.get(name);
      if (!m) throw err('NotFoundError', "Failed to execute 'deleteObjectStore' on 'IDBDatabase': The specified object store was not found.");
      const before = [...d.stores], indexes = [...m.indexes]; d.stores.delete(name); m.gone = true; m.indexes.clear(); for (const [, i] of indexes) i.gone = true;
      t.undo.push(() => { d.stores.clear(); for (const [k, v] of before) d.stores.set(k, v); m.gone = false; for (const [k, i] of indexes) { m.indexes.set(k, i); i.gone = false; } });
      pass(t, 'deleteStore', [`${t.number}`, name]);
    }
  }
  onProperties(IDBDatabase, ['abort', 'close', 'error', 'versionchange']); expose(IDBDatabase);

  // ---- Stores ----

  const isOptions = q => isObject(q) && kind(q) !== 'IDBKeyRange' && !Array.isArray(q) && !ArrayBuffer.isView(q) && !['Date', 'ArrayBuffer'].includes(kindOf(q));
  // The rows of an answer: the key, the key in the store, the value and how many bytes belong to it.
  const readRows = (m, words, bytes, withValue) => {
    const out = [], all = bytes ? new Uint8Array(bytes) : null; let at = 0;
    for (let i = 0; i < words.length; i += withValue ? 4 : 2) {
      const r = { key: words[i], row: words[i + 1], value: undefined };
      if (withValue) { const n = +words[i + 3]; r.value = unpack(words[i + 2], n < 0 ? null : all.slice(at, at + n).buffer)[0]; if (n > 0) at += n; if (m.auto && m.keyPath !== null && valueAt(r.value, m.keyPath) === NONE) putAt(r.value, m.keyPath, fromKey(r.row)); }
      out.push(r);
    }
    return out;
  };
  // What a store and an index have in common. `parts` gives the transaction, the store, the name of the index and whether something was deleted.
  const reading = parts => {
    const check = o => { const p = parts(o); if (p.gone) throw err('InvalidStateError', 'The object store or index has been deleted.'); if (of(p.tx).over === 'aborted' || of(p.tx).gone) throw err('TransactionInactiveError', 'The transaction has finished.'); needActive(of(p.tx)); return p; };
    const one = (o, q, what, pick) => { const p = check(o), w = words4(q, true); return request(p.tx, o, 'get', [p.m.name, p.index, ...w, 'next', '1', what], null, (r, b) => { const l = readRows(p.m, r, b, what !== 'k'); return l.length ? pick(l[0], p) : undefined; }); };
    const many = (o, q, count, what, pick, always, name) => {
      const p = check(o); let direction = 'next';
      if (always || isOptions(q)) { const d = dictionary(q, name); q = d.query; count = d.count; direction = directionOf(d.direction); }
      count = count === undefined ? 0 : whole(count, 4294967295);
      const w = words4(q);
      return request(p.tx, o, 'get', [p.m.name, p.index, ...w, direction, `${count}`, what], null, (r, b) => readRows(p.m, r, b, what !== 'k').map(x => pick(x, p)));
    };
    const cursor = (o, q, direction, isKey) => {
      const p = check(o); const w = words4(q); direction = directionOf(direction);
      const c = of(p.tx).homeCursor(isKey, { source: o, p, range: w, direction, key: '', row: '', got: false, isKey, value: undefined, keyValue: undefined, rowValue: undefined, request: null });
      return of(c).request = request(p.tx, o, 'step', [p.m.name, p.index, ...w, direction, '', '', '1', '', '', isKey ? 'k' : 'v'], null, (r, b) => arrive(c, r, b));
    };
    return {
      get(query) { need(1, arguments, 'get'); return one(this, query, 'v', x => x.value); },
      getKey(query) { need(1, arguments, 'getKey'); return one(this, query, 'k', x => fromKey(x.row)); },
      getAll(query, count) { return many(this, query, count, 'v', x => x.value, false, 'getAll'); },
      getAllKeys(query, count) { return many(this, query, count, 'k', x => fromKey(x.row), false, 'getAllKeys'); },
      getAllRecords(options) { return many(this, options, undefined, 'r', x => make(IDBRecord, { key: fromKey(x.key), row: fromKey(x.row), value: x.value }), true, 'getAllRecords'); },
      count(query) { const p = check(this), w = words4(query); return request(p.tx, this, 'count', [p.m.name, p.index, ...w], null, r => +r[0]); },
      openCursor(query, direction) { return cursor(this, query, direction, false); },
      openKeyCursor(query, direction) { return cursor(this, query, direction, true); },
    };
  };
  class IDBRecord { constructor() { hidden(); } get key() { return of(this).key; } get primaryKey() { return of(this).row; } get value() { return of(this).value; } }
  expose(IDBRecord);

  // The copy is made while the transaction takes no requests, because a getter of the value may ask for some.
  const copyFor = (t, v) => { t.frozen = true; try { return clone(v)[0]; } finally { t.frozen = false; } };
  function write(tx, source, m, value, key, isAdd, atCursor) {
    const t = of(tx); let k = '';
    const v = copyFor(t, value), inline = m.keyPath !== null;
    let missing = false;
    if (inline) {
      const x = valueAt(v, m.keyPath);
      if (x === NONE) { if (!m.auto) throw err('DataError', 'Evaluating the object store\'s key path did not yield a value.'); if (!canPut(v, m.keyPath)) throw err('DataError', 'A generated key could not be inserted into the value.'); missing = true; }
      else k = needKey(x);
      if (atCursor !== undefined && (missing || k !== atCursor)) throw err('DataError', 'The effective object store of this cursor uses in-line keys and evaluating the key path of the value parameter results in a different value than the cursor\'s effective key.');
    } else if (atCursor !== undefined) k = atCursor; else { k = key ?? ''; missing = k === ''; }
    const marks = [];
    for (const i of m.indexes.values()) for (const x of marksOf(v, i, m, missing)) marks.push(i.name, x);
    const [text, bytes] = pack(v);
    return request(tx, source, isAdd ? 'add' : 'put', [m.name, k, text, m.auto ? '1' : '', ...marks], bytes, r => fromKey(r[0]));
  }
  const changeable = o => {
    const s = of(o), t = of(s.tx);
    if (s.m.gone) throw err('InvalidStateError', 'The object store has been deleted.');
    needActive(t);
    if (t.mode === 'readonly') throw err('ReadOnlyError', 'The transaction is read-only.');
    return [s, t];
  };
  const upgrading = (o, m, what) => { const s = of(o), t = of(s.tx); if (t.mode !== 'versionchange') throw err('InvalidStateError', `Failed to execute '${what}': The database is not running a version change transaction.`); if (m.gone || s.m.gone) throw err('InvalidStateError', `Failed to execute '${what}': It has been deleted.`); needActive(t); return [s, t]; };
  const rename = (map, from, to) => { const all = [...map]; map.clear(); for (const [k, v] of all) map.set(k === from ? to : k, v); return all; };
  const put = (store, value, key, isAdd) => {
      const [s] = changeable(store), m = s.m;
      if (m.keyPath !== null && key !== undefined) throw err('DataError', 'The object store uses in-line keys and the key parameter was provided.');
      if (m.keyPath === null && !m.auto && key === undefined) throw err('DataError', 'The object store uses out-of-line keys and has no key generator and the key parameter was not provided.');
      return write(s.tx, store, m, value, key === undefined ? undefined : needKey(key), isAdd);
  };
  class IDBObjectStore {
    constructor() { hidden(); }
    get name() { return of(this).m.name; }
    set name(v) {
      v = str(v); const [s, t] = upgrading(this, of(this).m, 'name'), m = s.m, old = m.name, d = of(t.db); if (v === old) return;
      if (d.stores.has(v)) throw err('ConstraintError', 'An object store with the specified name already exists.');
      const all = rename(d.stores, old, v); m.name = v; t.undo.push(() => { d.stores.clear(); for (const [k, x] of all) d.stores.set(k, x); if (m.born !== s.tx) m.name = old; });
      pass(t, 'renameStore', [`${t.number}`, old, v]);
    }
    get keyPath() { const s = of(this); return s.path ??= Array.isArray(s.m.keyPath) ? [...s.m.keyPath] : s.m.keyPath; }
    get indexNames() { return names(of(this).m.indexes.keys()); }
    get transaction() { return of(this).tx; }
    get autoIncrement() { return of(this).m.auto; }
    put(value, key) { need(1, arguments, "put' on 'IDBObjectStore"); return put(this, value, key, false); }
    add(value, key) { need(1, arguments, "add' on 'IDBObjectStore"); return put(this, value, key, true); }
    delete(query) { need(1, arguments, "delete' on 'IDBObjectStore"); const [s] = changeable(this), w = words4(query, true); return request(s.tx, this, 'delete', [s.m.name, ...w], null, () => undefined); }
    clear() { const [s] = changeable(this); return request(s.tx, this, 'clear', [s.m.name], null, () => undefined); }
    index(name) {
      need(1, arguments, "index' on 'IDBObjectStore"); const s = of(this), t = of(s.tx); name = str(name);
      if (s.m.gone || t.over === 'aborted' || t.gone) throw err('InvalidStateError', "Failed to execute 'index' on 'IDBObjectStore': The transaction has finished or the object store has been deleted.");
      const i = s.m.indexes.get(name); if (!i) throw err('NotFoundError', "Failed to execute 'index' on 'IDBObjectStore': The specified index was not found.");
      return indexOf(this, i);
    }
    createIndex(name, path, options) {
      need(2, arguments, "createIndex' on 'IDBObjectStore"); name = str(name); path = pathOf(path) ?? 'null'; options = dictionary(options, "createIndex' on 'IDBObjectStore");
      const unique = !!options.unique, multi = !!options.multiEntry, [s, t] = upgrading(this, of(this).m, 'createIndex'), m = s.m;
      if (m.indexes.has(name)) throw err('ConstraintError', "Failed to execute 'createIndex' on 'IDBObjectStore': An index with the specified name already exists.");
      if (!isPath(path)) throw err('SyntaxError', "Failed to execute 'createIndex' on 'IDBObjectStore': The keyPath argument contains an invalid key path.");
      if (multi && Array.isArray(path)) throw err('InvalidAccessError', "Failed to execute 'createIndex' on 'IDBObjectStore': The keyPath argument was an array and the multiEntry option is true.");
      const i = { name, keyPath: path, unique, multi, gone: false, born: s.tx }; m.indexes.set(name, i); t.undo.push(() => { for (const [k, x] of m.indexes) if (x === i) m.indexes.delete(k); i.gone = true; });
      pass(t, 'createIndex', [`${t.number}`, m.name, name, JSON.stringify([path, unique, multi]), unique ? '1' : '']);
      // The rows that are there come here, and their keys go back.
      const job = `index ${H.databaseCall()}`, tx = s.tx; t.pending.add(job);
      const over = () => { if (t.pending.delete(job)) settle(tx); };
      pass(t, 'get', [`${t.number}`, m.name, '', '', '', '', '', 'next', '0', 'r'], null, (k, w, b) => {
        if (t.over === 'aborted') return;
        const marks = []; if (k === 'rows') for (const r of readRows(m, w, b, true)) for (const x of marksOf(r.value, i, m, false)) marks.push(r.row, x);
        const wait = t.queue ?? []; t.queue = null;
        if (marks.length) ask('fillIndex', [`${t.number}`, m.name, name, ...marks], null, (k, w) => { if (t.over === 'aborted') return; if (k === 'error') { t.pending.delete(job); end(tx, err(w[0], w[1])); } else over(); });
        for (let n = 0; n < wait.length; n++) { if (t.queue) { t.queue.push(...wait.slice(n)); break; } pass(t, ...wait[n]); if (wait[n][0] === 'get' && wait[n][4]) t.queue = []; }
        if (!marks.length) over();
      });
      t.queue ??= [];
      const last = t.queue.at(-1); if (last?.[0] === 'get') last[4] = true;
      return indexOf(this, i);
    }
    deleteIndex(name) {
      need(1, arguments, "deleteIndex' on 'IDBObjectStore"); name = str(name); const [s, t] = upgrading(this, of(this).m, 'deleteIndex'), m = s.m, i = m.indexes.get(name);
      if (!i) throw err('NotFoundError', "Failed to execute 'deleteIndex' on 'IDBObjectStore': The specified index was not found.");
      const all = [...m.indexes]; m.indexes.delete(name); i.gone = true; t.undo.push(() => { m.indexes.clear(); for (const [k, x] of all) m.indexes.set(k, x); i.gone = false; });
      pass(t, 'deleteIndex', [`${t.number}`, m.name, name]);
    }
  }
  mix(IDBObjectStore.prototype, reading(o => { const s = of(o, 'IDBObjectStore'); return { tx: s.tx, m: s.m, index: '', gone: s.m.gone }; }));
  expose(IDBObjectStore);
  const indexOf = (store, i) => { const s = of(store); let o = s.indexes.get(i); if (!o) s.indexes.set(i, o = make(IDBIndex, { store, i, m: s.m, tx: s.tx })); return o; };
  class IDBIndex {
    constructor() { hidden(); }
    get name() { return of(this).i.name; }
    set name(v) {
      v = str(v); const i = of(this).i, [s, t] = upgrading(this, i, 'name'), old = i.name; if (v === old) return;
      if (s.m.indexes.has(v)) throw err('ConstraintError', 'An index with the specified name already exists.');
      const all = rename(s.m.indexes, old, v); i.name = v; t.undo.push(() => { s.m.indexes.clear(); for (const [k, x] of all) s.m.indexes.set(k, x); if (i.born !== s.tx) i.name = old; });
      pass(t, 'renameIndex', [`${t.number}`, s.m.name, old, v]);
    }
    get objectStore() { return of(this).store; }
    get keyPath() { const s = of(this); return s.path ??= Array.isArray(s.i.keyPath) ? [...s.i.keyPath] : s.i.keyPath; }
    get multiEntry() { return of(this).i.multi; }
    get unique() { return of(this).i.unique; }
  }
  mix(IDBIndex.prototype, reading(o => { const s = of(o, 'IDBIndex'); return { tx: s.tx, m: s.m, index: '=' + s.i.name, gone: s.i.gone || s.m.gone }; }));
  expose(IDBIndex);

  // ---- Cursors ----

  const arrive = (c, words, bytes) => {
    const s = of(c), [r] = readRows(s.p.m, words, bytes, !s.isKey);
    if (!r) { s.key = s.row = ''; s.keyValue = s.rowValue = s.value = undefined; return null; }
    if (r.key !== s.key) s.keyValue = undefined; s.key = r.key; s.row = r.row; s.value = r.value; s.rowValue = undefined; s.got = true;
    return c;
  };
  const isGone = s => s.p.m.gone || kind(s.source) === 'IDBIndex' && of(s.source).i.gone;
  class IDBCursor {
    constructor() { hidden(); }
    get source() { return of(this).source; }
    get direction() { return of(this).direction; }
    get key() { const s = of(this); return s.key === '' ? undefined : s.keyValue ??= fromKey(s.key); }
    get primaryKey() { const s = of(this); return s.row === '' ? undefined : s.rowValue ??= fromKey(s.row); }
    get request() { return of(this).request; }
    #ready() { const s = of(this); needActive(of(s.p.tx)); if (isGone(s)) throw err('InvalidStateError', 'The cursor\'s source or effective object store has been deleted.'); return s; }
    #go(s, steps, key, row) {
      s.got = false;
      const index = kind(s.source) === 'IDBIndex' ? '=' + of(s.source).i.name : '';
      request(s.p.tx, s.source, 'step', [s.p.m.name, index, ...s.range, s.direction, s.key, s.row, `${steps}`, key, row, s.isKey ? 'k' : 'v'], null, (r, b) => arrive(this, r, b), s.request);
    }
    advance(count) { need(1, arguments, "advance' on 'IDBCursor"); count = whole(count, 4294967295); if (count === 0) throw type("Failed to execute 'advance' on 'IDBCursor': A count argument with value 0 (zero) was supplied, must be greater than 0."); const s = this.#ready(); if (!s.got) throw err('InvalidStateError', 'The cursor is being iterated or has iterated past its end.'); this.#go(s, count, '', ''); }
    continue(key) {
      const s = this.#ready(); if (!s.got) throw err('InvalidStateError', 'The cursor is being iterated or has iterated past its end.');
      let k = '';
      if (key !== undefined) { k = needKey(key); if (s.direction.startsWith('next') ? k <= s.key : k >= s.key) throw err('DataError', 'The parameter is not beyond this cursor\'s position.'); }
      this.#go(s, 1, k, '');
    }
    continuePrimaryKey(key, primary) {
      need(2, arguments, "continuePrimaryKey' on 'IDBCursor"); const s = this.#ready();
      if (kind(s.source) !== 'IDBIndex' || s.direction.endsWith('unique')) throw err('InvalidAccessError', 'The cursor\'s source is not an index, or its direction is unique.');
      if (!s.got) throw err('InvalidStateError', 'The cursor is being iterated or has iterated past its end.');
      const k = needKey(key), r = needKey(primary), next = s.direction === 'next';
      if (next ? k < s.key : k > s.key) throw err('DataError', 'The parameter is behind this cursor\'s position.');
      if (k === s.key && (next ? r <= s.row : r >= s.row)) throw err('DataError', 'The parameter is not beyond this cursor\'s position.');
      this.#go(s, 1, k, r);
    }
    #change() {
      const s = of(this), t = of(s.p.tx); needActive(t); if (t.mode === 'readonly') throw err('ReadOnlyError', 'The transaction is read-only.');
      if (isGone(s)) throw err('InvalidStateError', 'The cursor\'s source or effective object store has been deleted.');
      if (!s.got) throw err('InvalidStateError', 'The cursor is being iterated or has iterated past its end.');
      if (s.isKey) throw err('InvalidStateError', 'The cursor is a key cursor.');
      return s;
    }
    update(value) { need(1, arguments, "update' on 'IDBCursor"); const s = this.#change(); return write(s.p.tx, this, s.p.m, value, undefined, false, s.row); }
    delete() { const s = this.#change(); return request(s.p.tx, this, 'delete', [s.p.m.name, s.row, s.row, '', ''], null, () => undefined); }
  }
  expose(IDBCursor);
  class IDBCursorWithValue extends IDBCursor { get value() { return of(this).value; } }
  expose(IDBCursorWithValue);

  // ---- The factory ----

  const allowed = what => { if (H.origin() === 'null') throw err('SecurityError', `Failed to execute '${what}' on 'IDBFactory': access to the Indexed Database API is denied in this context.`); };
  const connect = (link, name, version, plan) => { const db = make(IDBDatabase, { link: +link, name, version: +version, stores: parsePlan(plan), closed: false, upgrade: null }); links.set(+link, db); return db; };
  class IDBFactory {
    constructor() { hidden(); }
    open(name, wanted) {
      need(1, arguments, "open' on 'IDBFactory"); of(this); name = str(name);
      if (wanted !== undefined) wanted = whole(wanted, Number.MAX_SAFE_INTEGER, 1);
      allowed('open');
      const r = newRequest(IDBOpenDBRequest, null, null), s = of(r);
      ask('open', wanted === undefined ? [name] : [name, `${wanted}`], null, (kind, w) => {
        if (kind === 'blocked') { eventAt(r, version('blocked', +w[0], +w[1])); return; }
        if (kind === 'upgrade') {
          const db = connect(w[0], name, w[3], w[4]), tx = newWork(db, +w[1], 'versionchange', []), t = of(tx), d = of(db);
          t.open = r; t.undo.push(() => { d.version = +w[2]; }); d.upgrade = tx; s.result = db; s.tx = tx; s.ready = 'done';
          inside(tx, () => eventAt(r, version('upgradeneeded', +w[2], +w[3])));
          settle(tx); return;
        }
        if (kind === 'error') { s.ready = 'done'; s.result = undefined; s.error = err(w[0], w[1]); s.tx = null; eventAt(r, new Event('error', { bubbles: true, cancelable: true })); return; }
        s.ready = 'done'; s.tx = null; s.result ??= connect(w[0], name, w[1], w[2]); eventAt(r, new Event('success'));
      });
      return r;
    }
    deleteDatabase(name) {
      need(1, arguments, "deleteDatabase' on 'IDBFactory"); of(this); name = str(name); allowed('deleteDatabase');
      const r = newRequest(IDBOpenDBRequest, null, null), s = of(r);
      ask('drop', [name], null, (kind, w) => { if (kind === 'blocked') { eventAt(r, version('blocked', +w[0], null)); return; } s.ready = 'done'; s.result = undefined; eventAt(r, version('success', +w[0], null)); });
      return r;
    }
    databases() { return new Promise((resolve, reject) => { of(this); try { allowed('databases'); } catch (e) { reject(e); return; } ask('names', [], null, (_, w) => { const out = []; for (let i = 0; i < w.length; i += 2) out.push({ name: w[i], version: +w[i + 1] }); resolve(out); }); }); }
    cmp(a, b) { need(2, arguments, "cmp' on 'IDBFactory"); const x = needKey(a), y = needKey(b); return x < y ? -1 : x > y ? 1 : 0; }
  }
  expose(IDBFactory);
  const factoryOfAll = make(IDBFactory, {});
  defineProperty(kindOfWorker ? WorkerGlobalScope.prototype : G, 'indexedDB', { get: { get indexedDB() { return factoryOfAll; } }.__lookupGetter__('indexedDB'), enumerable: true, configurable: true });

  out.database = (id, kind, words, bytes) => {
    if (id) { const f = calls.get(id); if (kind !== 'blocked' && kind !== 'upgrade') calls.delete(id); f?.(kind, words, bytes); return; }
    if (kind === 'versionchange') { const db = links.get(+words[0]); if (db && !of(db).closed) eventAt(db, version('versionchange', +words[1], words[2] === '' ? null : +words[2])); send(0, 'seen', [words[0]]); return; }
    if (kind === 'complete') {
      const tx = works.get(+words[0]); if (!tx) return; const t = of(tx); works.delete(t.number); t.gone = true; t.over = 'done';
      if (t.mode === 'versionchange') { of(t.db).upgrade = null; }
      eventAt(tx, new Event('complete'), [t.db]);
      if (t.open) of(t.open).tx = null;
    }
  };
}
