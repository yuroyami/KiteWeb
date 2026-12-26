package io.github.yuroyami.buildplugins.cage

/**
 * Translates a WebAssembly module into C that cannot leave one block of memory.
 *
 * - Each address is cut to the size of the block before each access, so it always points inside.
 * - Each loop reads a stop flag, and each function checks how much of the stack is left.
 * - A call through a table checks the number and the type of the function.
 * - The code calls out only through the functions `import_<module>_<name>`.
 *
 * It knows the instructions that clang writes for QuickJS: version 1.0 with sign extension, bulk memory and
 * conversions that do not trap. Anything else stops the build.
 */
internal class WasmToC(private val wasm: ByteArray, private val exportOrder: List<String>) {
    private class Type(val params: List<Char>, val results: List<Char>) {
        val result: Char? get() = results.firstOrNull()
    }

    private class Global(val type: Char, val init: String)
    private class Label(val isLoop: Boolean, val height: Int, val result: Char?, val number: Int, val startsDead: Boolean, val isIf: Boolean) {
        var used = false
        var hasElse = false
    }

    private var pos = 0
    private val types = ArrayList<Type>()
    private val imports = ArrayList<Pair<String, Int>>()
    private val functions = ArrayList<Int>()
    private val globals = ArrayList<Global>()
    private val exports = HashMap<String, Int>()
    private var tableSize = 0
    private val elements = HashMap<Int, Int>()
    private var minPages = 0
    private val out = StringBuilder(16 shl 20)

    private fun u8() = wasm[pos++].toInt() and 255
    private fun u32(): Int {
        var result = 0
        var shift = 0
        while (true) {
            val b = u8()
            result = result or ((b and 127) shl shift)
            if (b < 128) return result
            shift += 7
        }
    }

    private fun signed(bits: Int): Long {
        var result = 0L
        var shift = 0
        while (true) {
            val b = u8()
            result = result or ((b and 127).toLong() shl shift)
            shift += 7
            if (b < 128) return if (shift < 64 && b and 64 != 0) result or (-1L shl shift) else result
            check(shift < bits + 7)
        }
    }

    private fun name(): String = u32().let { n -> String(wasm, pos, n).also { pos += n } }
    private fun valueType(code: Int): Char = when (code) { 0x7f -> 'i'; 0x7e -> 'l'; 0x7d -> 'f'; 0x7c -> 'd'; else -> error("value type $code") }

    private fun constant(): String {
        val value = when (val op = u8()) {
            0x41 -> "${signed(32).toInt()}"
            0x42 -> "${signed(64)}ll"
            0x44 -> "0.0".also { pos += 8 }
            0x43 -> "0.0f".also { pos += 4 }
            else -> error("constant $op")
        }
        check(u8() == 0x0b)
        return value
    }

    private fun c(type: Char?) = when (type) { 'i' -> "u32"; 'l' -> "u64"; 'f' -> "float"; 'd' -> "double"; else -> "void" }
    private fun prototype(index: Int, names: Boolean): String {
        val type = typeOf(index)
        return "static ${c(type.result)} f$index(Cage* c" + type.params.withIndex().joinToString("") { (i, t) -> ", ${c(t)}" + if (names) " p$i" else "" } + ")"
    }

    private fun typeOf(function: Int) = types[if (function < imports.size) imports[function].second else functions[function - imports.size]]

    fun translate(): String {
        check(wasm.size > 8 && wasm[0].toInt() == 0 && wasm[1].toInt() == 'a'.code)
        pos = 8
        val data = StringBuilder()
        var codeAt = -1
        while (pos < wasm.size) {
            val id = u8()
            val size = u32()
            val end = pos + size
            when (id) {
                1 -> repeat(u32()) {
                    check(u8() == 0x60)
                    types.add(Type(List(u32()) { valueType(u8()) }, List(u32()) { valueType(u8()) }))
                    check(types.last().results.size <= 1)
                }
                2 -> repeat(u32()) {
                    val name = "import_${name()}_${name()}"
                    check(u8() == 0) { "$name is no function" }
                    imports.add(name to u32())
                }
                3 -> repeat(u32()) { functions.add(u32()) }
                4 -> { check(u32() == 1); u8(); val flags = u8(); tableSize = u32(); if (flags and 1 != 0) u32() }
                5 -> { check(u32() == 1); val flags = u8(); minPages = u32(); if (flags and 1 != 0) u32() }
                6 -> repeat(u32()) { val type = valueType(u8()); u8(); globals.add(Global(type, constant())) }
                7 -> repeat(u32()) { val name = name(); val kind = u8(); val index = u32(); if (kind == 0) exports[name] = index }
                9 -> repeat(u32()) {
                    check(u32() == 0) { "only plain element segments" }
                    val start = constant().toInt()
                    repeat(u32()) { elements[start + it] = u32() }
                }
                10 -> codeAt = pos
                11 -> repeat(u32()) { n ->
                    check(u32() == 0) { "only plain data segments" }
                    val start = constant()
                    val length = u32()
                    data.append("static const uint8_t data$n[] = \"")
                    // Octal escapes of three digits never swallow the character after them.
                    for (i in 0 until length) {
                        val b = wasm[pos + i].toInt() and 255
                        if (b in 32..126 && b != '"'.code && b != '\\'.code && b != '?'.code) data.append(b.toChar())
                        else data.append('\\').append(b.toString(8).padStart(3, '0'))
                        if (i % 200 == 199) data.append("\"\n\"")
                    }
                    data.append("\";\n")
                    loads.append("  memcpy(c->mem + $start, data$n, $length);\n")
                    pos += length
                }
            }
            pos = end
        }
        // Equal types can stand in the module more than once.
        val canonical = types.map { t -> types.indexOfFirst { it.params == t.params && it.results == t.results } }

        out.append("/* Made from engine.wasm by build-plugins/cage. Do not edit. */\n#include \"cage_system.h\"\n")
        out.append("struct Cage {\n  uint8_t* mem; u32 mask, pages, max_pages; int32_t dead; volatile int32_t stop; uintptr_t stack_limit, thread_end; void* thread; JumpBuffer* trap; CageHost host; void* user;\n")
        globals.forEachIndexed { i, g -> out.append("  ${c(g.type)} g$i;\n") }
        out.append("};\n#include \"cage_runtime.h\"\n")
        for ((name, type) in imports) out.append("static ${c(types[type].result)} $name(Cage* c${types[type].params.joinToString("") { ", ${c(it)}" }});\n")
        for (i in functions.indices) out.append(prototype(i + imports.size, names = false)).append(";\n")
        imports.forEachIndexed { i, (name, type) ->
            val t = types[type]
            out.append(prototype(i, names = true)).append(" { ").append(if (t.result != null) "return " else "").append("$name(c${t.params.indices.joinToString("") { ", p$it" }}); }\n")
        }
        out.append(data)
        var slots = 1
        while (slots < tableSize) slots *= 2
        out.append("static const Entry table[$slots] = {\n")
        for ((slot, function) in elements.toSortedMap()) {
            val type = if (function < imports.size) imports[function].second else functions[function - imports.size]
            out.append("[$slot] = { ${canonical[type] + 1}, (void (*)(void))f$function },\n")
        }
        out.append("};\n#define TABLE_MASK ${slots - 1}\n")

        pos = codeAt
        repeat(u32()) { n ->
            val end = u32() + pos
            function(n + imports.size, canonical)
            check(pos == end) { "function $n ended at the wrong place" }
        }

        out.append("static void cage_load(Cage* c) {\n  c->pages = $minPages;\n")
        globals.forEachIndexed { i, g -> out.append("  c->g$i = ${g.init};\n") }
        out.append(loads).append("}\n")
        out.append("static u32 cage_export(Cage* c, int32_t number, u32 a0, u32 a1, u32 a2, u32 a3) {\n  switch (number) {\n")
        exportOrder.forEachIndexed { i, name ->
            val function = exports[name] ?: error("the engine exports no $name")
            val type = typeOf(function)
            check(type.params.all { it == 'i' } && type.params.size <= 4 && type.result != 'l')
            val call = "f$function(c${type.params.indices.joinToString("") { ", a$it" }})"
            out.append("  case $i: ").append(if (type.result == null) "$call; return 0;\n" else "return $call;\n")
        }
        out.append("  }\n  return 0;\n}\n#include \"cage_api.h\"\n")
        return out.toString()
    }

    private val loads = StringBuilder()

    // One function.

    private val stack = ArrayList<Char>()
    private val labels = ArrayList<Label>()
    private var labelCount = 0
    private val used = HashSet<String>()
    private val body = StringBuilder()

    private fun top(offset: Int = 0) = "${stack[stack.size - 1 - offset]}${stack.size - 1 - offset}"
    private fun push(type: Char): String {
        stack.add(type)
        return top().also { used.add(it) }
    }

    private fun pop(): String = top().also { stack.removeLast() }
    private fun line(text: String) { body.append(text).append('\n') }

    private fun function(index: Int, canonical: List<Int>) {
        val type = typeOf(index)
        stack.clear(); labels.clear(); used.clear(); body.clear(); labelCount = 0
        val locals = StringBuilder()
        var number = type.params.size
        currentLocals.clear()
        currentLocals.addAll(type.params)
        repeat(u32()) {
            val count = u32()
            val t = valueType(u8())
            repeat(count) { currentLocals.add(t); locals.append("  ${c(t)} p${number++} = 0;\n") }
        }
        val whole = Label(isLoop = false, 0, type.result, labelCount++, startsDead = false, isIf = false)
        labels.add(whole)
        code(canonical)
        out.append(prototype(index, names = true)).append(" {\n  ENTER\n").append(locals)
        for ((t, names) in used.groupBy { it[0] }.toSortedMap()) out.append("  ${c(t)} ${names.sorted().joinToString(", ")};\n")
        out.append(body).append("}\n")
    }

    private fun branch(depth: Int): String {
        val label = labels[labels.size - 1 - depth]
        label.used = true
        val move = if (!label.isLoop && label.result != null) {
            val target = "${label.result}${label.height}"
            used.add(target)
            if (top() != target) "$target = ${top()}; " else ""
        } else ""
        return "${move}goto L${label.number};"
    }

    /** Skips code that nothing reaches, up to the `else` or `end` that closes the present block. */
    private fun skipDead(): Int {
        var depth = 0
        while (true) {
            val op = u8()
            when (op) {
                0x02, 0x03, 0x04 -> { blockType(); depth++ }
                0x05 -> if (depth == 0) return op
                0x0b -> if (depth-- == 0) return op
                0x0c, 0x0d, 0x10, in 0x20..0x24 -> u32()
                0x0e -> repeat(u32() + 1) { u32() }
                0x11 -> { u32(); u32() }
                in 0x28..0x3e -> { u32(); u32() }
                0x3f, 0x40 -> u8()
                0x41 -> signed(32)
                0x42 -> signed(64)
                0x43 -> pos += 4
                0x44 -> pos += 8
                0xfc -> when (u32()) { 10 -> { u8(); u8() }; 11 -> u8(); in 0..7 -> Unit; else -> error("0xfc") }
            }
        }
    }

    private fun blockType(): Char? {
        val b = wasm[pos].toInt() and 255
        if (b == 0x40) { pos++; return null }
        if (b in 0x7c..0x7f) { pos++; return valueType(b) }
        error("blocks with parameters are not known")
    }

    private fun binary(result: Char, text: (String, String) -> String) {
        val b = pop()
        val a = pop()
        line("  ${push(result)} = ${text(a, b)};")
    }

    private fun unary(result: Char, text: (String) -> String) {
        val a = pop()
        line("  ${push(result)} = ${text(a)};")
    }

    private fun load(result: Char, call: String) {
        u32()
        val offset = Integer.toUnsignedString(u32())
        val a = pop()
        line("  ${push(result)} = $call(m, k, $a + ${offset}u);")
    }

    private fun store(call: String) {
        u32()
        val offset = Integer.toUnsignedString(u32())
        val value = pop()
        val a = pop()
        line("  $call(m, k, $a + ${offset}u, $value);")
    }

    private fun code(canonical: List<Int>) {
        while (true) {
            var op = u8()
            var dead = false
            while (true) {
                dead = false
                when (op) {
                    0x00 -> { line("  TRAP(TRAP_UNREACHABLE);"); dead = true }
                    0x01 -> Unit
                    0x02, 0x03 -> {
                        val result = blockType()
                        val label = Label(op == 0x03, stack.size, result, labelCount++, false, false)
                        labels.add(label)
                        if (label.isLoop) line("  L${label.number}:; LOOP")
                    }
                    0x04 -> {
                        val result = blockType()
                        val condition = pop()
                        labels.add(Label(false, stack.size, result, labelCount++, false, true))
                        line("  if ($condition) {")
                    }
                    0x05, 0x0b -> if (closing(op)) return
                    0x0c -> { line("  " + branch(u32())); dead = true }
                    0x0d -> { val condition = pop(); line("  if ($condition) { ${branch(u32())} }") }
                    0x0e -> {
                        val targets = List(u32()) { u32() }
                        val otherwise = u32()
                        val value = pop()
                        line("  switch ($value) {")
                        for ((target, cases) in targets.withIndex().groupBy { it.value }) {
                            if (target != otherwise) line("  " + cases.joinToString(" ") { "case ${it.index}:" } + " " + branch(target))
                        }
                        line("  default: ${branch(otherwise)}\n  }")
                        dead = true
                    }
                    0x0f -> { val label = labels[0]; line(if (label.result != null) "  return ${top()};" else "  return;"); dead = true }
                    0x10 -> { val function = u32(); call(typeOf(function), "f$function") }
                    0x11 -> {
                        val type = u32()
                        u32()
                        val index = pop()
                        val t = types[type]
                        line("  { Entry e = table[$index & TABLE_MASK]; if (e.type != ${canonical[type] + 1}) TRAP(TRAP_CALL);")
                        call(t, "((${c(t.result)} (*)(Cage*${t.params.joinToString("") { ", ${c(it)}" }}))e.function)")
                        line("  }")
                    }
                    0x1a -> pop()
                    0x1b -> {
                        val condition = pop()
                        val b = pop()
                        val a = top()
                        line("  $a = $condition ? $a : $b;")
                    }
                    0x20 -> { val i = u32(); val t = localType(i); line("  ${push(t)} = p$i;") }
                    0x21 -> line("  p${u32()} = ${pop()};")
                    0x22 -> line("  p${u32()} = ${top()};")
                    0x23 -> { val i = u32(); line("  ${push(globals[i].type)} = c->g$i;") }
                    0x24 -> line("  c->g${u32()} = ${pop()};")
                    0x28 -> load('i', "load32")
                    0x29 -> load('l', "load64")
                    0x2a -> load('f', "loadf")
                    0x2b -> load('d', "loadd")
                    0x2c -> load('i', "(u32)(int8_t)load8")
                    0x2d -> load('i', "load8")
                    0x2e -> load('i', "(u32)(int16_t)load16")
                    0x2f -> load('i', "load16")
                    0x30 -> load('l', "(u64)(int8_t)load8")
                    0x31 -> load('l', "load8")
                    0x32 -> load('l', "(u64)(int16_t)load16")
                    0x33 -> load('l', "load16")
                    0x34 -> load('l', "(u64)(int32_t)load32")
                    0x35 -> load('l', "load32")
                    0x36 -> store("store32")
                    0x37 -> store("store64")
                    0x38 -> store("storef")
                    0x39 -> store("stored")
                    0x3a, 0x3c -> store("store8")
                    0x3b, 0x3d -> store("store16")
                    0x3e -> store("store32")
                    0x3f -> { u8(); line("  ${push('i')} = c->pages;") }
                    0x40 -> { u8(); unary('i') { "cage_grow(c, $it)" } }
                    0x41 -> line("  ${push('i')} = ${Integer.toUnsignedString(signed(32).toInt())}u;")
                    0x42 -> line("  ${push('l')} = ${java.lang.Long.toUnsignedString(signed(64))}ull;")
                    0x43 -> { var bits = 0; repeat(4) { bits = bits or (u8() shl (8 * it)) }; line("  ${push('f')} = f32_bits(${Integer.toUnsignedString(bits)}u);") }
                    0x44 -> { var bits = 0L; repeat(8) { bits = bits or (u8().toLong() shl (8 * it)) }; line("  ${push('d')} = f64_bits(${java.lang.Long.toUnsignedString(bits)}ull);") }
                    0x45 -> unary('i') { "!$it" }
                    0x50 -> unary('i') { "!$it" }
                    in 0x46..0x4f -> compare(op - 0x46, "int32_t")
                    in 0x51..0x5a -> compare(op - 0x51, "int64_t")
                    in 0x5b..0x60 -> binary('i') { a, b -> "$a ${FLOAT_COMPARE[op - 0x5b]} $b" }
                    in 0x61..0x66 -> binary('i') { a, b -> "$a ${FLOAT_COMPARE[op - 0x61]} $b" }
                    0x67 -> unary('i') { "clz32($it)" }
                    0x68 -> unary('i') { "ctz32($it)" }
                    0x69 -> unary('i') { "__builtin_popcount($it)" }
                    in 0x6a..0x78 -> arithmetic(op - 0x6a, 'i', "int32_t", "32")
                    0x79 -> unary('l') { "clz64($it)" }
                    0x7a -> unary('l') { "ctz64($it)" }
                    0x7b -> unary('l') { "__builtin_popcountll($it)" }
                    in 0x7c..0x8a -> arithmetic(op - 0x7c, 'l', "int64_t", "64")
                    in 0x8b..0x91 -> unary('f') { FLOAT_UNARY[op - 0x8b] + "f($it)" }
                    in 0x92..0x98 -> floats(op - 0x92, 'f')
                    in 0x99..0x9f -> unary('d') { FLOAT_UNARY[op - 0x99] + "($it)" }
                    in 0xa0..0xa6 -> floats(op - 0xa0, 'd')
                    0xa7 -> unary('i') { "(u32)$it" }
                    0xa8, 0xaa -> unary('i') { "(u32)cut_i32(c, $it)" }
                    0xa9, 0xab -> unary('i') { "cut_u32(c, $it)" }
                    0xac -> unary('l') { "(u64)(int64_t)(int32_t)$it" }
                    0xad -> unary('l') { "(u64)$it" }
                    0xae, 0xb0 -> unary('l') { "(u64)cut_i64(c, $it)" }
                    0xaf, 0xb1 -> unary('l') { "cut_u64(c, $it)" }
                    0xb2 -> unary('f') { "(float)(int32_t)$it" }
                    0xb3, 0xb5 -> unary('f') { "(float)$it" }
                    0xb4 -> unary('f') { "(float)(int64_t)$it" }
                    0xb6 -> unary('f') { "(float)$it" }
                    0xb7 -> unary('d') { "(double)(int32_t)$it" }
                    0xb8, 0xba, 0xbb -> unary('d') { "(double)$it" }
                    0xb9 -> unary('d') { "(double)(int64_t)$it" }
                    0xbc -> unary('i') { "bits_f32($it)" }
                    0xbd -> unary('l') { "bits_f64($it)" }
                    0xbe -> unary('f') { "f32_bits($it)" }
                    0xbf -> unary('d') { "f64_bits($it)" }
                    0xc0 -> unary('i') { "(u32)(int8_t)$it" }
                    0xc1 -> unary('i') { "(u32)(int16_t)$it" }
                    0xc2 -> unary('l') { "(u64)(int8_t)$it" }
                    0xc3 -> unary('l') { "(u64)(int16_t)$it" }
                    0xc4 -> unary('l') { "(u64)(int32_t)$it" }
                    0xfc -> when (val sub = u32()) {
                        0, 2 -> unary('i') { "(u32)sat_i32($it)" }
                        1, 3 -> unary('i') { "sat_u32($it)" }
                        4, 6 -> unary('l') { "(u64)sat_i64($it)" }
                        5, 7 -> unary('l') { "sat_u64($it)" }
                        10 -> { u8(); u8(); val n = pop(); val from = pop(); val to = pop(); line("  cage_copy(c, $to, $from, $n);") }
                        11 -> { u8(); val n = pop(); val value = pop(); val to = pop(); line("  cage_fill(c, $to, $value, $n);") }
                        else -> error("instruction 0xfc $sub")
                    }
                    else -> error("instruction 0x${op.toString(16)} at $pos")
                }
                if (!dead) break
                op = skipDead()
                deadEnd = true
            }
        }
    }

    private var deadEnd = false
    private fun localType(index: Int): Char = currentLocals[index]
    private val currentLocals = ArrayList<Char>()

    /** Handles `else` and `end`. Returns true at the end of the function. */
    private fun closing(op: Int): Boolean {
        val label = labels.last()
        val live = !deadEnd
        deadEnd = false
        if (live && label.result != null && label.number != 0) {
            val target = "${label.result}${label.height}"
            used.add(target)
            if (top() != target) line("  $target = ${top()};")
        }
        if (op == 0x05) {
            while (stack.size > label.height) stack.removeLast()
            line("  } else {")
            return false
        }
        labels.removeLast()
        if (label.number == 0) {
            if (label.result == null) { if (label.used) line("  L0:;"); return true }
            val target = "${label.result}0"
            if (label.used) {
                used.add(target)
                if (live && top() != target) line("  $target = ${top()};")
                line("  L0:;\n  return $target;")
            } else if (live) line("  return ${top()};") else line("  __builtin_unreachable();")
            return true
        }
        while (stack.size > label.height) stack.removeLast()
        if (label.isIf) line("  }")
        if (!label.isLoop && label.used) line("  L${label.number}:;")
        if (label.result != null) push(label.result)
        return false
    }

    private fun call(type: Type, function: String) {
        val arguments = type.params.map { pop() }.asReversed()
        val text = "$function(c${arguments.joinToString("") { ", $it" }});"
        line(if (type.result == null) "  $text" else "  ${push(type.result!!)} = $text")
    }

    private fun compare(which: Int, signed: String) {
        val sign = INT_COMPARE[which]
        val isSigned = which >= 2 && which % 2 == 0
        binary('i') { a, b -> if (isSigned) "($signed)$a $sign ($signed)$b" else "$a $sign $b" }
    }

    private fun arithmetic(which: Int, type: Char, signed: String, bits: String) = binary(type) { a, b ->
        val mask = bits.toInt() - 1
        when (which) {
            0 -> "$a + $b"; 1 -> "$a - $b"; 2 -> "$a * $b"
            3 -> "div_s$bits(c, $a, $b)"; 4 -> "div_u$bits(c, $a, $b)"; 5 -> "rem_s$bits(c, $a, $b)"; 6 -> "rem_u$bits(c, $a, $b)"
            7 -> "$a & $b"; 8 -> "$a | $b"; 9 -> "$a ^ $b"
            10 -> "$a << ($b & $mask)"; 11 -> "(${c(type)})(($signed)$a >> ($b & $mask))"; 12 -> "$a >> ($b & $mask)"
            13 -> "rotl$bits($a, $b)"; else -> "rotr$bits($a, $b)"
        }
    }

    private fun floats(which: Int, type: Char) = binary(type) { a, b ->
        val f = if (type == 'f') "f" else ""
        when (which) { 0 -> "$a + $b"; 1 -> "$a - $b"; 2 -> "$a * $b"; 3 -> "$a / $b"; 4 -> "fmin_wasm$f($a, $b)"; 5 -> "fmax_wasm$f($a, $b)"; else -> "__builtin_copysign$f($a, $b)" }
    }

    private companion object {
        val INT_COMPARE = listOf("==", "!=", "<", "<", ">", ">", "<=", "<=", ">=", ">=")
        val FLOAT_COMPARE = listOf("==", "!=", "<", ">", "<=", ">=")
        val FLOAT_UNARY = listOf("__builtin_fabs", "neg", "__builtin_ceil", "__builtin_floor", "__builtin_trunc", "__builtin_rint", "__builtin_sqrt")
    }
}
