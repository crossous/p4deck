package dev.p4deck.ui

import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.Project
import com.intellij.ui.ColoredTreeCellRenderer
import com.intellij.ui.DoubleClickListener
import com.intellij.ui.JBColor
import com.intellij.ui.PopupHandler
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.TreeSpeedSearch
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.ui.tree.TreeUtil
import dev.p4deck.diff.ChangeDiffs
import dev.p4deck.p4.ChangeDetails
import dev.p4deck.p4.ChangeFile
import dev.p4deck.p4.ChangeKind
import dev.p4deck.p4.Changelist
import dev.p4deck.p4.P4Service
import dev.p4deck.swarm.SwarmReview
import dev.p4deck.swarm.SwarmService
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.text.SimpleDateFormat
import java.util.Date
import javax.swing.JTree
import javax.swing.event.TreeExpansionEvent
import javax.swing.event.TreeWillExpandListener
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreePath
import javax.swing.tree.TreeSelectionModel

class ChangeNode(val change: Changelist, var details: ChangeDetails?) : DefaultMutableTreeNode(change) {
    var loading = false
    override fun toString(): String = "${change.number} ${change.title} ${change.user}"
}

class FileNode(val file: ChangeFile) : DefaultMutableTreeNode(file) {
    val changeNode: ChangeNode? get() = parent as? ChangeNode
    override fun toString(): String = file.fileName
}

class MessageNode(val text: String) : DefaultMutableTreeNode(text) {
    override fun toString(): String = text
}

/**
 * Tree of changelists and their files. Files of changelists without [ChangeNode.details] are loaded
 * with `p4 describe` when the node is first expanded.
 */
class ChangeTree(private val project: Project) {
    private val root = DefaultMutableTreeNode()
    private val model = DefaultTreeModel(root)
    val component: Tree = Tree(model)

    /**
     * Called on a double-click on a changelist. When set, double-click no longer toggles the node
     * (expand with the arrow or the keyboard instead), like P4V where double-click opens a change.
     */
    var onChangeDoubleClick: ((ChangeNode) -> Unit)? = null
        set(value) {
            field = value
            component.toggleClickCount = if (value == null) 2 else 0
        }

    init {
        component.isRootVisible = false
        component.showsRootHandles = true
        val swarm = SwarmService.getInstance(project)
        component.cellRenderer = Renderer({ P4Service.getInstance(project).cachedClient }, swarm::cachedReview)
        project.messageBus.connect(project).subscribe(SwarmService.TOPIC, SwarmService.Listener { component.repaint() })
        component.selectionModel.selectionMode = TreeSelectionModel.DISCONTIGUOUS_TREE_SELECTION
        TreeSpeedSearch.installOn(component, true) { path -> path.lastPathComponent.toString() }
        component.addTreeWillExpandListener(object : TreeWillExpandListener {
            override fun treeWillExpand(event: TreeExpansionEvent) {
                (event.path.lastPathComponent as? ChangeNode)?.let(::loadIfNeeded)
            }
            override fun treeWillCollapse(event: TreeExpansionEvent) {}
        })
        object : DoubleClickListener() {
            override fun onDoubleClick(event: MouseEvent): Boolean {
                val node = component.getPathForLocation(event.x, event.y)?.lastPathComponent
                if (node is FileNode) { showDiff(); return true }
                if (node is ChangeNode) onChangeDoubleClick?.let { it(node); return true }
                return false
            }
        }.installOn(component)
        component.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                if (e.keyCode == KeyEvent.VK_ENTER && component.selectionPath?.lastPathComponent is FileNode) {
                    showDiff()
                    e.consume()
                }
            }
        })
    }

    fun installPopup(group: ActionGroup) {
        PopupHandler.installPopupMenu(component, group, "P4DeckChangeTree")
    }

    /** Replaces the content, keeping expanded changelists and the selection where possible. */
    fun setChanges(nodes: List<ChangeNode>, message: String? = null) {
        val expanded = expandedNumbers()
        val selected = selectionKey()
        root.removeAllChildren()
        message?.let { root.add(MessageNode(it)) }
        for (node in nodes) {
            fillChildren(node)
            root.add(node)
        }
        model.reload()
        for (node in nodes) {
            if (node.change.number in expanded) component.expandPath(TreePath(node.path))
        }
        selected?.let(::restoreSelection)
    }

    /** Adds [nodes] after the current ones, leaving scroll position, expansion and selection alone. */
    fun appendChanges(nodes: List<ChangeNode>) {
        val known = changeNodes().mapTo(HashSet()) { it.change.number }
        val added = nodes.filter { it.change.number !in known }
        if (added.isEmpty()) return
        val start = root.childCount
        for (node in added) {
            fillChildren(node)
            root.add(node)
        }
        model.nodesWereInserted(root, IntArray(added.size) { start + it })
    }

    fun changeNodes(): List<ChangeNode> = root.children().toList().filterIsInstance<ChangeNode>()

    fun select(number: String, expand: Boolean = true): Boolean {
        val node = changeNodes().firstOrNull { it.change.number == number } ?: return false
        val path = TreePath(node.path)
        if (expand) component.expandPath(path)
        TreeUtil.selectPath(component, path)
        component.requestFocusInWindow()
        return true
    }

    fun expandAll() = changeNodes().forEach { component.expandPath(TreePath(it.path)) }

    private fun fillChildren(node: ChangeNode) {
        node.removeAllChildren()
        val details = node.details
        when {
            details == null -> node.add(MessageNode("Loading…"))
            details.files.isEmpty() -> node.add(MessageNode("No files"))
            else -> details.files.forEach { node.add(FileNode(it)) }
        }
    }

    private fun loadIfNeeded(node: ChangeNode) {
        if (node.details != null || node.loading) return
        node.loading = true
        ApplicationManager.getApplication().executeOnPooledThread {
            val result = runCatching { P4Service.getInstance(project).describe(node.change.number) }
            ApplicationManager.getApplication().invokeLater {
                node.loading = false
                result.onSuccess { node.details = it }
                    .onFailure { node.removeAllChildren(); node.add(MessageNode("Error: ${it.message}")) }
                if (result.isSuccess) fillChildren(node)
                model.nodeStructureChanged(node)
            }
        }
    }

    /** The changelist of the lead selection (the change itself or the parent of a file). */
    fun selectedChange(): ChangeNode? {
        val node = component.selectionPath?.lastPathComponent ?: return null
        return node as? ChangeNode ?: (node as? FileNode)?.changeNode
    }

    fun selectedFiles(): List<FileNode> = component.selectionPaths.orEmpty().mapNotNull { it.lastPathComponent as? FileNode }

    fun selectedChangeOnly(): ChangeNode? = component.selectionPath?.lastPathComponent as? ChangeNode

    /** Opens the diff chain of the selected changelist, positioned at the selected file. */
    fun showDiff() {
        val changeNode = selectedChange() ?: return
        val details = changeNode.details
        if (details == null) {
            component.expandPath(TreePath(changeNode.path))
            return
        }
        ChangeDiffs.show(project, details, selectedFiles().firstOrNull()?.file)
    }

    private fun expandedNumbers(): Set<String> =
        changeNodes().filter { component.isExpanded(TreePath(it.path)) }.map { it.change.number }.toSet()

    private fun selectionKey(): Pair<String, String?>? = when (val n = component.selectionPath?.lastPathComponent) {
        is ChangeNode -> n.change.number to null
        is FileNode -> n.changeNode?.let { it.change.number to n.file.depotPath }
        else -> null
    }

    private fun restoreSelection(key: Pair<String, String?>) {
        val changeNode = changeNodes().firstOrNull { it.change.number == key.first } ?: return
        val target = key.second?.let { depot ->
            changeNode.children().toList().filterIsInstance<FileNode>().firstOrNull { it.file.depotPath == depot }
        } ?: changeNode
        component.selectionPath = TreePath((target as DefaultMutableTreeNode).path)
    }

    private class Renderer(
        private val currentClient: () -> String?,
        private val reviewOf: (Changelist) -> SwarmReview?,
    ) : ColoredTreeCellRenderer() {
        private val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm")

        override fun customizeCellRenderer(
            tree: JTree, value: Any?, selected: Boolean, expanded: Boolean, leaf: Boolean, row: Int, hasFocus: Boolean,
        ) {
            when (value) {
                is ChangeNode -> {
                    val c = value.change
                    val review = reviewOf(c)
                    icon = P4DeckIcons.change(c, value.details, currentClient(), review)
                    if (c.isDefault) {
                        append("default", SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES)
                    } else {
                        append(c.number, SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES)
                        append("  ${c.title}", SimpleTextAttributes.REGULAR_ATTRIBUTES)
                    }
                    val count = value.details?.files?.size
                    val meta = buildList {
                        count?.let { add("$it files") }
                        if (c.shelved) add("shelved")
                        review?.let { add("review ${it.id}: ${it.stateLabel}") }
                        if (c.user.isNotEmpty()) add(c.user)
                        if (c.client.isNotEmpty() && c.status == "pending") add(c.client)
                        if (c.time > 0) add(dateFormat.format(Date(c.time * 1000)))
                    }
                    if (meta.isNotEmpty()) append("  ${meta.joinToString(" · ")}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
                    toolTipText = c.description.ifEmpty { null }
                }
                is FileNode -> {
                    val f = value.file
                    icon = FileTypeManager.getInstance().getFileTypeByFileName(f.fileName).icon
                    append(f.fileName, SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, actionColor(f)))
                    append("  ${f.directory}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
                    append("  ${f.action}${if (f.rev > 0) " #${f.rev}" else ""}", SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES)
                    toolTipText = f.depotPath
                }
                is MessageNode -> append(value.text, SimpleTextAttributes.GRAYED_ITALIC_ATTRIBUTES)
            }
        }

        private fun actionColor(f: ChangeFile): JBColor = when {
            f.isAdd -> JBColor(0x067D17, 0x62B543)
            f.isDelete -> JBColor(0x8C8C8C, 0x6F737A)
            else -> JBColor(0x0A50A1, 0x6897BB)
        }
    }
}
