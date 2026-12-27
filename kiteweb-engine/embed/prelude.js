// The part of the web interfaces that is written in JavaScript. It runs once in each window, before any other script,
// and what it keeps in its closure is out of the reach of the page.
//   H      the internals of the page in Kotlin (KiteInternals)
//   T      the tools of the engine: extra, id, is, undetectable, detach, hooks, realm
//   DATA   the interfaces of events: lines of "name parent json"
'use strict';
const G = globalThis;
const { extra, id: idOf, is, undetectable, detach, hooks, realm: realmOf } = T;
const { defineProperty, defineProperties, getOwnPropertyDescriptor, setPrototypeOf, getPrototypeOf, create, keys, assign } = Object;
const { apply, construct, ownKeys } = Reflect;
const { push, splice, slice: arraySlice, includes } = Array.prototype;
const iterator = Symbol.iterator;
const err = (name, message) => new DOMException(message, name);
const type = message => new TypeError(message);
const str = v => { if (typeof v === 'symbol') throw type('Cannot convert a Symbol value to a string'); return `${v}`; };
const isObject = v => typeof v === 'object' && v !== null || typeof v === 'function';
const need = (n, args, what) => { if (args.length < n) throw type(`Failed to execute '${what}': ${n} argument${n > 1 ? 's' : ''} required, but only ${args.length} present.`); };
const dictionary = (v, what) => { if (v == null) return {}; if (!isObject(v)) throw type(`Failed to execute '${what}': The provided value is not an object.`); return v; };

// All classes that the prelude makes.
const platform = new WeakSet();
// Members of an interface are enumerable, and those of a class are not.
function expose(C, name = C.name, on = G) {
  for (const o of [C.prototype, C]) for (const k of ownKeys(o)) {
    if (typeof k === 'symbol' || k === 'constructor' || k === 'prototype' || o === C && (k === 'length' || k === 'name')) continue;
    const d = getOwnPropertyDescriptor(o, k);
    if (d.configurable) { d.enumerable = true; defineProperty(o, k, d); }
  }
  defineProperty(C.prototype, Symbol.toStringTag, { value: name, configurable: true });
  platform.add(C);
  if (on) defineProperty(on, name, { value: C, writable: true, configurable: true, enumerable: false });
  return C;
}
function constants(C, values) { for (const k in values) for (const o of [C, C.prototype]) defineProperty(o, k, { value: values[k], enumerable: true }); }
// Adds functions and accessors to an object, as the members of an interface.
function mix(o, members) {
  for (const k of ownKeys(members)) { const d = getOwnPropertyDescriptor(members, k); d.enumerable = typeof k === 'string'; defineProperty(o, k, d); }
}
const proto = name => G[name].prototype;

// ---- DOMException ----

const codes = { IndexSizeError: 1, HierarchyRequestError: 3, WrongDocumentError: 4, InvalidCharacterError: 5, NoModificationAllowedError: 7, NotFoundError: 8, NotSupportedError: 9, InUseAttributeError: 10,
  InvalidStateError: 11, SyntaxError: 12, InvalidModificationError: 13, NamespaceError: 14, InvalidAccessError: 15, TypeMismatchError: 17, SecurityError: 18, NetworkError: 19, AbortError: 20,
  URLMismatchError: 21, QuotaExceededError: 22, TimeoutError: 23, InvalidNodeTypeError: 24, DataCloneError: 25 };
class DOMException {
  #name; #message;
  constructor(message = '', name = 'Error') {
    this.#message = str(message);
    if (isObject(name)) { if ('cause' in name) defineProperty(this, 'cause', { value: name.cause, writable: true, configurable: true }); name = name.name === undefined ? 'Error' : name.name; }
    this.#name = str(name);
    Error.captureStackTrace(this, DOMException);
  }
  get name() { return this.#name; }
  get message() { return this.#message; }
  get code() { return codes[this.#name] || 0; }
}
setPrototypeOf(DOMException.prototype, Error.prototype);
expose(DOMException);
{
  const c = {};
  for (const [k, v] of Object.entries({ INDEX_SIZE: 1, DOMSTRING_SIZE: 2, HIERARCHY_REQUEST: 3, WRONG_DOCUMENT: 4, INVALID_CHARACTER: 5, NO_DATA_ALLOWED: 6, NO_MODIFICATION_ALLOWED: 7, NOT_FOUND: 8, NOT_SUPPORTED: 9,
    INUSE_ATTRIBUTE: 10, INVALID_STATE: 11, SYNTAX: 12, INVALID_MODIFICATION: 13, NAMESPACE: 14, INVALID_ACCESS: 15, VALIDATION: 16, TYPE_MISMATCH: 17, SECURITY: 18, NETWORK: 19, ABORT: 20, URL_MISMATCH: 21,
    QUOTA_EXCEEDED: 22, TIMEOUT: 23, INVALID_NODE_TYPE: 24, DATA_CLONE: 25 })) c[k + '_ERR'] = v;
  constants(DOMException, c);
}
class QuotaExceededError extends DOMException {
  #quota; #requested;
  constructor(message = '', { quota = null, requested = null } = {}) { super(message, 'QuotaExceededError'); this.#quota = quota; this.#requested = requested; }
  get quota() { return this.#quota; }
  get requested() { return this.#requested; }
}
expose(QuotaExceededError);

// ---- Events ----

let stateOf, isEvent, currentEvent;
const now = () => H.now();
class Event {
  #s;
  static { stateOf = e => e.#s; isEvent = e => isObject(e) && #s in e; }
  constructor(type, init) {
    need(1, arguments, 'Event constructor');
    const d = dictionary(init, 'Event constructor');
    this.#s = { type: str(type), target: null, related: null, touch: null, current: null, phase: 0, stop: false, stopNow: false, canceled: false, passive: false,
      bubbles: !!d.bubbles, cancelable: !!d.cancelable, composed: !!d.composed, ready: true, dispatch: false, trusted: false, time: now(), path: null, v: null };
  }
  get type() { return this.#s.type; }
  get target() { return this.#s.target; }
  get srcElement() { return this.#s.target; }
  get currentTarget() { return this.#s.current; }
  composedPath() {
    const s = this.#s;
    if (!s.path || !s.current) return [];
    return s.node ? H.composedPath(s.node, s.current, s.composed, s.type === 'load') : [s.current];
  }
  get eventPhase() { return this.#s.phase; }
  stopPropagation() { this.#s.stop = true; }
  get cancelBubble() { return this.#s.stop; }
  set cancelBubble(v) { if (v) this.#s.stop = true; }
  stopImmediatePropagation() { this.#s.stop = this.#s.stopNow = true; }
  get bubbles() { return this.#s.bubbles; }
  get cancelable() { return this.#s.cancelable; }
  get returnValue() { return !this.#s.canceled; }
  set returnValue(v) { if (!v) this.preventDefault(); }
  preventDefault() { const s = this.#s; if (s.cancelable && !s.passive) s.canceled = true; }
  get defaultPrevented() { return this.#s.canceled; }
  get composed() { return this.#s.composed; }
  get isTrusted() { return this.#s.trusted; }
  get timeStamp() { return this.#s.time; }
  initEvent(type, bubbles = false, cancelable = false) {
    need(1, arguments, "initEvent' on 'Event");
    const s = this.#s;
    if (s.dispatch) return;
    s.ready = true; s.stop = s.stopNow = s.canceled = false; s.trusted = false; s.target = null;
    s.type = str(type); s.bubbles = !!bubbles; s.cancelable = !!cancelable;
  }
}
constants(Event, { NONE: 0, CAPTURING_PHASE: 1, AT_TARGET: 2, BUBBLING_PHASE: 3 });
expose(Event);

// The other events differ only in their attributes, so a table makes them.
const valuesOf = e => { const s = stateOf(e); return s.v ??= create(null); };
const eventClasses = { Event };
// How a pen leans can be told in two ways, and each gives the other.
const lean = (v, d) => {
  const quarter = Math.PI / 2, one = Math.PI / 180, knows = d.tiltX !== undefined || d.tiltY !== undefined, asks = d.altitudeAngle !== undefined || d.azimuthAngle !== undefined;
  if (d.altitudeAngle === undefined) v.altitudeAngle = quarter;
  if (knows && !asks) {
    const { tiltX: x, tiltY: y } = v, tx = x * one, ty = y * one;
    v.azimuthAngle = !x ? y > 0 ? quarter : y < 0 ? 3 * quarter : 0 : !y ? x < 0 ? Math.PI : 0 : Math.abs(x) === 90 || Math.abs(y) === 90 ? 0 : (Math.atan2(Math.tan(ty), Math.tan(tx)) + 4 * quarter) % (4 * quarter);
    v.altitudeAngle = Math.abs(x) === 90 || Math.abs(y) === 90 ? 0 : !x ? quarter - Math.abs(ty) : !y ? quarter - Math.abs(tx) : Math.atan(1 / Math.sqrt(Math.tan(tx) ** 2 + Math.tan(ty) ** 2));
  } else if (asks && !knows) {
    const a = v.azimuthAngle, h = v.altitudeAngle; let x, y;
    if (h === 0) { const near = (p, q) => Math.abs(p - q) < 1e-9, c = near(a % quarter, 0); x = c && (near(a, quarter) || near(a, 3 * quarter)) ? 0 : a < quarter || a > 3 * quarter ? quarter : -quarter; y = c && (near(a, 0) || near(a, 2 * quarter) || near(a, 4 * quarter)) ? 0 : a < 2 * quarter ? quarter : -quarter; }
    else { const t = Math.tan(h); x = Math.atan(Math.cos(a) / t); y = Math.atan(Math.sin(a) / t); }
    v.tiltX = Math.round(x / one) || 0; v.tiltY = Math.round(y / one) || 0;
  }
};
for (const line of DATA.split('\n')) {
  if (!line) continue;
  const [name, parent] = line.split(' ', 2), defaults = JSON.parse(line.slice(name.length + parent.length + 2)), P = eventClasses[parent] ?? Event, names = keys(defaults);
  const C = { [name]: class extends P {
    constructor(type, init = undefined) {
      super(...arguments);
      const v = valuesOf(this), d = init ?? {};
      for (const k of names) {
        const given = d[k], standard = defaults[k];
        if (k === 'elapsedTime' && given !== undefined && !Number.isFinite(+given)) throw type(`Failed to construct '${name}': The provided double value is non-finite.`);
        if (given === undefined) v[k] = standard;
        else if (typeof standard === 'number') { const n = +given; if (n !== n && k !== 'deltaX') v[k] = 0; else v[k] = n; }
        else if (typeof standard === 'boolean') v[k] = !!given;
        else if (typeof standard === 'string') v[k] = str(given);
        else v[k] = given;
      }
      if ('ctrlKey' in v) v.modifiers = keys(d).filter(k => k.startsWith('modifier') && d[k]).map(k => k.slice(8));
      if (name === 'PointerEvent') lean(v, d);
      if (name === 'InputEvent') v.targetRanges = [...d.targetRanges ?? []];
      if ('relatedTarget' in v && v.relatedTarget) stateOf(this).related = v.relatedTarget;
    }
  } }[name];
  for (const k of names) defineProperty(C.prototype, k, { get: { get() { const v = stateOf(this).v; return k === 'relatedTarget' ? stateOf(this).related : v ? v[k] ?? (k in v ? v[k] : defaults[k]) : defaults[k]; } }.get, enumerable: true, configurable: true });
  eventClasses[name] = expose(C);
}
const legacy = (name, method, names) => {
  if (!eventClasses[name]) return;
  mix(proto(name), { [method](first, ...rest) {
    const args = arguments.length ? [first, ...rest] : [];
    need(1, args, `${method}' on '${name}`);
    if (stateOf(this).dispatch) return;
    this.initEvent(args[0], args[1], args[2]);
    const v = valuesOf(this);
    names.forEach((k, i) => { const a = args[i + 3]; if (k === 'relatedTarget') stateOf(this).related = a ?? null; else if (k) v[k] = a === undefined ? k === 'view' || k === 'detail' && name === 'CustomEvent' ? null : typeof v[k] === 'boolean' ? false : typeof v[k] === 'string' ? '' : 0 : a; });
  } });
};
legacy('CustomEvent', 'initCustomEvent', ['detail']);
legacy('UIEvent', 'initUIEvent', ['view', 'detail']);
legacy('MouseEvent', 'initMouseEvent', ['view', 'detail', 'screenX', 'screenY', 'clientX', 'clientY', 'ctrlKey', 'altKey', 'shiftKey', 'metaKey', 'button', 'relatedTarget']);
legacy('KeyboardEvent', 'initKeyboardEvent', ['view', 'key', 'location', 'ctrlKey', 'altKey', 'shiftKey', 'metaKey']);
legacy('CompositionEvent', 'initCompositionEvent', ['view', 'data']);
legacy('MessageEvent', 'initMessageEvent', ['data', 'origin', 'lastEventId', 'source', 'ports']);
legacy('StorageEvent', 'initStorageEvent', ['key', 'oldValue', 'newValue', 'url', 'storageArea']);
constants(G.MouseEvent ?? Event, {});
if (G.WheelEvent) constants(WheelEvent, { DOM_DELTA_PIXEL: 0, DOM_DELTA_LINE: 1, DOM_DELTA_PAGE: 2 });
if (G.KeyboardEvent) constants(KeyboardEvent, { DOM_KEY_LOCATION_STANDARD: 0, DOM_KEY_LOCATION_LEFT: 1, DOM_KEY_LOCATION_RIGHT: 2, DOM_KEY_LOCATION_NUMPAD: 3 });
if (G.MouseEvent) {
  const modifiers = { getModifierState(key) { const v = valuesOf(this); switch (str(key)) { case 'Control': return !!v.ctrlKey; case 'Shift': return !!v.shiftKey; case 'Alt': return !!v.altKey; case 'Meta': return !!v.metaKey; default: return !!v.modifiers?.includes(str(key)); } } };
  mix(MouseEvent.prototype, modifiers);
  mix(KeyboardEvent.prototype, modifiers);
  mix(MouseEvent.prototype, { get x() { return valuesOf(this).clientX; }, get y() { return valuesOf(this).clientY; },
    get pageX() { return valuesOf(this).clientX + G.scrollX; }, get pageY() { return valuesOf(this).clientY + G.scrollY; },
    get offsetX() { return offset(this)[0]; }, get offsetY() { return offset(this)[1]; }, get layerX() { return offset(this)[2] ?? this.pageX; }, get layerY() { return offset(this)[3] ?? this.pageY; } });
  const offset = e => { const t = stateOf(e).target, v = valuesOf(e); if (v.pointerId === -1 && e.isTrusted) return [0, 0]; return t && is(t, 'Element') ? H.offsetIn(t, v.clientX, v.clientY) : [v.clientX, v.clientY]; };
}
if (G.PointerEvent) mix(PointerEvent.prototype, { getCoalescedEvents() { return valuesOf(this).coalescedEvents ?? []; }, getPredictedEvents() { return valuesOf(this).predictedEvents ?? []; } });
if (G.UIEvent) mix(UIEvent.prototype, { get which() { const v = valuesOf(this); return v.which || (v.keyCode ?? (v.button !== undefined ? v.button + 1 : 0)); } });
if (G.InputEvent) mix(InputEvent.prototype, { getTargetRanges() { return valuesOf(this).targetRanges ?? []; } });
if (G.BeforeUnloadEvent) defineProperty(BeforeUnloadEvent.prototype, 'returnValue', { get() { return valuesOf(this).returnValue ?? ''; }, set(v) { valuesOf(this).returnValue = str(v); }, enumerable: true, configurable: true });

// ---- EventTarget ----

const listenersOf = (target, make) => { const x = extra(target, make); return x && (x.l ?? (make ? x.l = create(null) : undefined)); };
const heardAnything = t => { syncHandlers(t); const all = listenersOf(t); return !!all && keys(all).some(x => all[x].length); };
const passiveByDefault = new Set(['touchstart', 'touchmove', 'wheel', 'mousewheel']);
const heard = new Set();
const blocks = new Set(['touchstart', 'touchmove', 'wheel', 'mousewheel']);
function hear(t, name) { if (!heard.has(name)) { heard.add(name); H.listening(name); } }

// A media query lives as long as somebody listens to it, even when the page did not keep it.
const heardQueries = new Set();
function keepQuery(t) { if (is(t, 'MediaQueryList')) heardQueries.add(t); }
function addListener(target, name, callback, options) {
  if (options.signal?.aborted || callback == null) return;
  const all = listenersOf(target, true), list = all[name] ??= [];
  for (const l of list) if (l.f === callback && l.capture === options.capture) return;
  const passive = options.passive ?? (passiveByDefault.has(name) && H.isTop(target));
  const l = { f: callback, capture: options.capture, once: options.once, passive, gone: false, handler: false };
  // A dispatch that runs goes over the old list.
  all[name] = [...list, l];
  if (!passive && blocks.has(name)) H.blocks(target);
  hear(target, name); keepQuery(target);
  if (options.signal) onAbort(options.signal, () => removeListener(target, name, l));
}
function removeListener(target, name, l) {
  const all = listenersOf(target), list = all?.[name];
  if (!list) return;
  l.gone = true;
  all[name] = list.filter(x => x !== l);
  if (heardQueries.size && !all[name].length && heardQueries.has(target) && !keys(all).some(x => all[x].length)) heardQueries.delete(target);
}
function flatten(options) { return typeof options === 'object' && options !== null || typeof options === 'function' ? !!options.capture : !!options; }
const targetOf = t => { t ??= G; if (!is(t, 'EventTarget')) throw type('Illegal invocation'); return t; };

mix(proto('EventTarget'), {
  addEventListener(name, callback, options) {
    const t = targetOf(this);
    need(2, arguments, "addEventListener' on 'EventTarget");
    name = str(name);
    if (callback != null && !isObject(callback)) throw type("Failed to execute 'addEventListener' on 'EventTarget': parameter 2 is not of type 'Object'.");
    const o = { capture: flatten(options), once: false, passive: null, signal: null };
    if (isObject(options)) {
      o.once = !!options.once;
      if (options.passive !== undefined) o.passive = !!options.passive;
      if (options.signal !== undefined) { if (!isSignal(options.signal)) throw type("Failed to execute 'addEventListener' on 'EventTarget': member signal is not of type AbortSignal."); o.signal = options.signal; }
    }
    syncHandlers(t);
    addListener(t, name, callback, o);
  },
  removeEventListener(name, callback, options) {
    const t = targetOf(this);
    need(2, arguments, "removeEventListener' on 'EventTarget");
    const capture = flatten(options), l = listenersOf(t)?.[name = str(name)]?.find(l => l.f === callback && l.capture === capture && !l.handler);
    if (l) removeListener(t, name, l);
  },
  dispatchEvent(event) {
    const t = targetOf(this);
    need(1, arguments, "dispatchEvent' on 'EventTarget");
    if (!isEvent(event)) throw type("Failed to execute 'dispatchEvent' on 'EventTarget': parameter 1 is not of type 'Event'.");
    const s = stateOf(event);
    if (s.dispatch || !s.ready) throw err('InvalidStateError', 'The event is already being dispatched.');
    s.trusted = false;
    return dispatch(t, event);
  },
});

let fromHost = 0;
function innerInvoke(event, s, target, phase, name) {
  const list = listenersOf(target)?.[name];
  if (!list || !list.length) return false;
  let found = false;
  for (const l of list) {
    if (l.gone) continue;
    if (phase === 1 && !l.capture || phase === 3 && l.capture) continue;
    if (s.phase === 2 && (phase === 1) !== l.capture) continue;
    found = true;
    if (l.once) removeListener(target, name, l);
    const before = currentEvent;
    if (!s.inShadow) currentEvent = event;
    if (l.passive) s.passive = true;
    try {
      if (l.handler) runHandler(l, event, s, target, name);
      else if (typeof l.f === 'function') apply(l.f, target, [event]);
      else { const f = l.f.handleEvent; if (typeof f !== 'function') throw type('The listener has no handleEvent function.'); apply(f, l.f, [event]); }
    } catch (e) { thrown++; reportTo(realmOf(l.f) ?? G, e); }
    s.passive = false;
    currentEvent = before;
    if (fromHost === 1) H.checkpoint();
    if (s.stopNow) return found;
  }
  return found;
}
const prefixed = { animationend: 'webkitAnimationEnd', animationiteration: 'webkitAnimationIteration', animationstart: 'webkitAnimationStart', transitionend: 'webkitTransitionEnd' };
function invokeAt(event, s, path, i, phase) {
  s.target = s.targets[i >> 2];
  s.related = path[i + 2];
  if (s.stop) return;
  const target = path[i];
  s.current = target;
  s.inShadow = !!(path[i + 3] & 16);
  if (path[i + 3] & 4) syncHandlers(target);
  const found = innerInvoke(event, s, target, phase, s.type);
  if (!found && s.trusted && prefixed[s.type]) { const old = s.type; s.type = prefixed[old]; innerInvoke(event, s, target, phase, s.type); s.type = old; }
}
if (G.MediaQueryList) mix(MediaQueryList.prototype, {
  addListener(callback) { if (callback != null) this.addEventListener('change', callback); },
  removeListener(callback) { if (callback != null) this.removeEventListener('change', callback); },
});
// How many listeners have thrown something.
let thrown = 0;
// `parents` are the things that an event of a database goes through on its way.
function dispatch(target, event, override, parents) {
  const s = stateOf(event);
  s.dispatch = true;
  const isNode = is(target, 'Node'), related = s.related;
  const path = isNode ? H.path(target, s.composed, related, s.type === 'load') : [target, target, related, target === G ? 4 : 0];
  if (parents) for (const p of parents) push.call(path, p, null, null, 0);
  let activation = null, before = 0;
  if (path !== null) {
    s.path = path;
    s.node = isNode ? target : null;
    if (isNode && s.type === 'click' && event instanceof MouseEvent) { activation = H.activationTarget(target, s.bubbles); if (activation) before = H.preActivate(activation); }
    if (override) path[1] = override;
    const targets = s.targets = [];
    for (let i = 0, t = null; i < path.length; i += 4) { if (path[i + 1] !== null) t = path[i + 1]; targets.push(t); }
    for (let i = path.length - 4; i >= 0; i -= 4) { s.phase = path[i + 1] !== null ? 2 : 1; invokeAt(event, s, path, i, 1); }
    for (let i = 0; i < path.length; i += 4) {
      if (path[i + 1] !== null) s.phase = 2; else { if (!s.bubbles) continue; s.phase = 3; }
      invokeAt(event, s, path, i, 3);
    }
    const clear = path.length > 0 && path.some((x, i) => i % 4 === 3 && x & 8);
    s.phase = 0; s.current = null; s.path = null; s.targets = null; s.node = null; s.inShadow = false;
    if (clear) { s.target = null; s.related = null; } else s.related = related;
  }
  s.dispatch = s.stop = s.stopNow = false;
  if (activation) H.activate(activation, before, s.canceled, event);
  return !s.canceled;
}
function fireAt(target, event, trusted = true) { stateOf(event).trusted = trusted; return dispatch(target, event); }
const simple = (target, name, init) => fireAt(target, new Event(name, init));
defineProperty(G, 'event', { get() { return currentEvent; }, set(v) { defineProperty(G, 'event', { value: v, writable: true, configurable: true, enumerable: true }); }, enumerable: true, configurable: true });

// ---- on... attributes ----

// Takes over what the attributes of the page said since the last time.
function syncHandlers(target) {
  const changed = is(target, 'Element') || target === G ? H.handlers(target) : null;
  if (changed) for (let i = 0; i < changed.length; i += 2) setHandler(target, changed[i], changed[i + 1] === null ? null : { source: changed[i + 1] });
}
function setHandler(target, name, value) {
  const x = extra(target, true), type = name.slice(2), all = x.h ??= create(null), old = all[name];
  if (value === null) { if (old) { removeListener(target, type, old); delete all[name]; } return; }
  if (old) { old.value = value; return; }
  const lists = listenersOf(target, true), l = all[name] = { f: G, capture: false, once: false, passive: false, gone: false, handler: true, value };
  lists[type] = [...lists[type] ?? [], l];
  if (blocks.has(type)) H.blocks(target);
  hear(target, type); keepQuery(target);
}
// The content security policy can forbid to make code from text. What the page wrote in attributes has rules of its own.
let ours = 0, evalGuard = false;
function guardEval(on) { if (on === evalGuard) return; evalGuard = on; T.guard(on ? code => { if (ours) { ours = 0; return true; } if (!H.allowsEval(code)) throw new EvalError("Refused to evaluate a string as JavaScript because 'unsafe-eval' is not an allowed source of script in the content security policy of the page."); return true; } : undefined); }
function compile(target, name, l) {
  const { source } = l.value;
  if (source === undefined) return l.value;
  let f = null;
  if (H.allowsInline(target, source)) {
    const element = target === G ? null : target, args = target === G && name === 'onerror' ? 'event, source, lineno, colno, error' : 'event';
    try {
      ours = 1;
      const make = (0, eval)(`(function(d, f, e) { with (d) { with (f) { with (e) { return function ${name}(${args}) {\n${source}\n}; } } } })`);
      f = make(element ? element.ownerDocument : {}, element?.form ?? {}, element ?? {});
    } catch (e) { report(e); } finally { ours = 0; }
  }
  l.value = f ?? { source: undefined, dead: true };
  if (!f) l.value = null;
  return f;
}
function runHandler(l, event, s, target, name) {
  const f = compile(target, 'on' + name, l);
  if (typeof f !== 'function') return;
  let r;
  if (name === 'error' && target === G && event instanceof ErrorEvent) {
    r = apply(f, target, [event.message, event.filename, event.lineno, event.colno, event.error]);
    if (r === true) s.canceled = true;
    return;
  }
  r = apply(f, target, [event]);
  if (name === 'beforeunload') { if (r != null) { s.canceled = true; if (event.returnValue === '') event.returnValue = r; } } else if (r === false && s.cancelable) s.canceled = true;
}
function handler(target, name, value) {
  // <body> speaks for the window.
  if (is(target, 'HTMLBodyElement') || is(target, 'HTMLFrameSetElement')) if (H.belongsToWindow(name)) { syncHandlers(target); target = G; }
  syncHandlers(target);
  if (arguments.length > 2) { setHandler(target, name, isObject(value) ? value : null); return; }
  const l = extra(target)?.h?.[name];
  return l ? compile(target, name, l) : null;
}
hooks((message, name) => name === 'QuotaExceededError' ? new QuotaExceededError(message) : new DOMException(message, name), handler);

// ---- Errors that nobody caught ----

let reporting = false;
function place(error) {
  const stack = isObject(error) && typeof error.stack === 'string' ? error.stack : '', m = /\(?([^\s(]+?):(\d+)(?::(\d+))?\)?\s*$/m.exec(stack);
  return m ? [m[1], +m[2], +(m[3] ?? 0)] : [H.scriptAddress(), 0, 0];
}
function describe(error) {
  try { if (error instanceof Error || error instanceof DOMException) return `Uncaught ${error.name}: ${error.message}`; return `Uncaught ${typeof error === 'symbol' ? error.toString() : error}`; } catch { return 'Uncaught exception'; }
}
// Where an error goes that nobody caught. A worker tells the page that made it.
let uncaught = (message, filename, lineno, colno, stack) => H.uncaught(message, filename, lineno, stack);
function report(error) {
  const message = describe(error), [filename, lineno, colno] = place(error);
  let handled = false;
  if (!reporting) {
    reporting = true;
    try { handled = !fireAt(G, new ErrorEvent('error', { message, filename, lineno, colno, error, cancelable: true })); } finally { reporting = false; }
  }
  if (!handled) uncaught(message, filename, lineno, colno, isObject(error) && typeof error.stack === 'string' ? error.stack : '');
}
const reporters = (() => { const m = H.shared(); if (!m.has('reporters')) m.set('reporters', new WeakMap()); return m.get('reporters'); })();
function reportTo(global, error) { const f = global === G ? report : reporters.get(global); (f ?? report)(error); }
mix(G, { reportError(e) { need(1, arguments, 'reportError'); report(e); } });

// ---- AbortController ----

let signalState, isSignal;
let makingSignal = false;
const AbortSignalBase = G.EventTarget;
class AbortSignal extends AbortSignalBase {
  #s = { aborted: false, reason: undefined, steps: [], sources: null, dependents: null };
  static { signalState = s => s.#s; isSignal = s => isObject(s) && #s in s; }
  constructor() { if (!makingSignal) throw type('Illegal constructor'); super(); }
  static abort(reason = err('AbortError', 'signal is aborted without reason')) { const s = newSignal(); signalState(s).aborted = true; signalState(s).reason = reason; return s; }
  static timeout(ms) { need(1, arguments, "timeout' on 'AbortSignal"); const s = newSignal(); setTimeout(() => abortSignal(s, err('TimeoutError', 'signal timed out')), ms); return s; }
  static any(signals) { return anySignal([...signals]); }
  get aborted() { return this.#s.aborted; }
  get reason() { return this.#s.reason; }
  throwIfAborted() { if (this.#s.aborted) throw this.#s.reason; }
  get onabort() { return handler(this, 'onabort'); }
  set onabort(v) { handler(this, 'onabort', v); }
}
expose(AbortSignal);
function newSignal() { makingSignal = true; try { return new AbortSignal(); } finally { makingSignal = false; } }
function anySignal(signals) {
  for (const s of signals) if (!isSignal(s)) throw type("Failed to execute 'any' on 'AbortSignal': Failed to convert value to 'AbortSignal'.");
  const r = newSignal(), done = signals.find(s => s.aborted);
  if (done) { signalState(r).aborted = true; signalState(r).reason = done.reason; return r; }
  for (const s of signals) for (const source of signalState(s).sources ?? [s]) { (signalState(source).dependents ??= []).push(r); (signalState(r).sources ??= []).push(source); }
  signalState(r).sources ??= [];
  return r;
}
function abortSignal(signal, reason) {
  const s = signalState(signal);
  if (s.aborted) return;
  s.aborted = true;
  s.reason = reason;
  const others = (s.dependents ?? []).filter(d => !signalState(d).aborted);
  for (const d of others) { signalState(d).aborted = true; signalState(d).reason = reason; }
  for (const x of [signal, ...others]) { const steps = signalState(x).steps; signalState(x).steps = []; for (const f of steps) f(); simple(x, 'abort'); }
}
function onAbort(signal, f) { const s = signalState(signal); if (s.aborted) f(); else s.steps.push(f); return () => { s.steps = s.steps.filter(x => x !== f); }; }
class AbortController {
  #signal = newSignal();
  get signal() { return this.#signal; }
  abort(reason = err('AbortError', 'signal is aborted without reason')) { abortSignal(this.#signal, reason); }
}
expose(AbortController);

// ---- Timers and frames ----

const timers = new Map();
let nesting = 0;
function timer(f, delay, args, repeat) {
  if (typeof f !== 'function') { f = str(f); if (evalGuard && !H.allowsEval(f)) return 0; }
  delay = delay | 0;
  if (delay < 0) delay = 0;
  if (nesting >= 5 && delay < 4) delay = 4;
  const id = H.startTimer(delay, repeat);
  timers.set(id, { f, args, repeat, level: nesting + 1 });
  return id;
}
const runCode = code => { ours = 1; try { (0, eval)(code); } finally { ours = 0; } };
mix(G, {
  setTimeout(handler, timeout, ...args) { need(1, arguments, 'setTimeout'); return timer(handler, timeout, args, false); },
  setInterval(handler, timeout, ...args) { need(1, arguments, 'setInterval'); return timer(handler, timeout, args, true); },
  clearTimeout(id) { id = id | 0; if (timers.delete(id)) H.stopTimer(id); },
  clearInterval(id) { id = id | 0; if (timers.delete(id)) H.stopTimer(id); },
  queueMicrotask(callback) { need(1, arguments, 'queueMicrotask'); if (typeof callback !== 'function') throw type("Failed to execute 'queueMicrotask': parameter 1 is not of type 'Function'."); microtask(() => { try { callback(); } catch (e) { reportTo(realmOf(callback) ?? G, e); } }); },
});
const resolved = Promise.resolve(), then = Promise.prototype.then;
const microtask = f => { apply(then, resolved, [f]); };
function runTimer(id) {
  const t = timers.get(id);
  if (!t) return;
  if (!t.repeat) timers.delete(id);
  nesting = t.level++;
  try { if (typeof t.f === 'string') runCode(t.f); else apply(t.f, G, t.args); } catch (e) { report(e); }
  nesting = 0;
}
let frames = new Map(), frameId = 0, idles = new Map();
if (H.isWindow()) mix(G, {
  requestAnimationFrame(callback) {
    need(1, arguments, 'requestAnimationFrame');
    if (typeof callback !== 'function') throw type("Failed to execute 'requestAnimationFrame' on 'Window': parameter 1 is not of type 'Function'.");
    frames.set(++frameId, callback); H.wantFrame(); return frameId;
  },
  cancelAnimationFrame(id) { frames.delete(id | 0); },
  requestIdleCallback(callback, options) {
    need(1, arguments, 'requestIdleCallback');
    if (typeof callback !== 'function') throw type("Failed to execute 'requestIdleCallback' on 'Window': parameter 1 is not of type 'Function'.");
    const id = ++frameId; idles.set(id, callback); H.wantIdle(id, options?.timeout ?? 0); return id;
  },
  cancelIdleCallback(id) { idles.delete(id | 0); },
});
function runFrame(time) { const list = frames; frames = new Map(); for (const [id, f] of list) { if (list.has(id)) try { f.call(G, time); } catch (e) { report(e); } } }
// A callback that is cancelled by an earlier one of the same frame must not run, so the cancel looks in both maps.
{ const cancel = G.cancelAnimationFrame; let running = null; const run = runFrame; runFrame = time => { running = frames; run(time); running = null; }; if (cancel) mix(G, { cancelAnimationFrame(id) { frames.delete(id | 0); running?.delete(id | 0); } }); }
class IdleDeadline { #end; #late; constructor(key, end, late) { if (key !== H) throw type('Illegal constructor'); this.#end = end; this.#late = late; } timeRemaining() { return Math.max(0, this.#end - now()); } get didTimeout() { return this.#late; } }
expose(IdleDeadline);
function runIdle(id, late) { const f = idles.get(id); if (!f) return; idles.delete(id); try { f.call(G, new IdleDeadline(H, now() + 30, late)); } catch (e) { report(e); } }

// ---- MutationObserver ----

class MutationRecord {
  #r;
  constructor(key, r) { if (key !== H) throw type('Illegal constructor'); this.#r = r; }
  get type() { return this.#r[0]; }
  get target() { return this.#r[1]; }
  get addedNodes() { return this.#r[2] ??= H.nodeList(); }
  get removedNodes() { return this.#r[3] ??= H.nodeList(); }
  get previousSibling() { return this.#r[4]; }
  get nextSibling() { return this.#r[5]; }
  get attributeName() { return this.#r[6]; }
  get attributeNamespace() { return this.#r[7]; }
  get oldValue() { return this.#r[8]; }
}
expose(MutationRecord);
const observers = new Map();
const records = o => { const flat = H.takeRecords(o); const out = []; for (let i = 0; i < flat.length; i += 9) out.push(new MutationRecord(H, flat.slice(i, i + 9))); return out; };
class MutationObserver {
  #id; #f;
  constructor(callback) {
    if (typeof callback !== 'function') throw type("Failed to construct 'MutationObserver': parameter 1 is not of type 'Function'.");
    this.#id = H.newObserver(); this.#f = callback;
  }
  observe(target, options) {
    if (!is(target, 'Node')) throw type("Failed to execute 'observe' on 'MutationObserver': parameter 1 is not of type 'Node'.");
    const o = dictionary(options, "observe' on 'MutationObserver"), filter = o.attributeFilter === undefined ? null : [...o.attributeFilter].map(str);
    let attributes = o.attributes, data = o.characterData;
    if (attributes === undefined && (o.attributeOldValue !== undefined || filter)) attributes = true;
    if (data === undefined && o.characterDataOldValue !== undefined) data = true;
    if (!o.childList && !attributes && !data) throw type("Failed to execute 'observe' on 'MutationObserver': The options object must set at least one of 'attributes', 'characterData', or 'childList' to true.");
    if (o.attributeOldValue && !attributes || filter && !attributes || o.characterDataOldValue && !data) throw type("Failed to execute 'observe' on 'MutationObserver': The options object may only ask for old values of what it observes.");
    observers.set(this.#id, [this, this.#f]);
    H.observe(this.#id, target, (o.childList ? 1 : 0) | (attributes ? 2 : 0) | (data ? 4 : 0) | (o.subtree ? 8 : 0) | (o.attributeOldValue ? 16 : 0) | (o.characterDataOldValue ? 32 : 0), filter);
  }
  disconnect() { H.disconnect(this.#id); observers.delete(this.#id); }
  takeRecords() { return records(this.#id); }
}
expose(MutationObserver);
function notifyObservers() {
  microtask(() => {
    const { ids, slots } = { ids: H.observersWithRecords(), slots: H.changedSlots() };
    for (const id of ids) { const o = observers.get(id), list = records(id); if (o && list.length) try { o[1].call(o[0], list, o[0]); } catch (e) { report(e); } }
    for (const slot of slots) simple(slot, 'slotchange', { bubbles: true });
  });
}

// ---- NodeIterator and TreeWalker ----

const ACCEPT = 1, REJECT = 2, SKIP = 3;
if (G.NodeFilter) constants(NodeFilter, {});
class Filter {
  constructor(whatToShow, filter) { this.show = whatToShow >>> 0; this.filter = filter; this.active = false; }
  test(node) {
    if (this.active) throw err('InvalidStateError', 'The filter is already running.');
    if (!((1 << node.nodeType - 1) & this.show)) return SKIP;
    if (this.filter === null) return ACCEPT;
    this.active = true;
    try { const f = this.filter; return (typeof f === 'function' ? f.call(undefined, node) : callFilter(f, node)) & 0xffff; } finally { this.active = false; }
  }
}
const callFilter = (f, node) => { const g = f.acceptNode; if (typeof g !== 'function') throw type('The filter has no acceptNode function.'); return g.call(f, node); };
let inWalker = false;
class TreeWalker {
  #root; #f; #current;
  constructor(key, root, f) { if (key !== H) throw type('Illegal constructor'); this.#root = root; this.#f = f; this.#current = root; }
  get root() { return this.#root; }
  get whatToShow() { return this.#f.show; }
  get filter() { return this.#f.filter; }
  get currentNode() { return this.#current; }
  set currentNode(n) { if (!is(n, 'Node')) throw type("Failed to set the 'currentNode' property on 'TreeWalker': The provided value is not of type 'Node'."); this.#current = n; }
  parentNode() {
    let n = this.#current;
    while (n && n !== this.#root) { n = n.parentNode; if (n && this.#f.test(n) === ACCEPT) return this.#current = n; }
    return null;
  }
  #children(first) {
    let n = first ? this.#current.firstChild : this.#current.lastChild;
    while (n) {
      const r = this.#f.test(n);
      if (r === ACCEPT) return this.#current = n;
      if (r === SKIP) { const c = first ? n.firstChild : n.lastChild; if (c) { n = c; continue; } }
      while (n) { const s = first ? n.nextSibling : n.previousSibling; if (s) { n = s; break; } const p = n.parentNode; if (!p || p === this.#root || p === this.#current) return null; n = p; }
    }
    return null;
  }
  firstChild() { return this.#children(true); }
  lastChild() { return this.#children(false); }
  #siblings(next) {
    let n = this.#current;
    if (n === this.#root) return null;
    for (;;) {
      let s = next ? n.nextSibling : n.previousSibling;
      while (s) { n = s; const r = this.#f.test(n); if (r === ACCEPT) return this.#current = n; s = next ? n.firstChild : n.lastChild; if (r === REJECT || !s) s = next ? n.nextSibling : n.previousSibling; }
      n = n.parentNode;
      if (!n || n === this.#root || this.#f.test(n) === ACCEPT) return null;
    }
  }
  nextSibling() { return this.#siblings(true); }
  previousSibling() { return this.#siblings(false); }
  previousNode() {
    let n = this.#current;
    while (n !== this.#root) {
      let s = n.previousSibling;
      while (s) { n = s; let r = this.#f.test(n); while (r !== REJECT && n.lastChild) { n = n.lastChild; r = this.#f.test(n); } if (r === ACCEPT) return this.#current = n; s = n.previousSibling; }
      if (n === this.#root) return null;
      const p = n.parentNode;
      if (!p) return null;
      n = p;
      if (this.#f.test(n) === ACCEPT) return this.#current = n;
    }
    return null;
  }
  nextNode() {
    let n = this.#current, r = ACCEPT;
    for (;;) {
      while (r !== REJECT && n.firstChild) { n = n.firstChild; r = this.#f.test(n); if (r === ACCEPT) return this.#current = n; }
      let s = null, t = n;
      while (t) { if (t === this.#root) return null; s = t.nextSibling; if (s) { n = s; break; } t = t.parentNode; }
      if (!s) return null;
      r = this.#f.test(n);
      if (r === ACCEPT) return this.#current = n;
    }
  }
}
expose(TreeWalker);
class NodeIterator {
  #root; #f; #i;
  constructor(key, root, f) { if (key !== H) throw type('Illegal constructor'); this.#root = root; this.#f = f; this.#i = H.newIterator(root); }
  get root() { return this.#root; }
  get whatToShow() { return this.#f.show; }
  get filter() { return this.#f.filter; }
  get referenceNode() { return H.iteratorNode(this.#i); }
  get pointerBeforeReferenceNode() { return H.iteratorBefore(this.#i); }
  #go(next) {
    let n = H.iteratorNode(this.#i), before = H.iteratorBefore(this.#i);
    for (;;) {
      if (next) { if (!before) { n = H.after(n, this.#root); if (!n) return null; } before = false; } else { if (before) { n = H.before(n, this.#root); if (!n) return null; } before = true; }
      if (this.#f.test(n) === ACCEPT) break;
    }
    H.setIterator(this.#i, n, before);
    return n;
  }
  nextNode() { return this.#go(true); }
  previousNode() { return this.#go(false); }
  detach() {}
}
expose(NodeIterator);
const filterOf = f => { if (f === undefined || f === null) return null; if (!isObject(f)) throw type('The filter is not an object.'); return f; };
if (G.Document) mix(Document.prototype, {
  createTreeWalker(root, whatToShow = 0xffffffff, filter = null) { need(1, arguments, "createTreeWalker' on 'Document"); if (!is(root, 'Node')) throw type("Failed to execute 'createTreeWalker' on 'Document': parameter 1 is not of type 'Node'."); return new TreeWalker(H, root, new Filter(whatToShow, filterOf(filter))); },
  createNodeIterator(root, whatToShow = 0xffffffff, filter = null) { need(1, arguments, "createNodeIterator' on 'Document"); if (!is(root, 'Node')) throw type("Failed to execute 'createNodeIterator' on 'Document': parameter 1 is not of type 'Node'."); return new NodeIterator(H, root, new Filter(whatToShow, filterOf(filter))); },
  createEvent(name) {
    need(1, arguments, "createEvent' on 'Document");
    const n = str(name).toLowerCase(), C = { beforeunloadevent: 'BeforeUnloadEvent', compositionevent: 'CompositionEvent', customevent: 'CustomEvent', devicemotionevent: 'DeviceMotionEvent', deviceorientationevent: 'DeviceOrientationEvent',
      dragevent: 'DragEvent', event: 'Event', events: 'Event', focusevent: 'FocusEvent', hashchangeevent: 'HashChangeEvent', htmlevents: 'Event', keyboardevent: 'KeyboardEvent', messageevent: 'MessageEvent',
      mouseevent: 'MouseEvent', mouseevents: 'MouseEvent', storageevent: 'StorageEvent', svgevents: 'Event', textevent: 'TextEvent', touchevent: 'TouchEvent', uievent: 'UIEvent', uievents: 'UIEvent' }[n];
    if (!C || !eventClasses[C]) throw err('NotSupportedError', `The provided event type ('${name}') is invalid.`);
    const e = new eventClasses[C]('');
    stateOf(e).ready = false;
    return e;
  },
});

// ---- Live lists of the page can be walked with for-of; pairs come from the classes below. ----

function pairs(C, entries, name = C.name) {
  const IteratorPrototype = getPrototypeOf(getPrototypeOf([][iterator]()));
  const P = create(IteratorPrototype), states = new WeakMap();
  mix(P, { next() { const s = states.get(this); if (!s) throw type('Illegal invocation'); const list = entries(s.of); if (s.i >= list.length) return { value: undefined, done: true }; const [k, v] = list[s.i++]; return { value: s.kind === 0 ? [k, v] : s.kind === 1 ? k : v, done: false }; } });
  defineProperty(P, Symbol.toStringTag, { value: `${name} Iterator`, configurable: true });
  const make = (of, kind) => { entries(of); const it = create(P); states.set(it, { of, i: 0, kind }); return it; };
  mix(C.prototype, {
    entries() { return make(this, 0); }, keys() { return make(this, 1); }, values() { return make(this, 2); },
    forEach(f, self) { if (typeof f !== 'function') throw type(`Failed to execute 'forEach' on '${name}': parameter 1 is not of type 'Function'.`); for (let i = 0, l; i < (l = entries(this)).length; i++) f.call(self, l[i][1], l[i][0], this); },
  });
  defineProperty(C.prototype, iterator, { value: C.prototype.entries, writable: true, configurable: true });
}

// ---- What Kotlin calls ----

const out = {
  // Fires an event for the engine. `init` is an object with the attributes.
  fire(target, name, kind, init) {
    fromHost++;
    try { return fireAt(target, new (eventClasses[kind] ?? Event)(name, init ?? {})); } finally { fromHost--; }
  },
  guardEval,
  // The window is closed. Its document stays the same for whoever still has the window.
  keep(d) { T.extra(G, true).document = d; },
  // Where the script is that runs now: address, line and column.
  place() { for (const l of (new Error().stack ?? '').split('\n')) { const m = /\(?((?:https?|app|blob|data|about):[^\s]*?):(\d+)(?::(\d+))?\)?$/.exec(l); if (m) return m[1] + '\n' + m[2] + '\n' + (m[3] ?? 0); } return ''; },
  timer: runTimer, frame: time => runFrame(time), idle: runIdle, report, notifyObservers,
};
reporters.set(G, report);
