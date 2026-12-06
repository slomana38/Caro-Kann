package caro.kann

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.nio.file.Files
import java.nio.file.Path

enum class Tool(val label: String, val cargoCommand: String? = null) {
    CHECK("Cargo Check", "check"),
    RUN("Cargo Run", "run"),
    TEST("Cargo Test", "test"),
    EXTERNAL("External Tool")
}

enum class OutputFormat(val label: String) {
    TEXT("Plain text"),
    ZET_V1("Zet diagnostics v1")
}

data class Diagnostic(val file: Path?, val line: Int?, val column: Int?, val level: String, val message: String) {
    override fun toString(): String {
        val location = file?.fileName?.let { name ->
            if (line == null) "$name — " else "$name:$line:${column ?: 1} — "
        }.orEmpty()
        return "$location$level: $message"
    }
}

internal sealed interface OutputLine {
    data class Text(val value: String) : OutputLine
    data class Message(val diagnostic: Diagnostic, val rendered: String) : OutputLine
    data object Internal : OutputLine
}

internal class ToolOutput(private val root: Path, private val cargo: Boolean, private val format: OutputFormat) {
    private var buildFinished = false

    fun parse(line: String): OutputLine {
        if (cargo && buildFinished || !cargo && format == OutputFormat.TEXT || !line.startsWith("{")) {
            return OutputLine.Text(line)
        }
        val value = runCatching { JsonParser.parseString(line) }.getOrNull()?.objectValue()
            ?: return OutputLine.Text(line)
        return if (cargo) parseCargo(value, line) else parseZet(value, line)
    }

    private fun parseCargo(value: JsonObject, line: String): OutputLine {
        return when (value.text("reason")) {
            "compiler-message" -> {
                val message = value.get("message")?.objectValue() ?: return OutputLine.Text(line)
                val text = message.text("message") ?: return OutputLine.Text(line)
                val primary = message.get("spans")?.takeIf { it.isJsonArray }?.asJsonArray
                    ?.mapNotNull { it.objectValue() }
                    ?.firstOrNull { it.get("is_primary")?.let { flag -> flag.isJsonPrimitive && flag.asJsonPrimitive.isBoolean && flag.asBoolean } == true }
                val diagnostic = Diagnostic(
                    cargoSourcePath(primary?.text("file_name"), value.text("manifest_path")), primary?.positiveInt("line_start"),
                    primary?.positiveInt("column_start"), message.text("level") ?: "error", text
                )
                OutputLine.Message(diagnostic, message.text("rendered") ?: diagnostic.toString())
            }
            "build-finished" -> {
                buildFinished = true
                OutputLine.Internal
            }
            "compiler-artifact", "build-script-executed" -> OutputLine.Internal
            else -> OutputLine.Text(line)
        }
    }

    private fun parseZet(value: JsonObject, line: String): OutputLine {
        if (value.positiveInt("version") != 1 || value.text("type") != "diagnostic") return OutputLine.Text(line)
        val message = value.text("message") ?: return OutputLine.Text(line)
        val diagnostic = Diagnostic(
            sourcePath(value.text("file")), value.positiveInt("line"), value.positiveInt("column"),
            value.text("severity") ?: "error", message
        )
        return OutputLine.Message(diagnostic, diagnostic.toString())
    }

    private fun sourcePath(value: String?): Path? = value?.takeIf { it.isNotBlank() && !it.startsWith("<") }?.let {
        runCatching { root.resolve(it).normalize() }.getOrNull()
    }

    private fun cargoSourcePath(value: String?, manifest: String?): Path? {
        val fileName = value ?: return null
        val defaultPath = sourcePath(fileName) ?: return null
        val packageRoot = sourcePath(manifest)?.parent ?: return defaultPath
        // Cargo reports workspace-relative spans even when run from a member package.
        return generateSequence(packageRoot) { it.parent }
            .map { it.resolve(fileName).normalize() }
            .firstOrNull { it.startsWith(packageRoot) && Files.isRegularFile(it) }
            ?: defaultPath
    }

    private fun JsonElement.objectValue(): JsonObject? = if (isJsonObject) asJsonObject else null

    private fun JsonObject.text(key: String): String? =
        get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    private fun JsonObject.positiveInt(key: String): Int? =
        get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
            ?.asString?.toIntOrNull()?.takeIf { it > 0 }
}

internal fun cargoRoot(workDirectory: Path): Path? =
    generateSequence(workDirectory) { it.parent }.firstOrNull { Files.isRegularFile(it.resolve("Cargo.toml")) }

internal fun toolArguments(tool: Tool, additional: List<String>): List<String> =
    tool.cargoCommand?.let { listOf(it, "--message-format=json", "--color=never") + additional } ?: additional

internal fun sourceColumn(line: String, column: Int): Int =
    line.offsetByCodePoints(0, (column - 1).coerceIn(0, line.codePointCount(0, line.length)))
