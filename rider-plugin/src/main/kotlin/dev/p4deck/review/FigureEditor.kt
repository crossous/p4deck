package dev.p4deck.review

import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorPolicy
import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.LightVirtualFile
import java.beans.PropertyChangeListener
import javax.swing.JComponent

/** The figures of one place of a review, opened in an editor tab where they have room. */
internal class FigureFile(
    name: String,
    val html: String,
    val onEntry: (String) -> Unit,
    val onDiff: (path: String, line: Int?, old: Boolean) -> Unit,
) : LightVirtualFile(name) {
    init {
        isWritable = false
    }
}

class FigureEditorProvider : FileEditorProvider, DumbAware {
    override fun accept(project: Project, file: VirtualFile) = file is FigureFile
    override fun createEditor(project: Project, file: VirtualFile): FileEditor = FigureEditor(file as FigureFile)
    override fun getEditorTypeId() = "p4deck-review-figures"
    override fun getPolicy() = FileEditorPolicy.HIDE_DEFAULT_EDITOR
}

private class FigureEditor(private val file: FigureFile) : UserDataHolderBase(), FileEditor {
    private val view = FigureView.create(this, file.onEntry, file.onDiff).also { it.show(file.html) }

    override fun getComponent(): JComponent = view.component
    override fun getPreferredFocusedComponent(): JComponent = view.component
    override fun getName() = "Figures"
    override fun getFile(): VirtualFile = file
    override fun setState(state: FileEditorState) = Unit
    override fun isModified() = false
    override fun isValid() = true
    override fun addPropertyChangeListener(listener: PropertyChangeListener) = Unit
    override fun removePropertyChangeListener(listener: PropertyChangeListener) = Unit
    override fun dispose() = Unit
}
