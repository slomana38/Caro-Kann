package caro.kann

import java.nio.file.Files
import java.nio.file.Path

fun main() {
    val root = Files.createTempDirectory("Caro-Kann şğ workspace ")
    try {
        adapterChecks(root)
        welcomeChecks(root)
        workspaceFolderChecks(root)
        cargoChecks(root)
    } finally {
        Files.walk(root).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
    }
    println("Caro-Kann tool tests passed")
}

private fun workspaceFolderChecks(root: Path) {
    val primary = root.resolve("Zet")
    val attached = root.resolve("Rust araçları")
    val roots = listOf(primary, attached)
    check(overlapsWorkspaceRoot(primary, roots))
    check(overlapsWorkspaceRoot(root, roots))
    check(overlapsWorkspaceRoot(attached.resolve("src"), roots))
    check(!overlapsWorkspaceRoot(root.resolve("Rust araçları - ayrı"), roots))
    check(!overlapsWorkspaceRoot(root.resolve("Zet testleri"), roots))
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

private fun welcomeChecks(root: Path) {
    val plain = Files.createDirectory(root.resolve("plain-folder"))
    check(detectWorkspaceKind(plain) == WorkspaceKind.FOLDER)

    val zetByFile = Files.createDirectories(root.resolve("zet-sample/src")).parent
    Files.writeString(zetByFile.resolve("src/main.zet"), "fn main() {}\n")
    check(detectWorkspaceKind(zetByFile) == WorkspaceKind.ZET)

    val zetByIcon = Files.createDirectory(root.resolve("Zet"))
    Files.write(zetByIcon.resolve("zet.ico"), byteArrayOf(0))
    check(detectWorkspaceKind(zetByIcon) == WorkspaceKind.ZET)

    val rustWs = Files.createDirectory(root.resolve("rust-crate"))
    Files.writeString(rustWs.resolve("Cargo.toml"), "[package]\nname = \"demo\"\nversion = \"0.1.0\"\n")
    check(detectWorkspaceKind(rustWs) == WorkspaceKind.RUST)

    Files.createDirectory(rustWs.resolve(".git"))
    Files.writeString(rustWs.resolve(".git/HEAD"), "ref: refs/heads/feat/welcome-a1\n")
    check(detectGitBranch(rustWs) == "feat/welcome-a1")

    check(formatWorkspacePath("C:\\Users\\ASUS\\Desktop\\ProjeKöz\\Zet", "C:\\Users\\ASUS") == "~/Desktop/ProjeKöz/Zet")

    val projectsHome = Files.createDirectory(root.resolve("projects-home"))
    val defaultProjects = defaultProjectsDirectory(projectsHome.toString())
    check(defaultProjects == projectsHome.resolve("Caro-KannProjects"))
    var savedDefault = ""
    check(resolveWorkspaceStartDirectory(projectsHome.toString(), "", { savedDefault = it }) == defaultProjects)
    check(savedDefault == defaultProjects.toString())
    check(Files.isDirectory(defaultProjects))
    val marker = Files.writeString(defaultProjects.resolve("keep.txt"), "preserve")
    check(resolveWorkspaceStartDirectory(projectsHome.toString(), "") == defaultProjects)
    check(Files.readString(marker) == "preserve")

    val customProjects = Files.createDirectory(projectsHome.resolve("CustomProjects"))
    val explicitSetting = customProjects.toString()
    var overwrittenSetting = ""
    check(resolveWorkspaceStartDirectory(projectsHome.toString(), explicitSetting, { overwrittenSetting = it }) == customProjects)
    check(explicitSetting == customProjects.toString())
    check(overwrittenSetting.isEmpty())
    var savedAfterFailure = ""
    check(resolveWorkspaceStartDirectory(
        projectsHome.toString(), null,
        setDefaultDirectory = { savedAfterFailure = it },
        createDirectories = { throw java.io.IOException("denied") }
    ) == projectsHome)
    check(savedAfterFailure.isEmpty())

    listOf("caro-kann-logo.png", "zet-logo.png", "rust-logo.png").forEach { asset ->
        val file = Path.of("src/main/resources", asset)
        check(Files.isRegularFile(file)) { "Missing logo asset: $file" }
        val img = javax.imageio.ImageIO.read(file.toFile())
        check(img != null && img.width >= 256 && img.height >= 256) { "Invalid logo dimensions for $asset" }
    }

    mapOf("caro_kann_splash.png" to (640 to 400), "caro_kann_splash@2x.png" to (1280 to 800)).forEach { (asset, expected) ->
        val file = Path.of(asset)
        check(Files.isRegularFile(file)) { "Missing splash asset: $file" }
        val img = javax.imageio.ImageIO.read(file.toFile())
        check(img != null && img.width == expected.first && img.height == expected.second) {
            "Invalid splash dimensions for $asset"
        }
    }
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
