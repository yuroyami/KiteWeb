package io.github.yuroyami.buildplugins.cage

import java.io.IOException
import java.net.URI
import java.nio.channels.FileChannel
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import kotlin.io.path.*

/**
 * The compiler zig, which writes code for every platform. The build uses the program that the variable `ZIG` names.
 * Without it, the build downloads this version once, checks its hash and keeps it in `~/.cache/kiteweb`.
 */
internal object Zig {
    private const val VERSION = "0.17.1"
    private const val HOST = "https://files.pythonhosted.org/packages/"

    private class Download(val path: String, val sha256: String)

    // The packages of the Python project "ziglang", because that server allows downloads by a build.
    private val downloads = mapOf(
        "linux-x64" to Download("59/e3/2a34676370a11c36b7cd04ffb2439c1089c0530cf4b01408c77cf7f8d9c3/ziglang-0.17.1-py3-none-manylinux_2_12_x86_64.manylinux2010_x86_64.musllinux_1_1_x86_64.whl", "ea6cc5d87b033cf0aedfbc8f9549a908cae6c50ac31f1698188fa48a74524b54"),
        "linux-arm64" to Download("91/72/bb7c4f098ba3e535fa2ebefd9f26327ba63fb0672562959255cb5dd37aff/ziglang-0.17.1-py3-none-manylinux_2_17_aarch64.manylinux2014_aarch64.musllinux_1_1_aarch64.whl", "b7c5f02fccd40f89b999ee16a1f5ddced56e6182370f8affe494bcf8a28cf07e"),
        "macos-x64" to Download("17/f6/f4dfc8cf0e510980fda251a8edf99823b9446f5d7a2a6a24801e55e09c28/ziglang-0.17.1-py3-none-macosx_13_0_x86_64.whl", "4e0b4b9c02b8d0d220e9948010f860b62ff11d96abb39762eca5fa2ef3f7bc97"),
        "macos-arm64" to Download("ea/e1/4a9a97324fcf2d292c14a2e0121ea0df86c01d0c307ea24fa35aebaccd15/ziglang-0.17.1-py3-none-macosx_13_0_arm64.whl", "09953b6af7f64168b915180a42774f520f92d86ef6331b28e33915c7e1f0bb23"),
        "windows-x64" to Download("c8/6c/2013114fa780f0cf490cdc98bdd5bf7dce706a5dbd86e50ec4132cf7d4b1/ziglang-0.17.1-py3-none-win_amd64.whl", "69c3dfc3aff6a297ec4017aa904782c0e450eb988982d7f675d83edce27526fb"),
        "windows-arm64" to Download("70/34/a1d775ceaf325b08c3aca909865e057919d0fe1355e2b59081500ef230a1/ziglang-0.17.1-py3-none-win_arm64.whl", "27a8da5f8eaa0e76ebbc7c2594130ed4646c1101ada2ce0aa86fe580c74154b9"),
    )

    private val program: String by lazy { System.getenv("ZIG")?.takeIf { it.isNotBlank() } ?: install().absolutePathString() }

    fun run(folder: Path, vararg arguments: String) {
        val process = ProcessBuilder(listOf(program) + arguments).directory(folder.toFile()).redirectErrorStream(true).start()
        process.outputStream.close()
        val output = process.inputStream.bufferedReader().readText()
        val code = process.waitFor()
        check(code == 0) { "zig ${arguments.take(3).joinToString(" ")} ended with $code:\n${output.take(8000)}" }
    }

    @OptIn(ExperimentalPathApi::class)
    private fun install(): Path {
        val os = System.getProperty("os.name").lowercase().let { if ("mac" in it) "macos" else if ("win" in it) "windows" else "linux" }
        val cpu = if (System.getProperty("os.arch") in listOf("aarch64", "arm64")) "arm64" else "x64"
        val download = downloads["$os-$cpu"] ?: error("KiteWeb knows no zig for $os-$cpu. Set the variable ZIG to a zig $VERSION.")
        val cache = (Path(System.getProperty("user.home")) / ".cache" / "kiteweb").createDirectories()
        val folder = cache / "zig-$VERSION-$os-$cpu"
        val executable = folder / "ziglang" / if (os == "windows") "zig.exe" else "zig"
        FileChannel.open(cache / "zig.lock", StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { lock ->
            lock.lock().use {
                if ((folder / "done").exists()) return executable
                folder.deleteRecursively()
                val archive = cache / "zig-$VERSION.zip"
                val digest = MessageDigest.getInstance("SHA-256")
                try {
                    URI(HOST + download.path).toURL().openStream().use { input ->
                        archive.outputStream().use { output ->
                            val buffer = ByteArray(1 shl 16)
                            while (true) {
                                val n = input.read(buffer)
                                if (n < 0) break
                                digest.update(buffer, 0, n)
                                output.write(buffer, 0, n)
                            }
                        }
                    }
                    if (digest.digest().toHexString() != download.sha256) throw IOException("The download of zig has the wrong hash.")
                    ZipInputStream(archive.inputStream().buffered()).use { zip ->
                        while (true) {
                            val entry = zip.nextEntry ?: break
                            val file = (folder / entry.name).normalize()
                            check(file.startsWith(folder)) { "A name in the archive leads outside: ${entry.name}" }
                            if (entry.isDirectory) continue
                            file.createParentDirectories()
                            file.outputStream().use { zip.copyTo(it) }
                        }
                    }
                } finally {
                    archive.deleteIfExists()
                }
                executable.toFile().setExecutable(true)
                (folder / "done").writeText(download.sha256)
            }
        }
        return executable
    }
}
