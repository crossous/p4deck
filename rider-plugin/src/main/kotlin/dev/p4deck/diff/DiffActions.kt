package dev.p4deck.diff

import com.intellij.diff.FrameDiffTool
import com.intellij.diff.tools.fragmented.UnifiedDiffViewer
import com.intellij.diff.tools.simple.SimpleDiffViewer
import com.intellij.diff.tools.util.side.TwosideTextDiffViewer
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.vfs.LocalFileSystem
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

/**
 * Diff editor and diff tab menus: opens the workspace file of a changelist diff at the caret line.
 * On the left side the line is moved to the matching line of the right side first.
 */
class OpenDiffSourceAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    /** The diff's file, the editor whose caret line to open and the viewer, from the editor or the tab. */
    private class Target(val info: P4DeckDiffInfo, val editor: Editor, val viewer: FrameDiffTool.DiffViewer?)

    private fun target(e: AnActionEvent): Target? {
        val project = e.project ?: return null
        val editor = e.getData(CommonDataKeys.EDITOR)
        editor?.getUserData(P4DeckDiffInfo.KEY)?.let { info ->
            val viewer = e.getData(DiffDataKeys.DIFF_VIEWER) as? FrameDiffTool.DiffViewer
            return Target(info, editor, viewer)
        }
        (e.getData(DiffDataKeys.DIFF_VIEWER) as? UnifiedDiffViewer)?.let { viewer ->
            viewer.request.getUserData(P4DeckDiffInfo.KEY)?.let { return Target(it, viewer.editor, viewer) }
        }
        val file = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return null
        val (info, viewer) = DiffSessions.getInstance(project).shownIn(file) ?: return null
        if (viewer is UnifiedDiffViewer) return Target(info, viewer.editor, viewer)
        val editors = sideEditors(viewer)
        return Target(info, editors[Side.RIGHT] ?: editors.values.firstOrNull() ?: return null, viewer)
    }

    override fun update(e: AnActionEvent) {
        val target = target(e)
        e.presentation.isVisible = target != null
        e.presentation.isEnabled = target != null && !target.info.file.isDelete
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val target = target(e) ?: return
        val info = target.info
        val editor = target.editor
        val side = editor.getUserData(P4DeckDiffInfo.SIDE) ?: Side.RIGHT
        val viewer = target.viewer
        val caret = editor.caretModel.logicalPosition
        val line = when {
            viewer is UnifiedDiffViewer -> viewer.transferLineFromOneside(Side.RIGHT, caret.line)
            side == Side.LEFT && viewer is TwosideTextDiffViewer ->
                viewer.transferPosition(Side.LEFT, com.intellij.diff.util.LineCol(caret.line, caret.column)).line
            else -> caret.line
        }
        val local = DiffSessions.getInstance(project).localFileOf(info, viewer?.let(::rightDocument))
        if (local != null) {
            dev.p4deck.util.openInEditor(project, local, line)
            return
        }
        ApplicationManager.getApplication().executeOnPooledThread {
            val path = runCatching { P4Service.getInstance(project).localPaths(listOf(info.file.depotPath))[info.file.depotPath] }.getOrNull()
            val file = path?.let { LocalFileSystem.getInstance().refreshAndFindFileByPath(it.replace('\\', '/')) }
            ApplicationManager.getApplication().invokeLater {
                if (file != null) dev.p4deck.util.openInEditor(project, file, line)
                else notifyError(project, "Cannot open ${info.file.fileName}", P4Exception("${info.file.depotPath} is not in this workspace"))
            }
        }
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

/**
 * From a normal editor, its tab or the Project view: shows the file in the Pending tab and opens
 * the diff of the changelist it is opened in, at the caret line. Shown for files the last polled
 * snapshot lists as opened (for any local file before the first poll).
 */
class ShowInChangelistDiffAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        val file = e.getData(CommonDataKeys.VIRTUAL_FILE)
        if (project == null || file == null || !file.isInLocalFileSystem || file.isDirectory) {
            e.presentation.isEnabledAndVisible = false
            return
        }
        val service = P4Service.getInstance(project)
        val known = service.pending.localPaths.isNotEmpty() || service.pending.changes.isNotEmpty()
        val opened = service.openedAt(file.path)
        e.presentation.isEnabledAndVisible = opened != null || !known
        e.presentation.text = when (val change = opened?.first) {
            null -> "Open in Pending Changelist"
            "default" -> "Open in Pending Changelist (default)"
            else -> "Open in Pending Changelist $change"
        }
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
                ApplicationManager.getApplication().invokeLater {
                    ChangeDiffs.show(project, details, target, line)
                    dev.p4deck.ui.P4DeckUi.getInstance(project).revealInPending(details.change.number, target.depotPath)
                }
            }

            override fun onThrowable(error: Throwable) = notifyError(project, "Cannot show changelist diff", error)
        }.queue()
    }
}
