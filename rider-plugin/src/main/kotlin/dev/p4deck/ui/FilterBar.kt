package dev.p4deck.ui

import com.google.gson.Gson
import com.intellij.icons.AllIcons
import com.intellij.openapi.ui.ComboBox
import com.intellij.ui.InplaceButton
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.JBUI
import dev.p4deck.query.ChangeFilter
import dev.p4deck.query.Condition
import dev.p4deck.query.Field
import dev.p4deck.query.Op
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import javax.swing.BoxLayout
import javax.swing.DefaultComboBoxModel
import javax.swing.JButton
import javax.swing.JPanel

/**
 * Condition editor shown under the toolbar: one row per condition (field, operator, value),
 * combined with "all" (AND) or "any" (OR). Enter or Apply runs the query.
 */
class FilterBar(initial: ChangeFilter, private val onApply: (ChangeFilter) -> Unit) : JPanel(BorderLayout()) {
    private val rowsPanel = JPanel().apply { layout = BoxLayout(this, BoxLayout.Y_AXIS) }
    private val rows = mutableListOf<Row>()
    private val match = ComboBox(arrayOf("all conditions (AND)", "any condition (OR)"))

    init {
        border = JBUI.Borders.compound(JBUI.Borders.customLineBottom(JBUI.CurrentTheme.ToolWindow.headerBorderBackground()), JBUI.Borders.empty(4))
        add(rowsPanel, BorderLayout.CENTER)
        val footer = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)).apply {
            add(JBLabel("Match"))
            add(match)
            add(ActionLink("Add condition") { addRow(Condition()).focus() })
            add(JButton("Apply").apply { addActionListener { apply() } })
            add(ActionLink("Clear") { setFilter(ChangeFilter()); apply() })
        }
        add(footer, BorderLayout.SOUTH)
        setFilter(initial)
    }

    fun setFilter(filter: ChangeFilter) {
        rows.clear()
        rowsPanel.removeAll()
        filter.conditions.forEach { addRow(it) }
        match.selectedIndex = if (filter.matchAll) 0 else 1
        revalidate()
        repaint()
    }

    fun current(): ChangeFilter = ChangeFilter(rows.map { it.condition() }, match.selectedIndex == 0)

    /** Shows the bar ready for typing: adds a "Description contains" row when there is none. */
    fun focusFirst() {
        (rows.firstOrNull() ?: addRow(Condition())).focus()
    }

    private fun apply() = onApply(current())

    private fun addRow(condition: Condition): Row {
        val row = Row(condition)
        rows += row
        rowsPanel.add(row.panel)
        rowsPanel.revalidate()
        rowsPanel.repaint()
        return row
    }

    private inner class Row(initial: Condition) {
        val field = ComboBox(Field.entries.toTypedArray())
        val op = ComboBox<Op>()
        val value = JBTextField()
        val panel = JPanel(BorderLayout(4, 0))

        init {
            field.selectedItem = initial.field
            resetOps(initial.field, initial.op)
            value.text = initial.value
            field.addActionListener { resetOps(field.selectedItem as Field, null) }
            value.addKeyListener(object : KeyAdapter() {
                override fun keyPressed(e: KeyEvent) {
                    if (e.keyCode == KeyEvent.VK_ENTER) apply()
                }
            })
            val left = JPanel(FlowLayout(FlowLayout.LEFT, 2, 0)).apply { add(field); add(op) }
            panel.border = JBUI.Borders.empty(1, 0)
            panel.add(left, BorderLayout.WEST)
            panel.add(value, BorderLayout.CENTER)
            panel.add(InplaceButton("Remove condition", AllIcons.Actions.Close) { remove() }, BorderLayout.EAST)
        }

        private fun resetOps(f: Field, selected: Op?) {
            op.model = DefaultComboBoxModel(f.ops.toTypedArray())
            op.selectedItem = selected?.takeIf { it in f.ops } ?: f.ops.first()
            value.isEnabled = f != Field.SHELVED
            value.emptyText.text = f.hint
        }

        fun condition() = Condition(field.selectedItem as Field, op.selectedItem as Op, value.text)

        fun focus() = value.requestFocusInWindow()

        fun remove() {
            rows.remove(this)
            rowsPanel.remove(panel)
            rowsPanel.revalidate()
            rowsPanel.repaint()
        }
    }

    companion object {
        private val gson = Gson()

        fun toJson(filter: ChangeFilter): String = gson.toJson(filter)

        fun fromJson(json: String?): ChangeFilter =
            json?.let { runCatching { gson.fromJson(it, ChangeFilter::class.java) }.getOrNull() }
                ?.let { f -> ChangeFilter(f.conditions.orEmpty().filter { it.field != null && it.op != null }.map { Condition(it.field, it.op, it.value.orEmpty()) }, f.matchAll) }
                ?: ChangeFilter()
    }
}
