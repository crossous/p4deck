package dev.p4deck.ui

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.content.Content
import com.intellij.ui.content.ContentFactory
import com.intellij.ui.content.ContentManagerEvent
import com.intellij.ui.content.ContentManagerListener
import com.intellij.ide.projectView.ProjectView
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.ToolWindowId
import dev.p4deck.p4.ChangeDetails
import dev.p4deck.p4.ChangeFile
import dev.p4deck.p4.ChangeKind
import dev.p4deck.query.ChangeFilter
import dev.p4deck.review.ReviewDocument
import dev.p4deck.review.ReviewPanel
import dev.p4deck.review.ReviewStore

const val TOOL_WINDOW_ID = "P4Deck"

/**
 * Tabs: Pending (polled, P4V's Pending), Submitted (P4V's Submitted), Lookup (changelists
 * looked up by number or double-clicked in the other tabs) and Review (a review written with the
 * p4review tool).
 */
class P4DeckToolWindowFactory : ToolWindowFactory, DumbAware {
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val ui = P4DeckUi.getInstance(project)
        val factory = ContentFactory.getInstance()
        val manager = toolWindow.contentManager
        // The header hides tabs that don't fit; drop the "P4Deck" title so all tabs fit
        // in a narrow side window (ToolWindowContentUi.HIDE_ID_LABEL).
        toolWindow.component.putClientProperty("HideIdLabel", "true")

        val pending = PendingPanel(project)
        val submitted = SubmittedPanel(project)
        ui.pending = pending
        ui.submitted = submitted
        ui.pendingContent = factory.createContent(pending, "Pending", false).also {
            it.isCloseable = false
            it.setDisposer(pending)
            manager.addContent(it)
        }
        ui.submittedContent = factory.createContent(submitted, "Submitted", false).also {
            it.isCloseable = false
            it.setDisposer(submitted)
            manager.addContent(it)
        }
        val lookup = LookupPanel(project)
        ui.lookup = lookup
        ui.lookupContent = factory.createContent(lookup, "Lookup", false).also {
            it.isCloseable = false
            it.setDisposer(lookup)
            manager.addContent(it)
        }
        val review = ReviewPanel(project)
        ui.review = review
        ui.reviewContent = factory.createContent(review, "Review", false).also {
            it.isCloseable = false
            it.setDisposer(review)
            manager.addContent(it)
        }
        manager.addContentManagerListener(object : ContentManagerListener {
            override fun selectionChanged(event: ContentManagerEvent) {
                (event.content.component as? SubmittedPanel)?.loadOnce()
            }
        })
    }
}

/** Gives actions access to the tool window panels of a project. */
@Service(Service.Level.PROJECT)
class P4DeckUi(private val project: Project) {
    var pending: PendingPanel? = null
    var submitted: SubmittedPanel? = null
    var pendingContent: Content? = null
    var submittedContent: Content? = null
    var lookup: LookupPanel? = null
    var lookupContent: Content? = null
    var review: ReviewPanel? = null
    var reviewContent: Content? = null

    private fun withToolWindow(body: (ToolWindow) -> Unit) {
        val toolWindow = ToolWindowManager.getInstance(project).getToolWindow(TOOL_WINDOW_ID) ?: return
        toolWindow.activate { body(toolWindow) }
    }

    /** Adds a changelist to the Lookup tab and shows it there. */
    fun showInLookup(details: ChangeDetails) = withToolWindow { toolWindow ->
        lookupContent?.let { toolWindow.contentManager.setSelectedContent(it, true) }
        lookup?.add(details)
    }

    /** Looks up a changelist node: uses its loaded files, or describes it first. */
    fun showInLookup(node: ChangeNode) {
        val details = node.details
        if (details != null) showInLookup(details) else dev.p4deck.actions.GoToChangelistAction.goTo(project, node.change.number)
    }

    /** Shows the Lookup tab with the number field focused. */
    fun focusLookup() = withToolWindow { toolWindow ->
        lookupContent?.let { toolWindow.contentManager.setSelectedContent(it, true) }
        lookup?.focusInput()
    }

    /** Shows a review in the Review tab. */
    fun showReview(document: ReviewDocument) {
        ReviewStore.getInstance(project).show(document)
        withToolWindow { toolWindow -> reviewContent?.let { toolWindow.contentManager.setSelectedContent(it, true) } }
    }

    /**
     * Follows the file a changelist diff shows: selects it in the P4Deck tab in front when that tab
     * lists the changelist, and [local] in the Project view. Tool windows that are not shown are
     * left alone, and neither takes the focus.
     */
    fun revealDiffFile(details: ChangeDetails, file: ChangeFile, local: VirtualFile?) {
        val windows = ToolWindowManager.getInstance(project)
        windows.getToolWindow(TOOL_WINDOW_ID)?.takeIf { it.isVisible }?.let { toolWindow ->
            val tree = when (val panel = toolWindow.contentManager.selectedContent?.component) {
                is ChangesPanel -> panel.tree
                is LookupPanel -> panel.tree
                else -> null
            }
            tree?.revealFile(details.change.number, file.depotPath, details.kind == ChangeKind.SHELVED)
        }
        if (local != null && local.isValid && windows.getToolWindow(ToolWindowId.PROJECT_VIEW)?.isVisible == true) {
            ProjectView.getInstance(project).select(null, local, false)
        }
    }

    /** Shows the Pending tab (without taking focus) with a file of a changelist selected. */
    fun revealInPending(number: String, depotPath: String) {
        val toolWindow = ToolWindowManager.getInstance(project).getToolWindow(TOOL_WINDOW_ID) ?: return
        toolWindow.show {
            pendingContent?.let { toolWindow.contentManager.setSelectedContent(it, false) }
            val tree = pending?.tree ?: return@show
            if (!tree.revealFile(number, depotPath, false)) tree.select(number)
        }
    }

    /** Switches to the Submitted tab with the given filter applied. */
    fun showSubmitted(filter: ChangeFilter) = withToolWindow { toolWindow ->
        submittedContent?.let { toolWindow.contentManager.setSelectedContent(it, true) }
        submitted?.setFilterAndApply(filter)
    }

    companion object {
        fun getInstance(project: Project): P4DeckUi = project.service()
    }
}
