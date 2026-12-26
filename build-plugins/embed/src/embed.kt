package io.github.yuroyami.buildplugins.embed

import org.jetbrains.amper.plugins.Configurable
import org.jetbrains.amper.plugins.Input
import org.jetbrains.amper.plugins.Output
import org.jetbrains.amper.plugins.TaskAction
import java.nio.file.Path
import kotlin.io.path.*

@Configurable
interface EmbedSettings {
    /** The package of the generated object `Embedded`. */
    val packageName: String get() = "embedded"
}

/** One function for each file: `prelude.js` becomes `Embedded.preludeJs()`. */
@OptIn(ExperimentalPathApi::class)
@TaskAction
fun writeEmbedded(@Input sourceDir: Path, packageName: String, @Output outputDir: Path) {
    outputDir.deleteRecursively()
    outputDir.createDirectories()
    val out = StringBuilder("package $packageName\n\n/** The files in embed/. Made by build-plugins/embed. */\ninternal object Embedded {\n")
    val parts = StringBuilder()
    for (file in sourceDir.listDirectoryEntries().filter { it.isRegularFile() }.sortedBy { it.name }) {
        val name = file.name.split('.', '-', '_').mapIndexed { i, s -> if (i == 0) s else s.replaceFirstChar { it.uppercase() } }.joinToString("")
        // A constant of the JVM holds 65535 bytes, and a character takes up to three.
        val chunks = file.readText().replace("\r\n", "\n").chunked(20_000)
        out.append("    fun $name(): String = buildString {\n")
        chunks.forEachIndexed { i, chunk ->
            out.append("        append(${name}$i)\n")
            parts.append("private const val ${name}$i = \"").append(escape(chunk)).append("\"\n")
        }
        out.append("    }\n")
    }
    (outputDir / "Embedded.kt").writeText(out.append("}\n\n").append(parts).toString())
}

private fun escape(text: String) = buildString {
    for (c in text) when {
        c == '\\' -> append("\\\\")
        c == '"' -> append("\\\"")
        c == '$' -> append("\\$")
        c == '\n' -> append("\\n")
        c.code < 32 || c.code > 126 -> append("\\u").append(c.code.toString(16).padStart(4, '0'))
        else -> append(c)
    }
}
