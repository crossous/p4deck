package dev.p4deck.actions

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.InputValidator
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.VirtualFile
import dev.p4deck.diff.ChangeDiffs
import dev.p4deck.diff.RevisionDiffs
import dev.p4deck.diff.P4DiffProducer
import dev.p4deck.p4.ChangeDetails
import dev.p4deck.p4.ChangeFile
import dev.p4deck.p4.ChangeKind
import dev.p4deck.p4.Changelist
import dev.p4deck.p4.P4Exception
import dev.p4deck.p4.P4Ops
import dev.p4deck.p4.P4Service
import dev.p4deck.ui.P4DeckUi
import dev.p4deck.util.notifyError

/** Jumps to a changelist by number, like Ctrl+B in P4V. */
class GoToChangelistAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = e.project != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val input = Messages.showInputDialog(project, "Changelist number:", "Go to Changelist", null, null,
            object : InputValidator {
                override fun checkInput(s: String?) = s?.trim()?.let { it == "default" || it.toLongOrNull() != null } == true
                override fun canClose(s: String?) = checkInput(s)
            })?.trim() ?: return
        goTo(project, input)
    }

    companion object {
        /** Adds the changelist to the Lookup tab; a pending change of this workspace is also selected in Pending. */
        fun goTo(project: Project, number: String) {
            object : Task.Backgroundable(project, "Looking up changelist $number", true) {
                override fun run(indicator: ProgressIndicator) {
                    val details = P4Service.getInstance(project).describe(number, useCache = false)
                    ApplicationManager.getApplication().invokeLater {
                        val ui = P4DeckUi.getInstance(project)
                        ui.showInLookup(details)
                        if (details.kind == ChangeKind.PENDING_LOCAL) ui.pending?.tree?.select(number)
                    }
                }

                override fun onThrowable(error: Throwable) = notifyError(project, "Cannot open changelist $number", error)
            }.queue()
        }
    }
}

/** Creates an empty pending changelist in the current workspace. */
class NewChangelistAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = e.project != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        create(e.project ?: return)
    }

    companion object {
        fun create(project: Project) {
            val text = dev.p4deck.ui.DescriptionDialog.ask(project, "New Changelist", "New changelist", "An empty pending changelist in this workspace")
            if (text.isNullOrBlank()) return
            val service = P4Service.getInstance(project)
            object : Task.Backgroundable(project, "Creating changelist", false) {
                var number = ""
                override fun run(indicator: ProgressIndicator) { number = P4Ops(service).newChange(text) }
                override fun onSuccess() {
                    service.changed()
                    P4DeckUi.getInstance(project).pending?.tree?.let { tree ->
                        ApplicationManager.getApplication().invokeLater { tree.select(number) }
                    }
                }
                override fun onThrowable(error: Throwable) = notifyError(project, "Cannot create changelist", error)
            }.queue()
        }
    }
}

/** Diffs the current file against its have or head revision, or one picked from its history. */
abstract class CompareWithRevisionAction(private val which: Which) : DumbAwareAction() {
    enum class Which { HAVE, HEAD, PICK }

    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val file = e.getData(CommonDataKeys.VIRTUAL_FILE)
        e.presentation.isEnabledAndVisible = e.project != null && file != null && file.isInLocalFileSystem && !file.isDirectory
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val file: VirtualFile = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return
        val line = e.getData(CommonDataKeys.EDITOR)?.caretModel?.logicalPosition?.line?.plus(1)
        object : Task.Backgroundable(project, "Comparing ${file.name}", true) {
            override fun run(indicator: ProgressIndicator) {
                val stat = P4Service.getInstance(project).fstat(file.path)
                    ?: throw P4Exception("${file.name} is not in the Perforce workspace")
                // The workspace file as the right side of a pending change, so the diff gets the
                // same enhancements as a changelist diff.
                val change = Changelist(stat.change.ifEmpty { "default" }, "", "", "", "pending", 0, false)
                val changeFile = ChangeFile(stat.depotPath, stat.action.ifEmpty { "edit" }, stat.haveRev, stat.type)
                val details = ChangeDetails(change, ChangeKind.PENDING_LOCAL, listOf(changeFile))
                val rev = when (which) {
                    Which.HAVE -> stat.haveRev
                    Which.HEAD -> stat.headRev
                    Which.PICK -> {
                        ApplicationManager.getApplication().invokeLater {
                            RevisionDiffs.pickRevision(project, stat.depotPath, stat.haveRev.takeIf { it > 0 }) { r ->
                                RevisionDiffs.open(project, details, changeFile, "${stat.depotPath}#${r.rev}", line)
                            }
                        }
                        return
                    }
                }
                if (rev == 0) throw P4Exception("${file.name} has no ${if (which == Which.HEAD) "head" else "have"} revision (newly added?)")
                RevisionDiffs.open(project, details, changeFile, "${stat.depotPath}#$rev", line)
            }

            override fun onThrowable(error: Throwable) = notifyError(project, "Cannot compare ${file.name}", error)
        }.queue()
    }
}

class CompareWithHaveAction : CompareWithRevisionAction(Which.HAVE)
class CompareWithHeadAction : CompareWithRevisionAction(Which.HEAD)
class CompareWithPickedRevisionAction : CompareWithRevisionAction(Which.PICK)
