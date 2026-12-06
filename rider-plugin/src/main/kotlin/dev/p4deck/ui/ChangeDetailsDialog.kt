package dev.p4deck.ui

import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorFontType
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.JBColor
import com.intellij.ui.JBSplitter
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.TitledSeparator
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import dev.p4deck.p4.ChangeDetails
import dev.p4deck.p4.ChangeFile
import dev.p4deck.p4.ChangeKind
import dev.p4deck.p4.P4Service
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.text.SimpleDateFormat
import java.util.Date
import javax.swing.Action
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.ScrollPaneConstants

/**
 * Non-modal details of one changelist, like P4V's changelist view: number, status, author,
 * workspace, date, branch, file summary, the full description and the file list (double-click a
 * file for its diff; right-click for the usual changelist menu).
 */
class ChangeDetailsDialog(private val project: Project, private val details: ChangeDetails) : DialogWrapper(project, false) {
    private val tree = ChangeTree(project)

    init {
        val c = details.change
        title = if (c.isDefault) "Default Changelist" else "Changelist ${c.number}"
        isModal = false
        setOKButtonText("Close")
        init()
    }

    override fun createActions(): Array<Action> = arrayOf(okAction)

    override fun createCenterPanel(): JComponent {
        val c = details.change
        val files = details.files
        val date = if (c.time > 0) SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(Date(c.time * 1000)) else ""

        val header = JPanel(BorderLayout(JBUI.scale(10), 0)).apply {
            border = JBUI.Borders.emptyBottom(10)
            add(JBLabel(P4DeckIcons.change(c, details, P4Service.getInstance(project).cachedClient)), BorderLayout.WEST)
            add(JPanel(BorderLayout(0, JBUI.scale(2))).apply {
                isOpaque = false
                add(JBLabel(if (c.isDefault) "Default changelist" else "Change ${c.number}").apply { font = JBFont.h3().asBold() }, BorderLayout.NORTH)
                add(JBLabel(c.title.ifBlank { "(no description)" }).apply { foreground = UIUtil.getContextHelpForeground() }, BorderLayout.CENTER)
            }, BorderLayout.CENTER)
        }

        // Two columns of label/value pairs.
        val grid = JPanel(GridBagLayout())
        val rows = listOf(
            "Status" to status(), "Files" to fileSummary(files),
            "Author" to c.user, "Workspace" to c.client,
            "Date" to date, "Branch" to branches(files).joinToString(", "),
        )
        rows.forEachIndexed { i, (label, value) ->
            val col = (i % 2) * 2
            val gc = GridBagConstraints().apply { gridx = col; gridy = i / 2; anchor = GridBagConstraints.WEST; insets = JBUI.insets(2, if (col == 0) 0 else 16, 2, 6) }
            grid.add(JBLabel("$label:").apply { foreground = UIUtil.getContextHelpForeground() }, gc)
            grid.add(field(value), GridBagConstraints().apply {
                gridx = col + 1; gridy = i / 2; weightx = 1.0; fill = GridBagConstraints.HORIZONTAL; insets = JBUI.insets(2, 0)
            })
        }
        grid.add(JBLabel("Common path:").apply { foreground = UIUtil.getContextHelpForeground() },
            GridBagConstraints().apply { gridx = 0; gridy = 3; anchor = GridBagConstraints.WEST; insets = JBUI.insets(2, 0, 2, 6) })
        grid.add(field(commonDirectory(files)), GridBagConstraints().apply {
            gridx = 1; gridy = 3; gridwidth = 3; weightx = 1.0; fill = GridBagConstraints.HORIZONTAL; insets = JBUI.insets(2, 0)
        })

        val description = JBTextArea(c.description.trimEnd()).apply {
            isEditable = false
            lineWrap = true
            wrapStyleWord = true
            font = UIUtil.getFontWithFallback(EditorColorsManager.getInstance().globalScheme.getFont(EditorFontType.PLAIN))
            margin = JBUI.insets(8)
            caretPosition = 0
        }
        val descriptionScroll = ScrollPaneFactory.createScrollPane(description).apply {
            border = JBUI.Borders.customLine(JBColor.border(), 1)
            horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
        }
        tree.setChanges(listOf(ChangeNode(c, details)))
        tree.expandAll()
        tree.installPopup(ChangeActions(project, tree).group())

        val top = JPanel(BorderLayout(0, JBUI.scale(8))).apply {
            add(JPanel(BorderLayout()).apply {
                add(header, BorderLayout.NORTH)
                add(grid, BorderLayout.CENTER)
            }, BorderLayout.NORTH)
            add(JPanel(BorderLayout(0, JBUI.scale(4))).apply {
                add(TitledSeparator("Description"), BorderLayout.NORTH)
                add(descriptionScroll, BorderLayout.CENTER)
            }, BorderLayout.CENTER)
        }
        val bottom = JPanel(BorderLayout(0, JBUI.scale(4))).apply {
            border = JBUI.Borders.emptyTop(6)
            add(TitledSeparator("Files"), BorderLayout.NORTH)
            add(ScrollPaneFactory.createScrollPane(tree.component).apply { border = JBUI.Borders.customLine(JBColor.border(), 1) }, BorderLayout.CENTER)
        }
        return JBSplitter(true, 0.55f).apply {
            firstComponent = top
            secondComponent = bottom
            preferredSize = Dimension(JBUI.scale(760), JBUI.scale(660))
        }
    }

    private fun status(): String {
        val c = details.change
        return when (details.kind) {
            ChangeKind.SUBMITTED -> "Submitted"
            ChangeKind.PENDING_LOCAL -> if (c.shelved) "Pending in this workspace, shelved" else "Pending in this workspace"
            ChangeKind.SHELVED -> "Pending in ${c.client}, shelved"
            ChangeKind.PENDING_REMOTE -> "Pending in ${c.client}, not shelved"
        }
    }

    private fun field(text: String) = JBTextField(text).apply {
        isEditable = false
        border = JBUI.Borders.empty(1, 2)
        background = null
        caretPosition = 0
    }

    companion object {
        /** Branch roots of the files: the first two depot path segments, e.g. `//depot/main`. */
        fun branches(files: List<ChangeFile>): List<String> =
            files.map { f -> f.depotPath.removePrefix("//").split('/').take(2).joinToString("/", prefix = "//") }.distinct().sorted()

        /** The deepest directory containing every file, e.g. `//depot/main/src/`. */
        fun commonDirectory(files: List<ChangeFile>): String {
            if (files.isEmpty()) return ""
            var prefix = files.first().depotPath.substringBeforeLast('/') + "/"
            for (f in files) {
                while (!f.depotPath.startsWith(prefix)) {
                    prefix = prefix.dropLast(1).substringBeforeLast('/', "") + "/"
                    if (prefix == "/") return ""
                }
            }
            return prefix
        }

        fun fileSummary(files: List<ChangeFile>): String {
            val byAction = files.groupingBy { it.action }.eachCount().entries.sortedByDescending { it.value }
            return "${files.size}" + if (byAction.isEmpty()) "" else "  (" + byAction.joinToString(", ") { "${it.key} ${it.value}" } + ")"
        }
    }
}
