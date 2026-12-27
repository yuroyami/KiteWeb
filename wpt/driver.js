// The fingers, mouse and keys of testdriver.js, for the runners WptTest and HostWptTest. Kotlin answers `kite.hand` with messages of a view,
// and `kite.read` with what a screen reader hears.
{
  let kite = self.kite; try { kite ??= top.kite; } catch {}
  const i = self.test_driver_internal;
  if (kite && i) {
    i.in_automation = true;
    const wait = ms => new Promise(r => setTimeout(r, ms));
    const settle = async () => { await new Promise(r => { requestAnimationFrame(r); setTimeout(r, 100); }); await wait(0); };
    let mods = 0, clicks = 0, last = [0, -1e9, -1e9, -1];
    const at = new Map();
    const hand = async (...all) => { if (all.length) await kite.hand(all.map(m => m.join('\t'))); };
    // From the window of the test to that of the page.
    const out = (w, x, y) => { while (w !== w.top) { const f = w.frameElement; if (!f) break; const r = f.getBoundingClientRect(), s = f.ownerDocument.defaultView.getComputedStyle(f); x += r.left + f.clientLeft + parseFloat(s.paddingLeft); y += r.top + f.clientTop + parseFloat(s.paddingTop); w = w.parent; } return [x, y]; };
    const middle = e => { const r = e.getClientRects()[0] ?? e.getBoundingClientRect(), w = e.ownerDocument.defaultView; const l = Math.max(0, r.left), t = Math.max(0, r.top), ri = Math.min(w.innerWidth, r.right), b = Math.min(w.innerHeight, r.bottom); return [w, (l + ri) / 2, (t + b) / 2]; };
    const named = { '\uE003': ['Backspace', 'Backspace', 8], '\uE004': ['Tab', 'Tab', 9], '\uE006': ['Enter', 'Enter', 13], '\uE007': ['Enter', 'Enter', 13], '\uE008': ['Shift', 'ShiftLeft', 16, 1], '\uE009': ['Control', 'ControlLeft', 17, 2], '\uE00A': ['Alt', 'AltLeft', 18, 4],
      '\uE00C': ['Escape', 'Escape', 27], '\uE00D': [' ', 'Space', 32], '\uE00E': ['PageUp', 'PageUp', 33], '\uE00F': ['PageDown', 'PageDown', 34], '\uE010': ['End', 'End', 35], '\uE011': ['Home', 'Home', 36], '\uE012': ['ArrowLeft', 'ArrowLeft', 37], '\uE013': ['ArrowUp', 'ArrowUp', 38], '\uE014': ['ArrowRight', 'ArrowRight', 39], '\uE015': ['ArrowDown', 'ArrowDown', 40],
      '\uE016': ['Insert', 'Insert', 45], '\uE017': ['Delete', 'Delete', 46], '\uE03D': ['Meta', 'MetaLeft', 91, 8], '\uE050': ['Shift', 'ShiftRight', 16, 1], '\uE051': ['Control', 'ControlRight', 17, 2], '\uE052': ['Alt', 'AltRight', 18, 4], '\uE053': ['Meta', 'MetaRight', 92, 8], '\t': ['Tab', 'Tab', 9], '\n': ['Enter', 'Enter', 13], '\r': ['Enter', 'Enter', 13] };
    for (let n = 1; n <= 12; n++) named[String.fromCharCode(0xE030 + n)] = ['F' + n, 'F' + n, 111 + n];
    const key = (down, c) => {
      const n = named[c];
      if (n) { if (n[3]) mods = down ? mods | n[3] : mods & ~n[3]; return ['k', down, n[0], n[1], n[2], mods, n[0] === ' ' && down ? ' ' : '']; }
      const u = c.toUpperCase(), code = /^[A-Z]$/.test(u) ? 'Key' + u : /^[0-9]$/.test(c) ? 'Digit' + c : c === ' ' ? 'Space' : '';
      const k = mods & 1 ? u : c;
      return ['k', down, k, code, code ? u.charCodeAt(0) : 0, mods, down && !(mods & 14) ? k : ''];
    };
    const count = (x, y, b) => { const now = performance.now(); clicks = now - last[0] < 500 && Math.hypot(x - last[1], y - last[2]) < 5 && b === last[3] ? clicks + 1 : 1; last = [now, x, y, b]; return clicks; };
    i.click = async (e, c) => { const [x, y] = out(e.ownerDocument.defaultView, c.x, c.y); const n = count(x, y, 0); await hand(['p', 'move', 1, 'mouse', x, y, 0, 0, 0, mods, 0]); await hand(['p', 'down', 1, 'mouse', x, y, 0, 1, 0.5, mods, n]); await hand(['p', 'up', 1, 'mouse', x, y, 0, 0, 0, mods, n]); await settle(); };
    i.send_keys = async (e, keys) => {
      if (e.ownerDocument.activeElement !== e && !e.contains(e.ownerDocument.activeElement)) e.focus?.();
      if (e.type === 'file') throw new Error('Files cannot be given here.');
      for (const c of keys) { await hand(key(true, c)); if (!named[c]?.[3]) await hand(key(false, c)); }
      const m = mods; for (const [c, n] of Object.entries(named)) if (n[3] && m & n[3] && keys.includes(c)) await hand(key(false, c));
      await settle();
    };
    // A wheel that nobody took scrolls the box under it, as the view does.
    const wheel = async (w, x, y, dx, dy) => {
      let taken = false; const see = e => { taken ||= e.defaultPrevented; }; w.addEventListener('wheel', see, { passive: true });
      await hand(['w', ...out(w, x, y), dx, dy, mods]); w.removeEventListener('wheel', see);
      if (taken) return;
      let e = w.document.elementFromPoint(x, y); while (e?.shadowRoot?.elementFromPoint(x, y) && e.shadowRoot.elementFromPoint(x, y) !== e) e = e.shadowRoot.elementFromPoint(x, y);
      for (; e; e = e.assignedSlot ?? e.parentElement ?? e.getRootNode().host) {
        const s = w.getComputedStyle(e), root = e === w.document.scrollingElement;
        const mx = root || /auto|scroll/.test(s.overflowX), my = root || /auto|scroll/.test(s.overflowY); if (!mx && !my) continue;
        const a = e.scrollLeft, b = e.scrollTop; e.scrollBy({ left: mx ? dx : 0, top: my ? dy : 0, behavior: 'instant' }); if (e.scrollLeft !== a || e.scrollTop !== b) return;
        if (dx && s.overscrollBehaviorX !== 'auto' || dy && s.overscrollBehaviorY !== 'auto') return;
      }
      if (w !== w.parent && w.frameElement) { const r = w.frameElement.getBoundingClientRect(); w.parent.scrollBy({ left: dx, top: dy, behavior: 'instant' }); }
    };
    i.action_sequence = async (sources, context) => {
      const w = context ?? self, most = Math.max(0, ...sources.map(s => s.actions.length));
      for (let t = 0; t < most; t++) {
        let time = 0;
        for (const s of sources) {
          const a = s.actions[t]; if (!a) continue; time = Math.max(time, a.duration ?? 0);
          const id = s.type + s.id; const p = at.get(id) ?? { x: 0, y: 0, buttons: 0, moved: false, n: 0, id: 1 }; at.set(id, p);
          const kind = s.parameters?.pointerType ?? 'mouse'; if (kind !== 'mouse' && p.id === 1) p.id = 2 + [...at.keys()].indexOf(id);
          let win = w, x, y;
          const place = () => { if (a.origin === 'pointer') { x = p.x + (a.x ?? 0); y = p.y + (a.y ?? 0); } else if (a.origin && typeof a.origin === 'object') { const [ew, mx, my] = middle(a.origin); win = ew; x = mx + (a.x ?? 0); y = my + (a.y ?? 0); } else { x = a.x ?? 0; y = a.y ?? 0; } };
          const tell = (k, b, pressure, n) => hand(['p', k, p.id, kind, ...out(p.win ?? w, p.x, p.y), b, p.buttons, pressure, mods, n]);
          if (a.type === 'pointerMove') { place(); if (p.buttons && Math.hypot(x - p.x, y - p.y) > 3) p.moved = true; p.x = x; p.y = y; p.win = win; if (kind !== 'touch' || p.buttons) await tell('move', 0, p.buttons ? 0.5 : 0, 0); }
          else if (a.type === 'pointerDown') { const b = a.button ?? 0; p.buttons |= [1, 4, 2, 8, 16][b]; p.moved = false; p.n = count(p.x, p.y, b); await tell('down', b, 0.5, p.n); }
          else if (a.type === 'pointerUp') { const b = a.button ?? 0; p.buttons &= ~[1, 4, 2, 8, 16][b]; await tell('up', b, 0, kind !== 'mouse' && p.moved ? 0 : p.n); }
          else if (a.type === 'keyDown' || a.type === 'keyUp') await hand(key(a.type === 'keyDown', a.value));
          else if (a.type === 'scroll') { place(); await wheel(win, x, y, a.deltaX ?? 0, a.deltaY ?? 0); }
        }
        await wait(Math.min(time, 1000)); await settle();
      }
    };
    let asked = 0;
    const ask = async (e, what) => { const k = String(++asked); e.setAttribute('data-kite-asked', k); try { return await kite.read([k, what]); } finally { e.removeAttribute('data-kite-asked'); } };
    if (kite.read) { i.get_computed_role = e => ask(e, 'role'); i.get_computed_label = e => ask(e, 'name'); }
    if (kite.clearCookies) {
      const facts = async () => (await kite.cookieFacts()).map(c => ({ ...c, secure: c.secure === 'true', httpOnly: c.httpOnly === 'true', expiry: c.expiry === null ? undefined : +c.expiry }));
      i.delete_all_cookies = async () => { await kite.clearCookies(); }; i.get_all_cookies = facts; i.get_named_cookie = async n => (await facts()).find(c => c.name === n);
    }
  }
}
