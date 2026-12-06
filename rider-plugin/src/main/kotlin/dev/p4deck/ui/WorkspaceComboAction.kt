package dev.p4deck.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.ex.ComboBoxAction
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import dev.p4deck.p4.P4Service
import javax.swing.JComponent

/**
 * Workspace switcher, like P4V's workspace drop-down. The choice applies to this project only and
 * is passed to every p4 call as `-c`; "Default" falls back to P4CONFIG / P4CLIENT.
 */
class WorkspaceComboAction(private val project: Project) : ComboBoxAction() {
    @Volatile private var workspaces: List<String>? = null
    @Volatile private var current: String = "…"

    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val service = P4Service.getInstance(project)
        current = runCatching { service.info().client }.getOrDefault("(no workspace)")
        e.presentation.text = current
        e.presentation.icon = AllIcons.Nodes.Folder
        e.presentation.description = "Perforce workspace used by P4Deck"
        if (workspaces == null) {
            workspaces = emptyList()
            ApplicationManager.getApplication().executeOnPooledThread {
                workspaces = runCatching { service.myWorkspaces() }.getOrDefault(emptyList())
            }
        }
    }

    override fun createPopupActionGroup(button: JComponent, context: DataContext): DefaultActionGroup {
        val service = P4Service.getInstance(project)
        val group = DefaultActionGroup()
        group.add(DumbAwareAction.create("Default (P4CONFIG / P4CLIENT)") { service.switchWorkspace(null) })
        group.addSeparator()
        workspaces.orEmpty().forEach { name ->
            val icon = if (name.equals(current, ignoreCase = true)) AllIcons.Actions.Checked else null
            group.add(DumbAwareAction.create(name, icon) { service.switchWorkspace(name) })
        }
        return group
    }
}
