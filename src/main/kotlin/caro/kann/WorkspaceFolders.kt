package caro.kann

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.platform.PlatformProjectOpenProcessor
import com.intellij.projectImport.ProjectAttachProcessor
import com.intellij.projectImport.ProjectOpenedCallback
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.ListSelectionModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun overlapsWorkspaceRoot(candidate: Path, roots: Iterable<Path>): Boolean =
    roots.any { root -> candidate.startsWith(root) || root.startsWith(candidate) }

class WorkspaceAttachProcessor : ProjectAttachProcessor() {
    override suspend fun attachToProjectAsync(
        project: Project,
        projectDir: Path,
        callback: ProjectOpenedCallback?,
        beforeOpen: (suspend (Project) -> Boolean)?
    ): Boolean {
        val candidate = withContext(Dispatchers.IO) { directoryPath(projectDir) }
        val existing = readAction {
            ProjectRootManager.getInstance(project).contentRoots.mapNotNull { localPath(it) }
        }
        val canonicalRoots = withContext(Dispatchers.IO) {
            existing.map { directoryPath(it) ?: it }
        }
        val isCargo = withContext(Dispatchers.IO) {
            candidate != null && Files.isRegularFile(candidate.resolve("Cargo.toml"))
        }
        withContext(Dispatchers.EDT) {
            if (project.isDisposed) return@withContext
            val (module, roots) = ReadAction.computeBlocking<Pair<Module?, List<Path>>, RuntimeException> {
                workspaceModule(project) to ProjectRootManager.getInstance(project).contentRoots.mapNotNull(::localPath)
            }
            when {
                candidate == null -> showAttachError(project, "Select an existing local folder.")
                module == null -> showAttachError(project, "The workspace has no primary content root.")
                overlapsWorkspaceRoot(candidate, canonicalRoots) ||
                    overlapsWorkspaceRoot(candidate, roots) ->
                    showAttachError(project, "The folder overlaps a root that is already in this workspace.")
                !TrustedProjects.isProjectTrusted(project) || !TrustedProjects.isProjectTrusted(candidate) ->
                    showAttachError(project, "Both the workspace and the attached folder must be trusted.")
                else -> {
                    ModuleRootModificationUtil.addContentRoot(module, candidate.toString().replace('\\', '/'))
                    if (isCargo) registerCargoTargets(project, candidate)
                    callback?.projectOpened(project, module)
                }
            }
        }
        // Rejected attachments are handled here so File | Open does not continue in another window.
        return true
    }

    private fun showAttachError(project: Project, message: String) {
        Messages.showErrorDialog(project, message, "Cannot Attach Folder")
    }
}

private fun directoryPath(path: Path): Path? = try {
    path.toRealPath().takeIf(Files::isDirectory)
} catch (_: IOException) {
    null
}

private fun localPath(file: VirtualFile): Path? =
    if (file.isInLocalFileSystem) file.toNioPath().toAbsolutePath().normalize() else null

private fun workspaceModule(project: Project): Module? {
    val base = project.basePath?.let(Path::of)?.normalize() ?: return null
    return ModuleManager.getInstance(project).modules.firstOrNull { module ->
        ModuleRootManager.getInstance(module).contentRoots.any { localPath(it) == base }
    }
}

private data class WorkspaceFolder(val url: String, val path: Path, val primary: Boolean) {
    override fun toString(): String = if (primary) "Primary  ·  $path" else path.toString()
}

private fun workspaceFolders(project: Project): List<WorkspaceFolder> {
    val module = workspaceModule(project) ?: return emptyList()
    val base = project.basePath?.let(Path::of)?.normalize()
    return ModuleRootManager.getInstance(module).contentEntries.mapNotNull { entry ->
        val path = entry.file?.let(::localPath)
            ?: entry.url.takeIf { it.startsWith("file://") }?.let {
                runCatching { Path.of(VfsUtilCore.urlToPath(it)) }.getOrNull()
            }
        path?.let { WorkspaceFolder(entry.url, it, it == base) }
    }.sortedWith(compareBy<WorkspaceFolder> { !it.primary }.thenBy { it.path.toString() })
}

private fun detachFolder(project: Project, folder: WorkspaceFolder) {
    val module = ReadAction.computeBlocking<Module?, RuntimeException> { workspaceModule(project) } ?: return
    if (folder.primary) return
    ModuleRootModificationUtil.modifyModel(module) { model ->
        val entry = model.contentEntries.firstOrNull { it.url == folder.url } ?: return@modifyModel false
        model.removeContentEntry(entry)
        true
    }
    removeAttachedCargoTargets(project, folder.path)
}

class DetachWorkspaceFolderAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(event: AnActionEvent) {
        event.presentation.isEnabledAndVisible = selectedFolder(event) != null
    }

    override fun actionPerformed(event: AnActionEvent) {
        val project = event.project ?: return
        val folder = ReadAction.computeBlocking<WorkspaceFolder?, RuntimeException> { selectedFolder(event) } ?: return
        detachFolder(project, folder)
    }

    private fun selectedFolder(event: AnActionEvent): WorkspaceFolder? {
        val project = event.project ?: return null
        val selection = event.getData(CommonDataKeys.VIRTUAL_FILE_ARRAY)?.singleOrNull() ?: return null
        return workspaceFolders(project).firstOrNull { !it.primary && it.url == selection.url }
    }
}

class WorkspaceFoldersAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(event: AnActionEvent) {
        event.presentation.isEnabledAndVisible = event.project?.let { workspaceModule(it) != null } == true
    }

    override fun actionPerformed(event: AnActionEvent) {
        event.project?.let { WorkspaceFoldersDialog(it).show() }
    }
}

private class WorkspaceFoldersDialog(private val project: Project) : DialogWrapper(project) {
    private val entries = DefaultListModel<WorkspaceFolder>()
    private val list = JBList(entries)
    private val pathField = JBTextField()
    private val detach = JButton("Detach")

    init {
        title = "Workspace Folders"
        setOKButtonText("Done")
        list.selectionMode = ListSelectionModel.SINGLE_SELECTION
        list.addListSelectionListener { detach.isEnabled = list.selectedValue?.primary == false }
        detach.addActionListener {
            list.selectedValue?.let { detachFolder(project, it) }
            reload()
        }
        reload()
        init()
    }

    override fun createActions() = arrayOf(okAction)
    override fun getPreferredFocusedComponent() = pathField

    override fun createCenterPanel(): JComponent = JPanel(BorderLayout(JBUI.scale(8), JBUI.scale(8))).apply {
        add(JBScrollPane(list).apply { preferredSize = JBUI.size(600, 230) }, BorderLayout.CENTER)
        add(JPanel(BorderLayout(JBUI.scale(8), 0)).apply {
            add(JLabel("Folder path").apply { labelFor = pathField }, BorderLayout.WEST)
            add(pathField.apply { addActionListener { attachEnteredPath() } }, BorderLayout.CENTER)
            add(JPanel().apply {
                add(JButton("Browse…").apply {
                    addActionListener {
                        val descriptor = FileChooserDescriptorFactory.createSingleFolderDescriptor().withTitle("Attach Folder")
                        FileChooser.chooseFile(descriptor, project, pathField, null) { file ->
                            pathField.text = file.toNioPath().toString()
                        }
                    }
                })
                add(JButton("Attach Folder").apply { addActionListener { attachEnteredPath() } })
                add(detach)
            }, BorderLayout.EAST)
        }, BorderLayout.SOUTH)
    }

    private fun attachEnteredPath() {
        val entered = pathField.text.trim()
        val base = project.basePath ?: return
        val path = if (entered.isEmpty()) null else runCatching {
            Path.of(base).resolve(entered).normalize().takeIf(Files::isDirectory)
        }.getOrNull()
        if (path == null) {
            Messages.showErrorDialog(project, "Enter a path to an existing folder.", "Cannot Attach Folder")
            return
        }
        PlatformProjectOpenProcessor.attachToProject(project, path, null)
        reload()
        val selected = entries.elements().asSequence().firstOrNull { it.path == path }
        if (selected != null) {
            list.setSelectedValue(selected, true)
            pathField.text = ""
        }
    }

    private fun reload() {
        val folders = ReadAction.computeBlocking<List<WorkspaceFolder>, RuntimeException> { workspaceFolders(project) }
        entries.clear()
        entries.addAll(folders)
        detach.isEnabled = false
    }
}
