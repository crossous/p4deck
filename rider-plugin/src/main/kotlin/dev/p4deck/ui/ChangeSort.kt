package dev.p4deck.ui

import com.intellij.icons.AllIcons
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.project.DumbAwareToggleAction
import com.intellij.openapi.project.Project
import dev.p4deck.p4.Changelist

/** Orders of a changelist list. The default changelist always stays on top, like in P4V. */
enum class ChangeSort(private val label: String) {
    NUMBER_DESC("Number (newest first)"),
    NUMBER_ASC("Number (oldest first)"),
    DESCRIPTION_ASC("Description A→Z"),
    DESCRIPTION_DESC("Description Z→A"),
    /** Keeps the incoming order; for Lookup this is most recently looked up first. */
    RECENT("Recently looked up");

    override fun toString() = label

    fun <T> sort(items: List<T>, change: (T) -> Changelist): List<T> {
        val (default, numbered) = items.partition { change(it).isDefault }
        val byNumber = compareBy<T> { change(it).number.toLongOrNull() ?: 0L }
        val byTitle = compareBy<T, String>(String.CASE_INSENSITIVE_ORDER) { change(it).title }
        val sorted = when (this) {
            NUMBER_DESC -> numbered.sortedWith(byNumber.reversed())
            NUMBER_ASC -> numbered.sortedWith(byNumber)
            DESCRIPTION_ASC -> numbered.sortedWith(byTitle.then(byNumber.reversed()))
            DESCRIPTION_DESC -> numbered.sortedWith(byTitle.reversed().then(byNumber.reversed()))
            RECENT -> numbered
        }
        return default + sorted
    }

    companion object {
        fun load(project: Project, key: String, default: ChangeSort = NUMBER_DESC): ChangeSort =
            runCatching { valueOf(PropertiesComponent.getInstance(project).getValue("p4deck.sort.$key", default.name)) }
                .getOrDefault(default)

        fun save(project: Project, key: String, sort: ChangeSort) =
            PropertiesComponent.getInstance(project).setValue("p4deck.sort.$key", sort.name)
    }
}

/**
 * Compact toolbar button (sort icon) whose popup lists the [ChangeSort] options, the current one
 * checked.
 */
class SortAction(
    options: List<ChangeSort>,
    private val get: () -> ChangeSort,
    private val set: (ChangeSort) -> Unit,
) : DefaultActionGroup("Sort", true) {
    init {
        templatePresentation.icon = AllIcons.ObjectBrowser.Sorted
        templatePresentation.description = "Sort changelists"
        options.forEach { s ->
            add(object : DumbAwareToggleAction(s.toString()) {
                override fun getActionUpdateThread() = ActionUpdateThread.EDT
                override fun isSelected(e: AnActionEvent) = get() == s
                override fun setSelected(e: AnActionEvent, state: Boolean) = set(s)
            })
        }
    }

    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
        e.presentation.text = "Sort: ${get()}"
    }
}
