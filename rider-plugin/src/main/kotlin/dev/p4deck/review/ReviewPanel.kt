package dev.p4deck.review

import com.intellij.icons.AllIcons
import com.intellij.ide.BrowserUtil
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.SimpleToolWindowPanel
import com.intellij.diff.util.Side
import com.intellij.ui.CheckboxTree
import com.intellij.ui.CheckedTreeNode
import com.intellij.ui.ColorUtil
import com.intellij.ui.JBColor
import com.intellij.ui.JBSplitter
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.ActionLink
import com.intellij.util.ui.HTMLEditorKitBuilder
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.intellij.util.ui.tree.TreeUtil
import dev.p4deck.diff.ChangeDiffs
import dev.p4deck.p4.P4Exception
import dev.p4deck.p4.P4Service
import dev.p4deck.util.notifyError
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.nio.file.Path
import javax.swing.JEditorPane
import javax.swing.JPanel
import javax.swing.event.HyperlinkEvent
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreeNode
import javax.swing.tree.TreePath

/**
 * The Review tab: reviews written with the `p4review` tool, one node per changelist. Under each:
 * the figures that belong to no entry (when there are any), the findings (most severe first), the
 * chapters of the walkthrough and the mechanical changes. Double-click an entry (or a reference in
 * the detail pane) to open the changelist diff at that place; tick entries off as you read them.
 * Entries and chapters with figures show them under their text, and in an editor tab on request.
 */
class ReviewPanel(private val project: Project) : SimpleToolWindowPanel(true, true), Disposable {
    private val store = ReviewStore.getInstance(project)
    private var documents: List<ReviewDocument> = emptyList()

    private val root = CheckedTreeNode("Reviews")
    private val tree = object : CheckboxTree(Renderer(), root) {
        override fun onNodeStateChanged(node: CheckedTreeNode?) = scheduleSync()

        // CheckboxTree handles double-clicks itself and reports them here.
        override fun onDoubleClick(node: CheckedTreeNode?) = openSelected()
    }
    private val detail = JEditorPane().apply {
        editorKit = HTMLEditorKitBuilder().withWordWrapViewFactory().build()
        isEditable = false
        border = JBUI.Borders.empty(6, 8)
        addHyperlinkListener { e ->
            if (e.eventType != HyperlinkEvent.EventType.ACTIVATED) return@addHyperlinkListener
            val href = e.description ?: return@addHyperlinkListener
            val doc = docOf(selectedNode())
            when {
                href.startsWith("target:") -> currentTargets.getOrNull(href.removePrefix("target:").toInt())?.let { t -> doc?.let { open(it, t) } }
                href.startsWith("http://") || href.startsWith("https://") -> BrowserUtil.browse(href)
            }
        }
    }
    private var currentTargets: List<Target> = emptyList()
    private var syncQueued = false

    private val detailScroll = ScrollPaneFactory.createScrollPane(detail, true)
    /** Holds the text detail, alone or above the figures of the selection. */
    private val detailHolder = JPanel(BorderLayout()).apply { add(detailScroll, BorderLayout.CENTER) }
    /** Created when the first figure is shown. */
    private var figures: FigureView? = null
    /** The change whose figures [figures] shows, for the links in them. */
    private var figureChange: String? = null
    /** Editor tabs already opened for figures, so opening again focuses them. */
    private val figureFiles = HashMap<String, FigureFile>()

    init {
        tree.isRootVisible = false
        tree.showsRootHandles = true
        tree.emptyText.text = "No review loaded"
        tree.emptyText.appendSecondaryText("Ask your agent to review a changelist, or load a review.json", SimpleTextAttributes.GRAYED_ATTRIBUTES, null)
        tree.addTreeSelectionListener { showSelected() }
        tree.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                if (e.keyCode == KeyEvent.VK_ENTER) {
                    openSelected()
                    e.consume()
                }
            }
        })

        val group = DefaultActionGroup().apply {
            add(DumbAwareAction.create("Open Diff", AllIcons.Actions.Diff) { openSelected() })
            add(object : DumbAwareAction("Next Unread", "Select and open the next entry of this review not yet read", AllIcons.Actions.Forward) {
                override fun actionPerformed(e: AnActionEvent) = nextUnread()
                override fun update(e: AnActionEvent) { e.presentation.isEnabled = documents.isNotEmpty() }
                override fun getActionUpdateThread() = ActionUpdateThread.EDT
            })
            add(object : DumbAwareAction("Open Figures in Editor", "Show the figures of the selection in an editor tab", AllIcons.FileTypes.Image) {
                override fun actionPerformed(e: AnActionEvent) = openFiguresInEditor()
                override fun update(e: AnActionEvent) { e.presentation.isEnabled = selectedPage() != null }
                override fun getActionUpdateThread() = ActionUpdateThread.EDT
            })
            addSeparator()
            add(DumbAwareAction.create("Load Review…", AllIcons.Actions.MenuOpen) { chooseFile() })
            add(object : DumbAwareAction("Reload Review", "Read the selected review's file again", AllIcons.Actions.Refresh) {
                override fun actionPerformed(e: AnActionEvent) { docOf(selectedNode())?.source?.let { loadFile(Path.of(it)) } }
                override fun update(e: AnActionEvent) { e.presentation.isEnabled = docOf(selectedNode())?.source != null }
                override fun getActionUpdateThread() = ActionUpdateThread.EDT
            })
            add(object : DumbAwareAction("Close Review", "Remove the selected changelist's review from this tab", AllIcons.Actions.Close) {
                override fun actionPerformed(e: AnActionEvent) { docOf(selectedNode())?.let { store.close(it.change) } }
                override fun update(e: AnActionEvent) { e.presentation.isEnabled = docOf(selectedNode()) != null }
                override fun getActionUpdateThread() = ActionUpdateThread.EDT
            })
            addSeparator()
            add(DumbAwareAction.create("Expand All", AllIcons.Actions.Expandall) { TreeUtil.expandAll(tree) })
            add(DumbAwareAction.create("Collapse All", AllIcons.Actions.Collapseall) { TreeUtil.collapseAll(tree, 0) })
        }
        val toolbar = ActionManager.getInstance().createActionToolbar("P4DeckReviewToolbar", group, true)
        toolbar.targetComponent = tree
        setToolbar(toolbar.component)

        setContent(JBSplitter(true, 0.55f).apply {
            firstComponent = ScrollPaneFactory.createScrollPane(tree, true)
            secondComponent = detailHolder
        })

        project.messageBus.connect(this).subscribe(ReviewStore.TOPIC, ReviewStore.Listener { shown ->
            ApplicationManager.getApplication().invokeLater({
                if (store.documents != documents || shown != null) rebuild(shown) else refreshChecks()
            }, project.disposed)
        })
        store.restore()
        rebuild(store.documents.firstOrNull()?.change)
    }

    override fun dispose() = Unit

    // --- tree -------------------------------------------------------------------------------

    private sealed class Node(label: Any) : CheckedTreeNode(label)
    private class ReviewNode(val doc: ReviewDocument) : Node(doc.change)
    private class GroupNode(val title: String, val chapter: Chapter?) : Node(title)
    private class EntryNode(val entry: Entry, val chapter: Chapter?, val key: String) : Node(entry.id)
    private class HunkNode(val file: DiffFile, val hunk: Hunk) : Node(hunk.id)
    /** The figures placed in no chapter or entry; not a check box, since there is nothing to read off. */
    private class FiguresNode(val count: Int) : DefaultMutableTreeNode("Figures")

    private fun reviewNodes(): List<ReviewNode> = root.children().toList().filterIsInstance<ReviewNode>()

    private fun groups(review: ReviewNode): List<GroupNode> = review.children().toList().filterIsInstance<GroupNode>()

    private fun leaves(review: ReviewNode): List<CheckedTreeNode> =
        groups(review).flatMap { it.children().toList() }.filterIsInstance<CheckedTreeNode>()

    private fun reviewNodeOf(node: Any?): ReviewNode? {
        var n = node as? TreeNode
        while (n != null && n !is ReviewNode) n = n.parent
        return n as? ReviewNode
    }

    private fun docOf(node: Any?): ReviewDocument? = reviewNodeOf(node)?.doc

    /** Names a node across rebuilds: its change, then the group and entry or hunk. */
    private fun nodeKey(node: Any?): String? {
        val change = docOf(node)?.change ?: return null
        return when (node) {
            is ReviewNode -> change
            is FiguresNode -> "$change|figures"
            is GroupNode -> "$change|g:${node.chapter?.id ?: node.title}"
            is EntryNode -> "$change|e:${node.chapter?.id}:${node.entry.id}"
            is HunkNode -> "$change|h:${node.hunk.id}"
            else -> null
        }
    }

    /** Rebuilds the tree; [shown] is a change just shown, which is expanded and selected. */
    private fun rebuild(shown: String?) {
        // Keep what was open and selected, by change and node, so reloading a review changes nothing.
        val before = reviewNodes().map { it.doc.change }.toSet()
        val expanded = reviewNodes().flatMap { listOf(it) + it.children().toList() }
            .filter { tree.isExpanded(TreePath((it as DefaultMutableTreeNode).path)) }
            .mapNotNull { nodeKey(it) }.toSet()
        val selected = nodeKey(selectedNode())
        documents = store.documents
        root.removeAllChildren()
        for (doc in documents) {
            val node = ReviewNode(doc)
            val review = doc.review
            val overview = doc.figuresAt("")
            if (overview.isNotEmpty()) node.add(FiguresNode(overview.size))
            val findings = review.findings()
            if (findings.isNotEmpty()) {
                node.add(GroupNode("Findings", null).apply { findings.forEach { add(EntryNode(it, null, doc.readKey(it))) } })
            }
            for (c in review.chapters()) {
                node.add(GroupNode(c.title, c).apply { c.items().forEach { add(EntryNode(it, c, doc.readKey(it))) } })
            }
            val mechanical = review.mechanical?.hunks().orEmpty().mapNotNull { doc.hunk(it) }
            if (mechanical.isNotEmpty()) {
                node.add(GroupNode("Mechanical changes", null).apply { mechanical.forEach { (f, h) -> add(HunkNode(f, h)) } })
            }
            root.add(node)
        }
        (tree.model as DefaultTreeModel).reload()
        refreshChecks()
        val all = reviewNodes().flatMap { review -> listOf(review) + review.children().toList() + groups(review).flatMap { it.children().toList() } }
        for (node in reviewNodes()) {
            val change = node.doc.change
            if (change == shown && change !in before) {
                // A review shown for the first time opens with its groups expanded.
                tree.expandPath(TreePath(node.path))
                groups(node).forEach { tree.expandPath(TreePath(it.path)) }
                continue
            }
            if (change == shown || nodeKey(node) in expanded) tree.expandPath(TreePath(node.path))
            groups(node).filter { nodeKey(it) in expanded }.forEach { tree.expandPath(TreePath(it.path)) }
        }
        val shownNode = reviewNodes().firstOrNull { it.doc.change == shown }
        val keep = all.firstOrNull { selected != null && nodeKey(it) == selected }
            ?.takeIf { shownNode == null || reviewNodeOf(it) === shownNode }
        val select = (keep ?: shownNode) as? DefaultMutableTreeNode
        if (select != null) {
            tree.selectionPath = TreePath(select.path)
            tree.scrollPathToVisible(TreePath(select.path))
        }
        showSelected()
    }

    /** Sets the check boxes from the store. */
    private fun refreshChecks() {
        for (review in reviewNodes()) {
            val change = review.doc.change
            for (group in groups(review)) {
                for (leaf in group.children().toList().filterIsInstance<CheckedTreeNode>()) leaf.isChecked = store.isRead(change, keyOf(leaf))
                group.isChecked = group.children().toList().filterIsInstance<CheckedTreeNode>().all { it.isChecked }
            }
            review.isChecked = groups(review).all { it.isChecked }
        }
        tree.repaint()
    }

    private fun keyOf(node: Any): String = when (node) {
        is EntryNode -> node.key
        is HunkNode -> node.hunk.id
        else -> ""
    }

    /** Writes the check boxes to the store once the tree has finished propagating a click. */
    private fun scheduleSync() {
        if (syncQueued) return
        syncQueued = true
        ApplicationManager.getApplication().invokeLater({
            syncQueued = false
            for (review in reviewNodes()) {
                val change = review.doc.change
                val (read, unread) = leaves(review).partition { it.isChecked }
                store.setRead(change, unread.map { keyOf(it) }, false)
                store.setRead(change, read.map { keyOf(it) }, true)
            }
        }, project.disposed)
    }

    private inner class Renderer : CheckboxTree.CheckboxTreeCellRenderer(true) {
        override fun customizeRenderer(
            tree: javax.swing.JTree, value: Any, selected: Boolean, expanded: Boolean, leaf: Boolean, row: Int, hasFocus: Boolean,
        ) {
            val r = textRenderer
            when (value) {
                is ReviewNode -> {
                    val doc = value.doc
                    val all = leaves(value)
                    r.icon = AllIcons.Vcs.Changelist
                    r.append("CL ${doc.change}", SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES)
                    r.append("  ${doc.review.title}")
                    val risk = doc.review.risk?.let { "risk $it · " } ?: ""
                    r.append("  $risk${all.count { it.isChecked }}/${all.size} read", SimpleTextAttributes.GRAYED_ATTRIBUTES)
                }
                is FiguresNode -> {
                    r.icon = AllIcons.FileTypes.Image
                    r.append("Figures", SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES)
                    r.append("  ${value.count}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
                }
                is GroupNode -> {
                    r.icon = if (value.chapter == null && value.title == "Findings") AllIcons.General.InspectionsEye else AllIcons.Nodes.Folder
                    r.append(value.title, SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES)
                    r.append("  ${value.childCount}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
                    value.chapter?.let { figureMark(value, it.id) }
                }
                is EntryNode -> {
                    val e = value.entry
                    if (e is Finding) {
                        r.icon = severityIcon(e.severity)
                        r.append("[${e.severity ?: "?"}] ", SimpleTextAttributes.GRAYED_BOLD_ATTRIBUTES)
                        r.append(e.title)
                    } else {
                        val importance = (e as? Item)?.importance
                        r.icon = AllIcons.Nodes.Bookmark.takeIf { importance == "critical" }
                        r.append(e.title, if (importance == "critical" || importance == "important") SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES else SimpleTextAttributes.REGULAR_ATTRIBUTES)
                        importance?.takeIf { it != "important" }?.let { r.append("  $it", SimpleTextAttributes.GRAYED_ATTRIBUTES) }
                    }
                    e.evidence?.let { r.append("  $it", SimpleTextAttributes.GRAYED_ITALIC_ATTRIBUTES) }
                    figureMark(value, e.id)
                }
                is HunkNode -> {
                    r.append(value.file.fileName)
                    r.append("  @@ -${value.hunk.oldStart},${value.hunk.oldLines} +${value.hunk.newStart},${value.hunk.newLines}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
                }
            }
        }
    }

    /** A quiet hint that the entry or chapter has figures. */
    private fun CheckboxTree.CheckboxTreeCellRenderer.figureMark(node: Any, place: String) {
        val n = docOf(node)?.figuresAt(place)?.size ?: 0
        if (n > 0) textRenderer.append(if (n == 1) "  ◆ figure" else "  ◆ $n figures", SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES)
    }

    private fun severityIcon(severity: String?) = when (severity) {
        "blocker", "major" -> AllIcons.General.Error
        "minor" -> AllIcons.General.Warning
        "question" -> AllIcons.General.QuestionDialog
        else -> AllIcons.General.Information
    }

    // --- detail -----------------------------------------------------------------------------

    private fun selectedNode(): Any? = tree.selectionPath?.lastPathComponent

    private fun showSelected() {
        val node = selectedNode()
        val doc = docOf(node)
        currentTargets = emptyList()
        val html = when {
            doc == null -> ""
            node is EntryNode -> entryHtml(doc, node.entry, node.chapter)
            node is HunkNode -> {
                currentTargets = listOf(Target(node.file, node.hunk, ReviewSide.NEW, null, null))
                "<p><b>Mechanical change</b></p>" + ReviewMarkdown.toHtml(doc.review.mechanical?.note) + targetsHtml(currentTargets)
            }
            node is GroupNode && node.chapter != null ->
                "<p><b>${ReviewMarkdown.escape(node.chapter.title)}</b></p>" + ReviewMarkdown.toHtml(node.chapter.intent)
            node is FiguresNode -> ""
            else -> overviewHtml(doc)
        }
        detail.text = "<html><body>$html</body></html>"
        detail.caretPosition = 0
        showFigures()
    }

    /** The place ("" for the Figures node) whose figures the selection shows, and its page. */
    private fun selectedPage(): Pair<String, String>? {
        val node = selectedNode()
        val doc = docOf(node) ?: return null
        val place = when (node) {
            is FiguresNode -> ""
            is EntryNode -> node.entry.id
            is GroupNode -> node.chapter?.id
            else -> null
        } ?: return null
        if (doc.figuresAt(place).isEmpty()) return null
        return doc.figurePages[place]?.let { place to it }
    }

    /** The figures of the selection under the text, or only the figures for the Figures node. */
    private fun showFigures() {
        val node = selectedNode()
        val page = selectedPage()
        detailHolder.removeAll()
        if (page == null) {
            detailHolder.add(detailScroll, BorderLayout.CENTER)
        } else {
            figureChange = docOf(node)?.change
            val view = figures ?: FigureView.create(this, { ref -> figureChange?.let { selectEntry(it, ref) } }, { p, l, o ->
                figureChange?.let { openDiffAt(it, p, l, o) }
            }).also { figures = it }
            view.show(page.second)
            val figurePane = JPanel(BorderLayout()).apply {
                add(JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0)).apply {
                    border = JBUI.Borders.empty(2, 0)
                    add(ActionLink("Open in editor") { openFiguresInEditor() })
                }, BorderLayout.NORTH)
                add(view.component, BorderLayout.CENTER)
            }
            if (node is FiguresNode) detailHolder.add(figurePane, BorderLayout.CENTER)
            else detailHolder.add(JBSplitter(true, "P4Deck.Review.FigureSplit", 0.3f).apply {
                firstComponent = detailScroll
                secondComponent = figurePane
            }, BorderLayout.CENTER)
        }
        detailHolder.revalidate()
        detailHolder.repaint()
    }

    /** Shows the figures of the selection in an editor tab, where they have room. */
    private fun openFiguresInEditor() {
        val (place, page) = selectedPage() ?: return
        val doc = docOf(selectedNode()) ?: return
        val change = doc.change
        val title = when {
            place.isEmpty() -> "Figures"
            else -> doc.figuresAt(place).singleOrNull()?.title ?: "Figures"
        }
        val key = "$change/$place"
        val file = figureFiles[key]?.takeIf { it.html == page }
            ?: FigureFile("CL $change: $title", page, { ref -> selectEntry(change, ref) }, { p, l, o -> openDiffAt(change, p, l, o) })
                .also { figureFiles[key] = it }
        FileEditorManager.getInstance(project).openFile(file, true)
    }

    /** Selects the entry a figure links to (`f-<finding id>` or `i-<item id>`) in a change's review. */
    private fun selectEntry(change: String, ref: String) {
        val id = ref.substringAfter('-')
        val review = reviewNodes().firstOrNull { it.doc.change == change } ?: return
        val node = groups(review).flatMap { it.children().toList() }.filterIsInstance<EntryNode>()
            .firstOrNull { it.entry.id == id && (it.entry is Finding) == ref.startsWith("f-") } ?: return
        val path = TreePath(node.path)
        tree.selectionPath = path
        tree.scrollPathToVisible(path)
    }

    /** Opens the diff at a place a figure links to. */
    private fun openDiffAt(change: String, depotPath: String, line: Int?, old: Boolean) {
        val doc = documents.firstOrNull { it.change == change } ?: return
        val file = doc.diff.files().firstOrNull { it.depotPath.equals(depotPath, ignoreCase = true) } ?: return
        val side = if (old) ReviewSide.OLD else ReviewSide.NEW
        val hunk = line?.let { l -> file.hunks().firstOrNull { it.covers(side, l) } } ?: file.hunks().firstOrNull()
        open(doc, Target(file, hunk, side, line, line))
    }

    private fun overviewHtml(doc: ReviewDocument): String = buildString {
        val r = doc.review
        append("<p><b>CL ${ReviewMarkdown.escape(doc.change)}: ${ReviewMarkdown.escape(r.title)}</b></p>")
        append(ReviewMarkdown.toHtml(r.summary))
        val chapters = r.chapters().filter { !it.intent.isNullOrBlank() }
        if (chapters.isNotEmpty()) {
            append("<ul>")
            chapters.forEach { append("<li><b>${ReviewMarkdown.escape(it.title)}</b>: ${ReviewMarkdown.toHtml(it.intent).removePrefix("<p>").removeSuffix("</p>")}</li>") }
            append("</ul>")
        }
        doc.source?.let { append("<p><font color=\"${gray()}\">${ReviewMarkdown.escape(it)}</font></p>") }
    }

    private fun entryHtml(doc: ReviewDocument, entry: Entry, chapter: Chapter?): String = buildString {
        currentTargets = doc.targets(entry.anchors())
        val tags = listOfNotNull((entry as? Finding)?.severity, (entry as? Item)?.importance, entry.evidence, chapter?.title)
        append("<p><b>${ReviewMarkdown.escape(entry.title)}</b><br><font color=\"${gray()}\">${ReviewMarkdown.escape(tags.joinToString(" · "))}</font></p>")
        append(ReviewMarkdown.toHtml(entry.body))
        append(targetsHtml(currentTargets))
        val unresolved = entry.anchors().count { doc.resolve(it).isEmpty() }
        if (unresolved > 0) append("<p><font color=\"${gray()}\">$unresolved reference(s) not found in the diff.</font></p>")
    }

    private fun targetsHtml(targets: List<Target>): String = buildString {
        targets.forEachIndexed { i, t ->
            val (side, line) = t.openAt()
            val where = line?.let { ":$it" + (if (side == ReviewSide.OLD) " (old)" else "") } ?: ""
            append("<p><a href=\"target:$i\">${ReviewMarkdown.escape(t.file.depotPath)}$where</a></p>")
            t.hunk?.let { append(hunkHtml(it, t)) } ?: t.file.note?.let { append("<p>${ReviewMarkdown.escape(it)}</p>") }
            if (t.hunk == null && t.file.binary) append("<p><font color=\"${gray()}\">binary file</font></p>")
        }
    }

    private fun hunkHtml(hunk: Hunk, target: Target): String = buildString {
        val added = ColorUtil.toHtmlColor(JBColor(0xE6F4EA, 0x294436))
        val removed = ColorUtil.toHtmlColor(JBColor(0xFCE8E6, 0x4C2B2B))
        val marked = ColorUtil.toHtmlColor(JBColor(0xFFF3C4, 0x5A4F25))
        val range = target.line?.let { it..(target.endLine ?: it) }
        append("<table cellspacing=\"0\" cellpadding=\"0\" width=\"100%\">")
        var old = hunk.oldStart
        var new = hunk.newStart
        for (l in hunk.lines()) {
            val kind = l.firstOrNull() ?: ' '
            val oldNo = if (kind != '+') old else null
            val newNo = if (kind != '-') new else null
            val inRange = range != null && ((target.side == ReviewSide.OLD && oldNo in range) || (target.side == ReviewSide.NEW && newNo in range))
            val bg = when {
                inRange -> marked
                kind == '+' -> added
                kind == '-' -> removed
                else -> null
            }
            append("<tr")
            bg?.let { append(" bgcolor=\"$it\"") }
            append("><td width=\"40\" align=\"right\"><font color=\"${gray()}\">${oldNo ?: ""}</font></td>")
            append("<td width=\"40\" align=\"right\"><font color=\"${gray()}\">${newNo ?: ""}</font></td>")
            append("<td><code>${ReviewMarkdown.escape(l).replace(" ", "&nbsp;")}</code></td></tr>")
            if (kind != '+') old++
            if (kind != '-') new++
        }
        append("</table>")
    }

    private fun gray(): String = ColorUtil.toHtmlColor(UIUtil.getContextHelpForeground())

    // --- actions ----------------------------------------------------------------------------

    private fun openSelected() {
        val node = selectedNode()
        if (node is FiguresNode) return openFiguresInEditor()
        val doc = docOf(node) ?: return
        val target = when (node) {
            is EntryNode -> doc.targets(node.entry.anchors()).firstOrNull()
            is HunkNode -> Target(node.file, node.hunk, ReviewSide.NEW, null, null)
            else -> null
        } ?: return
        open(doc, target)
    }

    private fun open(doc: ReviewDocument, target: Target) {
        val (side, line) = target.openAt()
        ApplicationManager.getApplication().executeOnPooledThread {
            try {
                val details = P4Service.getInstance(project).describe(doc.change)
                val file = details.files.firstOrNull { it.depotPath.equals(target.file.depotPath, ignoreCase = true) }
                    ?: throw P4Exception("${target.file.depotPath} is not part of changelist ${doc.change}")
                ChangeDiffs.show(project, details, file, line, if (side == ReviewSide.OLD) Side.LEFT else Side.RIGHT)
            } catch (e: Exception) {
                notifyError(project, "Cannot open diff", e)
            }
        }
    }

    /** The next unread entry of the selected review (the first review when nothing is selected). */
    private fun nextUnread() {
        val review = reviewNodeOf(selectedNode()) ?: reviewNodes().firstOrNull() ?: return
        val all = leaves(review)
        if (all.isEmpty()) return
        val start = all.indexOf(selectedNode()).let { if (it < 0) 0 else it + 1 }
        val next = (all.drop(start) + all.take(start)).firstOrNull { !it.isChecked } ?: return
        val path = TreePath(next.path)
        tree.selectionPath = path
        tree.scrollPathToVisible(path)
        openSelected()
    }

    private fun chooseFile() {
        val descriptor = FileChooserDescriptorFactory.createSingleFileDescriptor("json").withTitle("Load Review")
        val file = FileChooser.chooseFile(descriptor, project, null) ?: return
        loadFile(Path.of(file.path))
    }

    private fun loadFile(path: Path) = loadReview(project, path)

    companion object {
        /** Reads a review.json off the EDT and shows it in the Review tab. */
        fun loadReview(project: Project, path: Path) {
            ApplicationManager.getApplication().executeOnPooledThread {
                try {
                    val doc = ReviewDocument.load(path)
                    ApplicationManager.getApplication().invokeLater({ dev.p4deck.ui.P4DeckUi.getInstance(project).showReview(doc) }, project.disposed)
                } catch (e: Exception) {
                    notifyError(project, "Cannot load review", e)
                }
            }
        }
    }
}
