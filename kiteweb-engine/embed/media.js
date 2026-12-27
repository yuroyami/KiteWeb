// The script side of videos and sounds: promises of play(), lists of times and captions. `Medias` in Kotlin has the state.
if (G.HTMLMediaElement) {
  const M = HTMLMediaElement.prototype, isMedia = v => is(v, 'HTMLMediaElement');
  const self = (v, name) => { if (!isMedia(v)) throw type(`Failed to execute '${name}' on 'HTMLMediaElement': Illegal invocation`); return v; };
  let making = false;
  const make = (C, ...a) => { making = true; try { return new C(...a); } finally { making = false; } };
  const guard = () => { if (!making) throw type('Illegal constructor'); };

  // ---- Times ----

  class TimeRanges {
    #t;
    constructor(t) { guard(); this.#t = t; }
    get length() { return this.#t.length >> 1; }
    #at(i, side, name, n) {
      if (n < 1) throw type(`Failed to execute '${name}' on 'TimeRanges': 1 argument required, but only 0 present.`);
      i >>>= 0;
      if (i >= this.length) throw err('IndexSizeError', `Failed to execute '${name}' on 'TimeRanges': The index provided (${i}) is greater than or equal to the maximum bound (${this.length}).`);
      return this.#t[i * 2 + side];
    }
    start(index) { return this.#at(index, 0, 'start', arguments.length); }
    end(index) { return this.#at(index, 1, 'end', arguments.length); }
  }
  expose(TimeRanges);
  const ranges = (e, n) => make(TimeRanges, H.mediaRanges(e, n));

  // ---- play() ----

  const waiting = new WeakMap(), batches = new Map();
  let batch = 0;
  const reasons = { NotSupportedError: 'The element has no supported sources.', NotAllowedError: "play() failed because the user didn't interact with the document first." };
  out.mediaTake = e => { const l = waiting.get(e); if (!l?.length) return -1; waiting.delete(e); batches.set(++batch, l); return batch; };
  out.mediaSettle = (id, name, message) => { const l = batches.get(id); batches.delete(id); if (l) for (const [yes, no] of l) name ? no(err(name, message)) : yes(); };
  const streams = new WeakMap(), objectUrls = new WeakMap();
  const isStream = v => ['MediaStream', 'MediaSource', 'Blob', 'MediaSourceHandle'].some(n => G[n] && v instanceof G[n]);
  mix(M, {
    play() {
      if (!isMedia(this)) return Promise.reject(type("Failed to execute 'play' on 'HTMLMediaElement': Illegal invocation"));
      return new Promise((yes, no) => {
        const l = waiting.get(this) ?? []; l.push([yes, no]); waiting.set(this, l);
        const error = H.mediaPlay(this);
        if (error) { l.splice(l.findIndex(p => p[0] === yes), 1); no(err(error, reasons[error])); }
      });
    },
    get buffered() { return ranges(self(this, 'buffered'), 0); },
    get played() { return ranges(self(this, 'played'), 1); },
    get seekable() { return ranges(self(this, 'seekable'), 2); },
    get srcObject() { return streams.get(self(this, 'srcObject')) ?? null; },
    set srcObject(v) {
      self(this, 'srcObject');
      if (v != null && !isStream(v)) throw type("Failed to set the 'srcObject' property on 'HTMLMediaElement': Failed to convert value to 'MediaStream'.");
      if (v == null) streams.delete(this); else streams.set(this, v);
      const u = objectUrls.get(this); if (u) { H.dropBlob(u); objectUrls.delete(this); }
      if (G.Blob && v instanceof Blob) objectUrls.set(this, URL.createObjectURL(v));
      H.mediaSource(this, v == null ? null : objectUrls.get(this) ?? '');
    },
    get textTracks() { return tracksOf(self(this, 'textTracks')).list; },
    addTextTrack(kind, label = '', language = '') {
      self(this, 'addTextTrack'); need(1, arguments, "addTextTrack' on 'HTMLMediaElement");
      if (!KINDS.includes(kind = str(kind))) throw type(`Failed to execute 'addTextTrack' on 'HTMLMediaElement': The provided value '${kind}' is not a valid enum value of type TextTrackKind.`);
      const t = make(TextTrack, { kind, label: str(label), language: str(language), id: '', mode: 'hidden', cues: [], media: this, state: 2, element: null });
      const s = tracksOf(this); s.added.push(t); numbers(this); came(this, t);
      return t;
    },
  });

  // ---- Captions ----

  const KINDS = ['subtitles', 'captions', 'descriptions', 'chapters', 'metadata'];
  const sets = new WeakMap(), inner = new WeakMap(), cueState = new WeakMap();
  const st = t => { const s = inner.get(t); if (!s) throw type('Illegal invocation'); return s; };
  // The lists are proxies, so that `list[0]` and `list.length` always show the present state.
  const proxies = new WeakMap();
  const index = k => typeof k === 'string' && /^(0|[1-9]\d*)$/.test(k);
  const live = (C, all) => {
    const target = make(C), get = () => all();
    const p = new Proxy(target, {
      get: (o, k) => index(k) ? get()[k] : Reflect.get(o, k, p),
      has: (o, k) => index(k) ? +k < get().length : Reflect.has(o, k),
      ownKeys: o => [...get().keys()].map(String).concat(Reflect.ownKeys(o)),
      getOwnPropertyDescriptor: (o, k) => index(k) ? +k < get().length ? { value: get()[k], writable: false, enumerable: true, configurable: true } : undefined : Reflect.getOwnPropertyDescriptor(o, k),
      set: (o, k, v) => index(k) ? false : Reflect.set(o, k, v),
      defineProperty: (o, k, d) => index(k) ? false : Reflect.defineProperty(o, k, d),
      deleteProperty: (o, k) => index(k) ? +k >= get().length : Reflect.deleteProperty(o, k),
    });
    proxies.set(p, get); proxies.set(target, get);
    return p;
  };
  const content = l => { const f = proxies.get(l); if (!f) throw type('Illegal invocation'); return f(); };

  class TextTrackCueList {
    constructor() { guard(); }
    get length() { return content(this).length; }
    getCueById(id) { need(1, arguments, "getCueById' on 'TextTrackCueList"); id = str(id); return id === '' ? null : content(this).find(c => c.id === id) ?? null; }
  }
  expose(TextTrackCueList);
  defineProperty(TextTrackCueList.prototype, iterator, { value: Array.prototype.values, writable: true, configurable: true });

  class TextTrack extends G.EventTarget {
    constructor(s) { guard(); super(); inner.set(this, s); s.track = this; s.active = []; s.all = live(TextTrackCueList, () => s.cues); s.now = live(TextTrackCueList, () => s.active); }
    get kind() { return st(this).kind; }
    get label() { return st(this).label; }
    get language() { return st(this).language; }
    get id() { return st(this).id; }
    get inBandMetadataTrackDispatchType() { st(this); return ''; }
    get mode() { return st(this).mode; }
    set mode(v) {
      const s = st(this); v = str(v);
      if (!['disabled', 'hidden', 'showing'].includes(v) || v === s.mode) return;
      s.mode = v;
      if (s.element && v !== 'disabled') load(s);
      if (s.media) { change(s.media); march(s.media); }
    }
    get cues() { const s = st(this); return s.mode === 'disabled' ? null : s.all; }
    get activeCues() { const s = st(this); return s.mode === 'disabled' ? null : s.now; }
    addCue(cue) {
      const s = st(this); need(1, arguments, "addCue' on 'TextTrack");
      const c = cueState.get(cue); if (!c) throw type("Failed to execute 'addCue' on 'TextTrack': parameter 1 is not of type 'TextTrackCue'.");
      if (c.track) c.track.removeCue(cue);
      c.track = this; put(s, cue);
      if (s.media) march(s.media);
    }
    removeCue(cue) {
      const s = st(this); need(1, arguments, "removeCue' on 'TextTrack");
      const c = cueState.get(cue); if (!c) throw type("Failed to execute 'removeCue' on 'TextTrack': parameter 1 is not of type 'TextTrackCue'.");
      const i = s.cues.indexOf(cue);
      if (i < 0) throw err('NotFoundError', "Failed to execute 'removeCue' on 'TextTrack': The specified cue is not listed in the TextTrack's list of cues.");
      s.cues.splice(i, 1); c.track = null;
      if (c.active) { c.active = false; s.active = s.active.filter(x => x !== cue); if (s.media) march(s.media); }
    }
  }
  expose(TextTrack);
  onProperties(TextTrack, ['cuechange']);
  // By the start, and the longer one first.
  function put(s, cue) {
    const a = cueState.get(cue); let i = s.cues.length;
    while (i > 0) { const b = cueState.get(s.cues[i - 1]); if (b.start < a.start || b.start === a.start && b.end >= a.end) break; i--; }
    s.cues.splice(i, 0, cue);
  }

  class TextTrackList extends G.EventTarget {
    constructor() { guard(); super(); }
    get length() { return content(this).length; }
    getTrackById(id) { need(1, arguments, "getTrackById' on 'TextTrackList"); id = str(id); return content(this).find(t => t.id === id) ?? null; }
  }
  expose(TextTrackList);
  onProperties(TextTrackList, ['change', 'addtrack', 'removetrack']);
  defineProperty(TextTrackList.prototype, iterator, { value: Array.prototype.values, writable: true, configurable: true });

  const number = (v, what) => { v = +v; if (!Number.isFinite(v)) throw type(`Failed to set the '${what}' property: The provided double value is non-finite.`); return v; };
  const endOf = v => { v = +v; if (Number.isNaN(v) || v === -Infinity) throw type("Failed to set the 'endTime' property on 'TextTrackCue': The provided value is not a valid end time."); return v; };
  const cs = c => { const s = cueState.get(c); if (!s) throw type('Illegal invocation'); return s; };
  const moved = c => { const s = cs(c); if (s.track) { const t = st(s.track); t.cues.splice(t.cues.indexOf(c), 1); put(t, c); if (t.media) march(t.media); } };
  class TextTrackCue extends G.EventTarget {
    constructor(start, end) { guard(); super(); cueState.set(this, { start, end, id: '', pause: false, track: null, active: false }); }
    get track() { return cs(this).track; }
    get id() { return cs(this).id; }
    set id(v) { cs(this).id = str(v); }
    get startTime() { return cs(this).start; }
    set startTime(v) { cs(this).start = number(v, 'startTime'); moved(this); }
    get endTime() { return cs(this).end; }
    set endTime(v) { cs(this).end = endOf(v); moved(this); }
    get pauseOnExit() { return cs(this).pause; }
    set pauseOnExit(v) { cs(this).pause = !!v; }
  }
  expose(TextTrackCue);
  onProperties(TextTrackCue, ['enter', 'exit']);

  const oneOf = (list, v, old) => list.includes(v = str(v)) ? v : old;
  const share = (v, what) => { v = number(v, what); if (v < 0 || v > 100) throw err('IndexSizeError', `Failed to set the '${what}' property: The value provided (${v}) is outside the range [0, 100].`); return v; };
  class VTTCue extends TextTrackCue {
    constructor(startTime, endTime, text) {
      need(3, arguments, 'VTTCue');
      const a = number(startTime, 'startTime'), b = endOf(endTime), t = str(text);
      making = true; try { super(a, b); } finally { making = false; }
      assign(cs(this), { text: t, region: null, vertical: '', snap: true, line: 'auto', lineAlign: 'start', position: 'auto', positionAlign: 'auto', size: 100, align: 'center' });
    }
    get region() { return cs(this).region; }
    set region(v) { if (v !== null && !(v instanceof VTTRegion)) throw type("Failed to set the 'region' property on 'VTTCue': Failed to convert value to 'VTTRegion'."); cs(this).region = v; }
    get vertical() { return cs(this).vertical; }
    set vertical(v) { const s = cs(this); s.vertical = oneOf(['', 'rl', 'lr'], v, s.vertical); }
    get snapToLines() { return cs(this).snap; }
    set snapToLines(v) { cs(this).snap = !!v; }
    get line() { return cs(this).line; }
    set line(v) { cs(this).line = v === 'auto' ? v : number(v, 'line'); }
    get lineAlign() { return cs(this).lineAlign; }
    set lineAlign(v) { const s = cs(this); s.lineAlign = oneOf(['start', 'center', 'end'], v, s.lineAlign); }
    get position() { return cs(this).position; }
    set position(v) { cs(this).position = v === 'auto' ? v : share(v, 'position'); }
    get positionAlign() { return cs(this).positionAlign; }
    set positionAlign(v) { const s = cs(this); s.positionAlign = oneOf(['line-left', 'center', 'line-right', 'auto'], v, s.positionAlign); }
    get size() { return cs(this).size; }
    set size(v) { cs(this).size = share(v, 'size'); }
    get align() { return cs(this).align; }
    set align(v) { const s = cs(this); s.align = oneOf(['start', 'center', 'end', 'left', 'right'], v, s.align); }
    get text() { return cs(this).text; }
    set text(v) { const s = cs(this); s.text = str(v); if (s.active) tellCaptions(st(s.track).media); }
    getCueAsHTML() { return fragment(cs(this).text); }
  }
  expose(VTTCue);

  class VTTRegion {
    #v = { id: '', width: 100, lines: 3, regionAnchorX: 0, regionAnchorY: 100, viewportAnchorX: 0, viewportAnchorY: 100, scroll: '' };
    get id() { return this.#v.id; } set id(v) { this.#v.id = str(v); }
    get width() { return this.#v.width; } set width(v) { this.#v.width = share(v, 'width'); }
    get lines() { return this.#v.lines; } set lines(v) { this.#v.lines = v >>> 0; }
    get regionAnchorX() { return this.#v.regionAnchorX; } set regionAnchorX(v) { this.#v.regionAnchorX = share(v, 'regionAnchorX'); }
    get regionAnchorY() { return this.#v.regionAnchorY; } set regionAnchorY(v) { this.#v.regionAnchorY = share(v, 'regionAnchorY'); }
    get viewportAnchorX() { return this.#v.viewportAnchorX; } set viewportAnchorX(v) { this.#v.viewportAnchorX = share(v, 'viewportAnchorX'); }
    get viewportAnchorY() { return this.#v.viewportAnchorY; } set viewportAnchorY(v) { this.#v.viewportAnchorY = share(v, 'viewportAnchorY'); }
    get scroll() { return this.#v.scroll; } set scroll(v) { this.#v.scroll = oneOf(['', 'up'], v, this.#v.scroll); }
  }
  expose(VTTRegion);

  // ---- WebVTT ----

  const time = /^(?:(\d+):)?([0-5]\d):([0-5]\d)\.(\d{3})/;
  const seconds = m => (m[1] ? +m[1] * 3600 : 0) + +m[2] * 60 + +m[3] + +m[4] / 1000;
  const percent = v => { const m = /^(\d+(?:\.\d+)?)%$/.exec(v); return m && +m[1] <= 100 ? +m[1] : null; };
  function settings(c, text, regions) {
    for (const part of text.split(/[ \t\f\r\n]+/)) {
      const i = part.indexOf(':'); if (i < 1 || i === part.length - 1) continue;
      const k = part.slice(0, i), v = part.slice(i + 1), [a, b] = [v.split(',')[0], v.includes(',') ? v.slice(v.indexOf(',') + 1) : null];
      if (k === 'region') c.region = regions.get(v) ?? c.region;
      else if (k === 'vertical') { if (v === 'rl' || v === 'lr') c.vertical = v; }
      else if (k === 'line') {
        if (b !== null && !['start', 'center', 'end'].includes(b)) continue;
        const p = a.endsWith('%') ? percent(a) : /^-?\d+(\.\d+)?$/.test(a) ? +a : null;
        if (p === null) continue;
        c.line = p + 0; c.snap = !a.endsWith('%'); if (b !== null) c.lineAlign = b;
      } else if (k === 'position') {
        if (b !== null && !['line-left', 'center', 'line-right'].includes(b)) continue;
        const p = percent(a); if (p === null) continue;
        c.position = p; if (b !== null) c.positionAlign = b;
      } else if (k === 'size') { const p = percent(v); if (p !== null) c.size = p; }
      else if (k === 'align') { if (['start', 'center', 'end', 'left', 'right'].includes(v)) c.align = v; }
    }
    if (c.region && (c.vertical !== '' || c.size !== 100 || c.line !== 'auto')) c.region = null;
  }
  function region(lines) {
    const r = new VTTRegion();
    for (const part of lines.join(' ').split(/[ \t\f]+/)) {
      const i = part.indexOf(':'); if (i < 1 || i === part.length - 1) continue;
      const k = part.slice(0, i), v = part.slice(i + 1);
      if (k === 'id') r.id = v;
      else if (k === 'width') { const p = percent(v); if (p !== null) r.width = p; }
      else if (k === 'lines') { if (/^\d+$/.test(v)) r.lines = +v; }
      else if (k === 'regionanchor' || k === 'viewportanchor') {
        const [x, y] = v.split(',').map(percent); if (x == null || y == null) continue;
        const n = k === 'regionanchor' ? 'regionAnchor' : 'viewportAnchor'; r[n + 'X'] = x; r[n + 'Y'] = y;
      } else if (k === 'scroll') { if (v === 'up') r.scroll = 'up'; }
    }
    return r;
  }
  /** The cues of a file, or null when it is no WebVTT. */
  function parse(text) {
    text = text.replace(/\0/g, '\uFFFD').replace(/\r\n?/g, '\n');
    if (text[0] === '\uFEFF') text = text.slice(1);
    if (!/^WEBVTT(?:[ \t\n]|$)/.test(text)) return null;
    const lines = text.split('\n'), cues = [], regions = new Map();
    let i = 1, inHead = true;
    if (lines[i] !== undefined && lines[i] !== '') i = block(i, true);
    while (i < lines.length) { while (i < lines.length && lines[i] === '') i++; if (i < lines.length) i = block(i, false); }
    return cues;
    function block(i, head) {
      let count = 0, cue = null, buffer = [], kind = '', sawArrow = false;
      const from = i;
      for (; i < lines.length; ) {
        const line = lines[i]; count++;
        if (line.includes('-->')) {
          if (!head && (count === 1 || count === 2 && !sawArrow)) {
            sawArrow = true;
            const c = timings(line);
            if (c) { cue = c; if (count === 2) cs(c).id = buffer[0]; buffer = []; inHead = false; } else { cue = null; buffer = []; kind = 'bad'; }
            i++; continue;
          }
          break;
        }
        if (line === '') break;
        if (!head && count === 2 && !cue) {
          if (inHead && /^STYLE[ \t\f]*$/.test(buffer[0] ?? '')) kind = 'style';
          else if (inHead && /^REGION[ \t\f]*$/.test(buffer[0] ?? '')) { kind = 'region'; buffer = []; }
        }
        buffer.push(line); i++;
      }
      if (cue) { cs(cue).text = buffer.join('\n'); cues.push(cue); } else if (kind === 'region') { const r = region(buffer); regions.set(r.id, r); }
      return i === from && !head ? i + 1 : i;
    }
    function timings(line) {
      let t = line.replace(/^[ \t\f]+/, ''); const a = time.exec(t); if (!a) return null;
      t = t.slice(a[0].length).replace(/^[ \t\f]+/, ''); if (!t.startsWith('-->')) return null;
      t = t.slice(3).replace(/^[ \t\f]+/, ''); const b = time.exec(t); if (!b) return null;
      const rest = t.slice(b[0].length);
      const c = new VTTCue(seconds(a), seconds(b), ''); settings(cs(c), rest, regions); return c;
    }
  }
  const TAGS = { c: 'span', i: 'i', b: 'b', u: 'u', ruby: 'ruby', rt: 'rt', v: 'span', lang: 'span' };
  const unescape = s => { const t = document.createElement('textarea'); t.innerHTML = s.replace(/</g, '&lt;'); return t.value; };
  /** The text of a cue as nodes. */
  function fragment(text) {
    const root = document.createDocumentFragment(), stack = [{ node: root, name: '' }], languages = [];
    const top = () => stack[stack.length - 1];
    for (const m of text.matchAll(/<([^>]*)(?:>|$)|[^<]+/g)) {
      if (m[1] === undefined) { top().node.append(unescape(m[0])); continue; }
      const tag = m[1];
      if (tag[0] === '/') {
        const n = tag.slice(1);
        if (n === top().name && n) { if (n === 'lang') languages.pop(); stack.pop(); } else if (n === 'ruby' && top().name === 'rt') { stack.pop(); stack.pop(); }
        continue;
      }
      const t = time.exec(tag);
      if (t && t[0].length === tag.length) { top().node.append(document.createProcessingInstruction('timestamp', `${(t[1] ?? '0').padStart(2, '0')}:${t[2]}:${t[3]}.${t[4]}`)); continue; }
      const p = /^([^ \t\n\f.]*)((?:\.[^ \t\n\f.]*)*)(?:[ \t\n\f]+([^]*))?$/.exec(tag); if (!p || !TAGS[p[1]] || p[1] === 'rt' && top().name !== 'ruby') continue;
      const e = document.createElement(TAGS[p[1]]), classes = p[2].split('.').filter(Boolean), note = p[3] === undefined ? '' : unescape(p[3]).replace(/[ \t\n\f]+/g, ' ').trim();
      if (p[1] === 'lang') languages.push(note);
      if (classes.length) e.className = classes.join(' ');
      if (p[1] === 'v') e.title = note;
      if (languages.length && languages[languages.length - 1]) e.lang = languages[languages.length - 1];
      top().node.append(e); stack.push({ node: e, name: p[1] });
    }
    return root;
  }

  // ---- Tracks of an element ----

  function tracksOf(e) {
    let s = sets.get(e);
    if (!s) {
      s = { elements: [], added: [], list: null, changing: false, last: 0, timer: 0 };
      sets.set(e, s);
      // A proxy is no target of events, so this list gets its numbers as properties of its own.
      s.list = make(TextTrackList); proxies.set(s.list, () => [...s.elements, ...s.added]);
    }
    return s;
  }
  function numbers(e) { const l = tracksOf(e).list, all = content(l); let i = 0; for (; i < all.length; i++) defineProperty(l, i, { value: all[i], writable: false, enumerable: true, configurable: true }); while (i in l) delete l[i++]; }
  const came = (e, t) => task(() => fireAt(tracksOf(e).list, new TrackEvent('addtrack', { track: t })));
  function change(e) { const s = tracksOf(e); if (s.changing) return; s.changing = true; task(() => { s.changing = false; fireAt(s.list, new Event('change')); }); }
  const byElement = new WeakMap();
  const kindOfTrack = e => { const k = e.getAttribute('kind')?.toLowerCase(); return k == null ? 'subtitles' : KINDS.includes(k) ? k : 'metadata'; };
  function trackOf(e) {
    let t = byElement.get(e);
    if (!t) { t = make(TextTrack, { get kind() { return kindOfTrack(e); }, get label() { return e.getAttribute('label') ?? ''; }, get language() { return e.getAttribute('srclang') ?? ''; }, get id() { return e.id; }, mode: 'disabled', cues: [], media: null, state: 0, element: e, url: null, run: 0 }); byElement.set(e, t); }
    return t;
  }
  mix(HTMLTrackElement.prototype, {
    get track() { if (!is(this, 'HTMLTrackElement')) throw type('Illegal invocation'); return trackOf(this); },
    get readyState() { if (!is(this, 'HTMLTrackElement')) throw type('Illegal invocation'); return st(trackOf(this)).state; },
    get kind() { return kindOfTrack(this); },
    set kind(v) { this.setAttribute('kind', v); },
  });
  function load(s) {
    const e = s.element, address = e.getAttribute('src');
    if (!s.media || s.mode === 'disabled' || s.url === address) return;
    const isFirst = s.url === null; s.url = address; const run = ++s.run;
    s.cues.length = 0; s.active = [];
    queueMicrotask(() => { if (run === s.run) s.state = 1; });
    task(async () => {
      if (run !== s.run) return;
      let cues = null;
      try {
        const cors = s.media.crossOrigin, url = address ? e.src : '';
        if (url) {
          const r = await fetchFile(url, { mode: cors === null ? 'same-origin' : 'cors', credentials: cors === 'use-credentials' ? 'include' : 'same-origin' });
          if (r.ok) cues = parse(await r.text());
        }
      } catch { }
      if (run !== s.run) return;
      if (cues) for (const c of cues) { cs(c).track = s.track; put(s, c); }
      task(() => { if (run !== s.run) return; s.state = cues ? 2 : 3; if (cues && s.media) march(s.media); fireAt(e, new Event(cues ? 'load' : 'error')); });
    });
  }
  const fetchFile = G.fetch;
  out.mediaTrack = (media, e, isHere) => {
    const s = tracksOf(media), t = trackOf(e), x = st(t);
    if (!isHere) { const i = s.elements.indexOf(t); if (i >= 0) { s.elements.splice(i, 1); numbers(media); x.media = null; task(() => fireAt(s.list, new TrackEvent('removetrack', { track: t }))); march(media); } return; }
    if (x.media === media) return;
    x.media = media;
    const all = [...media.children].filter(c => is(c, 'HTMLTrackElement'));
    s.elements.push(t); s.elements.sort((a, b) => all.indexOf(st(a).element) - all.indexOf(st(b).element)); numbers(media);
    came(media, t);
    // The automatic choice waits until the parser has read all attributes and neighbours.
    queueMicrotask(() => {
      if (x.media !== media || x.mode !== 'disabled') { if (x.media === media) load(x); return; }
      const words = x.kind === 'subtitles' || x.kind === 'captions';
      if (e.default && !(words && s.elements.some(o => o !== t && ['subtitles', 'captions'].includes(o.kind) && o.mode === 'showing'))) t.mode = words ? 'showing' : 'hidden';
    });
  };
  out.mediaTrackSource = e => { const s = st(trackOf(e)); if (s.media) { if (s.mode === 'disabled') { s.url = null; s.state = 0; } else { s.url = null; load(s); } } };
  out.mediaTracks = () => {};

  // ---- The march of the cues ----

  const plain = c => fragment(cs(c).text ?? '').textContent;
  function tellCaptions(e) {
    if (!e) return;
    const l = [...tracksOf(e).list].filter(t => t.mode === 'showing' && (t.kind === 'subtitles' || t.kind === 'captions'));
    const text = l.flatMap(t => st(t).active.map(plain)).join('\n'), s = tracksOf(e);
    if (text !== (s.told ?? '')) { s.told = text; H.mediaCaptions(e, text); }
  }
  function march(e, now = H.mediaPlace(e), runs = null, isSeek = false) {
    const s = tracksOf(e), all = [];
    clearTimeout(s.timer); s.timer = 0;
    if (runs !== null) s.runs = runs;
    if (e.readyState === 0) return;
    const before = s.last; s.last = now;
    let next = Infinity, pauses = false;
    for (const t of s.list) {
      const x = st(t); if (x.mode === 'disabled') { for (const c of x.active) cs(c).active = false; x.active = []; continue; }
      let isNew = false; const events = [];
      for (const c of [...x.cues]) {
        const k = cs(c), on = k.start <= now && k.end > now;
        // A short cue between two looks was there as well.
        const missed = !on && !k.active && !isSeek && s.runs && k.start > before && k.end <= now && before <= now;
        if (on && !k.active) events.push([k.start, 0, c]);
        if (!on && k.active) events.push([Math.max(k.end, k.start), 1, c]);
        if (missed) events.push([k.start, 0, c], [Math.max(k.end, k.start), 1, c]);
        if (!on && (k.active || missed) && k.pause && !isSeek) pauses = true;
        if (k.active !== on) { k.active = on; isNew = true; }
        if (missed) isNew = true;
        for (const at of [k.start, k.end]) if (at > now && at < next) next = at;
      }
      if (isNew) x.active = x.cues.filter(c => cs(c).active);
      if (events.length || isNew) { for (const v of events) all.push([...v, x]); all.push([Infinity, 2, null, x]); }
    }
    all.sort((a, b) => a[0] === b[0] ? a[1] - b[1] : a[0] - b[0]);
    if (all.length) {
      task(() => { for (const [, kind, cue, x] of all) { if (kind < 2) fireAt(cue, new Event(kind ? 'exit' : 'enter')); else { fireAt(x.track, new Event('cuechange')); if (x.element) fireAt(x.element, new Event('cuechange')); } } });
      tellCaptions(e);
    }
    if (pauses) e.pause();
    if (s.runs && next < Infinity) s.timer = setLater(() => march(e, H.mediaPlace(e)), Math.max(1, (next - now) * 1000 / (e.playbackRate || 1)));
  }
  const setLater = G.setTimeout, clearTimeout = G.clearTimeout;
  out.mediaTime = (e, now, runs, rate, isSeek) => { if (sets.has(e)) march(e, now, runs, isSeek); };
}
