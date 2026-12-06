package caro.kann

import java.nio.file.Files
import java.nio.file.Path

fun main() {
    val root = Files.createTempDirectory("Caro-Kann şğ workspace ")
    try {
        adapterChecks(root)
        cargoChecks(root)
    } finally {
        Files.walk(root).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
    }
    println("Caro-Kann tool tests passed")
}

private fun adapterChecks(root: Path) {
    val parser = ToolOutput(root, cargo = true, OutputFormat.TEXT)
    val error = """{"reason":"compiler-message","message":{"message":"bad type","level":"error","spans":[{"file_name":"src/örnek.rs","line_start":2,"column_start":4,"is_primary":true}]}}"""
    val line = parser.parse(error) as OutputLine.Message
    check(line.diagnostic == Diagnostic(root.resolve("src/örnek.rs"), 2, 4, "error", "bad type"))
    check(parser.parse("""{"reason":"compiler-artifact"}""") == OutputLine.Internal)
    check(parser.parse("""{"reason":"build-finished","success":true}""") == OutputLine.Internal)
    check(parser.parse(error) == OutputLine.Text(error))
    check(sourceColumn("ş😀a", 3) == 3)
    check(sourceColumn("ş😀a", 99) == 4)
    check(toolArguments(Tool.CHECK, listOf("--locked")) == listOf("check", "--message-format=json", "--color=never", "--locked"))
    check(toolArguments(Tool.EXTERNAL, listOf("check", "a b.zet")) == listOf("check", "a b.zet"))

    val zet = ToolOutput(root, cargo = false, OutputFormat.ZET_V1)
    val warning = """{"version":1,"type":"diagnostic","file":"örnek.zet","line":3,"column":2,"severity":"warning","message":"example warning"}"""
    check((zet.parse(warning) as OutputLine.Message).diagnostic == Diagnostic(root.resolve("örnek.zet"), 3, 2, "warning", "example warning"))
    check(zet.parse(warning.replace("\"version\":1", "\"version\":2")) is OutputLine.Text)
    check(zet.parse("{unstructured") == OutputLine.Text("{unstructured"))
    check(ToolOutput(root, cargo = false, OutputFormat.TEXT).parse(warning) == OutputLine.Text(warning))
}

private fun cargoChecks(root: Path) {
    val available = runCatching {
        val process = ProcessBuilder("cargo.exe", "--version").redirectErrorStream(true).start()
        process.inputStream.readAllBytes()
        process.waitFor() == 0
    }.getOrDefault(false)
    if (!available) {
        println("Cargo executable unavailable. Adapter checks ran, Cargo integration skipped.")
        return
    }
    val src = Files.createDirectory(root.resolve("src"))
    Files.writeString(root.resolve("Cargo.toml"), "[package]\nname = \"caro_fixture\"\nversion = \"0.1.0\"\nedition = \"2024\"\n")
    val main = src.resolve("main.rs")
    check(cargoRoot(src) == root)
    Files.writeString(main, "fn main() { let _ = \"😀\"; let _: i32 = \"broken\"; }\n")
    val error = cargo(root, Tool.CHECK)
    check(error.first != 0)
    val parser = ToolOutput(root, cargo = true, OutputFormat.TEXT)
    val diagnostic = error.second.lineSequence().map(parser::parse).filterIsInstance<OutputLine.Message>()
        .map { it.diagnostic }.first { it.file == main }
    check(diagnostic.line == 1 && diagnostic.column != null)
    check(Files.readString(main).substring(sourceColumn(Files.readString(main), diagnostic.column)).startsWith("\"broken\""))

    Files.writeString(main, "fn main() { println!(\"Caro-Kann Cargo OK\"); }\n#[test]\nfn compiles() { assert_eq!(2 + 2, 4); }\n")
    listOf(Tool.CHECK, Tool.RUN, Tool.TEST).forEach { tool ->
        val (exit, output) = cargo(root, tool)
        check(exit == 0) { "Cargo ${tool.label} failed: $output" }
        if (tool == Tool.RUN) check(output.contains("Caro-Kann Cargo OK"))
        if (tool == Tool.TEST) check(output.contains("1 passed"))
    }
    val workspace = Files.createDirectory(root.resolve("nested workspace"))
    Files.writeString(workspace.resolve("Cargo.toml"), "[workspace]\nmembers = [\"packages/foo\"]\nresolver = \"3\"\n")
    val member = workspace.resolve("packages/foo")
    val workspaceMain = Files.createDirectories(member.resolve("src")).resolve("main.rs")
    Files.writeString(member.resolve("Cargo.toml"), "[package]\nname = \"foo\"\nversion = \"0.1.0\"\nedition = \"2024\"\n")
    Files.writeString(workspaceMain, "fn main() { let _: i32 = \"broken\"; }\n")
    val (memberExit, memberOutput) = cargo(member, Tool.CHECK)
    check(memberExit != 0)
    val memberParser = ToolOutput(member, cargo = true, OutputFormat.TEXT)
    check(memberOutput.lineSequence().map(memberParser::parse).filterIsInstance<OutputLine.Message>()
        .any { it.diagnostic.file == workspaceMain })
    println("Cargo check, run, test and Unicode diagnostic navigation passed")
}

private fun cargo(root: Path, tool: Tool): Pair<Int, String> {
    val process = ProcessBuilder(listOf("cargo.exe") + toolArguments(tool, listOf("--offline")))
        .directory(root.toFile()).redirectErrorStream(true).start()
    val output = process.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    return process.waitFor() to output
}
