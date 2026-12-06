package dev.p4deck.diff

import com.intellij.openapi.actionSystem.ActionPromoter
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.project.DumbAwareAction

/**
 * Back / Forward through jumps made from changelist diffs. Both actions share the shortcuts of the
 * IDE's Back and Forward (`use-shortcut-of` in plugin.xml) and are enabled only when there is a diff
 * step to take, so everywhere else the IDE's own navigation runs.
 */
abstract class DiffHistoryAction(private val forward: Boolean) : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
        val editor = e.getData(CommonDataKeys.EDITOR)
        val project = e.project
        e.presentation.isEnabledAndVisible = editor != null && project != null &&
            DiffSessions.getInstance(project).let { if (forward) it.canGoForward(editor) else it.canGoBack(editor) }
    }

    override fun actionPerformed(e: AnActionEvent) {
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return
        val sessions = DiffSessions.getInstance(e.project ?: return)
        if (forward) sessions.goForward(editor) else sessions.goBack(editor)
    }
}

class DiffBackAction : DiffHistoryAction(forward = false)

class DiffForwardAction : DiffHistoryAction(forward = true)

/** Puts the diff history actions ahead of the IDE's Back / Forward for the shared shortcuts. */
class DiffNavigationPromoter : ActionPromoter {
    override fun promote(actions: List<AnAction>, context: DataContext): List<AnAction> =
        actions.filterIsInstance<DiffHistoryAction>()
}
