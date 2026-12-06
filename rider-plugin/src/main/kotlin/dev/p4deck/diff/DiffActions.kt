package dev.p4deck.diff

import com.intellij.diff.tools.simple.SimpleDiffViewer
import com.intellij.diff.tools.util.DiffDataKeys
import com.intellij.diff.util.Side
import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.DumbAwareToggleAction
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.ui.ColoredListCellRenderer
import com.intellij.ui.SimpleTextAttributes
import dev.p4deck.p4.ChangeFile
import dev.p4deck.p4.P4Exception
import dev.p4deck.p4.P4Service
import dev.p4deck.settings.P4DeckSettings
import dev.p4deck.util.notifyError
import dev.p4deck.util.notifyInfo
import javax.swing.JList

/**
 * Lists the functions and types touched by the changes of the current diff, with the number of
 * changes and added/removed lines; choosing one scrolls to its first change.
 */
class ChangedSymbolsAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = e.getData(DiffDataKeys.DIFF_VIEWER) is SimpleDiffViewer
    }

    private data class Entry(val name: String, val kind: ScopeScanner.Kind?, val side: Side, val line: Int, var changes: Int, var added: Int, var removed: Int)

    override fun actionPerformed(e: AnActionEvent) {
        val viewer = e.getData(DiffDataKeys.DIFF_VIEWER) as? SimpleDiffViewer ?: return
        val scopes = Side.entries.associateWith { DocumentScopes.of(viewer.getEditor(it).document) }
        val entries = LinkedHashMap<String, Entry>()
        for (change in viewer.diffChanges) {
            val added = change.getEndLine(Side.RIGHT) - change.getStartLine(Side.RIGHT)
            val removed = change.getEndLine(Side.LEFT) - change.getStartLine(Side.LEFT)
            val side = if (added > 0) Side.RIGHT else Side.LEFT
            val line = change.getStartLine(side)
            val symbol = ScopeScanner.symbolAt(scopes.getValue(side), line)
            val name = symbol?.name ?: OUTSIDE
            val entry = entries.getOrPut(name) { Entry(name, symbol?.kind, side, line, 0, 0, 0) }
            entry.changes++
            entry.added += added
            entry.removed += removed
        }
        if (entries.isEmpty()) {
            notifyInfo(e.project, "No changes in this file")
            return
        }
        JBPopupFactory.getInstance().createPopupChooserBuilder(entries.values.toList())
            .setTitle("Changed Symbols (${entries.size})")
            .setRenderer(object : ColoredListCellRenderer<Entry>() {
                override fun customizeCellRenderer(list: JList<out Entry>, value: Entry, index: Int, selected: Boolean, hasFocus: Boolean) {
                    icon = when (value.kind) {
                        ScopeScanner.Kind.FUNCTION -> AllIcons.Nodes.Method
                        ScopeScanner.Kind.TYPE -> AllIcons.Nodes.Class
                        else -> AllIcons.Nodes.Folder
                    }
                    append(value.name, if (value.kind == null) SimpleTextAttributes.GRAYED_ATTRIBUTES else SimpleTextAttributes.REGULAR_ATTRIBUTES)
                    append("   ${value.changes} change${if (value.changes == 1) "" else "s"}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
                    if (value.added > 0) append("  +${value.added}", SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, ADDED))
                    if (value.removed > 0) append("  −${value.removed}", SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, REMOVED))
                    append("   line ${value.line + 1}", SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES)
                }
            })
            .setNamerForFiltering { it.name }
            .setItemChosenCallback { entry ->
                val editor = viewer.getEditor(entry.side)
                scrollTo(editor, entry.line)
                editor.contentComponent.requestFocusInWindow()
            }
            .createPopup()
            .showInBestPositionFor(e.dataContext)
    }

    companion object {
        private const val OUTSIDE = "(outside functions)"
        private val ADDED = com.intellij.ui.JBColor(0x067D17, 0x62B543)
        private val REMOVED = com.intellij.ui.JBColor(0xC7222D, 0xE06C75)
    }
}

/** Diff toolbar menu with the P4Deck diff options. */
class DiffOptionsGroup : DefaultActionGroup() {
    init {
        templatePresentation.isPopupGroup = true
        templatePresentation.icon = AllIcons.General.Settings
        add(object : DumbAwareToggleAction("Follow Navigation into Changelist Diff",
            "Ctrl+B / Ctrl+Click into another file of this changelist opens that file's diff", null) {
            override fun getActionUpdateThread() = ActionUpdateThread.EDT
            override fun isSelected(e: AnActionEvent) = P4DeckSettings.getInstance().state.followNavigationIntoDiff
            override fun setSelected(e: AnActionEvent, state: Boolean) { P4DeckSettings.getInstance().state.followNavigationIntoDiff = state }
        })
        add(object : DumbAwareToggleAction("Color Symbols (Types, Macros, Functions, Members)",
            "Guess symbol kinds from naming and syntax and color them like the main editor (applies to newly shown files)", null) {
            override fun getActionUpdateThread() = ActionUpdateThread.EDT
            override fun isSelected(e: AnActionEvent) = P4DeckSettings.getInstance().state.diffSymbolColors
            override fun setSelected(e: AnActionEvent, state: Boolean) { P4DeckSettings.getInstance().state.diffSymbolColors = state }
        })
        add(object : DumbAwareToggleAction("Highlight Symbol Under Caret",
            "Mark every occurrence of the identifier under the caret on both sides (applies to newly shown files)", null) {
            override fun getActionUpdateThread() = ActionUpdateThread.EDT
            override fun isSelected(e: AnActionEvent) = P4DeckSettings.getInstance().state.diffCaretOccurrences
            override fun setSelected(e: AnActionEvent, state: Boolean) { P4DeckSettings.getInstance().state.diffCaretOccurrences = state }
        })
        add(object : DumbAwareToggleAction("Show Enclosing Scopes",
            "Pin the enclosing class, function and blocks above the diff (applies to newly shown files)", null) {
            override fun getActionUpdateThread() = ActionUpdateThread.EDT
            override fun isSelected(e: AnActionEvent) = P4DeckSettings.getInstance().state.stickyScopes
            override fun setSelected(e: AnActionEvent, state: Boolean) { P4DeckSettings.getInstance().state.stickyScopes = state }
        })
    }

    override fun getActionUpdateThread() = ActionUpdateThread.EDT
}

/** From a normal editor: opens the diff of the changelist the file is opened in, at the caret line. */
class ShowInChangelistDiffAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val file = e.getData(CommonDataKeys.VIRTUAL_FILE)
        e.presentation.isEnabledAndVisible = e.project != null && file != null && file.isInLocalFileSystem && !file.isDirectory
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val file = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return
        val line = e.getData(CommonDataKeys.EDITOR)?.caretModel?.logicalPosition?.line?.plus(1)
        object : Task.Backgroundable(project, "Finding changelist of ${file.name}", true) {
            override fun run(indicator: ProgressIndicator) {
                val service = P4Service.getInstance(project)
                val stat = service.fstat(file.path) ?: throw P4Exception("${file.name} is not in the Perforce workspace")
                if (stat.action.isEmpty()) throw P4Exception("${file.name} is not opened in a changelist")
                val details = service.describe(stat.change.ifEmpty { "default" })
                val target: ChangeFile = details.files.firstOrNull { it.depotPath == stat.depotPath }
                    ?: throw P4Exception("${file.name} is not in change ${details.change.number}")
                ApplicationManager.getApplication().invokeLater { ChangeDiffs.show(project, details, target, line) }
            }

            override fun onThrowable(error: Throwable) = notifyError(project, "Cannot show changelist diff", error)
        }.queue()
    }
}
