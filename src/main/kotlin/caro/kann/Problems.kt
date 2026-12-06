package caro.kann

import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.ColoredListCellRenderer
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.nio.file.Files
import java.util.LinkedHashMap
import javax.swing.DefaultListModel
import javax.swing.JList

@Service(Service.Level.PROJECT)
class Problems(private val project: Project) : Disposable {
    private val byTarget = LinkedHashMap<String, List<Diagnostic>>()
    internal val model = DefaultListModel<Diagnostic>()

    internal fun publish(target: String, problems: List<Diagnostic>) {
        ApplicationManager.getApplication().invokeLater {
            if (project.isDisposed) return@invokeLater
            byTarget[target] = problems
            model.clear()
            byTarget.values.forEach { model.addAll(it) }
            if (problems.isNotEmpty()) ToolWindowManager.getInstance(project).getToolWindow(PROBLEMS)?.show()
        }
    }

    internal fun navigate(diagnostic: Diagnostic) {
        val path = diagnostic.file?.takeIf(Files::isRegularFile) ?: return
        val file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path) ?: return
        val descriptor = ReadAction.compute<OpenFileDescriptor, RuntimeException> {
            val document = FileDocumentManager.getInstance().getDocument(file)
            if (document == null || document.lineCount == 0 || diagnostic.line == null) {
                OpenFileDescriptor(project, file)
            } else {
                val line = (diagnostic.line - 1).coerceIn(0, document.lineCount - 1)
                val offset = document.getLineStartOffset(line)
                OpenFileDescriptor(project, file, offset + sourceColumn(document.lineText(line), diagnostic.column ?: 1))
            }
        }
        descriptor.navigate(true)
    }

    override fun dispose() {
        byTarget.clear()
    }

    private fun Document.lineText(line: Int) =
        charsSequence.subSequence(getLineStartOffset(line), getLineEndOffset(line)).toString()
}

class ProblemsWindow : ToolWindowFactory, DumbAware {
    override fun init(toolWindow: ToolWindow) {
        toolWindow.title = "Problems"
        toolWindow.stripeTitle = "Problems"
    }

    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val problems = project.getService(Problems::class.java)
        val list = JBList(problems.model)
        list.emptyText.text = "No tool diagnostics"
        list.accessibleContext.accessibleName = "Tool diagnostics"
        list.cellRenderer = object : ColoredListCellRenderer<Diagnostic>() {
            override fun customizeCellRenderer(list: JList<out Diagnostic>, value: Diagnostic, index: Int, selected: Boolean, focused: Boolean) {
                icon = when (value.level) {
                    "error" -> AllIcons.General.Error
                    "warning" -> AllIcons.General.Warning
                    else -> AllIcons.General.Information
                }
                append(value.toString(), SimpleTextAttributes.REGULAR_ATTRIBUTES)
            }
        }
        list.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(event: MouseEvent) {
                if (event.clickCount == 2 && list.locationToIndex(event.point) == list.selectedIndex) {
                    list.selectedValue?.let(problems::navigate)
                }
            }
        })
        list.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(event: KeyEvent) {
                if (event.keyCode == KeyEvent.VK_ENTER) {
                    list.selectedValue?.let(problems::navigate)
                    event.consume()
                }
            }
        })
        toolWindow.contentManager.addContent(toolWindow.contentManager.factory.createContent(JBScrollPane(list), "", false))
    }
}

internal const val PROBLEMS = "Caro-Kann Problems"
