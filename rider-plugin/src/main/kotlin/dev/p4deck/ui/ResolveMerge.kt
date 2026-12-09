package dev.p4deck.ui

import com.intellij.diff.DiffManager
import com.intellij.diff.DiffRequestFactory
import com.intellij.diff.InvalidDiffRequestException
import com.intellij.diff.merge.MergeResult
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import dev.p4deck.p4.P4Exception
import dev.p4deck.p4.P4Ops
import dev.p4deck.p4.P4Service
import dev.p4deck.p4.str
import dev.p4deck.util.notifyError
import dev.p4deck.util.notifyInfo

/**
 * Resolves a file interactively in the IDE's three-way merge tool, like P4V's Run Merge Tool:
 * the workspace file (yours) on the left, the base in the middle and the incoming revision
 * (theirs) on the right. Applying the merge saves the workspace file and accepts it
 * (`p4 resolve -ay`).
 */
object ResolveMerge {
    private class Sides(val localPath: String, val base: ByteArray, val baseTitle: String, val theirs: ByteArray, val theirsTitle: String)

    fun merge(project: Project, depotPath: String) {
        val service = P4Service.getInstance(project)
        val name = depotPath.substringAfterLast('/')
        object : Task.Backgroundable(project, "Preparing merge of $name", true) {
            var sides: Sides? = null

            override fun run(indicator: ProgressIndicator) {
                val r = service.client.run("fstat", "-Or", depotPath).firstOrNull()
                    ?: throw P4Exception("$depotPath is not in this workspace")
                if (!r.has("unresolved")) throw P4Exception("$name has nothing to resolve")
                val type = r.str("resolveType0")
                if (type.isNotEmpty() && type != "content") {
                    throw P4Exception("$name needs a $type resolve; use Accept Source or Accept Target")
                }
                val from = r.str("resolveFromFile0")
                val fromRev = r.str("resolveEndFromRev0")
                if (from.isEmpty() || fromRev.isEmpty()) throw P4Exception("No pending resolve found for $name")
                val baseFile = r.str("resolveBaseFile0")
                val baseRev = r.str("resolveBaseRev0")
                val base = if (baseFile.isNotEmpty() && baseRev.isNotEmpty()) service.client.print("$baseFile#$baseRev") else ByteArray(0)
                val theirsSpec = "$from#$fromRev"
                sides = Sides(r.str("clientFile"), base, if (baseFile.isEmpty()) "Base (none)" else "Base $baseFile#$baseRev",
                    service.client.print(theirsSpec), "Theirs $theirsSpec")
            }

            override fun onSuccess() {
                val s = sides ?: return
                val file = LocalFileSystem.getInstance().refreshAndFindFileByPath(s.localPath.replace('\\', '/'))
                    ?: return notifyError(project, "Cannot merge $name", P4Exception("${s.localPath} not found"))
                val documents = FileDocumentManager.getInstance()
                documents.getCachedDocument(file)?.let(documents::saveDocument)
                val yours = file.contentsToByteArray()
                try {
                    val request = DiffRequestFactory.getInstance().createMergeRequest(
                        project, file, listOf(yours, s.base, s.theirs), "Resolve $name",
                        listOf("Yours (workspace)", s.baseTitle, s.theirsTitle),
                    ) { result: MergeResult ->
                        if (result != MergeResult.CANCEL) accept(project, depotPath, name)
                    }
                    DiffManager.getInstance().showMerge(project, request)
                } catch (e: InvalidDiffRequestException) {
                    notifyError(project, "Cannot merge $name", e)
                }
            }

            override fun onThrowable(error: Throwable) = notifyError(project, "Cannot merge $name", error)
        }.queue()
    }

    /** Saves the merged workspace file and accepts it as the resolve result. */
    private fun accept(project: Project, depotPath: String, name: String) {
        FileDocumentManager.getInstance().saveAllDocuments()
        val service = P4Service.getInstance(project)
        object : Task.Backgroundable(project, "Resolving $name", false) {
            override fun run(indicator: ProgressIndicator) {
                if (P4Ops(service).resolve(listOf(depotPath), "-ay").isNotEmpty()) throw P4Exception("$name still needs resolving")
            }
            override fun onSuccess() {
                notifyInfo(project, "Resolved $name with the merged result")
                service.changed()
            }
            override fun onThrowable(error: Throwable) {
                notifyError(project, "Resolving $name failed", error)
                service.changed()
            }
        }.queue()
    }
}
