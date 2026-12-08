package caro.kann

import com.intellij.execution.ExecutionException
import com.intellij.execution.Executor
import com.intellij.execution.RunManager
import com.intellij.execution.configurations.CommandLineState
import com.intellij.execution.configurations.ConfigurationFactory
import com.intellij.execution.configurations.ConfigurationTypeBase
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.configurations.RunConfigurationBase
import com.intellij.execution.configurations.RunConfigurationOptions
import com.intellij.execution.configurations.RuntimeConfigurationError
import com.intellij.execution.process.OSProcessHandler
import com.intellij.execution.process.ProcessOutputTypes
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.icons.AllIcons
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.options.SettingsEditor
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogPanel
import com.intellij.openapi.util.Key
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.execution.ParametersListUtil
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.DefaultListCellRenderer
import javax.swing.JList

class ToolOptions : RunConfigurationOptions() {
    var tool by enum(Tool.EXTERNAL)
    var executable by string("")
    var directory by string("")
    var arguments by string("")
    var attachedCargoRoot by string("")
    var outputFormat by enum(OutputFormat.TEXT)
}

class ToolConfigurationType : ConfigurationTypeBase(
    "CaroKann.Tool", "Caro-Kann Tool", "Run Cargo or a project tool", AllIcons.Actions.Execute
) {
    init {
        addFactory(object : ConfigurationFactory(this) {
            override fun getId() = "CaroKann.Tool"
            override fun getOptionsClass() = ToolOptions::class.java
            override fun createTemplateConfiguration(project: Project) = ToolConfiguration(project, this, "Tool")
        })
    }
}

class ToolConfiguration(project: Project, factory: ConfigurationFactory, name: String) :
    RunConfigurationBase<ToolOptions>(project, factory, name) {
    public override fun getOptions(): ToolOptions = super.getOptions() as ToolOptions

    override fun getConfigurationEditor(): SettingsEditor<ToolConfiguration> = ToolSettings()

    override fun excludeCompileBeforeLaunchOption() = true

    override fun checkConfiguration() {
        resolveCommand()
    }

    override fun getState(executor: Executor, environment: ExecutionEnvironment) = object : CommandLineState(environment) {
        override fun startProcess(): OSProcessHandler {
            if (!TrustedProjects.isProjectTrusted(project)) {
                throw ExecutionException("Trust this workspace before running project tools.")
            }
            val command = try {
                resolveCommand()
            } catch (error: RuntimeConfigurationError) {
                throw ExecutionException(error.localizedMessage ?: "Invalid tool configuration", error)
            }
            val application = ApplicationManager.getApplication()
            val save = Runnable { FileDocumentManager.getInstance().saveAllDocuments() }
            if (application.isDispatchThread) save.run() else application.invokeAndWait(save)
            val problems = project.getService(Problems::class.java)
            val cargo = options.tool.cargoCommand != null
            val handler = ToolProcess(
                command, ToolOutput(command.workingDirectory!!, cargo, options.outputFormat), name, problems,
                cargo || options.outputFormat != OutputFormat.TEXT
            )
            handler.setShouldDestroyProcessRecursively(true)
            problems.publish(name, emptyList())
            return handler
        }
    }

    private fun resolveCommand(): GeneralCommandLine {
        val projectPath = project.basePath?.let(Path::of)
            ?: throw RuntimeConfigurationError("Open a workspace folder before running a tool.")
        val requestedPath = runCatching {
            projectPath.resolve(options.directory.orEmpty().trim()).normalize()
        }.getOrElse { throw RuntimeConfigurationError("The working directory is invalid.") }
        if (!Files.isDirectory(requestedPath)) throw RuntimeConfigurationError("Working directory not found: $requestedPath")
        val cargo = options.tool.cargoCommand != null
        val workingPath = if (cargo) {
            cargoRoot(requestedPath) ?: throw RuntimeConfigurationError("Cargo.toml was not found from $requestedPath.")
        } else {
            requestedPath
        }
        val executable = options.executable.orEmpty().trim().ifBlank { if (cargo) "cargo.exe" else "" }
        if (executable.isBlank()) throw RuntimeConfigurationError("Set an executable for this target.")
        val resolvedExecutable = resolveExecutable(executable, workingPath)
            ?: throw RuntimeConfigurationError("Executable not found: $executable. Set its path in Edit Configurations.")
        return GeneralCommandLine(resolvedExecutable)
            .withWorkingDirectory(workingPath)
            .withParameters(toolArguments(options.tool, ParametersListUtil.parse(options.arguments.orEmpty())))
            .withCharset(Charsets.UTF_8)
    }

    private fun resolveExecutable(executable: String, directory: Path): String? = runCatching {
        val path = Path.of(executable)
        if (path.isAbsolute || path.nameCount > 1 || executable.startsWith(".")) {
            return@runCatching directory.resolve(path).normalize().takeIf(Files::isRegularFile)?.toString()
        }
        val pathEntries = System.getenv("PATH").orEmpty().split(java.io.File.pathSeparatorChar)
        val names = if (executable.endsWith(".exe", ignoreCase = true)) listOf(executable) else listOf(executable, "$executable.exe")
        val folders = pathEntries.filter(String::isNotBlank).mapNotNull { entry ->
            runCatching { Path.of(entry.trim('"')) }.getOrNull()?.takeIf(Path::isAbsolute)
        }
        folders.firstNotNullOfOrNull { folder ->
            names.firstNotNullOfOrNull { name -> folder.resolve(name).takeIf(Files::isRegularFile) }
        }?.toString()
    }.getOrNull()
}

private class ToolProcess(
    command: GeneralCommandLine,
    private val output: ToolOutput,
    private val target: String,
    private val problems: Problems,
    private val hasStructuredOutput: Boolean
) : OSProcessHandler(command) {
    private val pending = StringBuilder()
    private val diagnostics = ArrayList<Diagnostic>()

    @Synchronized
    override fun notifyTextAvailable(text: String, outputType: Key<*>) {
        if (!hasStructuredOutput || outputType != ProcessOutputTypes.STDOUT) {
            super.notifyTextAvailable(text, outputType)
            return
        }
        // The platform may split a tool message at any byte or line boundary.
        var start = 0
        while (start < text.length) {
            val end = text.indexOf('\n', start)
            if (end == -1) {
                pending.append(text, start, text.length)
                break
            }
            pending.append(text, start, end)
            render(pending.toString().trimEnd('\r'), "\n")
            pending.clear()
            start = end + 1
        }
    }

    @Synchronized
    override fun notifyProcessTerminated(exitCode: Int) {
        if (pending.isNotEmpty()) render(pending.toString().trimEnd('\r'), "")
        problems.publish(target, diagnostics.toList())
        super.notifyProcessTerminated(exitCode)
    }

    private fun render(line: String, ending: String) {
        when (val result = output.parse(line)) {
            is OutputLine.Text -> super.notifyTextAvailable(result.value + ending, ProcessOutputTypes.STDOUT)
            is OutputLine.Message -> {
                diagnostics.add(result.diagnostic)
                super.notifyTextAvailable(result.rendered.trimEnd('\r', '\n') + "\n", ProcessOutputTypes.STDOUT)
            }
            OutputLine.Internal -> Unit
        }
    }
}

private class ToolSettings : SettingsEditor<ToolConfiguration>() {
    private val tool = ComboBox(Tool.entries.toTypedArray())
    private val executable = JBTextField()
    private val directory = JBTextField()
    private val arguments = JBTextField()
    private val format = ComboBox(OutputFormat.entries.toTypedArray())

    init {
        tool.renderer = labeled { (it as Tool).label }
        format.renderer = labeled { (it as OutputFormat).label }
        tool.addActionListener { format.isEnabled = tool.selectedItem == Tool.EXTERNAL }
    }

    override fun createEditor(): DialogPanel = panel {
        row("Tool") { cell(tool) }
        row("Executable") { cell(executable).resizableColumn().align(com.intellij.ui.dsl.builder.AlignX.FILL) }
        row("Working directory") { cell(directory).resizableColumn().align(com.intellij.ui.dsl.builder.AlignX.FILL) }
        row("Additional arguments") { cell(arguments).resizableColumn().align(com.intellij.ui.dsl.builder.AlignX.FILL) }
        row("Output") { cell(format) }
        row { comment("Relative paths use the workspace folder. Cargo uses cargo.exe from PATH when no executable is set.") }
    }

    override fun resetEditorFrom(configuration: ToolConfiguration) {
        val options = configuration.options
        tool.selectedItem = options.tool
        executable.text = options.executable.orEmpty()
        directory.text = options.directory.orEmpty()
        arguments.text = options.arguments.orEmpty()
        format.selectedItem = options.outputFormat
        format.isEnabled = options.tool == Tool.EXTERNAL
    }

    override fun applyEditorTo(configuration: ToolConfiguration) {
        val options = configuration.options
        options.tool = tool.selectedItem as Tool
        options.executable = executable.text.trim()
        options.directory = directory.text.trim()
        options.arguments = arguments.text
        options.outputFormat = format.selectedItem as OutputFormat
    }

    private fun labeled(label: (Any) -> String) = object : DefaultListCellRenderer() {
        override fun getListCellRendererComponent(list: JList<*>?, value: Any?, index: Int, selected: Boolean, focused: Boolean) =
            super.getListCellRendererComponent(list, value?.let(label), index, selected, focused)
    }
}

class CargoTargets : ProjectActivity {
    override suspend fun execute(project: Project) {
        val root = project.basePath ?: return
        if (!Files.isRegularFile(Path.of(root).resolve("Cargo.toml"))) return
        ApplicationManager.getApplication().invokeLater {
            if (project.isDisposed) return@invokeLater
            registerCargoTargets(project)
        }
    }
}

internal fun registerCargoTargets(project: Project, attached: Path? = null) {
    val manager = RunManager.getInstance(project)
    val directory = attached?.toString().orEmpty()
    val existing = manager.getConfigurationSettingsList(ToolConfigurationType::class.java)
        .map { (it.configuration as ToolConfiguration).options }
    if (existing.any { it.tool.cargoCommand != null && it.directory.orEmpty() == directory }) return
    val configurations = Tool.entries.filter { it.cargoCommand != null }.map { tool ->
        val name = if (attached == null) tool.label else "${tool.label} · ${attached.fileName ?: attached}"
        val configuration = manager.createConfiguration(name, ToolConfigurationType::class.java)
        val options = (configuration.configuration as ToolConfiguration).options
        options.tool = tool
        options.directory = directory
        options.attachedCargoRoot = directory
        manager.setUniqueNameIfNeeded(configuration)
        manager.addConfiguration(configuration)
        configuration
    }
    if (manager.selectedConfiguration == null) manager.selectedConfiguration = configurations.first()
}

internal fun removeAttachedCargoTargets(project: Project, folder: Path) {
    val manager = RunManager.getInstance(project)
    manager.getConfigurationSettingsList(ToolConfigurationType::class.java)
        .filter { (it.configuration as ToolConfiguration).options.attachedCargoRoot == folder.toString() }
        .forEach(manager::removeConfiguration)
}
