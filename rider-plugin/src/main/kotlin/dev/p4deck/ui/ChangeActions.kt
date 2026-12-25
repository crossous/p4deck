package dev.p4deck.ui

import com.intellij.icons.AllIcons
import com.intellij.ide.BrowserUtil
import com.intellij.ide.actions.RevealFileAction
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonShortcuts
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.testFramework.LightVirtualFile
import dev.p4deck.diff.RevisionDiffs
import dev.p4deck.p4.ChangeDetails
import dev.p4deck.p4.ChangeFile
import dev.p4deck.p4.ChangeKind
import dev.p4deck.p4.Changelist
import dev.p4deck.p4.P4Exception
import dev.p4deck.p4.P4Ops
import dev.p4deck.p4.P4Service
import dev.p4deck.p4.P4V
import dev.p4deck.query.ChangeFilter
import dev.p4deck.query.Condition
import dev.p4deck.query.Field
import dev.p4deck.query.Op
import dev.p4deck.review.ReviewPanel
import dev.p4deck.review.ReviewStore
import dev.p4deck.swarm.SwarmOps
import dev.p4deck.swarm.SwarmService
import dev.p4deck.util.notifyError
import dev.p4deck.util.notifyInfo
import dev.p4deck.util.notifyWarning
import java.awt.datatransfer.StringSelection
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.Icon

/** The changelist context menu, modelled on P4V's. */
class ChangeActions(private val project: Project, private val tree: ChangeTree) {
    private val service get() = P4Service.getInstance(project)

    private val change get() = tree.selectedChange()
    private val details get() = change?.details
    private val isLocal get() = details?.kind == ChangeKind.PENDING_LOCAL
    private val isNumbered get() = change?.change?.isDefault == false
    private val localFiles get() = tree.selectedFiles().filter { it.changeNode?.details?.kind == ChangeKind.PENDING_LOCAL }

    fun group(): DefaultActionGroup = DefaultActionGroup().apply {
        add(action("Show Diff", AllIcons.Actions.Diff, { change != null }) { tree.showDiff() })
        add(action("Open Source File", AllIcons.Actions.EditSource, { tree.selectedFiles().isNotEmpty() }) { openFiles() }.also {
            it.registerCustomShortcutSet(CommonShortcuts.getEditSource(), tree.component)
        })
        add(openInGroup())
        add(action("Compare with Revision…", AllIcons.Actions.Diff, { revisionCompareTarget() != null }) { compareWithRevision() })
        add(action("Open This Revision (Read-only)", AllIcons.Actions.Preview, { tree.selectedFiles().size == 1 && revisionSpec() != null }) { openRevision() })
        add(action("Changelist Details…", AllIcons.Actions.Properties, { change != null }) { showDetails() })
        add(action("Add to Lookup", AllIcons.Actions.Find, { change != null }) {
            P4DeckUi.getInstance(project).showInLookup(change!!)
        })
        add(action("Show Review Walkthrough", AllIcons.Actions.ListFiles, { tree.selectedFiles().isEmpty() && reviewFile() != null }) {
            ReviewPanel.loadReview(project, reviewFile()!!)
        })
        add(action("Show File History", AllIcons.Vcs.History, { tree.selectedFiles().size == 1 }) { showFileHistory() })
        addSeparator()
        add(action("New Changelist…", AllIcons.General.Add, { true }) { newChange() })
        add(action("Edit Description…", AllIcons.Actions.Edit, { isLocal && isNumbered && tree.selectedFiles().isEmpty() }) { editDescription() })
        add(action("Move Files to Changelist…", AllIcons.Actions.Forward, { localFiles.isNotEmpty() }) { moveFiles() })
        add(action("Get Latest Revision", AllIcons.Actions.CheckOut, { isLocal && (localFiles.isNotEmpty() || details?.files?.isNotEmpty() == true) }) { getLatest() })
        add(resolveGroup())
        addSeparator()
        add(action("Shelve Files", AllIcons.Vcs.ShelveSilent, { isLocal && isNumbered }) { shelve() })
        add(action("Unshelve Files", AllIcons.Vcs.Unshelve, { change?.change?.shelved == true && isNumbered }) { unshelve() })
        add(action("Delete Shelved Files…", AllIcons.Actions.GC, { isLocal && change?.change?.shelved == true }) { deleteShelf() })
        add(action("Diff Shelved Files", AllIcons.Actions.Diff, { tree.selectedShelf()?.files?.isNotEmpty() == true }) { tree.showShelfDiff() })
        add(action("Unshelve", AllIcons.Vcs.Unshelve, { tree.selectedShelf() != null }) { unshelveSelected() })
        add(action("Delete from Shelf…", AllIcons.Actions.GC, { tree.selectedShelf() != null }) { deleteSelectedFromShelf() })
        add(swarmGroup())
        addSeparator()
        add(action("Revert Unchanged Files", AllIcons.Actions.Rollback, { isLocal && tree.selectedFiles().isEmpty() }) { revertUnchanged() })
        add(object : DumbAwareAction("Revert…", null, AllIcons.Actions.Rollback) {
            override fun getActionUpdateThread() = ActionUpdateThread.EDT
            override fun update(e: AnActionEvent) {
                e.presentation.isEnabled = isLocal
                val count = localFiles.size
                e.presentation.text = when {
                    count == 1 -> "Revert File…"
                    count > 1 -> "Revert $count Files…"
                    else -> "Revert Changelist…"
                }
            }
            override fun actionPerformed(e: AnActionEvent) = revert()
        })
        add(action("Submit…", AllIcons.Actions.Commit, { isLocal && isNumbered && tree.selectedFiles().isEmpty() }) { submit() })
        add(action("Delete Changelist…", AllIcons.Actions.Cancel, { isLocal && isNumbered && details?.files?.isEmpty() == true }) { deleteChange() })
        addSeparator()
        add(action("Copy Change Number", null, { isNumbered }) { copy(change!!.change.number) })
        add(action("Copy Description", null, { change != null }) { copy(change!!.change.description) })
        add(action("Copy Depot Path", null, { tree.selectedFiles().isNotEmpty() || tree.selectedShelvedFiles().isNotEmpty() }) {
            copy((tree.selectedFiles().map { it.file } + tree.selectedShelvedFiles().map { it.file }).joinToString("\n") { it.depotPath })
        })
    }

    // Open In -----------------------------------------------------------------------------------

    /** The one file Open In acts on: an open, submitted or shelved file. */
    private val openInFile: ChangeFile?
        get() = (tree.selectedFiles().map { it.file } + tree.selectedShelvedFiles().map { it.file }).singleOrNull()
            ?.takeIf { tree.component.selectionCount == 1 }

    private fun openInGroup() = object : DefaultActionGroup("Open In", true) {
        override fun getActionUpdateThread() = ActionUpdateThread.EDT
        override fun update(e: AnActionEvent) {
            // Nothing in it applies to a changelist, so it only shows for files.
            e.presentation.isVisible = tree.selectedFiles().isNotEmpty() || tree.selectedShelvedFiles().isNotEmpty()
            e.presentation.isEnabled = openInFile != null
        }
    }.apply {
        add(action("P4V Workspace", null, { openInFile != null }) {
            withLocalPath { P4V.selectFile(project, it) }
        })
        add(action("P4V Depot", null, { openInFile != null }) { P4V.selectFile(project, openInFile!!.depotPath) })
        add(action(RevealFileAction.getFileManagerName(), AllIcons.Actions.MenuOpen, { openInFile != null }) {
            withLocalPath { path ->
                val file = Path.of(path)
                if (Files.exists(file)) RevealFileAction.openFile(file)
                else notifyError(project, "Cannot show the file", P4Exception("$path does not exist in the workspace"))
            }
        })
    }

    /** Looks up the workspace path of the Open In file in the background and passes it to [body]. */
    private fun withLocalPath(body: (String) -> Unit) {
        val depotPath = openInFile?.depotPath ?: return
        ApplicationManager.getApplication().executeOnPooledThread {
            runCatching {
                body(service.localPaths(listOf(depotPath))[depotPath] ?: throw P4Exception("$depotPath is not in this workspace"))
            }.onFailure { notifyError(project, "Cannot open ${depotPath.substringAfterLast('/')}", it) }
        }
    }

    // Update and resolve ------------------------------------------------------------------------

    /** The files to update or resolve: the selected open files, or all files of the selected change. */
    private val targetFiles: List<ChangeFile>
        get() = localFiles.map { it.file }.ifEmpty { if (isLocal && tree.selectedFiles().isEmpty()) details?.files.orEmpty() else emptyList() }

    private val unresolvedFiles get() = targetFiles.filter { it.unresolved }

    private fun resolveGroup() = object : DefaultActionGroup("Resolve", true) {
        override fun getActionUpdateThread() = ActionUpdateThread.EDT
        override fun update(e: AnActionEvent) {
            val count = unresolvedFiles.size
            e.presentation.isEnabled = count > 0
            e.presentation.text = if (count > 1) "Resolve $count Files" else "Resolve"
        }
    }.apply {
        templatePresentation.icon = AllIcons.Vcs.Merge
        add(action("Merge…", AllIcons.Vcs.Merge, { unresolvedFiles.size == 1 }) {
            ResolveMerge.merge(project, unresolvedFiles.single().depotPath)
        })
        add(action("Auto Resolve (Accept Merged When No Conflicts)", null, { unresolvedFiles.isNotEmpty() }) { resolve("-am") })
        addSeparator()
        add(action("Accept Source (Theirs)", null, { unresolvedFiles.isNotEmpty() }) { resolve("-at") })
        add(action("Accept Target (Yours)", null, { unresolvedFiles.isNotEmpty() }) { resolve("-ay") })
    }

    private fun getLatest() {
        val files = targetFiles.filter { !it.isAdd }.map { it.depotPath }
        if (files.isEmpty()) return notifyInfo(project, "Newly added files have no depot revision to update to")
        object : Task.Backgroundable(project, "Getting latest revision", false) {
            var left = 0
            override fun run(indicator: ProgressIndicator) {
                val ops = P4Ops(service)
                ops.sync(files)
                indicator.text = "Resolving files that need no decision"
                left = ops.resolveTrivial(files)
            }
            override fun onSuccess() {
                notifyInfo(project, "Updated ${files.size} file(s)" +
                    if (left > 0) "; $left need resolving (right-click → Resolve)" else "; nothing to resolve")
                service.changed()
            }
            override fun onThrowable(error: Throwable) {
                notifyError(project, "Get Latest Revision failed", error)
                service.changed()
            }
        }.queue()
    }

    private fun resolve(mode: String) {
        val files = unresolvedFiles.map { it.depotPath }
        if (files.isEmpty()) return
        val what = when (mode) {
            "-at" -> "accept the incoming revision (theirs) for"
            "-ay" -> "keep the workspace version (yours) of"
            else -> "auto-resolve"
        }
        if (mode == "-at" && Messages.showYesNoDialog(project,
                "Replace the workspace content of ${files.size} file(s) with the incoming revision? Local edits will be lost.",
                "Accept Source", Messages.getWarningIcon()) != Messages.YES) return
        object : Task.Backgroundable(project, "Resolving ${files.size} file(s)", false) {
            var left: List<String> = emptyList()
            override fun run(indicator: ProgressIndicator) { left = P4Ops(service).resolve(files, mode) }
            override fun onSuccess() {
                val done = files.size - left.size
                if (left.isEmpty()) {
                    notifyInfo(project, "Resolved: $what ${files.size} file(s)")
                } else {
                    val names = left.take(5).joinToString(", ") { it.substringAfterLast('/') } + if (left.size > 5) ", …" else ""
                    notifyWarning(project, "${left.size} file(s) still need resolving",
                        (if (done > 0) "Resolved $done; " else "") +
                            "$names ${if (left.size == 1) "has" else "have"} conflicting changes that auto-resolve cannot merge. " +
                            "Use Resolve → Merge… to fix the conflict, or Accept Source / Accept Target.")
                }
                service.changed()
            }
            override fun onThrowable(error: Throwable) {
                notifyError(project, "Resolve failed", error)
                service.changed()
            }
        }.queue()
    }

    // Swarm -------------------------------------------------------------------------------------

    private val swarm get() = SwarmService.getInstance(project)
    private val review get() = change?.change?.let { swarm.cachedReview(it) }
    private val canReview get() = isLocal && isNumbered && tree.selectedFiles().isEmpty()

    private fun swarmGroup() = DefaultActionGroup("Swarm", true).apply {
        templatePresentation.icon = P4DeckIcons.reviewBadge("needsReview")
        add(action("Open Review in Browser", AllIcons.General.Web, { review != null }) {
            swarm.reviewUrl(review!!.id)?.let(BrowserUtil::browse)
        })
        add(action("Update Review…", AllIcons.Actions.Refresh, { canReview && review != null }) { swarmUpdate() })
        add(action("Request Review…", AllIcons.Actions.AddList, { canReview && review == null && swarm.baseUrl != null }) { swarmRequest() })
        add(action("Refresh Review State", null, { isNumbered }) {
            swarm.invalidate(number())
            tree.component.repaint()
        })
    }

    private fun swarmUpdate() {
        val n = number()
        val r = review!!
        if (Messages.showOkCancelDialog(project,
                "Shelve the open files of change $n (replacing its shelf) and add them to review ${r.id} as a new version?",
                "Update Swarm Review", "Update", Messages.getCancelButton(), P4DeckIcons.reviewBadge(r.state)) != Messages.OK) return
        swarmTask("Updating review ${r.id}") { SwarmOps.update(project, n) }
    }

    private fun swarmRequest() {
        val n = number()
        if (Messages.showOkCancelDialog(project,
                "Shelve the open files of change $n and request a Swarm review of them?",
                "Request Swarm Review", "Request Review", Messages.getCancelButton(), P4DeckIcons.reviewBadge("needsReview")) != Messages.OK) return
        swarmTask("Requesting review of $n") { SwarmOps.request(project, n) }
    }

    private fun swarmTask(title: String, body: () -> SwarmOps.Result) {
        object : Task.Backgroundable(project, title, false) {
            var result: SwarmOps.Result? = null
            override fun run(indicator: ProgressIndicator) {
                indicator.text = title
                result = body()
            }
            override fun onCancel() {
                notifyInfo(project, "$title was cancelled")
            }
            override fun onSuccess() {
                result?.let {
                    notifyInfo(project, it.message + (it.url?.let { u -> " — $u" } ?: ""))
                    // Like P4V: show the review once it is requested or updated.
                    it.url?.let(BrowserUtil::browse)
                }
                service.changed()
                tree.component.repaint()
            }
            override fun onThrowable(error: Throwable) {
                com.intellij.openapi.diagnostic.logger<ChangeActions>().info("$title failed: ${error.javaClass.simpleName}: ${error.message}")
                notifyError(project, "$title failed", error)
                service.changed()
            }
        }.queue()
    }

    private fun action(text: String, icon: Icon?, enabled: () -> Boolean, run: () -> Unit) = object : DumbAwareAction(text, null, icon) {
        override fun getActionUpdateThread() = ActionUpdateThread.EDT
        override fun update(e: AnActionEvent) { e.presentation.isEnabled = enabled() }
        override fun actionPerformed(e: AnActionEvent) = run()
    }

    /** Runs a p4 operation in the background, then refreshes all views. */
    private fun p4(title: String, success: String? = null, body: (P4Ops) -> Unit) {
        object : Task.Backgroundable(project, title, false) {
            override fun run(indicator: ProgressIndicator) = body(P4Ops(service))
            override fun onSuccess() {
                success?.let { notifyInfo(project, it) }
                service.changed()
            }
            override fun onThrowable(error: Throwable) {
                com.intellij.openapi.diagnostic.logger<ChangeActions>().info("$title failed: ${error.javaClass.simpleName}: ${error.message}")
                notifyError(project, "$title failed", error)
                service.changed()
            }
        }.queue()
    }

    private fun number() = change!!.change.number

    /** The review p4review wrote for the selected changelist, when there is one. */
    private fun reviewFile() = change?.change?.takeIf { !it.isDefault }?.let { ReviewStore.defaultReviewFile(it.number) }?.takeIf { Files.isRegularFile(it) }

    private fun newChange() = dev.p4deck.actions.NewChangelistAction.create(project)

    private fun editDescription() {
        val n = number()
        val c = change!!
        val sub = listOf(c.change.user, c.change.client, c.details?.let { "${it.files.size} file(s)" }.orEmpty()).filter { it.isNotBlank() }.joinToString(" · ")
        val text = DescriptionDialog.ask(project, "Edit Changelist", "Change $n", sub, c.change.description.trimEnd()) ?: return
        if (text.isBlank()) return
        p4("Updating change $n") { ops -> ops.editDescription(n, text) }
    }

    private fun moveFiles() {
        val files = localFiles.map { it.file.depotPath }
        val current = localFiles.first().changeNode?.change?.number
        val targets = service.pending.changes.filter { it.number != current }
        val newItem = Changelist("new", "", "", "", "pending", 0, false)
        val items = listOf(newItem) + targets
        JBPopupFactory.getInstance().createPopupChooserBuilder(items)
            .setTitle("Move ${files.size} File(s) to Changelist")
            .setRenderer(com.intellij.ui.SimpleListCellRenderer.create("") { c ->
                when {
                    c.number == "new" -> "New changelist…"
                    c.isDefault -> "default"
                    else -> "${c.number}  ${c.title}"
                }
            })
            .setNamerForFiltering { "${it.number} ${it.title}" }
            .setItemChosenCallback { target ->
                if (target.number == "new") {
                    val text = DescriptionDialog.ask(project, "New Changelist", "New changelist", "Move ${files.size} file(s) into a new pending changelist")
                    if (!text.isNullOrBlank()) p4("Moving files") { ops -> ops.move(files, ops.newChange(text)) }
                } else {
                    p4("Moving files") { ops -> ops.move(files, target.number) }
                }
            }
            .createPopup()
            .showInFocusCenter()
    }

    private fun shelve() {
        val n = number()
        val selected = localFiles.map { it.file.depotPath }
        if (change!!.change.shelved && selected.isEmpty() &&
            Messages.showYesNoDialog(project, "Change $n already has shelved files. Replace the shelf with the current files?",
                "Shelve Files", Messages.getQuestionIcon()) != Messages.YES) return
        p4("Shelving change $n", "Shelved change $n") { ops ->
            if (selected.isEmpty()) ops.shelve(n) else ops.shelveFiles(n, selected)
        }
    }

    private fun unshelve() {
        val n = number()
        val target = if (isLocal) n else "default"
        p4("Unshelving change $n", "Unshelved change $n into ${if (target == "default") "the default changelist" else "change $target"}") { ops ->
            ops.unshelve(n, target)
        }
    }

    private fun deleteShelf() {
        val n = number()
        if (Messages.showYesNoDialog(project, "Delete the shelved files of change $n? This cannot be undone.",
                "Delete Shelved Files", Messages.getWarningIcon()) != Messages.YES) return
        p4("Deleting shelf of $n") { ops -> ops.deleteShelf(n) }
    }

    /** The shelved files picked in the tree, or null for the whole shelf (the shelf node is selected). */
    private fun pickedShelvedFiles(): List<String>? =
        if (tree.component.selectionPaths.orEmpty().any { it.lastPathComponent is ShelfNode }) null
        else tree.selectedShelvedFiles().map { it.file.depotPath }

    private fun shelfWhat(n: String, files: List<String>?) =
        if (files == null) "the shelved files of change $n" else if (files.size == 1) files[0].substringAfterLast('/') else "${files.size} shelved files"

    /** Unshelves the picked files (or the whole shelf) into their own change, like P4V's default. */
    private fun unshelveSelected() {
        val n = tree.selectedShelf()?.change?.number ?: return
        val files = pickedShelvedFiles()
        p4("Unshelving from $n", "Unshelved ${shelfWhat(n, files)} into change $n") { ops -> ops.unshelve(n, n, files) }
    }

    private fun deleteSelectedFromShelf() {
        val n = tree.selectedShelf()?.change?.number ?: return
        val files = pickedShelvedFiles()
        if (Messages.showYesNoDialog(project, "Delete ${shelfWhat(n, files)} from the shelf of change $n? This cannot be undone.",
                "Delete Shelved Files", Messages.getWarningIcon()) != Messages.YES) return
        p4("Deleting shelved files of $n") { ops -> ops.deleteShelf(n, files) }
    }

    private fun revertUnchanged() {
        val n = change!!.change.number
        p4("Reverting unchanged files in $n") { ops -> ops.revertUnchanged(n) }
    }

    private fun revert() {
        val n = change!!.change.number
        val files = localFiles.map { it.file.depotPath }
        val what = if (files.isEmpty()) "all ${details?.files?.size ?: 0} files of ${if (n == "default") "the default changelist" else "change $n"}" else "${files.size} file(s)"
        if (Messages.showYesNoDialog(project, "Revert $what? Local edits will be lost.", "Revert", Messages.getWarningIcon()) != Messages.YES) return
        p4("Reverting") { ops -> ops.revert(n, files.ifEmpty { null }) }
    }

    private fun submit() {
        val n = number()
        val count = details?.files?.size ?: 0
        if (Messages.showYesNoDialog(project, "Submit change $n ($count files) to the depot?\n\n${change!!.change.title}",
                "Submit", Messages.getQuestionIcon()) != Messages.YES) return
        var submitted = n
        object : Task.Backgroundable(project, "Submitting change $n", false) {
            override fun run(indicator: ProgressIndicator) { submitted = P4Ops(service).submit(n) }
            override fun onSuccess() { notifyInfo(project, "Submitted as change $submitted"); service.changed() }
            override fun onThrowable(error: Throwable) { notifyError(project, "Submit failed", error); service.changed() }
        }.queue()
    }

    private fun deleteChange() {
        val n = number()
        if (Messages.showYesNoDialog(project, "Delete empty change $n?", "Delete Changelist", Messages.getQuestionIcon()) != Messages.YES) return
        p4("Deleting change $n") { ops -> ops.deleteChange(n) }
    }

    /** Opens the workspace files of the selection; a file outside the workspace opens at its revision instead. */
    private fun openFiles() {
        val files = tree.selectedFiles()
        val fallback = revisionSpec()
        ApplicationManager.getApplication().executeOnPooledThread {
            val paths = service.localPaths(files.map { it.file.depotPath })
            ApplicationManager.getApplication().invokeLater {
                files.forEachIndexed { i, node ->
                    val vFile = paths[node.file.depotPath]?.let { LocalFileSystem.getInstance().refreshAndFindFileByPath(it.replace('\\', '/')) }
                    when {
                        vFile != null -> dev.p4deck.util.openInEditor(project, vFile, focus = i == files.lastIndex)
                        files.size == 1 && fallback != null -> openRevision(node.file, fallback)
                        else -> notifyError(project, "Cannot open ${node.file.fileName}", P4Exception("${node.file.depotPath} is not in this workspace"))
                    }
                }
            }
        }
    }

    /** The revision a file has in this changelist: the submitted or shelved content, or the base of a pending edit. */
    private fun revisionSpec(): String? {
        val node = tree.selectedFiles().singleOrNull() ?: return null
        val f = node.file
        return when (node.changeNode?.details?.kind) {
            ChangeKind.SUBMITTED -> if (f.isDelete || f.rev <= 0) null else "${f.depotPath}#${f.rev}"
            ChangeKind.SHELVED -> if (f.isDelete) null else "${f.depotPath}@=${node.changeNode?.change?.number}"
            ChangeKind.PENDING_LOCAL, ChangeKind.PENDING_REMOTE -> if (f.rev > 0) "${f.depotPath}#${f.rev}" else null
            null -> null
        }
    }

    private fun openRevision() {
        val f = tree.selectedFiles().singleOrNull()?.file ?: return
        openRevision(f, revisionSpec() ?: return)
    }

    private fun openRevision(f: ChangeFile, spec: String) {
        object : Task.Backgroundable(project, "Fetching $spec", true) {
            var bytes = ByteArray(0)
            override fun run(indicator: ProgressIndicator) { bytes = service.client.print(spec) }
            override fun onSuccess() {
                val name = "${f.fileName} ${spec.removePrefix(f.depotPath)}"
                val fileType = FileTypeManager.getInstance().getFileTypeByFileName(f.fileName)
                val vFile = LightVirtualFile(name, fileType, String(bytes, Charsets.UTF_8).replace("\r\n", "\n"))
                vFile.isWritable = false
                OpenFileDescriptor(project, vFile).navigate(true)
            }
            override fun onThrowable(error: Throwable) = notifyError(project, "Cannot fetch $spec", error)
        }.queue()
    }

    /** The file and its changelist for Compare with Revision: a text file with content on the right side. */
    private fun revisionCompareTarget(): kotlin.Pair<ChangeFile, ChangeDetails>? {
        val node = tree.selectedFiles().singleOrNull() ?: return null
        val details = node.changeNode?.details ?: return null
        if (node.file.isBinary || node.file.isDelete || details.kind == ChangeKind.PENDING_REMOTE) return null
        return node.file to details
    }

    private fun compareWithRevision() {
        val (file, details) = revisionCompareTarget() ?: return
        RevisionDiffs.pickRevision(project, file.depotPath, file.rev.takeIf { it > 0 }) { revision ->
            RevisionDiffs.open(project, details, file, "${file.depotPath}#${revision.rev}")
        }
    }

    /** Opens the details dialog, describing the changelist first when its files are not loaded yet. */
    private fun showDetails() {
        val node = change ?: return
        node.details?.let { ChangeDetailsDialog(project, it).show(); return }
        val n = node.change.number
        object : Task.Backgroundable(project, "Loading changelist $n", true) {
            var loaded: ChangeDetails? = null
            override fun run(indicator: ProgressIndicator) { loaded = service.describe(n) }
            override fun onSuccess() { loaded?.let { ChangeDetailsDialog(project, it).show() } }
            override fun onThrowable(error: Throwable) = notifyError(project, "Cannot load changelist $n", error)
        }.queue()
    }

    private fun showFileHistory() {
        val file = tree.selectedFiles().firstOrNull()?.file ?: return
        P4DeckUi.getInstance(project).showSubmitted(ChangeFilter(listOf(Condition(Field.PATH, Op.UNDER, file.depotPath))))
    }

    private fun copy(text: String) = CopyPasteManager.getInstance().setContents(StringSelection(text))
}
