package caro.kann

import com.intellij.ide.AppLifecycleListener
import com.intellij.ide.RecentProjectListActionProvider
import com.intellij.ide.impl.ProjectUtil
import com.intellij.ide.ui.LafManager
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.wm.WelcomeScreen
import com.intellij.openapi.wm.WelcomeScreenProvider
import com.intellij.openapi.wm.WelcomeFrameProvider
import com.intellij.openapi.wm.impl.welcomeScreen.WelcomeFrame
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.Font
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.ImageIcon
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JFrame
import javax.swing.JPanel
import javax.swing.JRootPane

class CaroWelcomeProvider : WelcomeScreenProvider {
    override fun isAvailable() = true
    override fun createWelcomeScreen(rootPane: JRootPane): WelcomeScreen = CaroWelcome()
}

class CaroWelcomeFrameProvider : WelcomeFrameProvider {
    override fun createFrame(): WelcomeFrame = WelcomeFrame().apply {
        pack()
        setLocationRelativeTo(null)
    }
}

private class CaroWelcome : WelcomeScreen {
    private val content = JPanel(BorderLayout())

    init {
        content.preferredSize = JBUI.size(840, 510)
        content.background = JBColor(Color(0xF4F1EF), Color(0x171719))
        val lead = JPanel(BorderLayout()).apply {
            isOpaque = false
            border = JBUI.Borders.empty(60, 50)
        }
        val stack = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            isOpaque = false
        }
        javaClass.getResourceAsStream("/caro-kann-logo.png")?.use { resource ->
            val logo = ImageIO.read(resource)
            stack.add(JBLabel(ImageIcon(logo.getScaledInstance(JBUI.scale(128), JBUI.scale(128), java.awt.Image.SCALE_SMOOTH))))
        }
        stack.add(Box.createRigidArea(JBUI.size(0, 14)))
        stack.add(JBLabel("Caro-Kann").apply { font = font.deriveFont(Font.BOLD, JBUI.scale(37).toFloat()) })
        stack.add(Box.createRigidArea(JBUI.size(0, 24)))
        stack.add(button("Open Folder") { chooseFolder(create = false) })
        stack.add(Box.createRigidArea(JBUI.size(0, 8)))
        stack.add(button("New Workspace") { chooseFolder(create = true) })
        lead.add(stack, BorderLayout.NORTH)
        content.add(lead, BorderLayout.CENTER)

        val recent = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            border = JBUI.Borders.compound(
                JBUI.Borders.customLine(JBColor.border(), 0, 1, 0, 0),
                JBUI.Borders.empty(68, 30, 25, 30)
            )
            preferredSize = JBUI.size(350, 460)
            add(JBLabel("Recent Workspaces").apply { font = font.deriveFont(Font.BOLD, JBUI.scale(17).toFloat()) })
            add(Box.createRigidArea(JBUI.size(0, 14)))
            val projects = RecentProjectListActionProvider.getInstance().getActionsWithoutGroups()
            if (projects.isEmpty()) add(JBLabel("No recent workspaces").apply { foreground = UIUtil.getContextHelpForeground() })
            projects.forEach { action ->
                val label = action.templatePresentation.text.orEmpty()
                if (label.isNotEmpty()) add(button(label) { runAction(action) }.apply {
                    toolTipText = action.templatePresentation.description
                })
            }
        }
        content.add(JBScrollPane(recent).apply { border = JBUI.Borders.empty() }, BorderLayout.EAST)
    }

    private fun button(label: String, action: () -> Unit) = JButton(label).apply {
        alignmentX = JComponent.LEFT_ALIGNMENT
        maximumSize = Dimension(Int.MAX_VALUE, JBUI.scale(40))
        addActionListener { action() }
    }

    private fun runAction(action: AnAction) {
        ActionManager.getInstance().tryToExecute(action, null, content, ActionPlaces.WELCOME_SCREEN, true)
    }

    private fun chooseFolder(create: Boolean) {
        val descriptor = FileChooserDescriptorFactory.createSingleFolderDescriptor()
            .withTitle(if (create) "Choose a Parent Folder" else "Open Workspace")
        FileChooser.chooseFile(descriptor, null, content, null) { folder ->
            val base = folder.toNioPath()
            if (!create) {
                ProjectUtil.openOrImport(base)
                return@chooseFile
            }
            val name = Messages.showInputDialog(content, "Workspace name", "New Workspace", null)?.trim()
                ?: return@chooseFile
            val directory = runCatching {
                val namePath = Path.of(name)
                require(name.isNotBlank() && !namePath.isAbsolute && namePath.nameCount == 1 && name !in listOf(".", ".."))
                Files.createDirectory(base.resolve(namePath))
            }
            directory.onSuccess { ProjectUtil.openOrImport(it) }
                .onFailure { Messages.showErrorDialog(content, it.localizedMessage ?: "Invalid workspace name.", "Cannot Create Workspace") }
        }
    }

    override fun getWelcomePanel(): JComponent = content
    override fun setupFrame(frame: JFrame) { frame.title = "Caro-Kann" }
    override fun dispose() = Unit
}

class InitialTheme : AppLifecycleListener {
    override fun appFrameCreated(commandLineArgs: List<String>) {
        val application = ApplicationManager.getApplication()
        if (application.isHeadlessEnvironment) return
        application.invokeLater {
            val properties = PropertiesComponent.getInstance()
            if (properties.getBoolean("caro.kann.theme.initialized")) return@invokeLater
            val manager = LafManager.getInstance()
            val theme = manager.findLaf("CaroKann.Dark") ?: return@invokeLater
            manager.setCurrentUIThemeLookAndFeel(theme)
            manager.updateUI()
            properties.setValue("caro.kann.theme.initialized", true)
        }
    }
}
