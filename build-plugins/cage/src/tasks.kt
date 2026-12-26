package io.github.yuroyami.buildplugins.cage

import org.jetbrains.amper.plugins.Input
import org.jetbrains.amper.plugins.Output
import org.jetbrains.amper.plugins.TaskAction
import java.nio.file.Path
import java.util.Base64
import java.util.concurrent.Executors
import kotlin.io.path.*

/** Compiles the C code of the engine to WebAssembly, and translates that to C. */
@OptIn(ExperimentalPathApi::class)
@TaskAction
fun buildEngine(@Input nativeDir: Path, @Output outputDir: Path) {
    outputDir.deleteRecursively()
    outputDir.createDirectories()
    val wasm = outputDir / "engine.wasm"
    Zig.run(
        nativeDir, "cc", "-target", "wasm32-wasi", "-mcpu=generic+bulk_memory+sign_ext+nontrapping_fptoint+mutable_globals",
        "-O2", "-g0", "-s", "-w", "-DNDEBUG", "-D_GNU_SOURCE", "-DQJS_DISABLE_OS_CLOCK", "-mexec-model=reactor",
        "-Wl,-z,stack-size=1048576", "-Wl,--max-memory=268435456", "-I.",
        "engine.c", "quickjs/libregexp.c", "quickjs/libunicode.c", "-o", wasm.absolutePathString(),
    )
    val exports = (nativeDir / "exports.txt").readLines().filter { it.isNotBlank() }
    (outputDir / "engine_cage.c").writeText(WasmToC(wasm.readBytes(), exports).translate())
}

private val FLAGS = listOf("-O2", "-g0", "-fno-strict-aliasing", "-fwrapv", "-ffreestanding", "-fno-stack-protector", "-w")

private fun jniSources(nativeDir: Path, engineDir: Path) = arrayOf(
    "-DCAGE_API=__attribute__((visibility(\"hidden\")))", "-I${(nativeDir / "cage").absolutePathString()}",
    (engineDir / "engine_cage.c").absolutePathString(), (nativeDir / "cage" / "cage_jni.c").absolutePathString(),
)

/** `kiteweb/<system>-<processor>/<library>` for each desktop system. */
@OptIn(ExperimentalPathApi::class)
@TaskAction
fun buildDesktopLibraries(@Input nativeDir: Path, @Input engineDir: Path, @Output outputDir: Path) {
    outputDir.deleteRecursively()
    val targets = listOf(
        Triple("x86_64-linux-gnu.2.17", "linux-x64", "libkiteweb.so"),
        Triple("aarch64-linux-gnu.2.17", "linux-arm64", "libkiteweb.so"),
        Triple("x86_64-macos", "macos-x64", "libkiteweb.dylib"),
        Triple("aarch64-macos", "macos-arm64", "libkiteweb.dylib"),
        Triple("x86_64-windows-gnu", "windows-x64", "kiteweb.dll"),
    )
    inParallel(targets) { (target, folder, name) ->
        val file = (outputDir / "kiteweb" / folder / name).also { it.createParentDirectories() }
        val linking = when {
            // Without the name of a C library, one file serves glibc and musl: the process has the functions loaded.
            "linux" in target -> listOf("-nostdlib", "-Wl,-z,undefs", "-Wl,-z,max-page-size=65536")
            else -> emptyList()
        }
        Zig.run(outputDir, "cc", "-target", target, *FLAGS.toTypedArray(), "-fPIC", "-s", "-shared", *jniSources(nativeDir, engineDir), *linking.toTypedArray(), "-o", file.absolutePathString())
        // zig writes these beside a dll.
        file.parent.listDirectoryEntries().filter { it != file }.forEach { it.deleteIfExists() }
    }
}

/** `lib/<abi>/libkiteweb.so` for each processor of Android. */
@OptIn(ExperimentalPathApi::class)
@TaskAction
fun buildAndroidLibraries(@Input nativeDir: Path, @Input engineDir: Path, @Output outputDir: Path) {
    outputDir.deleteRecursively()
    val stubs = createTempDirectory("kiteweb-android")
    // zig cannot link for Android without the NDK. The code calls no more than the functions below, and those have the
    // same shape in every C library for Linux, so a target that zig knows gives the same machine code.
    val targets = listOf(
        listOf("aarch64-linux-musl") to "arm64-v8a", listOf("arm-linux-musleabi", "-mcpu=generic+v7a+vfp3d16", "-mfloat-abi=softfp") to "armeabi-v7a",
        listOf("x86_64-linux-musl") to "x86_64", listOf("x86-linux-musl", "-mcpu=i686+ssse3", "-mstackrealign") to "x86",
    )
    // Libraries with the names of the system and with nothing in them: the linker needs them to write down the names.
    val source = stubs / "stub.c"
    source.writeText(
        listOf("memcpy", "memmove", "memset", "_setjmp", "_longjmp", "mmap", "munmap", "clock_gettime", "pthread_self", "pthread_getattr_np", "pthread_attr_getstack", "pthread_attr_destroy").joinToString("\n") { "void $it(void) {}" }
    )
    val math = stubs / "math.c"
    math.writeText(listOf("floor", "ceil", "trunc", "rint", "floorf", "ceilf", "truncf", "rintf", "fmod", "sqrt").joinToString("\n") { "void $it(void) {}" })
    try {
        inParallel(targets) { (target, abi) ->
            val file = (outputDir / "lib" / abi / "libkiteweb.so").also { it.createParentDirectories() }
            val own = (stubs / abi).createDirectories()
            for ((code, name) in listOf(source to "libc.so", math to "libm.so")) {
                Zig.run(own, "cc", "-target", *target.toTypedArray(), "-ffreestanding", "-fno-builtin", "-w", "-shared", "-nostdlib", "-fPIC", "-Wl,-soname,$name", code.absolutePathString(), "-o", (own / name).absolutePathString())
            }
            Zig.run(
                own, "cc", "-target", *target.toTypedArray(), *FLAGS.toTypedArray(), "-fPIC", "-s", "-shared", "-nostdlib", "-Wl,-soname,libkiteweb.so", "-Wl,-z,max-page-size=16384",
                *jniSources(nativeDir, engineDir), (own / "libc.so").absolutePathString(), (own / "libm.so").absolutePathString(), "-rtlib=compiler-rt", "-o", file.absolutePathString(),
            )
        }
    } finally {
        stubs.deleteRecursively()
    }
}

/** A static library for one Kotlin/Native target, and the definition that puts it into the klib. */
@OptIn(ExperimentalPathApi::class)
@TaskAction
fun buildNativeLibrary(target: String, @Input nativeDir: Path, @Input engineDir: Path, @Output outputDir: Path, @Output definition: Path) {
    outputDir.deleteRecursively()
    outputDir.createDirectories()
    val work = createTempDirectory("kiteweb-native")
    try {
        val code = work / "engine_cage.o"
        Zig.run(work, "cc", "-target", target, *FLAGS.toTypedArray(), "-fPIC", "-DCAGE_API=", "-I${(nativeDir / "cage").absolutePathString()}", "-c", (engineDir / "engine_cage.c").absolutePathString(), "-o", code.absolutePathString())
        val format = if ("ios" in target || "macos" in target) "darwin" else "gnu"
        Zig.run(work, "ar", "--format=$format", "rcs", (outputDir / "libkiteweb_cage.a").absolutePathString(), code.absolutePathString())
    } finally {
        work.deleteRecursively()
    }
    definition.createParentDirectories()
    definition.writeText(
        """
        package = io.github.yuroyami.kiteweb.script.native
        staticLibraries = libkiteweb_cage.a
        libraryPaths = ${outputDir.absolutePathString().replace("\\", "/")}
        ---
        """.trimIndent() + "\n" + (nativeDir / "cage" / "cage.h").readText()
    )
}

/** The WebAssembly module as the text of a Kotlin file. */
@OptIn(ExperimentalPathApi::class)
@TaskAction
fun writeWebSource(@Input engineDir: Path, @Output outputDir: Path) {
    outputDir.deleteRecursively()
    outputDir.createDirectories()
    val chunks = Base64.getEncoder().encodeToString((engineDir / "engine.wasm").readBytes()).chunked(30_000)
    (outputDir / "EngineModule.kt").writeText(
        "package io.github.yuroyami.kiteweb.script\n\n/** engine.wasm in base64. Made by build-plugins/cage. */\ninternal fun engineModule(): String = buildString {\n" +
            chunks.indices.joinToString("") { "    append(part$it())\n" } + "}\n" +
            chunks.withIndex().joinToString("") { (i, text) -> "\nprivate fun part$i(): String = \"$text\"\n" }
    )
}

private fun <T> inParallel(items: List<T>, action: (T) -> Unit) {
    val pool = Executors.newFixedThreadPool(minOf(items.size, Runtime.getRuntime().availableProcessors()))
    try {
        items.map { pool.submit { action(it) } }.forEach { it.get() }
    } finally {
        pool.shutdown()
    }
}
