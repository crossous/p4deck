package dev.p4deck.rest

import com.google.gson.JsonObject
import com.intellij.ide.impl.ProjectUtil
import com.intellij.openapi.util.io.BufferExposingByteArrayOutputStream
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import dev.p4deck.actions.GoToChangelistAction
import dev.p4deck.diff.ChangeDiffs
import dev.p4deck.p4.P4Exception
import dev.p4deck.p4.P4Service
import dev.p4deck.swarm.SwarmOps
import dev.p4deck.util.notifyError
import dev.p4deck.util.notifyInfo
import io.netty.channel.ChannelHandlerContext
import io.netty.handler.codec.http.FullHttpRequest
import io.netty.handler.codec.http.HttpMethod
import io.netty.handler.codec.http.QueryStringDecoder
import org.jetbrains.ide.RestService

/**
 * Entry points for links in review documents, served by the IDE's built-in web server:
 *
 * - `/api/p4deck/open?path=<depot or local path>&line=<n>` opens the file at a line
 * - `/api/p4deck/diff?cl=<n>&path=<depot or local path>&line=<n>` opens the changelist diff at that file
 * - `/api/p4deck/change?cl=<n>` reveals a changelist in the P4Deck tool window
 * - `GET /api/p4deck/swarm?cl=<n>` returns the Swarm review of a changelist as JSON
 * - `POST /api/p4deck/swarm?cl=<n>&action=update|request` shelves the open files of a pending
 *   changelist of this workspace and updates its review, or requests a new one; answers with JSON
 *
 * Paths are resolved through Perforce, so only files mapped in the current workspace can be opened.
 * Requests from web pages go through the platform's origin check.
 */
class P4DeckRestService : RestService() {
    override fun getServiceName(): String = "p4deck"

    override fun isMethodSupported(method: HttpMethod): Boolean = method == HttpMethod.GET || method == HttpMethod.POST

    override fun execute(urlDecoder: QueryStringDecoder, request: FullHttpRequest, context: ChannelHandlerContext): String? {
        val command = urlDecoder.path().trimEnd('/').substringAfterLast('/')
        val path = getStringParameter("path", urlDecoder)
        val cl = getStringParameter("cl", urlDecoder)?.trim()
        val line = getIntParameter("line", urlDecoder).takeIf { it > 0 }
        if (path != null && path.startsWith("-")) return "invalid path"
        if (cl != null && cl != "default" && cl.toLongOrNull() == null) return "invalid changelist"

        val project = getLastFocusedOrOpenedProject() ?: return "no open project"
        if (command == "swarm") return swarm(project, cl ?: return "cl is required", getStringParameter("action", urlDecoder), request, context)
        if (request.method() != HttpMethod.GET) return "use GET for $command"
        when (command) {
            "open" -> openFile(project, path ?: return "path is required", line)
            "diff" -> openDiff(project, cl ?: return "cl is required", path, line)
            "change" -> {
                focus(project)
                GoToChangelistAction.goTo(project, cl ?: return "cl is required")
            }
            else -> return "unknown command: $command"
        }
        sendOk(request, context)
        return null
    }

    private fun swarm(project: Project, cl: String, action: String?, request: FullHttpRequest, context: ChannelHandlerContext): String? {
        val isPost = request.method() == HttpMethod.POST
        val json = try {
            when (action ?: "status") {
                "status" -> SwarmOps.status(project, cl)
                "update" -> if (isPost) SwarmOps.update(project, cl) else return "use POST to update a review"
                "request" -> if (isPost) SwarmOps.request(project, cl, getStringParameter("description", QueryStringDecoder(request.uri()))) else return "use POST to request a review"
                else -> return "unknown action: $action"
            }.toJson().apply { addProperty("ok", true) }
        } catch (e: Exception) {
            JsonObject().apply {
                addProperty("ok", false)
                addProperty("change", cl)
                addProperty("error", e.message ?: e.javaClass.simpleName)
            }
        }
        if (isPost && json.get("ok").asBoolean) notifyInfo(project, json.get("message").asString)
        val out = BufferExposingByteArrayOutputStream()
        out.write(json.toString().toByteArray(Charsets.UTF_8))
        send(out, request, context)
        return null
    }

    private fun openFile(project: Project, path: String, line: Int?) = background(project, "Cannot open $path") {
        val local = toLocalPath(project, path)
        ApplicationManager.getApplication().invokeLater {
            val file = LocalFileSystem.getInstance().refreshAndFindFileByPath(local.replace('\\', '/'))
                ?: return@invokeLater notifyError(project, "Cannot open file", P4Exception("$local does not exist"))
            focus(project)
            OpenFileDescriptor(project, file, (line ?: 1) - 1, 0).navigate(true)
        }
    }

    private fun openDiff(project: Project, cl: String, path: String?, line: Int?) = background(project, "Cannot open diff of $cl") {
        val service = P4Service.getInstance(project)
        val details = service.describe(cl)
        val depot = path?.let { toDepotPath(project, it) }
        val selected = depot?.let { d -> details.files.firstOrNull { it.depotPath.equals(d, ignoreCase = true) } }
        if (depot != null && selected == null) throw P4Exception("$depot is not part of changelist $cl")
        ApplicationManager.getApplication().invokeLater { focus(project) }
        ChangeDiffs.show(project, details, selected, line)
    }

    private fun toLocalPath(project: Project, path: String): String {
        val service = P4Service.getInstance(project)
        if (path.startsWith("//")) {
            return service.localPaths(listOf(path))[path] ?: throw P4Exception("$path is not mapped in this workspace")
        }
        service.fstat(path) ?: throw P4Exception("$path is not in this Perforce workspace")
        return path
    }

    private fun toDepotPath(project: Project, path: String): String =
        if (path.startsWith("//")) path
        else P4Service.getInstance(project).fstat(path)?.depotPath ?: throw P4Exception("$path is not in this Perforce workspace")

    private fun background(project: Project, errorTitle: String, body: () -> Unit) {
        ApplicationManager.getApplication().executeOnPooledThread {
            try {
                body()
            } catch (e: Exception) {
                notifyError(project, errorTitle, e)
            }
        }
    }

    private fun focus(project: Project) {
        ApplicationManager.getApplication().invokeLater { ProjectUtil.focusProjectWindow(project, true) }
    }
}
