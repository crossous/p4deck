package dev.p4deck.diff

import com.intellij.openapi.Disposable
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.ui.JBColor
import java.awt.Cursor
import java.awt.Graphics
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
import javax.swing.JComponent
import javax.swing.JLayeredPane
import javax.swing.SwingUtilities

/** Scopes of a document, cached until the document changes. */
object DocumentScopes {
    private val KEY = Key.create<Pair<Long, List<ScopeScanner.Scope>>>("p4deck.scopes")

    fun of(document: Document): List<ScopeScanner.Scope> {
        val cached = document.getUserData(KEY)
        if (cached != null && cached.first == document.modificationStamp) return cached.second
        val scopes = ScopeScanner.scan(document.immutableCharSequence)
        document.putUserData(KEY, document.modificationStamp to scopes)
        return scopes
    }
}

/**
 * Sticky lines for diff editors, which the platform only shows in normal editors: the lines that
 * open the class, function and blocks enclosing the top of the view stay pinned there.
 *
 * The overlay sits in the editor's own layered pane above the scroll pane, so it never changes the
 * editor layout (no jumping while scrolling). Each row is painted by the editor itself, gutter
 * included, so it keeps syntax and diff highlighting. Clicking a row scrolls to that line; the
 * mouse wheel scrolls the editor as usual.
 */
class StickyScopeOverlay private constructor(private val editor: EditorEx, private val pane: JLayeredPane) : JComponent() {
    /** Logical lines currently pinned, outermost first. */
    private var lines: List<Int> = emptyList()

    init {
        isOpaque = true
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        val mouse = object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                val line = lines.getOrNull(e.y / editor.lineHeight) ?: return
                editor.caretModel.moveToLogicalPosition(LogicalPosition(line, 0))
                // Put the line right below the rows that will stay pinned above it.
                val y = editor.logicalPositionToXY(LogicalPosition(line, 0)).y
                editor.scrollingModel.scrollVertically((y - lines.indexOf(line) * editor.lineHeight).coerceAtLeast(0))
                editor.contentComponent.requestFocusInWindow()
            }

            override fun mouseWheelMoved(e: MouseWheelEvent) {
                val target = editor.scrollPane
                target.dispatchEvent(SwingUtilities.convertMouseEvent(this@StickyScopeOverlay, e, target))
            }

            override fun mouseMoved(e: MouseEvent) {
                toolTipText = lines.getOrNull(e.y / editor.lineHeight)?.let { "Line ${it + 1} — click to scroll there" }
            }
        }
        addMouseListener(mouse)
        addMouseWheelListener(mouse)
        addMouseMotionListener(mouse)
    }

    fun update() {
        if (editor.isDisposed) return
        val newLines = computeLines()
        val lineHeight = editor.lineHeight
        val viewport = editor.scrollPane.viewport
        val right = SwingUtilities.convertPoint(viewport, viewport.width, 0, pane).x
        val bounds = Rectangle(0, 0, right.coerceAtLeast(0), newLines.size * lineHeight + if (newLines.isEmpty()) 0 else 1)
        isVisible = newLines.isNotEmpty()
        if (bounds != this.bounds) setBounds(bounds)
        lines = newLines
        repaint()
    }

    /**
     * Lines to pin: header lines of scopes that enclose the first line not covered by the overlay
     * and start above it. The covered area grows with each pinned row, so iterate to a fixed point.
     */
    private fun computeLines(): List<Int> {
        val scopes = DocumentScopes.of(editor.document)
        val top = editor.xyToLogicalPosition(Point(0, editor.scrollingModel.visibleArea.y)).line
        var result = emptyList<Int>()
        repeat(MAX_LINES + 1) {
            val probe = top + result.size
            val next = ScopeScanner.chainAt(scopes, probe, KINDS)
                .map { stickyLine(it) }
                .filter { it < probe }
                .distinct()
                .takeLast(MAX_LINES)
            if (next == result) return result
            result = next
        }
        return result
    }

    /** The line that names the scope: `class X` rather than a `UCLASS(...)` line above it. */
    private fun stickyLine(scope: ScopeScanner.Scope): Int {
        val key = when (scope.kind) {
            ScopeScanner.Kind.TYPE -> scope.name.substringAfterLast(' ')
            ScopeScanner.Kind.FUNCTION -> scope.name.substringAfterLast("::")
            ScopeScanner.Kind.CONTROL -> scope.name.substringBefore(' ').substringBefore('(')
            else -> return scope.headerLine
        }
        val doc = editor.document
        for (line in scope.headerLine..minOf(scope.openLine, doc.lineCount - 1)) {
            val text = doc.charsSequence.subSequence(doc.getLineStartOffset(line), doc.getLineEndOffset(line))
            if (Regex("""\b${Regex.escape(key)}\b""").containsMatchIn(text)) return line
        }
        return scope.headerLine
    }

    override fun paintComponent(g: Graphics) {
        val lineHeight = editor.lineHeight
        g.color = editor.colorsScheme.defaultBackground
        g.fillRect(0, 0, width, height)
        val gutter = editor.gutterComponentEx
        val content = editor.contentComponent
        val visible = editor.scrollingModel.visibleArea
        for ((row, line) in lines.withIndex()) {
            val y = editor.logicalPositionToXY(LogicalPosition(line, 0)).y
            val rowTop = row * lineHeight
            if (gutter.isShowing) {
                val at = SwingUtilities.convertPoint(gutter.parent, gutter.x, 0, this).x
                paintSlice(g, gutter, Rectangle(at, rowTop, gutter.width, lineHeight), 0, y)
            }
            val at = SwingUtilities.convertPoint(editor.scrollPane.viewport, 0, 0, this).x
            paintSlice(g, content, Rectangle(at, rowTop, width - at, lineHeight), visible.x, y)
        }
        g.color = JBColor.border()
        g.drawLine(0, height - 1, width, height - 1)
    }

    /** Paints the part of [component] at ([srcX], [srcY]) into [target]. */
    private fun paintSlice(g: Graphics, component: JComponent, target: Rectangle, srcX: Int, srcY: Int) {
        if (target.width <= 0) return
        val slice = g.create(target.x, target.y, target.width, target.height)
        try {
            slice.translate(-srcX, -srcY)
            slice.clipRect(srcX, srcY, target.width, target.height)
            component.paint(slice)
        } catch (_: Exception) {
            // Painting a slice is best effort; never break the editor over it.
        } finally {
            slice.dispose()
        }
    }

    companion object {
        private val KINDS = setOf(ScopeScanner.Kind.NAMESPACE, ScopeScanner.Kind.TYPE, ScopeScanner.Kind.FUNCTION, ScopeScanner.Kind.CONTROL)
        private const val MAX_LINES = 5

        /** Adds the overlay to a diff editor until [parent] is disposed. */
        fun install(editor: EditorEx, parent: Disposable) {
            val pane = editor.scrollPane.parent as? JLayeredPane ?: return
            val overlay = StickyScopeOverlay(editor, pane)
            pane.add(overlay, JLayeredPane.PALETTE_LAYER as Any)
            val resize = object : ComponentAdapter() {
                override fun componentResized(e: ComponentEvent) = overlay.update()
            }
            pane.addComponentListener(resize)
            editor.scrollingModel.addVisibleAreaListener({ overlay.update() }, parent)
            editor.document.addDocumentListener(object : com.intellij.openapi.editor.event.DocumentListener {
                override fun documentChanged(event: com.intellij.openapi.editor.event.DocumentEvent) {
                    SwingUtilities.invokeLater(overlay::update)
                }
            }, parent)
            Disposer.register(parent) {
                pane.removeComponentListener(resize)
                pane.remove(overlay)
            }
            overlay.update()
        }
    }
}

/** Moves the caret to a 0-based line and scrolls it into view. */
fun scrollTo(editor: Editor, line: Int, type: ScrollType = ScrollType.CENTER) {
    val target = line.coerceIn(0, (editor.document.lineCount - 1).coerceAtLeast(0))
    editor.caretModel.moveToLogicalPosition(LogicalPosition(target, 0))
    editor.scrollingModel.scrollToCaret(type)
}
