package dev.p4deck.p4

import com.intellij.execution.configurations.PathEnvironmentVariableUtil
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.SystemInfo
import dev.p4deck.util.notifyError
import java.io.File

/**
 * Shows files in P4V through its command interface (`p4v -p4vc …`, what the `p4vc`
 * script runs). A P4V window that is already open for the connection is reused. It has
 * no command to select a changelist in the Pending or Submitted list.
 */
object P4V {
    /** Selects a file: a depot path in the Depot tree, a local path in the Workspace tree. */
    fun selectFile(project: Project, path: String) = launch(project, listOf("workspacewindow", "-s", path))

    private fun launch(project: Project, command: List<String>) {
        ApplicationManager.getApplication().executeOnPooledThread {
            runCatching {
                val exe = find() ?: throw P4Exception("P4V was not found on PATH or in its default folder")
                val service = P4Service.getInstance(project)
                val info = service.info()
                // The port as configured for the project; the server's own address may differ (proxy, ssl).
                val port = service.client.setting("P4PORT")
                val connection = (if (port.isEmpty()) emptyList() else listOf("-p", port)) + listOf("-u", info.user, "-c", info.client)
                // The process ends once a running P4V took the command over, or stays as P4V itself.
                ProcessBuilder(listOf(exe.path, "-p4vc") + connection + command)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start()
            }.onFailure { notifyError(project, "Cannot open P4V", it) }
        }
    }

    private fun find(): File? {
        val name = if (SystemInfo.isWindows) "p4v.exe" else "p4v"
        PathEnvironmentVariableUtil.findInPath(name)?.let { return it }
        val defaults = when {
            SystemInfo.isWindows -> listOfNotNull(System.getenv("ProgramFiles"), System.getenv("ProgramFiles(x86)")).map { "$it/Perforce/$name" }
            SystemInfo.isMac -> listOf("/Applications/p4v.app/Contents/MacOS/p4v")
            else -> emptyList()
        }
        return defaults.map(::File).firstOrNull { it.isFile }
    }
}
