package dev.p4deck.p4

import com.google.gson.JsonObject
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.messages.Topic
import dev.p4deck.query.ChangeFilter
import dev.p4deck.settings.P4DeckSettings
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** Everything currently open in this workspace, grouped by changelist. */
data class PendingSnapshot(
    val changes: List<Changelist>,
    val files: Map<String, List<ChangeFile>>,
    val error: String? = null,
)

fun interface PendingListener {
    fun pendingChanged(snapshot: PendingSnapshot)

    companion object {
        val TOPIC = Topic.create("P4Deck pending changes", PendingListener::class.java)
    }
}

/** Fired after the active workspace changes or a changelist was modified through P4Deck. */
fun interface WorkspaceListener {
    fun workspaceChanged()

    companion object {
        val TOPIC = Topic.create("P4Deck workspace", WorkspaceListener::class.java)
    }
}

enum class PendingScope(val label: String) {
    WORKSPACE("This workspace"),
    MINE("All my workspaces"),
    EVERYONE("Everyone");

    override fun toString() = label
}

enum class SubmittedScope(val label: String) {
    WORKSPACE("Files in this workspace"),
    EVERYONE("Entire server");

    override fun toString() = label
}

/** Result of a changelist query; [files] holds file lists that were loaded for filtering. */
data class QueryResult(val changes: List<Changelist>, val files: Map<String, List<ChangeFile>>, val limited: Boolean)

/**
 * Project-level access to Perforce. All queries go to the server (`changes`, `opened`, `describe`),
 * so external `p4 edit/add` calls show up on the next poll without scanning the workspace.
 */
@Service(Service.Level.PROJECT)
class P4Service(private val project: Project) : Disposable {
    private val log = logger<P4Service>()
    private val whereCache = ConcurrentHashMap<String, String>()
    private val describeCache = ConcurrentHashMap<String, ChangeDetails>()

    @Volatile private var cachedInfo: P4Info? = null
    @Volatile private var lastPendingKey: String? = null
    @Volatile var pending: PendingSnapshot = PendingSnapshot(emptyList(), emptyMap())
        private set
    private var poller: ScheduledFuture<*>? = null

    /** Workspace chosen in the tool window; null uses the one from P4CONFIG / P4CLIENT. */
    var clientOverride: String?
        get() = PropertiesComponent.getInstance(project).getValue(CLIENT_KEY)?.takeIf { it.isNotBlank() }
        private set(value) = PropertiesComponent.getInstance(project).setValue(CLIENT_KEY, value)

    val client: P4Client
        get() {
            val settings = P4DeckSettings.getInstance()
            val dir = settings.state.workDir.orEmpty().ifBlank { project.basePath ?: "." }
            return P4Client(File(dir), settings.state.p4Executable.orEmpty().ifBlank { "p4" }, clientOverride)
        }

    /** The current workspace name if already known, without asking the server. */
    val cachedClient: String? get() = cachedInfo?.client

    fun info(): P4Info {
        cachedInfo?.let { return it }
        val r = client.run("info").firstOrNull() ?: throw P4Exception("p4 info returned nothing")
        val clientName = r.str("clientName")
        if (clientName.isEmpty() || clientName == "*unknown*") {
            throw P4Exception("No Perforce workspace found for ${project.basePath}. Set P4CONFIG or pick a workspace in P4Deck.")
        }
        return P4Info(r.str("userName"), clientName, r.str("clientRoot")).also { cachedInfo = it }
    }

    /** Workspaces owned by the current user. */
    fun myWorkspaces(): List<String> =
        client.run("clients", "-u", info().user).map { it.str("client") }.filter { it.isNotEmpty() }.sortedBy { it.lowercase() }

    fun switchWorkspace(name: String?) {
        clientOverride = name
        cachedInfo = null
        lastPendingKey = null
        whereCache.clear()
        describeCache.clear()
        project.messageBus.syncPublisher(WorkspaceListener.TOPIC).workspaceChanged()
        ApplicationManager.getApplication().executeOnPooledThread { refreshPending(force = true) }
    }

    /** Call after modifying changelists so every view refreshes. */
    fun changed() {
        describeCache.clear()
        ApplicationManager.getApplication().executeOnPooledThread { refreshPending(force = true) }
        project.messageBus.syncPublisher(WorkspaceListener.TOPIC).workspaceChanged()
    }

    @Synchronized
    fun startPolling() {
        if (poller != null) return
        val seconds = P4DeckSettings.getInstance().state.pollSeconds.coerceAtLeast(1).toLong()
        poller = AppExecutorUtil.getAppScheduledExecutorService().scheduleWithFixedDelay({
            if (ApplicationManager.getApplication().isActive) refreshPending(force = false)
        }, 0, seconds, TimeUnit.SECONDS)
    }

    /** Queries the server and publishes a new snapshot when anything changed (or when [force]). */
    fun refreshPending(force: Boolean) {
        if (project.isDisposed) return
        val snapshot = try {
            val me = info()
            val changes = client.run("changes", "-s", "pending", "-l", "-c", me.client)
            val opened = client.run("opened", "-C", me.client)
            val key = changes.toString() + opened.toString()
            if (!force && key == lastPendingKey) return
            lastPendingKey = key
            buildSnapshot(me, changes.map(Changelist::fromRecord), opened)
        } catch (e: Exception) {
            log.debug("pending refresh failed", e)
            val message = e.message ?: e.javaClass.simpleName
            if (!force && pending.error == message) return
            lastPendingKey = null
            PendingSnapshot(pending.changes, pending.files, message)
        }
        pending = snapshot
        project.messageBus.syncPublisher(PendingListener.TOPIC).pendingChanged(snapshot)
    }

    private fun buildSnapshot(me: P4Info, changes: List<Changelist>, opened: List<JsonObject>): PendingSnapshot {
        val files = opened.groupBy({ it.str("change") }, ::openedFile)
            .mapValues { (_, list) -> list.sortedBy { it.depotPath.lowercase() } }
        val all = buildList {
            if (files.containsKey("default")) add(defaultChange(me))
            addAll(changes.sortedByDescending { it.number.toLongOrNull() ?: 0 })
        }
        return PendingSnapshot(all, files)
    }

    private fun defaultChange(me: P4Info) = Changelist("default", "", me.user, me.client, "pending", 0, false)

    private fun openedFile(r: JsonObject) =
        ChangeFile(r.str("depotFile"), r.str("action"), r.str("haveRev").toIntOrNull() ?: 0, r.str("type"))

    /** Pending changes outside the polled workspace view. */
    fun queryPending(scope: PendingScope, filter: ChangeFilter, max: Int): QueryResult {
        val me = info()
        val push = filter.pushdown()
        val args = mutableListOf("changes", "-s", "pending", "-l", "-m", max.toString())
        when (scope) {
            PendingScope.WORKSPACE -> args += listOf("-c", me.client)
            PendingScope.MINE -> args += listOf("-u", me.user)
            PendingScope.EVERYONE -> {}
        }
        if (scope != PendingScope.MINE) push.user?.let { args += listOf("-u", it) }
        if (scope != PendingScope.WORKSPACE) push.client?.let { args += listOf("-c", it) }
        push.pathArgument(null)?.let { args += it }
        val changes = client.run(*args.toTypedArray()).map(Changelist::fromRecord)
        return finish(changes, filter, max)
    }

    fun querySubmitted(scope: SubmittedScope, filter: ChangeFilter, max: Int): QueryResult {
        val me = info()
        val push = filter.pushdown()
        val args = mutableListOf("changes", "-s", "submitted", "-l", "-m", max.toString())
        push.user?.let { args += listOf("-u", it) }
        push.client?.let { args += listOf("-c", it) }
        val defaultPath = if (scope == SubmittedScope.WORKSPACE) "//${me.client}/..." else null
        push.pathArgument(defaultPath)?.let { args += it }
        val changes = client.run(*args.toTypedArray()).map(Changelist::fromRecord)
        return finish(changes, filter, max)
    }

    private fun finish(changes: List<Changelist>, filter: ChangeFilter, max: Int): QueryResult {
        val files = if (filter.needsFiles) filesOf(changes) else emptyMap()
        val matched = changes.filter { filter.matches(it, files[it.number]) }
        return QueryResult(matched, files, changes.size >= max)
    }

    /** File lists of many changes with batched `p4 describe -s` calls (shelved files for shelves). */
    fun filesOf(changes: List<Changelist>): Map<String, List<ChangeFile>> {
        val result = mutableMapOf<String, List<ChangeFile>>()
        val numbers = changes.map { it.number }.filter { it.toLongOrNull() != null }
        for (chunk in numbers.chunked(50)) {
            client.run("describe", "-s", *chunk.toTypedArray()).forEach { r ->
                result[r.str("change")] = DescribeParser.files(r)
            }
        }
        val shelvedPending = changes.filter { it.shelved && it.status == "pending" && result[it.number].isNullOrEmpty() }
        for (chunk in shelvedPending.map { it.number }.chunked(50)) {
            client.run("describe", "-s", "-S", *chunk.toTypedArray()).forEach { r ->
                result[r.str("change")] = DescribeParser.files(r)
            }
        }
        return result
    }

    /**
     * Describes any changelist by number. Pending changes of this workspace use the opened-file
     * list; other pending changes use their shelf when there is one.
     */
    fun describe(number: String, useCache: Boolean = true): ChangeDetails {
        val me = info()
        if (number == "default") {
            return ChangeDetails(defaultChange(me), ChangeKind.PENDING_LOCAL, pending.files["default"].orEmpty())
        }
        if (useCache) describeCache[number]?.let { return it }
        val record = client.run("describe", "-s", number).firstOrNull()
            ?: throw P4Exception("Changelist $number not found")
        val change = Changelist.fromRecord(record)
        val details = when {
            change.status == "submitted" ->
                ChangeDetails(change, ChangeKind.SUBMITTED, DescribeParser.files(record))
            change.client.equals(me.client, ignoreCase = true) -> {
                val opened = client.run("opened", "-c", number).map(::openedFile)
                ChangeDetails(change, ChangeKind.PENDING_LOCAL, opened.ifEmpty { DescribeParser.files(record) })
            }
            change.shelved -> {
                val shelf = client.run("describe", "-s", "-S", number).firstOrNull()
                ChangeDetails(change, ChangeKind.SHELVED, shelf?.let(DescribeParser::files).orEmpty())
            }
            else -> ChangeDetails(change, ChangeKind.PENDING_REMOTE, DescribeParser.files(record))
        }
        // Submitted changes never change; pending ones are cheap enough to re-query.
        if (details.kind == ChangeKind.SUBMITTED) describeCache[number] = details
        return details
    }

    /** Shelved files of a pending change, whoever owns it. */
    /** Revisions of a file, newest first (`p4 filelog -l`). */
    fun filelog(depotPath: String, max: Int = 200): List<FileRevision> {
        val r = client.run("filelog", "-l", "-m", max.toString(), depotPath).firstOrNull() ?: return emptyList()
        val revisions = mutableListOf<FileRevision>()
        var i = 0
        while (r.has("rev$i")) {
            revisions += FileRevision(
                rev = r.str("rev$i").toIntOrNull() ?: 0,
                change = r.str("change$i"),
                action = r.str("action$i"),
                user = r.str("user$i"),
                client = r.str("client$i"),
                time = r.str("time$i").toLongOrNull() ?: 0,
                description = r.str("desc$i"),
            )
            i++
        }
        return revisions
    }

    fun shelvedFiles(number: String): List<ChangeFile> =
        client.run("describe", "-s", "-S", number).firstOrNull()?.let(DescribeParser::files).orEmpty()

    /** Maps depot paths to local paths with one `p4 where` call. Unmapped paths are omitted. */
    fun localPaths(depotPaths: Collection<String>): Map<String, String> {
        val missing = depotPaths.filter { !whereCache.containsKey(it) }
        if (missing.isNotEmpty()) {
            try {
                client.run("where", stdinLines = missing).forEach { r ->
                    if (!r.has("unmap")) whereCache[r.str("depotFile")] = r.str("path")
                }
            } catch (e: P4Exception) {
                log.debug("p4 where failed", e)
            }
        }
        return depotPaths.mapNotNull { p -> whereCache[p]?.let { p to it } }.toMap()
    }

    /** Resolves a local path to its depot path and revisions via `p4 fstat`. */
    fun fstat(localPath: String): FileStat? {
        val r = client.run("fstat", localPath).firstOrNull() ?: return null
        return FileStat(
            depotPath = r.str("depotFile"),
            haveRev = r.str("haveRev").toIntOrNull() ?: 0,
            headRev = r.str("headRev").toIntOrNull() ?: 0,
            action = r.str("action"),
            change = r.str("change"),
            type = r.str("type").ifEmpty { r.str("headType") },
        )
    }

    override fun dispose() {
        poller?.cancel(false)
    }

    companion object {
        private const val CLIENT_KEY = "p4deck.client"

        fun getInstance(project: Project): P4Service = project.service()
    }
}

data class FileStat(
    val depotPath: String,
    val haveRev: Int,
    val headRev: Int,
    val action: String,
    val change: String,
    val type: String,
)
