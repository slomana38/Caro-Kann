package caro.kann

import com.intellij.ide.AppLifecycleListener
import com.intellij.ide.GeneralLocalSettings
import com.intellij.ide.RecentProjectListActionProvider
import com.intellij.ide.RecentProjectsManager
import com.intellij.ide.ReopenProjectAction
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
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.wm.WelcomeFrameProvider
import com.intellij.openapi.wm.WelcomeScreen
import com.intellij.openapi.wm.WelcomeScreenProvider
import com.intellij.openapi.wm.impl.welcomeScreen.WelcomeFrame
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.WindowRoundedCornersManager
import com.jetbrains.JBR
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.JBUI
import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Font
import java.awt.GradientPaint
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GraphicsEnvironment
import java.awt.RadialGradientPaint
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.event.ActionEvent
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.InputEvent
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import javax.swing.AbstractAction
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JFrame
import javax.swing.JPanel
import javax.swing.JRootPane
import javax.swing.KeyStroke
import javax.swing.Scrollable
import javax.swing.SwingConstants
import javax.swing.event.DocumentEvent
import kotlin.math.hypot
import kotlin.math.roundToInt

internal enum class WorkspaceKind(val badge: String) {
    RUST("Cargo.toml"),
    ZET("Zet"),
    FOLDER("Workspace")
}

internal fun detectWorkspaceKind(path: Path): WorkspaceKind {
    if (!runCatching { Files.isDirectory(path) }.getOrDefault(false)) {
        val lower = path.fileName?.toString()?.lowercase().orEmpty()
        return if (lower == "zet" || lower.startsWith("zet-") || lower.endsWith("-zet")) WorkspaceKind.ZET else WorkspaceKind.FOLDER
    }
    if (hasZetMarker(path)) return WorkspaceKind.ZET
    if (cargoRoot(path) != null) return WorkspaceKind.RUST
    val folderName = path.fileName?.toString()?.lowercase().orEmpty()
    if (folderName == "zet" || folderName.startsWith("zet-") || folderName.endsWith("-zet")) return WorkspaceKind.ZET
    return WorkspaceKind.FOLDER
}

private fun hasZetMarker(path: Path): Boolean = runCatching {
    if (Files.isRegularFile(path.resolve("zet.toml")) ||
        Files.isRegularFile(path.resolve("Zet.toml")) ||
        Files.isRegularFile(path.resolve("zet.ico"))
    ) return@runCatching true
    listOf(path, path.resolve("src")).any { dir ->
        Files.isDirectory(dir) && Files.list(dir).use { stream ->
            stream.limit(64).anyMatch { entry ->
                Files.isRegularFile(entry) && entry.fileName.toString().endsWith(".zet", ignoreCase = true)
            }
        }
    }
}.getOrDefault(false)

internal fun detectGitBranch(path: Path): String? = runCatching {
    val gitRoot = generateSequence(path) { it.parent }.take(2).firstOrNull { dir ->
        Files.isRegularFile(dir.resolve(".git/HEAD"))
    } ?: return@runCatching null
    val head = Files.readString(gitRoot.resolve(".git/HEAD")).lineSequence().firstOrNull()?.trim().orEmpty()
    when {
        head.startsWith("ref: refs/heads/") -> head.removePrefix("ref: refs/heads/").takeIf(String::isNotBlank)
        head.length >= 7 && head.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' } -> head.take(7)
        else -> null
    }
}.getOrNull()

internal fun formatWorkspacePath(rawPath: String, userHome: String = System.getProperty("user.home").orEmpty()): String {
    val clean = rawPath.trim().replace('\\', '/')
    val homeClean = userHome.trim().replace('\\', '/').trimEnd('/')
    if (homeClean.isNotEmpty() && clean.startsWith(homeClean, ignoreCase = true)) {
        val rest = clean.substring(homeClean.length)
        if (rest.isEmpty()) return "~"
        if (rest.startsWith("/")) return "~$rest"
    }
    return clean
}

internal fun defaultProjectsDirectory(userHome: String): Path =
    Path.of(userHome, "Caro-KannProjects")

internal fun resolveWorkspaceStartDirectory(
    userHome: String,
    configuredDirectory: String?,
    setDefaultDirectory: (String) -> Unit = {},
    createDirectories: (Path) -> Unit = { Files.createDirectories(it) },
    isDirectory: (Path) -> Boolean = { Files.isDirectory(it) }
): Path? {
    val home = runCatching { Path.of(userHome) }.getOrNull() ?: return null
    val default = runCatching { defaultProjectsDirectory(userHome) }.getOrNull() ?: return null
    val configured = configuredDirectory?.takeIf(String::isNotBlank)
        ?.let { runCatching { Path.of(it) }.getOrNull() }
        ?.takeIf { runCatching { isDirectory(it) }.getOrDefault(false) }
    val startDirectory = runCatching {
        createDirectories(default)
        configured ?: default
    }.getOrElse {
        configured ?: home.takeIf { path -> runCatching { isDirectory(path) }.getOrDefault(false) }
    }
    if (configuredDirectory.isNullOrBlank() && startDirectory == default &&
        runCatching { isDirectory(default) }.getOrDefault(false)
    ) {
        runCatching { setDefaultDirectory(default.toString()) }
    }
    return startDirectory
}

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

private data class WorkspaceEntry(
    val name: String,
    val rawPath: String,
    val displayPath: String,
    val path: Path?,
    val kind: WorkspaceKind,
    val branch: String?,
    val action: AnAction
)

private class CaroWelcome : WelcomeScreen {
    private val content = JPanel(BorderLayout())
    private val filterField = JBTextField()
    private val cardsStack = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        isOpaque = false
    }
    private val scrollPane: JBScrollPane
    private val heroBitmap = loadResourceImage("/caro-kann-logo.png")
    private val rustBitmap = loadResourceImage("/rust-logo.png")
    private val zetBitmap = loadResourceImage("/zet-logo.png")
    private val tileRustIcon = rustBitmap?.let { HiDpiBitmapIcon(it, 26) }
    private val tileZetIcon = zetBitmap?.let { HiDpiBitmapIcon(it, 26) }
    private val tileFolderIcon = heroBitmap?.let { HiDpiBitmapIcon(it, 26) }

    private var allEntries: List<WorkspaceEntry> = emptyList()
    private var visibleEntries: List<WorkspaceEntry> = emptyList()
    private val cardViews = ArrayList<WorkspaceCard>()
    private var selectedIndex = 0
    private val cargoBadge = CargoStatusBadge()

    init {
        content.preferredSize = JBUI.size(900, 540)
        content.background = Palette.RIGHT_BG

        val leftHero = buildHeroPanel()
        val rightWorkspaces = buildWorkspacesPanel()
        scrollPane = JBScrollPane(WidthTrackingPanel(cardsStack)).apply {
            border = JBUI.Borders.empty()
            isOpaque = false
            viewport.isOpaque = false
            verticalScrollBar.unitIncrement = JBUI.scale(16)
        }
        rightWorkspaces.add(scrollPane, BorderLayout.CENTER)

        content.add(leftHero, BorderLayout.WEST)
        content.add(rightWorkspaces, BorderLayout.CENTER)

        bindShortcuts()
        reloadWorkspaces()
        probeCargoAsync()
    }

    private fun buildHeroPanel(): JComponent {
        val hero = HeroBackdropPanel().apply {
            preferredSize = JBUI.size(356, 540)
            border = JBUI.Borders.empty(32, 32, 20, 32)
        }

        val topCrest = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            isOpaque = false
            heroBitmap?.let { img ->
                add(JBLabel(HiDpiBitmapIcon(img, 122)).apply {
                    alignmentX = Component.CENTER_ALIGNMENT
                })
                add(Box.createRigidArea(JBUI.size(0, 14)))
            }
            add(JBLabel("Caro-Kann").apply {
                alignmentX = Component.CENTER_ALIGNMENT
                foreground = Palette.TEXT_BRIGHT
                font = font.deriveFont(Font.BOLD, JBUI.scale(28).toFloat())
            })
            add(Box.createRigidArea(JBUI.size(0, 8)))
            add(HeroPillLabel("Rust & Zet Workspace").apply {
                alignmentX = Component.CENTER_ALIGNMENT
            })
        }

        val actionsBlock = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            isOpaque = false
            add(Box.createVerticalGlue())
            add(ActionButton("Open Folder", "Ctrl+O", primary = true) { chooseFolder(create = false) })
            add(Box.createRigidArea(JBUI.size(0, 10)))
            add(ActionButton("New Workspace", "Ctrl+N", primary = false) { chooseFolder(create = true) })
            add(Box.createVerticalGlue())
        }

        val monoFont = monoFont(11)
        val bottomMeta = JPanel(BorderLayout()).apply {
            isOpaque = false
            add(JBLabel("v0.1.2").apply {
                foreground = Palette.TEXT_DIM
                font = monoFont
            }, BorderLayout.WEST)
            add(JBLabel("1. e4 c6").apply {
                foreground = Palette.TEXT_DIM
                font = monoFont
            }, BorderLayout.EAST)
        }

        hero.add(topCrest, BorderLayout.NORTH)
        hero.add(actionsBlock, BorderLayout.CENTER)
        hero.add(bottomMeta, BorderLayout.SOUTH)
        return hero
    }

    private fun buildWorkspacesPanel(): JPanel {
        val right = JPanel(BorderLayout()).apply {
            background = Palette.RIGHT_BG
            border = JBUI.Borders.empty(24, 28, 18, 28)
        }

        val header = JPanel(BorderLayout()).apply {
            isOpaque = false
            border = JBUI.Borders.emptyBottom(14)
            add(JBLabel("RECENT WORKSPACES").apply {
                foreground = Palette.SECTION_HEADER
                font = font.deriveFont(Font.BOLD, JBUI.scale(11).toFloat())
            }, BorderLayout.WEST)
            add(SearchFieldBox(filterField), BorderLayout.EAST)
        }

        filterField.emptyText.text = "Filter workspaces..."
        filterField.document.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(event: DocumentEvent) {
                selectedIndex = 0
                rebuildCardList()
            }
        })
        filterField.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(event: KeyEvent) {
                when (event.keyCode) {
                    KeyEvent.VK_DOWN -> {
                        moveSelection(1)
                        event.consume()
                    }
                    KeyEvent.VK_UP -> {
                        moveSelection(-1)
                        event.consume()
                    }
                    KeyEvent.VK_ENTER -> {
                        openSelected()
                        event.consume()
                    }
                }
            }
        })

        val footer = JPanel(BorderLayout()).apply {
            isOpaque = false
            border = JBUI.Borders.compound(
                JBUI.Borders.customLine(Palette.DIVIDER, 1, 0, 0, 0),
                JBUI.Borders.emptyTop(12)
            )
            add(JBLabel("Double-click or Enter to open · Del to remove").apply {
                foreground = Palette.TEXT_DIM
                font = font.deriveFont(Font.PLAIN, JBUI.scale(11).toFloat())
            }, BorderLayout.WEST)
            add(cargoBadge, BorderLayout.EAST)
        }

        right.add(header, BorderLayout.NORTH)
        right.add(footer, BorderLayout.SOUTH)
        return right
    }

    private fun bindShortcuts() {
        val inputMap = content.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
        val actionMap = content.actionMap

        fun bind(keyStroke: KeyStroke, id: String, block: () -> Unit) {
            inputMap.put(keyStroke, id)
            actionMap.put(id, object : AbstractAction() {
                override fun actionPerformed(event: ActionEvent?) = block()
            })
        }

        bind(KeyStroke.getKeyStroke(KeyEvent.VK_O, InputEvent.CTRL_DOWN_MASK), "caro.openFolder") { chooseFolder(create = false) }
        bind(KeyStroke.getKeyStroke(KeyEvent.VK_N, InputEvent.CTRL_DOWN_MASK), "caro.newWorkspace") { chooseFolder(create = true) }
        bind(KeyStroke.getKeyStroke(KeyEvent.VK_F, InputEvent.CTRL_DOWN_MASK), "caro.focusFilter") { filterField.requestFocusInWindow() }
        bind(KeyStroke.getKeyStroke(KeyEvent.VK_DOWN, 0), "caro.selectNext") { moveSelection(1) }
        bind(KeyStroke.getKeyStroke(KeyEvent.VK_UP, 0), "caro.selectPrev") { moveSelection(-1) }
        bind(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "caro.openSelected") { openSelected() }
        bind(KeyStroke.getKeyStroke(KeyEvent.VK_DELETE, 0), "caro.removeSelected") {
            if (!filterField.hasFocus()) removeAt(selectedIndex)
        }
    }

    private fun reloadWorkspaces() {
        val actions = RecentProjectListActionProvider.getInstance().getActionsWithoutGroups()
        allEntries = actions.mapNotNull { action ->
            if (action is ReopenProjectAction) {
                if (action.isRemoved) return@mapNotNull null
                val rawPath = action.projectPath
                val nioPath = runCatching { Path.of(rawPath) }.getOrNull()
                val name = action.projectNameToDisplay
                    .takeIf { it.isNotBlank() && !it.equals("Reopen Project", ignoreCase = true) }
                    ?: action.projectName?.takeIf { it.isNotBlank() && !it.equals("Reopen Project", ignoreCase = true) }
                    ?: nioPath?.fileName?.toString()
                    ?: rawPath
                val kind = nioPath?.let(::detectWorkspaceKind) ?: WorkspaceKind.FOLDER
                val branch = action.branchName?.takeIf(String::isNotBlank) ?: nioPath?.let(::detectGitBranch)
                WorkspaceEntry(
                    name = name,
                    rawPath = rawPath,
                    displayPath = formatWorkspacePath(rawPath),
                    path = nioPath,
                    kind = kind,
                    branch = branch,
                    action = action
                )
            } else {
                val label = action.templatePresentation.text.orEmpty().trim()
                if (label.isEmpty() || label.equals("Reopen Project", ignoreCase = true)) return@mapNotNull null
                val desc = action.templatePresentation.description.orEmpty()
                WorkspaceEntry(
                    name = label,
                    rawPath = desc,
                    displayPath = formatWorkspacePath(desc.ifEmpty { label }),
                    path = desc.takeIf(String::isNotBlank)?.let { runCatching { Path.of(it) }.getOrNull() },
                    kind = WorkspaceKind.FOLDER,
                    branch = null,
                    action = action
                )
            }
        }
        rebuildCardList()
    }

    private fun rebuildCardList() {
        val query = filterField.text.orEmpty().trim()
        visibleEntries = if (query.isEmpty()) {
            allEntries
        } else {
            allEntries.filter { entry ->
                entry.name.contains(query, ignoreCase = true) ||
                    entry.displayPath.contains(query, ignoreCase = true) ||
                    entry.kind.badge.contains(query, ignoreCase = true) ||
                    (entry.branch?.contains(query, ignoreCase = true) == true)
            }
        }
        selectedIndex = if (visibleEntries.isEmpty()) 0 else selectedIndex.coerceIn(0, visibleEntries.lastIndex)

        cardsStack.removeAll()
        cardViews.clear()

        if (visibleEntries.isEmpty()) {
            cardsStack.add(Box.createRigidArea(JBUI.size(0, 64)))
            val title = if (allEntries.isEmpty()) "No recent workspaces" else "No matching workspaces"
            val subtitle = if (allEntries.isEmpty()) {
                "Open a Cargo or Zet folder, or create a new workspace on the left."
            } else {
                "Try a different search term."
            }
            cardsStack.add(JBLabel(title, SwingConstants.CENTER).apply {
                alignmentX = Component.CENTER_ALIGNMENT
                foreground = Palette.SECTION_HEADER
                font = font.deriveFont(Font.BOLD, JBUI.scale(14).toFloat())
            })
            cardsStack.add(Box.createRigidArea(JBUI.size(0, 6)))
            cardsStack.add(JBLabel(subtitle, SwingConstants.CENTER).apply {
                alignmentX = Component.CENTER_ALIGNMENT
                foreground = Palette.TEXT_DIM
                font = font.deriveFont(Font.PLAIN, JBUI.scale(12).toFloat())
            })
        } else {
            visibleEntries.forEachIndexed { index, entry ->
                if (index > 0) cardsStack.add(Box.createRigidArea(JBUI.size(0, 8)))
                val icon = when (entry.kind) {
                    WorkspaceKind.RUST -> tileRustIcon
                    WorkspaceKind.ZET -> tileZetIcon
                    WorkspaceKind.FOLDER -> tileFolderIcon
                }
                val card = WorkspaceCard(
                    entry = entry,
                    logo = icon,
                    isSelected = { index == selectedIndex },
                    onSelect = { selectIndex(index) },
                    onOpen = {
                        selectIndex(index)
                        runAction(entry.action)
                    },
                    onRemove = { removeAt(index) }
                )
                cardViews.add(card)
                cardsStack.add(card)
            }
        }

        cardsStack.revalidate()
        cardsStack.repaint()
    }

    private fun selectIndex(index: Int) {
        if (visibleEntries.isEmpty()) return
        selectedIndex = index.coerceIn(0, visibleEntries.lastIndex)
        cardViews.forEach(Component::repaint)
        cardViews.getOrNull(selectedIndex)?.let { card ->
            cardsStack.scrollRectToVisible(card.bounds)
        }
    }

    private fun moveSelection(delta: Int) {
        if (visibleEntries.isEmpty()) return
        selectIndex((selectedIndex + delta).coerceIn(0, visibleEntries.lastIndex))
    }

    private fun openSelected() {
        val entry = visibleEntries.getOrNull(selectedIndex) ?: return
        runAction(entry.action)
    }

    private fun removeAt(index: Int) {
        val entry = visibleEntries.getOrNull(index) ?: return
        if (entry.rawPath.isNotBlank()) {
            RecentProjectsManager.getInstance().removePath(entry.rawPath)
            reloadWorkspaces()
        }
    }

    private fun probeCargoAsync() {
        ApplicationManager.getApplication().executeOnPooledThread {
            val found = isCargoDetected()
            ApplicationManager.getApplication().invokeLater {
                cargoBadge.updateState(found)
            }
        }
    }

    private fun isCargoDetected(): Boolean = runCatching {
        val pathEntries = System.getenv("PATH").orEmpty().split(java.io.File.pathSeparatorChar)
        val inPath = pathEntries.asSequence()
            .filter(String::isNotBlank)
            .mapNotNull { runCatching { Path.of(it.trim('"')).resolve("cargo.exe") }.getOrNull() }
            .any(Files::isRegularFile)
        if (inPath) return@runCatching true
        val homeCargo = Path.of(System.getProperty("user.home").orEmpty(), ".cargo", "bin", "cargo.exe")
        Files.isRegularFile(homeCargo)
    }.getOrDefault(false)

    private fun runAction(action: AnAction) {
        ActionManager.getInstance().tryToExecute(action, null, content, ActionPlaces.WELCOME_SCREEN, true)
    }

    private fun chooseFolder(create: Boolean) {
        val descriptor = FileChooserDescriptorFactory.createSingleFolderDescriptor()
            .withTitle(if (create) "Choose a Parent Folder" else "Open Workspace")
        val settings = GeneralLocalSettings.getInstance()
        val userHome = System.getProperty("user.home").orEmpty()
        val configuredDirectory = settings.defaultProjectDirectory
        val startDirectory = resolveWorkspaceStartDirectory(userHome, configuredDirectory, setDefaultDirectory = {
            settings.defaultProjectDirectory = it
        })
        val toSelect = startDirectory?.let { path ->
            runCatching { LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path) }.getOrNull()
        }
        if (toSelect == null) {
            Messages.showErrorDialog(
                content,
                "Could not prepare a folder for the chooser. Check the projects directory and its permissions.",
                "Cannot Open Folder"
            )
            return
        }
        FileChooser.chooseFile(descriptor, null, content, toSelect) { folder ->
            val base = folder.toNioPath()
            if (!create) {
                ProjectUtil.openOrImport(base)
                return@chooseFile
            }
            val name = Messages.showInputDialog(content, "Workspace name", "New Workspace", null)?.trim()
                ?: return@chooseFile
            val directory = runCatching {
                val namePath = Path.of(name)
                require(name.isNotBlank() && !namePath.isAbsolute && namePath.nameCount == 1 && name !in listOf(".", "..")) {
                    "Invalid workspace name."
                }
                Files.createDirectory(base.resolve(namePath))
            }
            directory.onSuccess { ProjectUtil.openOrImport(it) }
                .onFailure { error ->
                    val message = when (error) {
                        is FileAlreadyExistsException -> "A folder named '$name' already exists in this location."
                        else -> error.localizedMessage ?: "Invalid workspace name."
                    }
                    Messages.showErrorDialog(content, message, "Cannot Create Workspace")
                }
        }
    }

    override fun getWelcomePanel(): JComponent = content

    override fun setupFrame(frame: JFrame) {
        frame.title = "Caro-Kann"
        frame.minimumSize = JBUI.size(780, 480)
        runCatching {
            if (WindowRoundedCornersManager.isAvailable()) {
                WindowRoundedCornersManager.setRoundedCorners(frame)
            }
            if (JBR.isWindowDecorationsSupported()) {
                val barHeight = JBUI.scale(32)
                val titleBar = JBR.getWindowDecorations().createCustomTitleBar()
                titleBar.height = barHeight.toFloat()
                titleBar.putProperty("controls.dark", true)
                val header = JPanel(BorderLayout()).apply {
                    background = Color(0x0F, 0x0E, 0x11)
                    preferredSize = Dimension(0, barHeight)
                    border = JBUI.Borders.compound(
                        JBUI.Borders.customLine(Color(0x26, 0x22, 0x29), 0, 0, 1, 0),
                        JBUI.Borders.empty(0, 14, 0, 140)
                    )
                    val titleRow = JPanel().apply {
                        layout = BoxLayout(this, BoxLayout.X_AXIS)
                        isOpaque = false
                        heroBitmap?.let { img ->
                            add(JBLabel(HiDpiBitmapIcon(img, 16)))
                            add(Box.createRigidArea(JBUI.size(8, 0)))
                        }
                        add(JBLabel("Caro-Kann").apply {
                            foreground = Color(0xDD, 0xD6, 0xDA)
                            font = font.deriveFont(Font.BOLD, JBUI.scale(12).toFloat())
                        })
                        add(Box.createRigidArea(JBUI.size(8, 0)))
                        add(JBLabel("·").apply { foreground = Palette.TEXT_DIM })
                        add(Box.createRigidArea(JBUI.size(8, 0)))
                        add(JBLabel("Welcome").apply {
                            foreground = Color(0x85, 0x7C, 0x82)
                            font = monoFont(11)
                        })
                    }
                    add(titleRow, BorderLayout.WEST)
                }
                content.preferredSize = JBUI.size(900, 540 + 32)
                content.add(header, BorderLayout.NORTH)
                JBR.getWindowDecorations().setCustomTitleBar(frame, titleBar)
            }
        }
    }

    override fun dispose() = Unit

    private fun loadResourceImage(resourcePath: String): BufferedImage? = runCatching {
        javaClass.getResourceAsStream(resourcePath)?.use(ImageIO::read)
    }.getOrNull()
}

private object Palette {
    val HERO_BG = Color(0x15, 0x13, 0x18)
    val HERO_CHECKER = Color(255, 255, 255, 4)
    val HERO_GLOW_CENTER = Color(0xD7, 0x52, 0x62, 68)
    val HERO_GLOW_MID = Color(0xD7, 0x52, 0x62, 16)
    val HERO_GLOW_OUTER = Color(0xD7, 0x52, 0x62, 0)
    val HERO_BORDER = Color(0x2C, 0x27, 0x31)

    val RIGHT_BG = Color(0x19, 0x18, 0x1C)
    val DIVIDER = Color(0x27, 0x24, 0x2C)
    val SECTION_HEADER = Color(0xA7, 0x9D, 0xA4)

    val TEXT_BRIGHT = Color(0xF8, 0xF3, 0xF5)
    val TEXT_PRIMARY = Color(0xF3, 0xEC, 0xEF)
    val TEXT_SECONDARY = Color(0x8C, 0x82, 0x89)
    val TEXT_DIM = Color(0x7A, 0x70, 0x77)

    val ACCENT = Color(0xD7, 0x52, 0x62)
    val ACCENT_DARK = Color(0xB6, 0x3A, 0x49)
    val ACCENT_HOVER = Color(0xE3, 0x5F, 0x6F)
    val ACCENT_HOVER_DARK = Color(0xC2, 0x42, 0x52)

    val PILL_BG = Color(0xD7, 0x52, 0x62, 32)
    val PILL_BORDER = Color(0xD7, 0x52, 0x62, 82)
    val PILL_TEXT = Color(0xEA, 0xA0, 0xA9)

    val SECONDARY_BTN_BG = Color(0x20, 0x1D, 0x24)
    val SECONDARY_BTN_HOVER = Color(0x28, 0x24, 0x2E)
    val SECONDARY_BTN_BORDER = Color(0x38, 0x32, 0x3E)

    val CARD_BG = Color(0x1E, 0x1C, 0x22)
    val CARD_HOVER_BG = Color(0x24, 0x21, 0x29)
    val CARD_SEL_LEFT = Color(0x38, 0x21, 0x29)
    val CARD_SEL_RIGHT = Color(0x23, 0x1E, 0x26)
    val CARD_BORDER = Color(0x2E, 0x2A, 0x34)
    val CARD_HOVER_BORDER = Color(0x47, 0x3A, 0x44)

    val TILE_BG = Color(0x14, 0x12, 0x17)
    val TILE_BORDER = Color(0x2B, 0x27, 0x31)
    val TILE_SEL_BORDER = Color(0xD7, 0x52, 0x62, 128)

    val BRANCH_BG = Color(0x2A, 0x26, 0x30)
    val BRANCH_TEXT = Color(0xBD, 0xB3, 0xB9)

    val SEARCH_BG = Color(0x13, 0x12, 0x16)
    val SEARCH_BORDER = Color(0x2D, 0x29, 0x33)

    val STATUS_OK = Color(0x58, 0xB9, 0x87)
    val STATUS_WARN = Color(0xD9, 0x9B, 0x4E)
}

private class HeroBackdropPanel : JPanel(BorderLayout()) {
    init {
        isOpaque = true
        background = Palette.HERO_BG
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.color = Palette.HERO_BG
            g2.fillRect(0, 0, width, height)

            // Subtle Caro-Kann chessboard squares (1. e4 c6 motif)
            val cell = JBUI.scale(36).coerceAtLeast(16)
            g2.color = Palette.HERO_CHECKER
            var row = 0
            var y = 0
            while (y < height) {
                var col = row and 1
                var x = col * cell
                while (x < width) {
                    g2.fillRect(x, y, cell, cell)
                    x += cell * 2
                }
                y += cell
                row++
            }

            // Soft radial ruby aura behind the 122px hero crest
            val cx = width / 2f
            val cy = JBUI.scale(96).toFloat()
            val radius = JBUI.scale(148).toFloat()
            if (radius > 1f) {
                g2.paint = RadialGradientPaint(
                    cx, cy, radius,
                    floatArrayOf(0f, 0.52f, 1f),
                    arrayOf(Palette.HERO_GLOW_CENTER, Palette.HERO_GLOW_MID, Palette.HERO_GLOW_OUTER)
                )
                g2.fillRect(0, 0, width, height)
            }

            // Right divider line
            val borderW = JBUI.scale(1).coerceAtLeast(1)
            g2.color = Palette.HERO_BORDER
            g2.fillRect(width - borderW, 0, borderW, height)
        } finally {
            g2.dispose()
        }
    }
}

private class HeroPillLabel(private val text: String) : JComponent() {
    init {
        isOpaque = false
        font = Font(Font.SANS_SERIF, Font.BOLD, JBUI.scale(11))
    }

    override fun getPreferredSize(): Dimension {
        val fm = getFontMetrics(font)
        return Dimension(fm.stringWidth(text) + JBUI.scale(24), fm.height + JBUI.scale(8))
    }

    override fun getMaximumSize(): Dimension = preferredSize

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            val arc = height.toFloat()
            val shape = RoundRectangle2D.Float(0.5f, 0.5f, width - 1f, height - 1f, arc, arc)
            g2.color = Palette.PILL_BG
            g2.fill(shape)
            g2.color = Palette.PILL_BORDER
            g2.stroke = BasicStroke(1f)
            g2.draw(shape)

            g2.font = font
            g2.color = Palette.PILL_TEXT
            val fm = g2.fontMetrics
            val tx = (width - fm.stringWidth(text)) / 2
            val ty = (height - fm.height) / 2 + fm.ascent
            g2.drawString(text, tx, ty)
        } finally {
            g2.dispose()
        }
    }
}

private class ActionButton(
    private val label: String,
    private val shortcut: String,
    private val primary: Boolean,
    private val onClick: () -> Unit
) : JPanel() {
    private var hovered = false
    private var pressed = false

    init {
        isOpaque = false
        isFocusable = true
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        accessibleContext?.accessibleName = "$label ($shortcut)"
        val mouse = object : MouseAdapter() {
            override fun mouseEntered(e: MouseEvent) {
                hovered = true
                repaint()
            }
            override fun mouseExited(e: MouseEvent) {
                hovered = false
                pressed = false
                repaint()
            }
            override fun mousePressed(e: MouseEvent) {
                if (e.button == MouseEvent.BUTTON1) {
                    pressed = true
                    repaint()
                }
            }
            override fun mouseReleased(e: MouseEvent) {
                if (e.button == MouseEvent.BUTTON1) {
                    val trigger = pressed && contains(e.point)
                    pressed = false
                    repaint()
                    if (trigger) onClick()
                }
            }
        }
        addMouseListener(mouse)
        addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                if (e.keyCode == KeyEvent.VK_ENTER || e.keyCode == KeyEvent.VK_SPACE) {
                    onClick()
                    e.consume()
                }
            }
        })
        addFocusListener(object : FocusAdapter() {
            override fun focusGained(e: FocusEvent) = repaint()
            override fun focusLost(e: FocusEvent) = repaint()
        })
    }

    override fun getPreferredSize(): Dimension = Dimension(JBUI.scale(292), JBUI.scale(40))
    override fun getMaximumSize(): Dimension = Dimension(Int.MAX_VALUE, JBUI.scale(40))

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            val arc = JBUI.scale(10).toFloat()
            val rect = RoundRectangle2D.Float(0.75f, 0.75f, width - 1.5f, height - 1.5f, arc, arc)
            if (primary) {
                val c1 = if (hovered) Palette.ACCENT_HOVER else Palette.ACCENT
                val c2 = if (hovered) Palette.ACCENT_HOVER_DARK else Palette.ACCENT_DARK
                g2.paint = GradientPaint(0f, 0f, c1, width.toFloat(), height.toFloat(), c2)
                g2.fill(rect)
                g2.color = Color(255, 255, 255, if (hovered) 55 else 28)
                g2.stroke = BasicStroke(1f)
                g2.draw(rect)
            } else {
                g2.color = if (hovered) Palette.SECONDARY_BTN_HOVER else Palette.SECONDARY_BTN_BG
                g2.fill(rect)
                g2.color = if (hovered) Palette.ACCENT else Palette.SECONDARY_BTN_BORDER
                g2.stroke = BasicStroke(1.15f)
                g2.draw(rect)
            }

            val padX = JBUI.scale(14)
            val iconSize = JBUI.scale(15)
            val iconY = (height - iconSize) / 2
            if (primary) {
                paintFolderGlyph(g2, padX, iconY, iconSize, Palette.TEXT_BRIGHT)
            } else {
                paintPlusGlyph(g2, padX, iconY, iconSize, Palette.ACCENT)
            }

            val labelFont = font.deriveFont(if (primary) Font.BOLD else Font.PLAIN, JBUI.scale(12).toFloat())
            g2.font = labelFont
            g2.color = Palette.TEXT_BRIGHT
            val fm = g2.fontMetrics
            g2.drawString(label, padX + iconSize + JBUI.scale(9), (height - fm.height) / 2 + fm.ascent)

            val mono = monoFont(11)
            g2.font = mono
            val mfm = g2.fontMetrics
            g2.color = if (primary) Color(255, 248, 250, 210) else Palette.TEXT_SECONDARY
            g2.drawString(shortcut, width - padX - mfm.stringWidth(shortcut), (height - mfm.height) / 2 + mfm.ascent)
        } finally {
            g2.dispose()
        }
    }

    private fun paintFolderGlyph(g2: Graphics2D, x: Int, y: Int, s: Int, color: Color) {
        g2.color = color
        g2.stroke = BasicStroke(JBUI.scale(1).coerceAtLeast(1) * 1.45f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        val p = Path2D.Float()
        val x0 = x + s * 0.08f
        val x1 = x + s * 0.92f
        val yTop = y + s * 0.20f
        val yTab = y + s * 0.34f
        val yBot = y + s * 0.84f
        p.moveTo(x0, yTab)
        p.lineTo(x0, yTop)
        p.lineTo(x + s * 0.40f, yTop)
        p.lineTo(x + s * 0.50f, yTab)
        p.lineTo(x1, yTab)
        p.lineTo(x1, yBot)
        p.lineTo(x0, yBot)
        p.closePath()
        g2.draw(p)
    }

    private fun paintPlusGlyph(g2: Graphics2D, x: Int, y: Int, s: Int, color: Color) {
        g2.color = color
        g2.stroke = BasicStroke(JBUI.scale(1).coerceAtLeast(1) * 1.65f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        val cx = x + s / 2f
        val cy = y + s / 2f
        val d = s * 0.34f
        g2.drawLine((cx - d).roundToInt(), cy.roundToInt(), (cx + d).roundToInt(), cy.roundToInt())
        g2.drawLine(cx.roundToInt(), (cy - d).roundToInt(), cx.roundToInt(), (cy + d).roundToInt())
    }
}

private class SearchFieldBox(private val field: JBTextField) : JPanel(BorderLayout()) {
    init {
        isOpaque = false
        preferredSize = JBUI.size(214, 30)
        border = JBUI.Borders.empty(0, 10, 0, 8)
        val lens = JBLabel(object : Icon {
            override fun getIconWidth(): Int = JBUI.scale(13)
            override fun getIconHeight(): Int = JBUI.scale(13)
            override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
                val g2 = g.create() as Graphics2D
                try {
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                    g2.color = Palette.TEXT_SECONDARY
                    g2.stroke = BasicStroke(JBUI.scale(1).coerceAtLeast(1) * 1.35f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                    val r = JBUI.scale(8)
                    g2.drawOval(x + 1, y + 1, r, r)
                    g2.drawLine(x + r, y + r, x + JBUI.scale(12), y + JBUI.scale(12))
                } finally {
                    g2.dispose()
                }
            }
        }).apply {
            border = JBUI.Borders.emptyRight(7)
        }
        field.isOpaque = false
        field.border = JBUI.Borders.empty()
        field.foreground = Palette.TEXT_PRIMARY
        field.caretColor = Palette.ACCENT
        field.font = field.font.deriveFont(Font.PLAIN, JBUI.scale(12).toFloat())
        field.addFocusListener(object : FocusAdapter() {
            override fun focusGained(e: FocusEvent) = this@SearchFieldBox.repaint()
            override fun focusLost(e: FocusEvent) = this@SearchFieldBox.repaint()
        })
        add(lens, BorderLayout.WEST)
        add(field, BorderLayout.CENTER)
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val arc = JBUI.scale(8).toFloat()
            val rect = RoundRectangle2D.Float(0.5f, 0.5f, width - 1f, height - 1f, arc, arc)
            g2.color = Palette.SEARCH_BG
            g2.fill(rect)
            g2.color = if (field.hasFocus()) Palette.ACCENT else Palette.SEARCH_BORDER
            g2.stroke = BasicStroke(1.1f)
            g2.draw(rect)
        } finally {
            g2.dispose()
        }
    }
}

private class WorkspaceCard(
    private val entry: WorkspaceEntry,
    private val logo: Icon?,
    private val isSelected: () -> Boolean,
    private val onSelect: () -> Unit,
    private val onOpen: () -> Unit,
    private val onRemove: () -> Unit
) : JPanel() {
    private var hovered = false
    private var overRemove = false

    init {
        isOpaque = false
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        toolTipText = entry.rawPath.ifBlank { entry.displayPath }
        accessibleContext?.accessibleName = "${entry.name} (${entry.kind.badge}) ${entry.displayPath}"

        val mouse = object : MouseAdapter() {
            override fun mouseEntered(e: MouseEvent) {
                hovered = true
                overRemove = removeHitRect().contains(e.point)
                repaint()
            }
            override fun mouseMoved(e: MouseEvent) {
                val nowOver = removeHitRect().contains(e.point)
                if (nowOver != overRemove) {
                    overRemove = nowOver
                    toolTipText = if (overRemove) "Remove from Recent Workspaces" else entry.rawPath.ifBlank { entry.displayPath }
                    repaint()
                }
            }
            override fun mouseExited(e: MouseEvent) {
                hovered = false
                overRemove = false
                repaint()
            }
            override fun mouseClicked(e: MouseEvent) {
                if (e.button != MouseEvent.BUTTON1) return
                if (hovered && removeHitRect().contains(e.point)) {
                    onRemove()
                    return
                }
                onSelect()
                if (e.clickCount >= 2) {
                    onOpen()
                }
            }
        }
        addMouseListener(mouse)
        addMouseMotionListener(mouse)
    }

    override fun getPreferredSize(): Dimension = Dimension(JBUI.scale(420), JBUI.scale(62))
    override fun getMaximumSize(): Dimension = Dimension(Int.MAX_VALUE, JBUI.scale(62))

    private fun removeHitRect(): Rectangle {
        val size = JBUI.scale(20)
        return Rectangle(width - JBUI.scale(12) - size, (height - size) / 2, size, size)
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)

            val selected = isSelected()
            val arc = JBUI.scale(12).toFloat()
            val cardRect = RoundRectangle2D.Float(0.75f, 0.75f, width - 1.5f, height - 1.5f, arc, arc)
            when {
                selected -> {
                    g2.paint = GradientPaint(0f, 0f, Palette.CARD_SEL_LEFT, width.toFloat(), 0f, Palette.CARD_SEL_RIGHT)
                    g2.fill(cardRect)
                    g2.color = Palette.ACCENT
                    g2.stroke = BasicStroke(1.25f)
                    g2.draw(cardRect)
                }
                hovered -> {
                    g2.color = Palette.CARD_HOVER_BG
                    g2.fill(cardRect)
                    g2.color = Palette.CARD_HOVER_BORDER
                    g2.stroke = BasicStroke(1.1f)
                    g2.draw(cardRect)
                }
                else -> {
                    g2.color = Palette.CARD_BG
                    g2.fill(cardRect)
                    g2.color = Palette.CARD_BORDER
                    g2.stroke = BasicStroke(1f)
                    g2.draw(cardRect)
                }
            }

            // Dedicated 42x42 Logo Tile
            val padX = JBUI.scale(12)
            val tileSize = JBUI.scale(42)
            val tileY = (height - tileSize) / 2
            val tileArc = JBUI.scale(10).toFloat()
            val tileRect = RoundRectangle2D.Float(padX.toFloat(), tileY.toFloat(), tileSize.toFloat(), tileSize.toFloat(), tileArc, tileArc)
            g2.color = Palette.TILE_BG
            g2.fill(tileRect)
            g2.color = if (selected) Palette.TILE_SEL_BORDER else Palette.TILE_BORDER
            g2.stroke = BasicStroke(1f)
            g2.draw(tileRect)

            if (logo != null) {
                val lx = padX + (tileSize - logo.iconWidth) / 2
                val ly = tileY + (tileSize - logo.iconHeight) / 2
                logo.paintIcon(this, g2, lx, ly)
            }

            // Right-side Kind Badge + optional hover Remove '×'
            val monoSmall = monoFont(11)
            g2.font = monoSmall
            val badgeFm = g2.fontMetrics
            val badgeText = entry.kind.badge
            val badgePadX = JBUI.scale(8)
            val badgeW = badgeFm.stringWidth(badgeText) + badgePadX * 2
            val badgeH = badgeFm.height + JBUI.scale(4)
            val removeSpace = if (hovered && entry.rawPath.isNotBlank()) JBUI.scale(26) else 0
            val badgeX = width - padX - removeSpace - badgeW
            val badgeY = (height - badgeH) / 2
            val badgeShape = RoundRectangle2D.Float(badgeX.toFloat(), badgeY.toFloat(), badgeW.toFloat(), badgeH.toFloat(), JBUI.scale(7).toFloat(), JBUI.scale(7).toFloat())
            g2.color = Palette.PILL_BG
            g2.fill(badgeShape)
            g2.color = Palette.PILL_BORDER
            g2.draw(badgeShape)
            g2.color = Palette.PILL_TEXT
            g2.drawString(badgeText, badgeX + badgePadX, badgeY + (badgeH - badgeFm.height) / 2 + badgeFm.ascent)

            if (hovered && entry.rawPath.isNotBlank()) {
                val rr = removeHitRect()
                if (overRemove) {
                    g2.color = Palette.PILL_BG
                    g2.fillRoundRect(rr.x, rr.y, rr.width, rr.height, JBUI.scale(6), JBUI.scale(6))
                }
                g2.color = if (overRemove) Palette.ACCENT else Palette.TEXT_SECONDARY
                g2.font = font.deriveFont(Font.BOLD, JBUI.scale(12).toFloat())
                val rfm = g2.fontMetrics
                val mark = "✕"
                g2.drawString(mark, rr.x + (rr.width - rfm.stringWidth(mark)) / 2, rr.y + (rr.height - rfm.height) / 2 + rfm.ascent)
            }

            // Middle Title + Git Branch Pill + Truncated Monospace Path
            val textLeft = padX + tileSize + JBUI.scale(12)
            val textRightLimit = (badgeX - JBUI.scale(12)).coerceAtLeast(textLeft + JBUI.scale(40))
            val availableWidth = textRightLimit - textLeft

            val titleFont = font.deriveFont(Font.BOLD, JBUI.scale(13).toFloat())
            g2.font = titleFont
            val titleFm = g2.fontMetrics

            val branch = entry.branch
            val branchPillW = if (branch != null) {
                g2.font = monoSmall
                val bfm = g2.fontMetrics
                bfm.stringWidth(branch) + JBUI.scale(24)
            } else 0

            g2.font = titleFont
            val maxNameWidth = (availableWidth - (if (branchPillW > 0) branchPillW + JBUI.scale(8) else 0)).coerceAtLeast(JBUI.scale(40))
            val clippedName = ellipsize(entry.name, titleFm, maxNameWidth)
            val topBaseline = tileY + titleFm.ascent + JBUI.scale(2)
            g2.color = Palette.TEXT_BRIGHT
            g2.drawString(clippedName, textLeft, topBaseline)

            if (branch != null) {
                val bx = textLeft + titleFm.stringWidth(clippedName) + JBUI.scale(8)
                if (bx + branchPillW <= textRightLimit) {
                    g2.font = monoSmall
                    val bfm = g2.fontMetrics
                    val bh = bfm.height + JBUI.scale(3)
                    val by = topBaseline - bfm.ascent - JBUI.scale(1)
                    g2.color = Palette.BRANCH_BG
                    g2.fillRoundRect(bx, by, branchPillW, bh, JBUI.scale(6), JBUI.scale(6))
                    g2.color = Palette.BRANCH_TEXT
                    paintBranchGlyph(g2, bx + JBUI.scale(6), by + (bh - JBUI.scale(10)) / 2, JBUI.scale(10))
                    g2.drawString(branch, bx + JBUI.scale(19), topBaseline - JBUI.scale(1))
                }
            }

            g2.font = monoSmall
            val pathFm = g2.fontMetrics
            val clippedPath = ellipsize(entry.displayPath, pathFm, availableWidth)
            val bottomBaseline = tileY + tileSize - JBUI.scale(4)
            g2.color = Palette.TEXT_SECONDARY
            g2.drawString(clippedPath, textLeft, bottomBaseline)
        } finally {
            g2.dispose()
        }
    }

    private fun paintBranchGlyph(g2: Graphics2D, x: Int, y: Int, s: Int) {
        val r = (s * 0.22f).roundToInt().coerceAtLeast(2)
        val xLeft = x + (s * 0.25f).roundToInt()
        val xRight = x + (s * 0.78f).roundToInt()
        val yTop = y + (s * 0.18f).roundToInt()
        val yMid = y + (s * 0.36f).roundToInt()
        val yBot = y + (s * 0.82f).roundToInt()
        g2.stroke = BasicStroke(JBUI.scale(1).coerceAtLeast(1) * 1.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g2.drawOval(xLeft - r / 2, yTop - r / 2, r, r)
        g2.drawOval(xLeft - r / 2, yBot - r / 2, r, r)
        g2.drawOval(xRight - r / 2, yMid - r / 2, r, r)
        g2.drawLine(xLeft, yTop + r / 2, xLeft, yBot - r / 2)
        val curve = Path2D.Float()
        curve.moveTo(xRight.toFloat(), (yMid + r / 2).toFloat())
        curve.curveTo(xRight.toFloat(), (yBot - r).toFloat(), xLeft.toFloat(), (yMid + r).toFloat(), xLeft.toFloat(), (yBot - r / 2).toFloat())
        g2.draw(curve)
    }

    private fun ellipsize(text: String, fm: java.awt.FontMetrics, maxWidth: Int): String {
        if (fm.stringWidth(text) <= maxWidth) return text
        val dots = "..."
        val dotsW = fm.stringWidth(dots)
        if (maxWidth <= dotsW) return dots
        var end = text.length
        while (end > 0 && fm.stringWidth(text.substring(0, end)) + dotsW > maxWidth) {
            end--
        }
        return text.substring(0, end) + dots
    }
}

private val MONO_FAMILY: String by lazy {
    val families = runCatching {
        GraphicsEnvironment.getLocalGraphicsEnvironment().availableFontFamilyNames.toSet()
    }.getOrDefault(emptySet())
    listOf("JetBrains Mono", "Consolas", Font.MONOSPACED).first { it == Font.MONOSPACED || it in families }
}

private fun monoFont(size: Int, style: Int = Font.PLAIN): Font = Font(MONO_FAMILY, style, JBUI.scale(size))

private class CargoStatusBadge : JComponent() {
    private var ready: Boolean? = null

    init {
        isOpaque = false
        font = monoFont(11)
    }

    fun updateState(available: Boolean) {
        ready = available
        revalidate()
        repaint()
    }

    private fun labelText(): String = when (ready) {
        true -> "cargo.exe ready"
        false -> "cargo.exe not in PATH"
        null -> "checking cargo..."
    }

    override fun getPreferredSize(): Dimension {
        val fm = getFontMetrics(font)
        return Dimension(fm.stringWidth(labelText()) + JBUI.scale(16), fm.height + JBUI.scale(2))
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            val dot = JBUI.scale(7)
            val dy = (height - dot) / 2
            g2.color = when (ready) {
                true -> Palette.STATUS_OK
                false -> Palette.STATUS_WARN
                null -> Palette.TEXT_DIM
            }
            g2.fillOval(0, dy, dot, dot)
            g2.font = font
            g2.color = Palette.TEXT_SECONDARY
            val fm = g2.fontMetrics
            g2.drawString(labelText(), dot + JBUI.scale(6), (height - fm.height) / 2 + fm.ascent)
        } finally {
            g2.dispose()
        }
    }
}

private class WidthTrackingPanel(child: JComponent) : JPanel(BorderLayout()), Scrollable {
    init {
        isOpaque = false
        add(child, BorderLayout.NORTH)
    }
    override fun getPreferredScrollableViewportSize(): Dimension = preferredSize
    override fun getScrollableUnitIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int = JBUI.scale(16)
    override fun getScrollableBlockIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int = JBUI.scale(64)
    override fun getScrollableTracksViewportWidth(): Boolean = true
    override fun getScrollableTracksViewportHeight(): Boolean = false
}

private class HiDpiBitmapIcon(private val source: BufferedImage, private val logicalSize: Int) : Icon {
    private var cachedW = -1
    private var cachedH = -1
    private var cached: BufferedImage? = null

    override fun getIconWidth(): Int = JBUI.scale(logicalSize)
    override fun getIconHeight(): Int = JBUI.scale(logicalSize)

    override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
        val w = iconWidth.coerceAtLeast(1)
        val h = iconHeight.coerceAtLeast(1)
        val g2 = g.create() as Graphics2D
        try {
            val tx = g2.transform
            val scaleX = hypot(tx.scaleX, tx.shearY).let { if (it > 0.0) it else 1.0 }
            val scaleY = hypot(tx.shearX, tx.scaleY).let { if (it > 0.0) it else 1.0 }
            val physW = (w * scaleX).roundToInt().coerceAtLeast(1)
            val physH = (h * scaleY).roundToInt().coerceAtLeast(1)
            val bitmap = if (cached != null && cachedW == physW && cachedH == physH) {
                cached!!
            } else {
                downscaleProgressive(source, physW, physH).also {
                    cached = it
                    cachedW = physW
                    cachedH = physH
                }
            }
            g2.translate(x.toDouble(), y.toDouble())
            g2.scale(w.toDouble() / physW, h.toDouble() / physH)
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            g2.drawImage(bitmap, 0, 0, null)
        } finally {
            g2.dispose()
        }
    }

    private fun downscaleProgressive(src: BufferedImage, targetW: Int, targetH: Int): BufferedImage {
        var current = src
        var curW = src.width
        var curH = src.height
        while (curW / 2 >= targetW && curH / 2 >= targetH) {
            curW /= 2
            curH /= 2
            val step = BufferedImage(curW, curH, BufferedImage.TYPE_INT_ARGB)
            val sg = step.createGraphics()
            sg.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            sg.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            sg.drawImage(current, 0, 0, curW, curH, null)
            sg.dispose()
            current = step
        }
        if (curW == targetW && curH == targetH && current.type == BufferedImage.TYPE_INT_ARGB) return current
        val out = BufferedImage(targetW, targetH, BufferedImage.TYPE_INT_ARGB)
        val og = out.createGraphics()
        og.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
        og.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
        og.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        og.drawImage(current, 0, 0, targetW, targetH, null)
        og.dispose()
        return out
    }
}

class InitialTheme : AppLifecycleListener {
    override fun appFrameCreated(commandLineArgs: List<String>) {
        val settings = GeneralLocalSettings.getInstance()
        resolveWorkspaceStartDirectory(
            System.getProperty("user.home").orEmpty(), settings.defaultProjectDirectory,
            setDefaultDirectory = { settings.defaultProjectDirectory = it }
        )
        val application = ApplicationManager.getApplication()
        if (application.isHeadlessEnvironment) return
        val applyTheme = Runnable {
            val properties = PropertiesComponent.getInstance()
            if (properties.getBoolean("caro.kann.theme.initialized")) return@Runnable
            val manager = LafManager.getInstance()
            val theme = manager.findLaf("CaroKann.Dark") ?: return@Runnable
            manager.setCurrentUIThemeLookAndFeel(theme)
            manager.updateUI()
            properties.setValue("caro.kann.theme.initialized", true)
        }
        if (application.isDispatchThread) applyTheme.run() else application.invokeLater(applyTheme)
    }
}
