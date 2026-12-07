package dev.p4deck.swarm

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.messages.Topic
import com.intellij.util.net.ssl.CertificateManager
import dev.p4deck.p4.Changelist
import dev.p4deck.p4.P4Exception
import dev.p4deck.p4.P4Service
import dev.p4deck.p4.str
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** A Swarm review as far as P4Deck needs it. */
data class SwarmReview(
    val id: Long,
    val state: String,
    val stateLabel: String,
    val versions: Int = 0,
    /** The changes Swarm associates with the review, when asked for. */
    val changes: List<String> = emptyList(),
) {
    val isOpen: Boolean get() = state == "needsReview" || state == "needsRevision" || state == "approved"
}

/**
 * Helix Swarm reviews of changelists, through Swarm's REST API.
 *
 * Swarm is found through the server property `P4.Swarm.URL`, the same lookup P4V uses; servers
 * without it simply have no reviews. Requests authenticate as the Perforce user with the ticket from
 * `p4 tickets`, so whoever is logged in to Perforce is logged in to Swarm. The ticket is never logged
 * or shown and is only sent to that Swarm URL.
 */
@Service(Service.Level.PROJECT)
class SwarmService(private val project: Project) : Disposable {
    private class Cached(val review: SwarmReview?, val time: Long)

    private val reviews = ConcurrentHashMap<String, Cached>()
    private val queued = ConcurrentHashMap.newKeySet<String>()
    private val fetchScheduled = AtomicBoolean(false)
    @Volatile private var swarmUrl: Lazy<String?> = lazy { lookUpUrl() }

    private val http: HttpClient by lazy {
        val builder = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NORMAL)
        runCatching { CertificateManager.getInstance().sslContext }.getOrNull()?.let(builder::sslContext)
        builder.build()
    }

    /** The Swarm base URL without a trailing slash, or null when the server has no Swarm. */
    val baseUrl: String? get() = swarmUrl.value

    fun reviewUrl(id: Long): String? = baseUrl?.let { "$it/reviews/$id" }

    /**
     * The review of [change] if known. Unknown or stale entries are fetched in the background;
     * [TOPIC] fires when they arrive.
     */
    fun cachedReview(change: Changelist): SwarmReview? {
        if (change.isDefault || change.number.toLongOrNull() == null) return null
        val cached = reviews[change.number]
        if (cached == null || System.currentTimeMillis() - cached.time > CACHE_MILLIS) enqueue(change.number)
        return cached?.review
    }

    /** Forgets cached reviews, so the next look-up asks Swarm again. */
    fun invalidate(change: String? = null) {
        if (change == null) reviews.clear() else reviews.remove(change)
    }

    private fun enqueue(change: String) {
        if (!queued.add(change)) return
        if (fetchScheduled.compareAndSet(false, true)) {
            AppExecutorUtil.getAppScheduledExecutorService().schedule({ fetchQueued() }, 300, TimeUnit.MILLISECONDS)
        }
    }

    private fun fetchQueued() {
        fetchScheduled.set(false)
        val batch = queued.toList()
        queued.removeAll(batch.toSet())
        if (batch.isEmpty() || baseUrl == null) return
        try {
            val found = findReviews(batch)
            val now = System.currentTimeMillis()
            batch.forEach { reviews[it] = Cached(found[it], now) }
            ApplicationManager.getApplication().invokeLater({
                project.messageBus.syncPublisher(TOPIC).reviewsChanged()
            }, project.disposed)
        } catch (e: Exception) {
            LOG.info("Swarm review look-up failed: ${e.message}")
            val now = System.currentTimeMillis()
            batch.forEach { reviews.putIfAbsent(it, Cached(null, now)) }
        }
    }

    /** Reviews that include any of [changes], keyed by change number. Blocking. */
    fun findReviews(changes: List<String>): Map<String, SwarmReview> {
        val result = HashMap<String, SwarmReview>()
        for (chunk in changes.chunked(50)) {
            val query = chunk.joinToString("&") { "change[]=${enc(it)}" } + "&fields=id,state,stateLabel,changes&max=${chunk.size * 2}"
            val body = get("/api/v9/reviews?$query")
            val list = body.get("reviews")?.takeIf { it.isJsonArray }?.asJsonArray ?: continue
            for (r in list) {
                val o = r.asJsonObject
                val review = parse(o)
                o.get("changes")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { c ->
                    val n = c.asString
                    if (n in chunk) result.merge(n, review) { a, b -> if (a.id >= b.id) a else b }
                }
            }
        }
        return result
    }

    /** The review of [change]: by the changes Swarm recorded, or the `#review-N` tag in [description]. Blocking. */
    fun reviewOf(change: String, description: String): SwarmReview? {
        val id = findReviews(listOf(change))[change]?.id ?: reviewIdIn(description) ?: return null
        return review(id).also { reviews[change] = Cached(it, System.currentTimeMillis()) }
    }

    fun review(id: Long): SwarmReview = parse(get("/api/v9/reviews/$id?fields=id,state,stateLabel,versions,changes").getAsJsonObject("review"))

    /**
     * Adds [change] to review [id] (`POST /api/v9/reviews/{id}/changes`). Blocking.
     *
     * Only needed for a change the review does not contain yet: for one it does, Swarm refuses
     * with "The review already contains change N" and instead picks up re-shelves of it through
     * its server trigger (see [dev.p4deck.p4.P4Ops.shelveForReview]).
     */
    fun addChange(id: Long, change: String): SwarmReview {
        post("/api/v9/reviews/$id/changes", mapOf("change" to change))
        invalidate(change)
        return review(id)
    }

    /** Starts a review of the shelved files of [change]. Blocking. */
    fun requestReview(change: String, description: String?): SwarmReview {
        val form = buildMap {
            put("change", change)
            if (!description.isNullOrBlank()) put("description", description)
        }
        val review = parse(post("/api/v9/reviews", form).getAsJsonObject("review"))
        invalidate(change)
        return review
    }

    private fun parse(o: JsonObject) = SwarmReview(
        id = o.get("id").asLong,
        state = o.str("state"),
        stateLabel = o.str("stateLabel").ifEmpty { o.str("state") },
        // An array of versions in Swarm's API; tolerate a plain count too.
        versions = o.get("versions")?.let { v -> if (v.isJsonArray) v.asJsonArray.size() else runCatching { v.asInt }.getOrDefault(0) } ?: 0,
        changes = o.get("changes")?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull { runCatching { it.asString }.getOrNull() }.orEmpty(),
    )

    private fun get(path: String): JsonObject = send(request(path).GET().build())

    private fun post(path: String, form: Map<String, String>): JsonObject {
        val body = form.entries.joinToString("&") { "${enc(it.key)}=${enc(it.value)}" }
        return send(request(path).header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body)).build())
    }

    private fun request(path: String): HttpRequest.Builder {
        val base = baseUrl ?: throw P4Exception("This Perforce server has no Swarm (P4.Swarm.URL is not set)")
        val (user, ticket) = credentials()
        val auth = Base64.getEncoder().encodeToString("$user:$ticket".toByteArray(Charsets.UTF_8))
        return HttpRequest.newBuilder(URI.create(base + path))
            .timeout(Duration.ofSeconds(30))
            .header("Authorization", "Basic $auth")
            .header("Accept", "application/json")
    }

    private fun send(request: HttpRequest): JsonObject {
        val response = http.send(request, HttpResponse.BodyHandlers.ofString())
        val text = response.body().orEmpty()
        val json = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull()
        if (response.statusCode() !in 200..299) {
            // v9 puts the text in "error"; v11 in messages[].text, with "error" holding the code.
            val v11Text = json?.get("messages")?.takeIf { it.isJsonArray }?.asJsonArray
                ?.mapNotNull { m -> m.takeIf { it.isJsonObject }?.asJsonObject?.str("text")?.takeIf { it.isNotEmpty() } }
                ?.joinToString("; ").orEmpty()
            val message = v11Text.ifEmpty { json?.let { runCatching { it.str("error") }.getOrDefault("").ifEmpty { it.str("message") } }.orEmpty() }
                .ifEmpty { if (response.statusCode() == 401) "not authorized; run p4 login" else "HTTP ${response.statusCode()}" }
            throw P4Exception("Swarm: $message")
        }
        return json ?: throw P4Exception("Swarm returned no JSON for ${request.uri().path}")
    }

    /** The Perforce user and that user's ticket for this server. */
    private fun credentials(): Pair<String, String> {
        val p4 = P4Service.getInstance(project)
        val user = p4.info().user
        val port = normalizePort(p4.client.runText("set", "-q", "P4PORT").substringAfter('=').trim())
        val tickets = p4.client.runText("tickets").lines().mapNotNull(::parseTicket).filter { it.user.equals(user, ignoreCase = true) }
        val ticket = tickets.firstOrNull { normalizePort(it.port) == port }
            ?: tickets.singleOrNull()
            ?: throw P4Exception("No Perforce ticket for $user; run p4 login")
        return user to ticket.ticket
    }

    private fun lookUpUrl(): String? = try {
        P4Service.getInstance(project).client.run("property", "-l", "-n", "P4.Swarm.URL")
            .firstOrNull()?.str("value")?.trim()?.trimEnd('/')?.takeIf { it.startsWith("http") }
    } catch (e: Exception) {
        LOG.info("Cannot read P4.Swarm.URL: ${e.message}")
        null
    }

    /** Looks the Swarm URL up again, e.g. after switching workspaces. */
    fun reset() {
        swarmUrl = lazy { lookUpUrl() }
        reviews.clear()
    }

    override fun dispose() {}

    fun interface Listener {
        fun reviewsChanged()
    }

    data class Ticket(val port: String, val user: String, val ticket: String)

    companion object {
        private val LOG = logger<SwarmService>()
        private const val CACHE_MILLIS = 60_000L
        private val REVIEW_TAG = Regex("""#review-(\d+)""")
        private val TICKET_LINE = Regex("""^(\S+)\s+\(([^)]+)\)\s+(\S+)\s*$""")

        val TOPIC = Topic.create("P4Deck Swarm reviews", Listener::class.java)

        fun getInstance(project: Project): SwarmService = project.service()

        /** Swarm's answer when asked to add a change the review already contains. */
        fun isAlreadyContains(e: Exception): Boolean = e.message?.contains("already contains", ignoreCase = true) == true

        /** The review id from a `#review-N` tag in a changelist description. */
        fun reviewIdIn(description: String): Long? = REVIEW_TAG.find(description)?.groupValues?.get(1)?.toLongOrNull()

        /** A `p4 tickets` line: `host:port (user) TICKET`. */
        fun parseTicket(line: String): Ticket? =
            TICKET_LINE.find(line.trim())?.let { Ticket(it.groupValues[1], it.groupValues[2], it.groupValues[3]) }

        /** `ssl:Host:1666` and `host:1666` are the same server. */
        fun normalizePort(port: String): String =
            port.trim().lowercase().replace(Regex("""^(ssl|tcp|ssl4|tcp4|ssl6|tcp6|ssl46|tcp46|ssl64|tcp64):"""), "")

        private fun enc(s: String) = URLEncoder.encode(s, Charsets.UTF_8)
    }
}
