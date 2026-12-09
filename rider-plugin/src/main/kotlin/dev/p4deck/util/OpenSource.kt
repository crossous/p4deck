package dev.p4deck.util

import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile

/**
 * Opens [file] in a normal editor tab at [line] (0-based). Unlike `OpenFileDescriptor.navigate`,
 * this never lands in a diff tab that happens to show the same document (Rider routes navigation
 * to any editor of the document, and the right side of a changelist diff is the workspace file).
 */
fun openInEditor(project: Project, file: VirtualFile, line: Int? = null, focus: Boolean = true) {
    val editors = FileEditorManager.getInstance(project).openFile(file, focus)
    if (line == null) return
    val editor = editors.filterIsInstance<TextEditor>().firstOrNull()?.editor ?: return
    val document = editor.document
    val target = line.coerceIn(0, maxOf(0, document.lineCount - 1))
    editor.caretModel.moveToOffset(if (document.lineCount == 0) 0 else document.getLineStartOffset(target))
    editor.scrollingModel.scrollToCaret(ScrollType.CENTER)
}
