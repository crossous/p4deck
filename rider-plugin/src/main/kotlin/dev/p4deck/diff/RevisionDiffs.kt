package dev.p4deck.diff

import com.intellij.icons.AllIcons
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.ui.ColoredListCellRenderer
import com.intellij.ui.SimpleTextAttributes
import dev.p4deck.p4.ChangeDetails
import dev.p4deck.p4.ChangeFile
import dev.p4deck.p4.FileRevision
import dev.p4deck.p4.P4Service
import dev.p4deck.util.notifyError
import java.text.SimpleDateFormat
import java.util.Date
import javax.swing.JList

/** Compare a file with any revision from its history, in the same diff view as changelist diffs. */
object RevisionDiffs {
    /**
     * Opens [file] (as [details] shows it: the workspace file for a pending change, the submitted or
     * shelved content otherwise) against [baseSpec] in its own diff tab.
     */
    fun open(project: Project, details: ChangeDetails, file: ChangeFile, baseSpec: String, scrollToLine: Int? = null) {
        object : Task.Backgroundable(project, "Preparing diff of ${file.fileName}", true) {
            override fun run(indicator: ProgressIndicator) {
                val local = P4Service.getInstance(project).localPaths(listOf(file.depotPath))[file.depotPath]
                val producer = P4DiffProducer(project, details.change, details.kind, file, local, scrollToLine, details, baseSpec)
                ApplicationManager.getApplication().invokeLater({
                    ChangeDiffs.openInEditor(project, listOf(producer), 0, "${file.fileName} vs ${baseSpec.removePrefix(file.depotPath)}")
                }, project.disposed)
            }

            override fun onThrowable(error: Throwable) = notifyError(project, "Cannot compare ${file.fileName}", error)
        }.queue()
    }

    /** Shows the revisions of [depotPath], newest first, and calls [onChosen] with the one picked. */
    fun pickRevision(project: Project, depotPath: String, current: Int?, onChosen: (FileRevision) -> Unit) {
        val name = depotPath.substringAfterLast('/')
        object : Task.Backgroundable(project, "Loading history of $name", true) {
            var revisions = emptyList<FileRevision>()
            override fun run(indicator: ProgressIndicator) { revisions = P4Service.getInstance(project).filelog(depotPath) }
            override fun onSuccess() {
                if (revisions.isEmpty()) return notifyError(project, "No history", IllegalStateException("$depotPath has no submitted revisions"))
                JBPopupFactory.getInstance().createPopupChooserBuilder(revisions)
                    .setTitle("Compare $name with Revision")
                    .setRenderer(RevisionRenderer(current))
                    .setNamerForFiltering { "#${it.rev} ${it.change} ${it.user} ${it.description}" }
                    .setItemChosenCallback(onChosen)
                    .setVisibleRowCount(15)
                    .createPopup()
                    .showCenteredInCurrentWindow(project)
            }

            override fun onThrowable(error: Throwable) = notifyError(project, "Cannot load history of $name", error)
        }.queue()
    }

    private class RevisionRenderer(private val current: Int?) : ColoredListCellRenderer<FileRevision>() {
        private val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm")

        override fun customizeCellRenderer(list: JList<out FileRevision>, value: FileRevision, index: Int, selected: Boolean, hasFocus: Boolean) {
            icon = if (value.rev == current) AllIcons.Actions.Checked else AllIcons.Vcs.CommitNode
            append("#${value.rev}", SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES)
            append("  ${value.change}", SimpleTextAttributes.REGULAR_ATTRIBUTES)
            append("  ${value.action}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
            append("  ${value.user}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
            if (value.time > 0) append("  ${dateFormat.format(Date(value.time * 1000))}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
            append("   ${value.title.take(100)}", SimpleTextAttributes.REGULAR_ATTRIBUTES)
            toolTipText = value.description.ifBlank { null }
        }
    }
}
