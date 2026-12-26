@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package io.github.yuroyami.kiteweb.script

import kotlin.js.JsAny
import kotlin.js.js

/** The module of the engine, running in the WebAssembly of the browser, which is a cage by itself. */
internal external interface WebCage : JsAny {
    val dead: Int
    fun call(number: Int, a: Int, b: Int, c: Int, d: Int): Int
    fun getInt(at: Int): Int
    fun putInt(at: Int, value: Int)
    fun getDouble(at: Int): Double
    fun putDouble(at: Int, value: Double)
    fun getByte(at: Int): Int
    fun putByte(at: Int, value: Int)
    fun getText(at: Int, count: Int, wide: Boolean): String
    fun putText(at: Int, text: String, wide: Boolean)
}

private fun newWebCage(module: String, names: String, host: (Int, Int, Int, Int, Int) -> Int): WebCage = js(
    """{
    var cache = globalThis.__kitewebEngine;
    if (!cache) {
        var text = atob(module), bytes = new Uint8Array(text.length);
        for (var i = 0; i < text.length; i++) bytes[i] = text.charCodeAt(i);
        cache = globalThis.__kitewebEngine = new WebAssembly.Module(bytes);
    }
    var x, order = names.split(' '), buffer = null, view = null, all = null, wide = null;
    var cage = { dead: 0 };
    var alive = function (r) { if (cage.dead) throw new Error('the cage is dead'); return r; };
    var bad = function () { return 8; };
    var now = function (steady) { return Math.floor((steady ? performance.now() : Date.now()) * 10) / 10; };
    var instance = new WebAssembly.Instance(cache, {
        host: {
            call: function (k, a, b, c, d) { return alive(host(k & 0x7fffffff, a, b, c, d)); },
            random: function (at, n) { alive(host(-1, at, n, 0, 0)); },
            // A browser does not tell. The engine measures its own stack inside the cage, and that must do.
            room: function () { return 0x7fffffff; },
            now: now,
            offset: function (s) { var day = Math.floor(s / 86400); return alive(host(-2, day, Math.trunc(s - day * 86400), 0, 0)); }
        },
        wasi_snapshot_preview1: { fd_close: bad, fd_fdstat_get: bad, fd_seek: bad, fd_write: bad, random_get: function (at, n) { alive(host(-1, at, n, 0, 0)); return 0; } }
    });
    x = instance.exports;
    var fresh = function () { if (buffer !== x.memory.buffer) { buffer = x.memory.buffer; view = new DataView(buffer); all = new Uint8Array(buffer); wide = new Uint16Array(buffer); } };
    cage.call = function (n, a, b, c, d) {
        if (cage.dead) return 0;
        try { return x[order[n]](a, b, c, d) | 0; } catch (e) { cage.dead = cage.dead || 1; return 0; }
    };
    cage.getInt = function (at) { fresh(); return view.getInt32(at, true); };
    cage.putInt = function (at, v) { fresh(); view.setInt32(at, v, true); };
    cage.getDouble = function (at) { fresh(); return view.getFloat64(at, true); };
    cage.putDouble = function (at, v) { fresh(); view.setFloat64(at, v, true); };
    cage.getByte = function (at) { fresh(); return all[at]; };
    cage.putByte = function (at, v) { fresh(); all[at] = v; };
    cage.getText = function (at, n, w) {
        fresh();
        var from = w ? wide : all, start = w ? at >> 1 : at, out = '';
        if (start + n > from.length) throw new RangeError('outside of the cage');
        for (var i = 0; i < n; i += 8192) out += String.fromCharCode.apply(null, from.subarray(start + i, start + Math.min(n, i + 8192)));
        return out;
    };
    cage.putText = function (at, s, w) {
        fresh();
        var to = w ? wide : all, start = w ? at >> 1 : at;
        for (var i = 0; i < s.length; i++) to[start + i] = s.charCodeAt(i);
    };
    return cage;
}"""
)

internal actual val cagesCanBeStopped: Boolean get() = false

internal actual class CageBlock actual constructor(private val size: Int, pages: Int, private val host: CageHost) {
    private var fault = 0
    private var cage: WebCage? = newWebCage(engineModule(), EXPORT_NAMES) { kind, a, b, c, d -> host.host(kind, a, b, c, d) }

    private fun open(): WebCage = checkNotNull(cage) { "the cage is closed" }

    actual fun call(number: Int, a: Int, b: Int, c: Int, d: Int, stack: Int): Int = if (fault != 0) 0 else open().call(number, a, b, c, d)
    actual val dead: Int get() = if (fault != 0) fault else open().dead
    actual fun stop() { fault = 4 }
    actual fun free() { cage = null }

    private fun check(at: Int, bytes: Long) { if (cage == null || at < 0 || bytes < 0 || at + bytes > size) throw CageFault("$bytes bytes at $at") }

    actual fun getInt(at: Int): Int { check(at, 4); return open().getInt(at) }
    actual fun putInt(at: Int, value: Int) { check(at, 4); open().putInt(at, value) }
    actual fun getDouble(at: Int): Double { check(at, 8); return open().getDouble(at) }
    actual fun putDouble(at: Int, value: Double) { check(at, 8); open().putDouble(at, value) }
    actual fun getBytes(at: Int, count: Int): ByteArray { check(at, count.toLong()); val c = open(); return ByteArray(count) { c.getByte(at + it).toByte() } }
    actual fun putBytes(at: Int, bytes: ByteArray) { check(at, bytes.size.toLong()); val c = open(); for (i in bytes.indices) c.putByte(at + i, bytes[i].toInt() and 255) }
    actual fun getLatin1(at: Int, count: Int): String { check(at, count.toLong()); return open().getText(at, count, false) }
    actual fun getUtf16(at: Int, count: Int): String { check(at, count * 2L); return open().getText(at, count, true) }
    actual fun putLatin1(at: Int, text: String) { check(at, text.length.toLong()); open().putText(at, text, false) }
    actual fun putUtf16(at: Int, text: String) { check(at, text.length * 2L); open().putText(at, text, true) }
}

/** native/exports.txt. The test of the border compares the two. */
private const val EXPORT_NAMES = "_initialize kw_io kw_transfer kw_alloc kw_free kw_start kw_table kw_realm kw_realm_end kw_eval kw_module_run kw_module_namespace kw_module_meta kw_call kw_get kw_set kw_text kw_handle kw_drop kw_keep kw_tools kw_proto kw_jobs kw_gc kw_used kw_tree_join kw_tree_split kw_pin kw_has_wrapper kw_chain kw_global"
