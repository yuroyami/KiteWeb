// The third part of the prelude: points, matrices, pixels and canvases. It shares the closure of prelude.js and web.js.

// ---- Geometry ----

const num = v => +v;
class DOMPointReadOnly {
  #v;
  constructor(x = 0, y = 0, z = 0, w = 1) { this.#v = [num(x), num(y), num(z), num(w)]; }
  static { pointValues = p => p.#v; }
  get x() { return this.#v[0]; } get y() { return this.#v[1]; } get z() { return this.#v[2]; } get w() { return this.#v[3]; }
  static fromPoint(o) { return pointFrom(DOMPointReadOnly, o); }
  matrixTransform(m) { return new DOMPoint(...times4(matrixInit(m, 'matrixTransform').m, this.#v)); }
  toJSON() { return { x: this.x, y: this.y, z: this.z, w: this.w }; }
}
var pointValues;
class DOMPoint extends DOMPointReadOnly {
  get x() { return super.x; } set x(v) { pointValues(this)[0] = num(v); } get y() { return super.y; } set y(v) { pointValues(this)[1] = num(v); }
  get z() { return super.z; } set z(v) { pointValues(this)[2] = num(v); } get w() { return super.w; } set w(v) { pointValues(this)[3] = num(v); }
  static fromPoint(o) { return pointFrom(DOMPoint, o); }
}
const pointFrom = (C, o) => { o = dictionary(o, `fromPoint' on '${C.name}`); return new C(o.x === undefined ? 0 : o.x, o.y === undefined ? 0 : o.y, o.z === undefined ? 0 : o.z, o.w === undefined ? 1 : o.w); };
const times4 = (m, p) => [0, 1, 2, 3].map(r => m[r] * p[0] + m[4 + r] * p[1] + m[8 + r] * p[2] + m[12 + r] * p[3]);

const UNIT = () => [1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1];
const FLAT = [0, 1, 4, 5, 12, 13], DEEP = [2, 3, 6, 7, 8, 9, 10, 11, 14, 15];
const cells = []; for (let c = 1; c <= 4; c++) for (let r = 1; r <= 4; r++) cells.push(`m${c}${r}`);
const letters = ['a', 'b', 'c', 'd', 'e', 'f'];
// a then the same after b: the point goes through b first.
const product = (a, b) => { const r = new Array(16); for (let c = 0; c < 4; c++) for (let k = 0; k < 4; k++) { let s = 0; for (let i = 0; i < 4; i++) s += a[i * 4 + k] * b[c * 4 + i]; r[c * 4 + k] = s; } return r; };
const isFlat = m => DEEP.every(i => m[i] === (i === 10 || i === 15 ? 1 : 0));
const same = (a, b) => a === b || a !== a && b !== b;
// What a DOMMatrixInit says, as { m, flat }.
function matrixInit(o, what) {
  o = dictionary(o, what);
  if (matrixOf(o)) return { m: [...matrixOf(o).m], flat: matrixOf(o).flat };
  const m = UNIT();
  FLAT.forEach((at, i) => {
    const s = o[letters[i]], l = o[cells[at]];
    if (s !== undefined && l !== undefined && !same(+s, +l)) throw type(`Failed to execute '${what}': The '${letters[i]}' property should equal the '${cells[at]}' property.`);
    const v = l !== undefined ? l : s; if (v !== undefined) m[at] = +v;
  });
  let deep = false;
  for (const i of DEEP) { const v = o[cells[i]]; if (v !== undefined) { m[i] = +v; if (m[i] !== (i === 10 || i === 15 ? 1 : 0)) deep = true; } }
  if (o.is2D === true && deep) throw type(`Failed to execute '${what}': The is2D member is set to true but the input matrix is a 3d matrix.`);
  return { m, flat: o.is2D === undefined ? !deep : !!o.is2D };
}
const matrixData = new WeakMap(), matrixOf = o => matrixData.get(o);
const matrixNew = (C, m, flat) => { const r = new C(); matrixData.set(r, { m, flat }); return r; };
const turn = Math.PI / 180;
const rotation = (x, y, z, angle) => {
  const l = Math.hypot(x, y, z); if (l === 0) return UNIT();
  x /= l; y /= l; z /= l;
  const a = angle * turn, s = Math.sin(a), c = Math.cos(a), t = 1 - c;
  return [t * x * x + c, t * x * y + s * z, t * x * z - s * y, 0, t * x * y - s * z, t * y * y + c, t * y * z + s * x, 0, t * x * z + s * y, t * y * z - s * x, t * z * z + c, 0, 0, 0, 0, 1];
};
const moved = (x, y, z) => { const m = UNIT(); m[12] = x; m[13] = y; m[14] = z; return m; };
const sized = (x, y, z) => { const m = UNIT(); m[0] = x; m[5] = y; m[10] = z; return m; };
const inverse = m => {
  const a = Array.from({ length: 4 }, (_, r) => [0, 1, 2, 3].map(c => m[c * 4 + r]).concat([0, 1, 2, 3].map(c => c === r ? 1 : 0)));
  for (let c = 0; c < 4; c++) {
    let p = c; for (let r = c + 1; r < 4; r++) if (Math.abs(a[r][c]) > Math.abs(a[p][c])) p = r;
    if (!(Math.abs(a[p][c]) > 0) || !Number.isFinite(a[p][c])) return null;
    [a[c], a[p]] = [a[p], a[c]];
    const d = a[c][c]; for (let k = 0; k < 8; k++) a[c][k] /= d;
    for (let r = 0; r < 4; r++) if (r !== c) { const f = a[r][c]; if (f !== 0) for (let k = 0; k < 8; k++) a[r][k] -= f * a[c][k]; }
  }
  const o = new Array(16); for (let c = 0; c < 4; c++) for (let r = 0; r < 4; r++) o[c * 4 + r] = a[r][c + 4] + 0; return o;
};
// Every operation on the data itself. The members that make a new matrix run it on a copy.
const operations = {
  multiply(d, o) { const b = matrixInit(o, 'multiply'); d.m = product(d.m, b.m); d.flat &&= b.flat; },
  translate(d, x = 0, y = 0, z = 0) { d.m = product(d.m, moved(+x, +y, +z)); if (+z !== 0) d.flat = false; },
  scale(d, x = 1, y = x, z = 1, ox = 0, oy = 0, oz = 0) { x = +x; y = +y; z = +z; ox = +ox; oy = +oy; oz = +oz; d.m = product(product(product(d.m, moved(ox, oy, oz)), sized(x, y, z)), moved(-ox, -oy, -oz)); if (z !== 1 || oz !== 0) d.flat = false; },
  scale3d(d, s = 1, ox = 0, oy = 0, oz = 0) { operations.scale(d, s, s, s, ox, oy, oz); },
  rotate(d, x = 0, y, z) { x = +x; if (y === undefined && z === undefined) { z = x; x = 0; y = 0; } else { y = y === undefined ? 0 : +y; z = z === undefined ? 0 : +z; } if (x !== 0 || y !== 0) d.flat = false; d.m = product(d.m, rotation(0, 0, 1, z)); d.m = product(d.m, rotation(0, 1, 0, y)); d.m = product(d.m, rotation(1, 0, 0, x)); },
  rotateFromVector(d, x = 0, y = 0) { d.m = product(d.m, rotation(0, 0, 1, +x === 0 && +y === 0 ? 0 : Math.atan2(+y, +x) / turn)); },
  rotateAxisAngle(d, x = 0, y = 0, z = 0, a = 0) { if (+x !== 0 || +y !== 0) d.flat = false; d.m = product(d.m, rotation(+x, +y, +z, +a)); },
  skewX(d, a = 0) { const m = UNIT(); m[4] = Math.tan(a * turn); d.m = product(d.m, m); },
  skewY(d, a = 0) { const m = UNIT(); m[1] = Math.tan(a * turn); d.m = product(d.m, m); },
};
const parseMatrix = (text, what) => { const r = H.matrixText(str(text)); if (!r) throw err('SyntaxError', `Failed to ${what}: Failed to parse '${text}'.`); return { m: r.slice(0, 16), flat: !!r[16] }; };
const matrixList = (a, C) => {
  if (a.length === 6) { const m = UNIT(); FLAT.forEach((at, i) => { m[at] = +a[i]; }); return { m, flat: true }; }
  if (a.length === 16) return { m: Array.from(a, num), flat: false };
  throw type(`Failed to construct '${C.name}': The sequence must contain 6 elements for a 2D matrix or 16 elements for a 3D matrix.`);
};
class DOMMatrixReadOnly {
  constructor(init) {
    let d = { m: UNIT(), flat: true };
    if (init !== undefined) {
      if (isObject(init) && typeof init[iterator] === 'function') d = matrixList([...init], new.target);
      else { if (!H.isWindow()) throw type(`Failed to construct '${new.target.name}': Cannot use a string here.`); d = parseMatrix(init, `construct '${new.target.name}'`); }
    }
    matrixData.set(this, d);
  }
  static fromMatrix(o) { const d = matrixInit(o, `fromMatrix' on 'DOMMatrixReadOnly`); return matrixNew(DOMMatrixReadOnly, d.m, d.flat); }
  static fromFloat32Array(a) { if (!(a instanceof Float32Array)) throw type("parameter 1 is not of type 'Float32Array'."); return new DOMMatrixReadOnly(a); }
  static fromFloat64Array(a) { if (!(a instanceof Float64Array)) throw type("parameter 1 is not of type 'Float64Array'."); return new DOMMatrixReadOnly(a); }
  get is2D() { return matrixOf(this).flat; }
  get isIdentity() { return matrixOf(this).m.every((v, i) => v === (i % 5 === 0 ? 1 : 0)); }
  scaleNonUniform(x = 1, y = 1) { return this.scale(x, y); }
  flipX() { return this.multiply({ a: -1 }); }
  flipY() { return this.multiply({ d: -1 }); }
  inverse() { const d = matrixOf(this), i = inverse(d.m); return i ? matrixNew(DOMMatrix, i, d.flat) : matrixNew(DOMMatrix, new Array(16).fill(NaN), false); }
  transformPoint(p) { return new DOMPoint(...times4(matrixOf(this).m, pointValues(DOMPointReadOnly.fromPoint(p)))); }
  toFloat32Array() { return new Float32Array(matrixOf(this).m); }
  toFloat64Array() { return new Float64Array(matrixOf(this).m); }
  toString() {
    const d = matrixOf(this); if (d.m.some(v => !Number.isFinite(v))) throw err('InvalidStateError', "Failed to execute 'toString' on 'DOMMatrixReadOnly': DOMMatrix cannot be serialized with NaN or Infinity values.");
    return d.flat ? `matrix(${FLAT.map(i => d.m[i] + 0).join(', ')})` : `matrix3d(${d.m.map(v => v + 0).join(', ')})`;
  }
  toJSON() { const o = {}; for (const k of [...letters, ...cells, 'is2D', 'isIdentity']) o[k] = this[k]; return o; }
}
class DOMMatrix extends DOMMatrixReadOnly {
  static fromMatrix(o) { const d = matrixInit(o, `fromMatrix' on 'DOMMatrix`); return matrixNew(DOMMatrix, d.m, d.flat); }
  static fromFloat32Array(a) { return DOMMatrix.fromMatrix(DOMMatrixReadOnly.fromFloat32Array(a)); }
  static fromFloat64Array(a) { return DOMMatrix.fromMatrix(DOMMatrixReadOnly.fromFloat64Array(a)); }
  preMultiplySelf(o) { const d = matrixOf(this), b = matrixInit(o, "preMultiplySelf' on 'DOMMatrix"); d.m = product(b.m, d.m); d.flat &&= b.flat; return this; }
  invertSelf() { const d = matrixOf(this), i = inverse(d.m); if (i) d.m = i; else { d.m = new Array(16).fill(NaN); d.flat = false; } return this; }
  setMatrixValue(text) { need(1, arguments, "setMatrixValue' on 'DOMMatrix"); assign(matrixOf(this), parseMatrix(text, "execute 'setMatrixValue' on 'DOMMatrix'")); return this; }
}
for (const k in operations) {
  const f = operations[k];
  mix(DOMMatrixReadOnly.prototype, { [k](...a) { const d = matrixOf(this), c = { m: d.m, flat: d.flat }; f(c, ...a); return matrixNew(DOMMatrix, c.m, c.flat); } });
  mix(DOMMatrix.prototype, { [`${k}Self`](...a) { f(matrixOf(this), ...a); return this; } });
}
for (const [k, i] of [...letters.map((l, n) => [l, FLAT[n]]), ...cells.map((c, n) => [c, n])]) {
  const g = { get [k]() { return matrixOf(this).m[i]; } }, s = { get [k]() { return matrixOf(this).m[i]; }, set [k](v) { const d = matrixOf(this); d.m[i] = +v; if (DEEP.includes(i) && d.m[i] !== (i === 10 || i === 15 ? 1 : 0)) d.flat = false; } };
  mix(DOMMatrixReadOnly.prototype, g); mix(DOMMatrix.prototype, s);
}
class DOMQuad {
  #p;
  constructor(a, b, c, d) { this.#p = [a, b, c, d].map(p => DOMPoint.fromPoint(p)); }
  static fromRect(o) { const r = DOMRectReadOnly.fromRect(o), { x, y, width: w, height: h } = r; return new DOMQuad({ x, y }, { x: x + w, y }, { x: x + w, y: y + h }, { x, y: y + h }); }
  static fromQuad(o) { o = dictionary(o, "fromQuad' on 'DOMQuad"); return new DOMQuad(o.p1, o.p2, o.p3, o.p4); }
  get p1() { return this.#p[0]; } get p2() { return this.#p[1]; } get p3() { return this.#p[2]; } get p4() { return this.#p[3]; }
  getBounds() { const x = this.#p.map(p => p.x), y = this.#p.map(p => p.y), l = Math.min(...x), t = Math.min(...y); return new DOMRect(l, t, Math.max(...x) - l, Math.max(...y) - t); }
  toJSON() { return { p1: this.p1, p2: this.p2, p3: this.p3, p4: this.p4 }; }
}
for (const C of [DOMPointReadOnly, DOMPoint, DOMMatrixReadOnly, DOMMatrix, DOMQuad]) expose(C);
defineProperty(G, 'WebKitCSSMatrix', { value: DOMMatrix, writable: true, configurable: true });
defineProperty(G, 'SVGMatrix', { value: DOMMatrix, writable: true, configurable: true });
defineProperty(G, 'SVGPoint', { value: DOMPoint, writable: true, configurable: true });

// ---- Pixels ----

let imageDataOf;
const long = v => { v = Number(v); if (!Number.isFinite(v)) throw type('Value is outside the \'long\' value range.'); v = Math.trunc(v); if (v < -2147483648 || v > 2147483647) throw type('Value is outside the \'long\' value range.'); return v; };
class ImageData {
  #d; #w; #h; #s;
  static { imageDataOf = o => { if (!isObject(o) || !(#d in o)) return null; return { data: o.#d, w: o.#w, h: o.#h }; }; }
  constructor(a, b, c, o) {
    need(2, arguments, "ImageData");
    const what = "Failed to construct 'ImageData': ";
    if (isObject(a)) {
      if (!(a instanceof Uint8ClampedArray)) throw type(`${what}parameter 1 is not of type 'Uint8ClampedArray'.`);
      const w = b >>> 0;
      if (a.length === 0 || a.length % 4) throw err('InvalidStateError', `${what}The input data length is not a multiple of 4.`);
      if (w === 0 || a.length / 4 % w) throw err('IndexSizeError', `${what}The input data length is not a multiple of (4 * width).`);
      const h = a.length / 4 / w;
      if (c !== undefined && c >>> 0 !== h) throw err('IndexSizeError', `${what}The input data length is not equal to (4 * width * height).`);
      this.#d = a; this.#w = w; this.#h = h;
    } else {
      o = c; const w = a >>> 0, h = b >>> 0;
      if (w === 0 || h === 0) throw err('IndexSizeError', `${what}The source ${w === 0 ? 'width' : 'height'} is zero or not a number.`);
      if (w * h * 4 > 2147483647) throw new RangeError(`${what}Out of memory at ImageData creation`);
      this.#d = new Uint8ClampedArray(w * h * 4); this.#w = w; this.#h = h;
    }
    const s = dictionary(o, 'ImageData').colorSpace; this.#s = s === undefined ? 'srgb' : str(s);
    if (this.#s !== 'srgb' && this.#s !== 'display-p3') throw type(`${what}Failed to read the 'colorSpace' property from 'ImageDataSettings': The provided value '${this.#s}' is not a valid enum value of type PredefinedColorSpace.`);
    defineProperty(this, 'data', { value: this.#d, enumerable: true, configurable: true });
  }
  get width() { return this.#w; } get height() { return this.#h; } get data() { return this.#d; } get colorSpace() { return this.#s; }
}
expose(ImageData);

// ---- Canvases ----

const contextKinds = new Set(['2d', 'webgl', 'webgl2', 'bitmaprenderer', 'webgpu']), contextOptions = new WeakMap();
const contextModes = new WeakMap(), oneOf = (v, list, d, key) => { if (v === undefined) return d; v = str(v); if (!list.includes(v)) throw type(`Failed to execute 'getContext': Failed to read the '${key}' property from 'CanvasRenderingContext2DSettings': The provided value '${v}' is not a valid enum value.`); return v; };
class ImageBitmapRenderingContext {
  #canvas;
  constructor(canvas, inner) { if (inner !== contextModes) throw type('Illegal constructor'); this.#canvas = canvas; }
  get canvas() { return this.#canvas; }
  transferFromImageBitmap(b) {
    need(1, arguments, "transferFromImageBitmap' on 'ImageBitmapRenderingContext"); if (b != null && !(b instanceof ImageBitmap)) throw type("Failed to execute 'transferFromImageBitmap' on 'ImageBitmapRenderingContext': parameter 1 is not of type 'ImageBitmap'.");
    if (b && b.width === 0) throw err('InvalidStateError', "Failed to execute 'transferFromImageBitmap' on 'ImageBitmapRenderingContext': The input ImageBitmap has been detached");
    const c = H.canvasContext(this.#canvas, false); c.reset(); if (b) { c.drawImage(b, 0, 0, this.#canvas.width, this.#canvas.height); b.close(); }
  }
}
expose(ImageBitmapRenderingContext);
const contextOf = (canvas, kind, o) => {
  kind = str(kind);
  if (kind !== '2d' && kind !== 'bitmaprenderer') return null;
  o = o == null || !isObject(o) ? {} : o;
  const alpha = o.alpha, isClear = alpha === undefined || !!alpha; let said;
  if (kind === '2d') {
    // In the order of the names, as the standard converts a dictionary. The colors are always sRGB in eight bits.
    oneOf(o.colorSpace, ['srgb', 'display-p3', 'srgb-linear', 'display-p3-linear'], 'srgb', 'colorSpace'); oneOf(o.colorType, ['unorm8', 'float16'], 'unorm8', 'colorType');
    const desynchronized = !!o.desynchronized, willReadFrequently = !!o.willReadFrequently; said = { alpha: isClear, colorSpace: 'srgb', colorType: 'unorm8', desynchronized, willReadFrequently };
  }
  if (!is(canvas, 'Element') && H.canvasGone(canvas)) throw err('InvalidStateError', "Failed to execute 'getContext' on 'OffscreenCanvas': The object is detached.");
  const mode = contextModes.get(canvas);
  if (mode && mode.kind !== kind) return null;
  if (mode?.context) return mode.context;
  const c = H.canvasContext(canvas, !isClear);
  if (said && !contextOptions.has(c)) contextOptions.set(c, said);
  const context = kind === '2d' ? c : new ImageBitmapRenderingContext(canvas, contextModes);
  contextModes.set(canvas, { kind, context }); return context;
};
const quality = v => typeof v === 'number' && v >= 0 && v <= 1 ? v : -1;
const imageKind = v => { v = v === undefined ? 'image/png' : str(v).toLowerCase(); return v === 'image/webp' || v === 'image/jpeg' ? v : 'image/png'; };
mix(HTMLCanvasElement.prototype, {
  getContext(kind, options) { need(1, arguments, "getContext' on 'HTMLCanvasElement"); return contextOf(this, kind, options); },
  toDataURL(kind, q) { return H.canvasUrl(this, imageKind(kind), quality(q)); },
  toBlob(callback, kind, q) {
    need(1, arguments, "toBlob' on 'HTMLCanvasElement"); if (typeof callback !== 'function') throw type("Failed to execute 'toBlob' on 'HTMLCanvasElement': parameter 1 is not of type 'Function'.");
    const k = imageKind(kind), b = H.canvasEncode(this, k, quality(q)); setTimeout(() => callback(b ? new Blob([b], { type: k }) : null), 0);
  },
  transferControlToOffscreen() { return H.canvasGive(this); },
});
mix(OffscreenCanvas.prototype, {
  getContext(kind, options) { need(1, arguments, "getContext' on 'OffscreenCanvas"); if (!contextKinds.has(str(kind))) throw type(`Failed to execute 'getContext' on 'OffscreenCanvas': The provided value '${kind}' is not a valid enum value of type OffscreenRenderingContextType.`); return contextOf(this, kind, options); },
  async convertToBlob(o) { o = dictionary(o, "convertToBlob' on 'OffscreenCanvas"); const k = imageKind(o.type), b = H.canvasEncode(this, k, quality(o.quality)); if (!b) throw err('IndexSizeError', "Failed to execute 'convertToBlob' on 'OffscreenCanvas': The size of the OffscreenCanvas is zero."); return new Blob([b], { type: k }); },
  transferToImageBitmap() { return H.canvasTake(this); },
});
// The eight radii of a round rectangle, from what `roundRect` takes.
const radiiOf = (x, y, w, h, r) => {
  let list = r === undefined ? [0] : isObject(r) && typeof r[iterator] === 'function' ? [...r] : [r];
  if (list.length < 1 || list.length > 4) throw new RangeError(`Failed to execute 'roundRect': ${list.length} radii provided. Between one and four radii are necessary.`);
  list = list.map(v => { const p = isObject(v) ? [v.x === undefined ? 0 : +v.x, v.y === undefined ? 0 : +v.y] : [+v, +v]; for (const n of p.every(Number.isFinite) && [x, y, w, h].every(Number.isFinite) ? p : []) if (n < 0) throw new RangeError(`Failed to execute 'roundRect': Radius value ${n} is negative.`); return p; });
  const [a, b = a, c = a, d = b] = list;
  return [a, b, c, d].flat();
};
const dataArgument = (v, what) => { const d = imageDataOf(v); if (!d) throw type(`Failed to execute '${what}: parameter 1 is not of type 'ImageData'.`); return d; };
for (const C of [CanvasRenderingContext2D, OffscreenCanvasRenderingContext2D]) {
  const on = `' on '${C.name}'`, setTransform = C.prototype.setTransform;
  mix(C.prototype, {
    getContextAttributes() { return { ...contextOptions.get(this) }; },
    getTransform() { const [a, b, c, d, e, f] = H.canvasMatrix(this); return new DOMMatrix([a, b, c, d, e, f]); },
    setTransform(a, b, c, d, e, f) {
      if (arguments.length >= 6) return apply(setTransform, this, [a, b, c, d, e, f]);
      if (arguments.length > 1) throw type(`Failed to execute 'setTransform${on}: Valid arities are: [0, 1, 6], but ${arguments.length} arguments provided.`);
      const m = matrixInit(a, `setTransform${on.slice(0, -1)}`).m; apply(setTransform, this, FLAT.map(i => m[i]));
    },
    roundRect(x, y, w, h, r) { need(4, arguments, `roundRect${on.slice(0, -1)}`); H.canvasRound(this, [+x, +y, +w, +h, ...radiiOf(+x, +y, +w, +h, r)].join(' ')); },
    setLineDash(list) { need(1, arguments, `setLineDash${on.slice(0, -1)}`); H.canvasDash(this, listOf(list).map(num).join(' ')); },
    getLineDash() { return H.canvasDash(this); },
    createImageData(a, b, o) {
      need(1, arguments, `createImageData${on.slice(0, -1)}`);
      if (arguments.length === 1) { const d = dataArgument(a, `createImageData${on}`); return new ImageData(d.w, d.h); }
      const w = Math.abs(long(a)), h = Math.abs(long(b)); if (!w || !h) throw err('IndexSizeError', `Failed to execute 'createImageData${on}: The source ${w ? 'height' : 'width'} is 0.`); return new ImageData(w, h, o);
    },
    getImageData(x, y, w, h, o) {
      need(4, arguments, `getImageData${on.slice(0, -1)}`); x = long(x); y = long(y); w = long(w); h = long(h);
      if (!w || !h) throw err('IndexSizeError', `Failed to execute 'getImageData${on}: The source ${w ? 'height' : 'width'} is 0.`);
      if (w < 0) { x += w; w = -w; } if (h < 0) { y += h; h = -h; }
      return new ImageData(new Uint8ClampedArray(H.canvasRead(this, x, y, w, h)), w, h, o);
    },
    putImageData(data, x, y, sx, sy, sw, sh) {
      need(3, arguments, `putImageData${on.slice(0, -1)}`); const d = dataArgument(data, `putImageData${on}`); x = long(x); y = long(y);
      if (d.data.buffer.detached) throw err('InvalidStateError', `Failed to execute 'putImageData${on}: The source data has been detached.`);
      if (arguments.length > 3) { if (arguments.length < 7) throw type(`Failed to execute 'putImageData${on}: Valid arities are: [3, 7], but ${arguments.length} arguments provided.`); sx = long(sx); sy = long(sy); sw = long(sw); sh = long(sh); if (sw < 0) { sx += sw; sw = -sw; } if (sh < 0) { sy += sh; sh = -sh; } } else { sx = 0; sy = 0; sw = d.w; sh = d.h; }
      if (sx < 0) { sw += sx; sx = 0; } if (sy < 0) { sh += sy; sy = 0; } sw = Math.min(sw, d.w - sx); sh = Math.min(sh, d.h - sy); if (sw <= 0 || sh <= 0) return;
      H.canvasWrite(this, new Uint8Array(d.data.buffer, d.data.byteOffset, d.data.byteLength), [d.w, d.h, x, y, sx, sy, sw, sh].join(' '));
    },
  });
}
// A style is a gradient, a pattern or something that turns into text.
for (const C of [CanvasRenderingContext2D, OffscreenCanvasRenderingContext2D]) for (const k of ['fillStyle', 'strokeStyle']) {
  const { get, set } = Object.getOwnPropertyDescriptor(C.prototype, k);
  mix(C.prototype, Object.defineProperty({}, k, { get() { return apply(get, this, []); }, set(v) { apply(set, this, [v instanceof CanvasGradient || v instanceof CanvasPattern ? v : str(v)]); }, enumerable: true, configurable: true }));
}
mix(CanvasPattern.prototype, { setTransform(o) { const m = matrixInit(o, "setTransform' on 'CanvasPattern").m; if (FLAT.every(i => Number.isFinite(m[i]))) H.canvasPattern(this, FLAT.map(i => m[i]).join(' ')); } });
mix(Path2D.prototype, {
  roundRect(x, y, w, h, r) { need(4, arguments, "roundRect' on 'Path2D"); H.canvasRound(this, [+x, +y, +w, +h, ...radiiOf(+x, +y, +w, +h, r)].join(' ')); },
  addPath(p, o) { need(1, arguments, "addPath' on 'Path2D"); if (!(p instanceof Path2D)) throw type("Failed to execute 'addPath' on 'Path2D': parameter 1 is not of type 'Path2D'."); const m = matrixInit(o, "addPath' on 'Path2D").m; H.pathAdd(this, p, FLAT.map(i => m[i]).join(' ')); },
});

const createImageBitmap = { async createImageBitmap(source, x, y, w, h, o) {
  const what = "createImageBitmap' on 'Window"; need(1, arguments, what);
  const isCut = arguments.length >= 5; if (!isCut) { if (arguments.length > 2) throw type(`Failed to execute '${what}': Valid arities are: [1, 2, 5, 6], but ${arguments.length} arguments provided.`); o = x; }
  o = dictionary(o, what);
  if (isCut) { x = long(x); y = long(y); w = long(w); h = long(h); if (!w || !h) throw new RangeError(`Failed to execute '${what}': The crop rect ${w ? 'height' : 'width'} is 0.`); if (w < 0) { x += w; w = -w; } if (h < 0) { y += h; h = -h; } }
  const rw = o.resizeWidth === undefined ? '-' : o.resizeWidth >>> 0, rh = o.resizeHeight === undefined ? '-' : o.resizeHeight >>> 0;
  if (rw === 0 || rh === 0) throw err('InvalidStateError', `Failed to execute '${what}': The resize width or height is 0.`);
  const rest = [...(isCut ? [x, y, w, h] : ['-', '-', '-', '-']), rw, rh, o.imageOrientation === 'flipY' ? 1 : '-', o.resizeQuality === 'pixelated' ? 1 : '-'].join(' ');
  const d = imageDataOf(source);
  if (d) { const c = new OffscreenCanvas(d.w, d.h); c.getContext('2d').putImageData(source, 0, 0); return H.canvasBitmap(c, rest); }
  if (source instanceof Blob) { const b = bytesOf(source); await null; return H.canvasBitmap(H.canvasDecode(b), rest); }
  return H.canvasBitmap(source, rest);
} }.createImageBitmap;
mix(G, { createImageBitmap });
