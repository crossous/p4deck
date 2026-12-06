package dev.p4deck.ui

import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorFontType
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.ui.JBColor
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.event.ActionEvent
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import javax.swing.AbstractAction
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.KeyStroke
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener

/**
 * Edits a changelist description: a roomy text area that wraps long lines at word boundaries, with
 * a short header about the changelist and Ctrl+Enter to confirm.
 */
class DescriptionDialog(
    project: Project,
    dialogTitle: String,
    private val heading: String,
    private val subheading: String,
    initial: String,
) : DialogWrapper(project, true) {
    private val area = JBTextArea(initial).apply {
        lineWrap = true
        wrapStyleWord = true
        font = UIUtil.getFontWithFallback(EditorColorsManager.getInstance().globalScheme.getFont(EditorFontType.PLAIN))
        margin = JBUI.insets(8)
        emptyText.text = "Describe the change. The first line is its title."
        caretPosition = 0
    }
    private val stats = JBLabel().apply {
        foreground = UIUtil.getContextHelpForeground()
        font = JBFont.small()
    }

    init {
        title = dialogTitle
        setOKButtonText("Save")
        area.document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent) = updateStats()
            override fun removeUpdate(e: DocumentEvent) = updateStats()
            override fun changedUpdate(e: DocumentEvent) = updateStats()
        })
        area.inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, InputEvent.CTRL_DOWN_MASK), "p4deck.ok")
        area.actionMap.put("p4deck.ok", object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent) = doOKAction()
        })
        updateStats()
        init()
    }

    val text: String get() = area.text.trimEnd()

    override fun getPreferredFocusedComponent(): JComponent = area

    override fun doValidate(): ValidationInfo? =
        if (area.text.isBlank()) ValidationInfo("The description cannot be empty", area) else null

    override fun createCenterPanel(): JComponent {
        val header = JPanel(BorderLayout(0, JBUI.scale(2))).apply {
            border = JBUI.Borders.emptyBottom(8)
            add(JBLabel(heading).apply { font = JBFont.h4().asBold() }, BorderLayout.NORTH)
            if (subheading.isNotBlank()) add(JBLabel(subheading).apply { foreground = UIUtil.getContextHelpForeground() }, BorderLayout.CENTER)
        }
        val scroll = ScrollPaneFactory.createScrollPane(area).apply {
            border = JBUI.Borders.customLine(JBColor.border(), 1)
            horizontalScrollBarPolicy = javax.swing.ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
        }
        val footer = JPanel(BorderLayout()).apply {
            border = JBUI.Borders.emptyTop(6)
            add(stats, BorderLayout.WEST)
            add(JBLabel("Ctrl+Enter to save").apply {
                foreground = UIUtil.getContextHelpForeground()
                font = JBFont.small()
            }, BorderLayout.EAST)
        }
        return JPanel(BorderLayout()).apply {
            add(header, BorderLayout.NORTH)
            add(scroll, BorderLayout.CENTER)
            add(footer, BorderLayout.SOUTH)
            preferredSize = Dimension(JBUI.scale(640), JBUI.scale(380))
        }
    }

    private fun updateStats() {
        val lines = area.text.lines()
        val title = lines.firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        stats.text = "Title ${title.length} chars · ${lines.size} line${if (lines.size == 1) "" else "s"}"
    }

    companion object {
        /** Asks for a description; null when cancelled. */
        fun ask(project: Project, dialogTitle: String, heading: String, subheading: String = "", initial: String = ""): String? {
            val dialog = DescriptionDialog(project, dialogTitle, heading, subheading, initial)
            return if (dialog.showAndGet()) dialog.text else null
        }
    }
}
