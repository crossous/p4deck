package dev.p4deck.diff

import com.intellij.diff.chains.SimpleDiffRequestChain
import com.intellij.diff.editor.ChainDiffVirtualFile
import com.intellij.diff.editor.DiffEditorTabFilesManager
import com.intellij.diff.util.Side
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import dev.p4deck.p4.ChangeDetails
import dev.p4deck.p4.ChangeFile
import dev.p4deck.p4.ChangeKind
import dev.p4deck.p4.Changelist
import dev.p4deck.p4.P4Service
import dev.p4deck.util.notifyError

object ChangeDiffs {
    /**
     * Opens every file of a changelist as one diff chain in an editor tab (F7 / Shift+F7 move
     * between changes across files), starting at [selected], scrolled to [scrollToLine] (1-based)
     * on [side].
     */
    fun show(project: Project, details: ChangeDetails, selected: ChangeFile? = null, scrollToLine: Int? = null, side: Side = Side.RIGHT) {
        val app = ApplicationManager.getApplication()
        if (!app.isDispatchThread) {
            app.invokeLater({ show(project, details, selected, scrollToLine, side) }, project.disposed)
            return
        }
        if (DiffSessions.getInstance(project).reuse(details, selected, scrollToLine, side)) return
        object : Task.Backgroundable(project, "Preparing diff for ${details.change.number}", true) {
            override fun run(indicator: ProgressIndicator) {
                val service = P4Service.getInstance(project)
                // Shelved and submitted files are mapped too, so highlighting uses the real path.
                val local = service.localPaths(details.files.map { it.depotPath })
                val producers = details.files.map { f ->
                    P4DiffProducer(project, details.change, details.kind, f, local[f.depotPath],
                        if (f == selected) scrollToLine else null, details, scrollSide = side)
                }
                if (producers.isEmpty()) return
                val index = selected?.let { s -> details.files.indexOf(s).coerceAtLeast(0) } ?: 0
                ApplicationManager.getApplication().invokeLater {
                    if (project.isDisposed) return@invokeLater
                    val file = openInEditor(project, producers, index, tabTitle(details.change))
                    DiffSessions.getInstance(project).register(details, file, local)
                }
            }

            override fun onThrowable(error: Throwable) = notifyError(project, "Cannot open diff", error)
        }.queue()
    }

    fun openInEditor(project: Project, producers: List<P4DiffProducer>, index: Int, title: String): ChainDiffVirtualFile {
        val chain = SimpleDiffRequestChain.fromProducers(producers, index)
        val file = ChainDiffVirtualFile(chain, title)
        DiffEditorTabFilesManager.getInstance(project).showDiffFile(file, true)
        return file
    }

    private fun tabTitle(change: Changelist): String =
        if (change.isDefault) "Default changelist" else "CL ${change.number}: ${change.title.take(40)}"
}
