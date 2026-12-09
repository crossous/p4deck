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
    /** Depot path → local path of the opened files. */
    val localPaths: Map<String, String> = emptyMap(),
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

/**
 * Result of a changelist query; [files] holds file lists that were loaded for filtering. [limited]
 * means more matches may exist; [scanned] changes were read, back to [reachedTime] (seconds), and
 * [cancelled] means the user stopped the scan early.
 */
data class QueryResult(
    val changes: List<Changelist>,
    val files: Map<String, List<ChangeFile>>,
    val limited: Boolean,
    val scanned: Int = changes.size,
    val cancelled: Boolean = false,
    val reachedTime: Long = 0,
    /** For a limited Submitted query: pass as `below` to read the next page of matches. */
    val nextBelow: Long? = null,
)

/** Progress of a submitted-changes scan, reported after each page. */
data class ScanProgress(val scanned: Int, val matched: Int, val reachedTime: Long)

/** How far back the Submitted tab looks. */
enum class TimeRange(val label: String, val days: Int?) {
    ANY("Any time", null),
    DAY("Last 24 hours", 1),
    WEEK("Last 7 days", 7),
    MONTH("Last 30 days", 30),
    QUARTER("Last 3 months", 91),
    YEAR("Last year", 365);

    /** The start in epoch milliseconds, or null for no limit. */
    fun since(nowMillis: Long = System.currentTimeMillis()): Long? = days?.let { nowMillis - it * 24L * 3600 * 1000 }

    override fun toString() = label
}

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

    @Volatile private var usersCache: Pair<Long, List<Pair<String, String>>>? = null

    /** All users of the server as (user name, full name), cached for a few minutes. */
    fun users(): List<Pair<String, String>> {
        usersCache?.let { (time, list) -> if (System.currentTimeMillis() - time < USERS_MILLIS) return list }
        val list = client.run("users").map { it.str("User") to it.str("FullName") }.filter { it.first.isNotEmpty() }
        usersCache = System.currentTimeMillis() to list
        return list
    }

    /** [filter] with Author "contains" resolved to user names ([ChangeFilter.resolveAuthors]). */
    private fun resolved(filter: ChangeFilter): ChangeFilter =
        if (filter.active.any { it.field == dev.p4deck.query.Field.USER && (it.op == dev.p4deck.query.Op.CONTAINS || it.op == dev.p4deck.query.Op.NOT_CONTAINS) })
            filter.resolveAuthors(users()) else filter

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
            // Local paths, head revisions and resolve state of the open files.
            val stats = if (opened.isEmpty()) emptyList() else
                client.run("fstat", "-T", "depotFile,clientFile,headRev,unresolved", stdinLines = opened.map { it.str("depotFile") })
            val key = changes.toString() + opened.toString() + stats.toString()
            if (!force && key == lastPendingKey) return
            lastPendingKey = key
            buildSnapshot(me, changes.map(Changelist::fromRecord), opened, stats)
        } catch (e: Exception) {
            log.debug("pending refresh failed", e)
            val message = e.message ?: e.javaClass.simpleName
            if (!force && pending.error == message) return
            lastPendingKey = null
            PendingSnapshot(pending.changes, pending.files, message, pending.localPaths)
        }
        pending = snapshot
        project.messageBus.syncPublisher(PendingListener.TOPIC).pendingChanged(snapshot)
    }

    private fun buildSnapshot(me: P4Info, changes: List<Changelist>, opened: List<JsonObject>, stats: List<JsonObject>): PendingSnapshot {
        val statOf = stats.associateBy { it.str("depotFile") }
        val files = opened.groupBy({ it.str("change") }) { r ->
            val stat = statOf[r.str("depotFile")]
            openedFile(r).copy(headRev = stat?.str("headRev")?.toIntOrNull() ?: 0, unresolved = stat?.has("unresolved") == true)
        }
            .mapValues { (_, list) -> list.sortedBy { it.depotPath.lowercase() } }
        val all = buildList {
            if (files.containsKey("default")) add(defaultChange(me))
            addAll(changes.sortedByDescending { it.number.toLongOrNull() ?: 0 })
        }
        val localPaths = stats.associate { it.str("depotFile") to it.str("clientFile") }.filter { it.key.isNotEmpty() && it.value.isNotEmpty() }
        whereCache.putAll(localPaths)
        return PendingSnapshot(all, files, localPaths = localPaths)
    }

    /**
     * The pending change (number, file) a local file is opened in, from the last polled snapshot;
     * null when it is not opened or the snapshot does not know it.
     */
    fun openedAt(localPath: String): Pair<String, ChangeFile>? {
        val snapshot = pending
        val wanted = normalizePath(localPath)
        val depot = snapshot.localPaths.entries.firstOrNull { normalizePath(it.value) == wanted }?.key ?: return null
        for ((change, files) in snapshot.files) files.firstOrNull { it.depotPath == depot }?.let { return change to it }
        return null
    }

    private fun normalizePath(path: String) = path.replace('\\', '/').trimEnd('/').lowercase()

    private fun defaultChange(me: P4Info) = Changelist("default", "", me.user, me.client, "pending", 0, false)

    private fun openedFile(r: JsonObject) =
        ChangeFile(r.str("depotFile"), r.str("action"), r.str("haveRev").toIntOrNull() ?: 0, r.str("type"))

    /** Pending changes outside the polled workspace view. */
    fun queryPending(scope: PendingScope, query: ChangeFilter, max: Int): QueryResult {
        val me = info()
        val filter = resolved(query)
        val push = filter.pushdown()
        fun run(user: String?): List<Changelist> {
            val args = mutableListOf("changes", "-s", "pending", "-l", "-m", max.toString())
            when (scope) {
                PendingScope.WORKSPACE -> args += listOf("-c", me.client)
                PendingScope.MINE -> args += listOf("-u", me.user)
                PendingScope.EVERYONE -> {}
            }
            if (scope != PendingScope.MINE) user?.let { args += listOf("-u", it) }
            if (scope != PendingScope.WORKSPACE) push.client?.let { args += listOf("-c", it) }
            push.pathArgument(null)?.let { args += it }
            return client.run(*args.toTypedArray()).map(Changelist::fromRecord)
        }
        val users = push.users?.takeIf { scope != PendingScope.MINE }
        val changes = if (users == null) run(push.user) else
            users.flatMap(::run).distinctBy { it.number }.sortedByDescending { it.number.toLongOrNull() ?: 0 }.take(max)
        return finish(changes, filter, max)
    }

    /**
     * The newest [max] submitted changes that match [filter], from [since] (epoch ms) on if given.
     *
     * Conditions the server can't evaluate (description, "contains", OR filters, …) are applied
     * here, so one page of the newest changes may hold few matches: older pages are then read
     * until there are [max] matches, the start date is passed or history runs out. That can take
     * long on a big server, so [progress] reports each page and [isCancelled] stops the scan,
     * returning what was found. Pages are addressed by change number, not date, which keeps each
     * `p4 changes` call fast.
     */
    fun querySubmitted(
        scope: SubmittedScope,
        query: ChangeFilter,
        max: Int,
        since: Long? = null,
        isCancelled: () -> Boolean = { false },
        /** Continues an earlier query: only changes numbered at most this (its [QueryResult.nextBelow]). */
        startBelow: Long? = null,
        progress: (ScanProgress) -> Unit = {},
    ): QueryResult {
        val me = info()
        val filter = resolved(query)
        val push = filter.pushdown()
        // Author "contains" that matched nobody.
        if (push.users?.isEmpty() == true) return QueryResult(emptyList(), emptyMap(), false)
        val defaultPath = if (scope == SubmittedScope.WORKSPACE) "//${me.client}/..." else null
        val matched = mutableListOf<Changelist>()
        val files = mutableMapOf<String, List<ChangeFile>>()
        var below: Long? = startBelow
        var first = true
        var scanned = 0
        var reached = 0L
        var more = false
        var cancelled = false
        val start = listOfNotNull(since, push.startMillis).maxOrNull()
        while (true) {
            if (isCancelled()) { cancelled = true; break }
            // The first page is what the list shows without a client-side filter; later pages
            // only feed the filter, so they are larger unless each needs its file lists.
            val page = if (first || filter.needsFiles) max else maxOf(max, SCAN_PAGE)
            first = false
            val fetched = fetchSubmitted(push, defaultPath, below, page)
            val all = fetched.changes
            // Newest first, so the first change older than the start ends the scan.
            val changes = if (start == null) all else all.takeWhile { it.time * 1000 >= start }
            val pastStart = changes.size < all.size
            val pageFiles = if (filter.needsFiles) filesOf(changes, isCancelled) else emptyMap()
            // A page cut short has incomplete file lists, which would let path conditions pass.
            if (isCancelled()) { cancelled = true; break }
            scanned += changes.size
            val hits = changes.filter { filter.matches(it, pageFiles[it.number]) }
            matched += hits
            hits.forEach { c -> pageFiles[c.number]?.let { files[c.number] = it } }
            changes.lastOrNull()?.let { reached = it.time }
            progress(ScanProgress(scanned, matched.size, reached))
            val next = fetched.nextBelow
            if (pastStart || next == null || next < 1) break
            if (matched.size >= max) { more = true; break }
            below = next
        }
        if (matched.size > max) more = true
        val shown = matched.take(max)
        // A limited result continues below the last change shown (a few already read may be read
        // again); a stopped one below the last page read in full.
        val next = when {
            more -> shown.lastOrNull()?.number?.toLongOrNull()?.minus(1)?.takeIf { it > 0 }
            cancelled -> below
            else -> null
        }
        return QueryResult(shown, files, more, scanned, cancelled, reached, next)
    }

    private class SubmittedPage(val changes: List<Changelist>, val nextBelow: Long?)

    /**
     * One page of submitted changes, newest first, numbered at most [below]. With several authors
     * each is queried with `-u` and the lists are merged: changes older than the last one of a full
     * list may be missing from it, so the page ends there and the next one starts below it.
     */
    private fun fetchSubmitted(push: dev.p4deck.query.Pushdown, defaultPath: String?, below: Long?, page: Int): SubmittedPage {
        fun run(user: String?): List<Changelist> {
            val args = mutableListOf("changes", "-s", "submitted", "-l", "-m", page.toString())
            user?.let { args += listOf("-u", it) }
            push.client?.let { args += listOf("-c", it) }
            push.pagedPath(defaultPath, below)?.let { args += it }
            return client.run(*args.toTypedArray()).map(Changelist::fromRecord)
        }
        fun number(c: Changelist) = c.number.toLongOrNull() ?: 0
        val users = push.users
        if (users == null) {
            val all = run(push.user)
            return SubmittedPage(all, if (all.size < page) null else all.lastOrNull()?.let { number(it) - 1 })
        }
        val lists = users.map(::run)
        val cutoff = lists.filter { it.size >= page }.mapNotNull { it.lastOrNull()?.let(::number) }.maxOrNull()
        val merged = lists.flatten().distinctBy { it.number }.sortedByDescending(::number)
            .filter { cutoff == null || number(it) >= cutoff }
        return SubmittedPage(merged, cutoff?.minus(1))
    }

    private fun finish(changes: List<Changelist>, filter: ChangeFilter, max: Int): QueryResult {
        val files = if (filter.needsFiles) filesOf(changes) else emptyMap()
        val matched = changes.filter { filter.matches(it, files[it.number]) }
        return QueryResult(matched, files, changes.size >= max)
    }

    /** File lists of many changes with batched `p4 describe -s` calls (shelved files for shelves). */
    fun filesOf(changes: List<Changelist>, isCancelled: () -> Boolean = { false }): Map<String, List<ChangeFile>> {
        val result = mutableMapOf<String, List<ChangeFile>>()
        val numbers = changes.map { it.number }.filter { it.toLongOrNull() != null }
        for (chunk in numbers.chunked(50)) {
            if (isCancelled()) return result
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

    /** Shelved files of a pending change, whoever owns it. */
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
        /** Changes read per page when scanning older history for a client-side filter. */
        private const val SCAN_PAGE = 1000
        private const val USERS_MILLIS = 10 * 60_000L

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
