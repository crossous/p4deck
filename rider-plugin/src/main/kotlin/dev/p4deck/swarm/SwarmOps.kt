package dev.p4deck.swarm

import com.google.gson.JsonObject
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import dev.p4deck.p4.ChangeKind
import dev.p4deck.p4.P4Exception
import dev.p4deck.p4.P4Ops
import dev.p4deck.p4.P4Service

/**
 * Swarm operations on a pending changelist of this workspace, shared by the context menu and the
 * REST interface. All of them block; run them off the UI thread.
 */
object SwarmOps {
    private val LOG = logger<SwarmOps>()

    data class Result(
        val change: String,
        val review: SwarmReview?,
        val url: String?,
        /** Files shelved by this operation (0 when nothing was shelved). */
        val shelved: Int = 0,
        /** For an update: whether Swarm already shows a new version. */
        val versionAdded: Boolean? = null,
        val message: String,
    ) {
        fun toJson() = JsonObject().apply {
            addProperty("change", change)
            review?.let {
                addProperty("review", it.id)
                addProperty("state", it.state)
                addProperty("stateLabel", it.stateLabel)
                addProperty("versions", it.versions)
            }
            url?.let { addProperty("url", it) }
            if (shelved > 0) addProperty("shelved", shelved)
            versionAdded?.let { addProperty("versionAdded", it) }
            addProperty("message", message)
        }
    }

    fun status(project: Project, change: String): Result {
        val swarm = SwarmService.getInstance(project)
        val details = P4Service.getInstance(project).describe(change, useCache = false)
        val review = swarm.reviewOf(change, details.change.description)
        return Result(change, review, review?.let { swarm.reviewUrl(it.id) },
            message = review?.let { "Change $change is in review ${it.id} (${it.stateLabel}, ${it.versions} versions)" }
                ?: "Change $change has no Swarm review")
    }

    /**
     * Re-shelves the open files of [change] and makes them the next version of its review, as
     * P4V's Update Review does. For a change the review already contains, that is the shelve
     * alone: Swarm's server trigger turns it into a new version, with no REST call (Swarm refuses
     * to add a change twice). A change new to the review is added through the REST API. Waits
     * briefly for the version so the result can say whether it is there yet.
     */
    fun update(project: Project, change: String): Result {
        val swarm = SwarmService.getInstance(project)
        val description = localChange(project, change)
        val before = swarm.reviewOf(change, description)
            ?: throw P4Exception("Change $change has no Swarm review yet; request one first")
        LOG.info("Swarm update: change $change, review ${before.id}, ${before.versions} versions")
        val shelved = shelve(project, change)
        if (change !in before.changes) {
            try {
                swarm.addChange(before.id, change)
            } catch (e: P4Exception) {
                if (!SwarmService.isAlreadyContains(e)) throw e
            }
        }
        var after = swarm.review(before.id)
        for (i in 1..VERSION_POLLS) {
            if (after.versions > before.versions) break
            Thread.sleep(1000)
            after = swarm.review(before.id)
        }
        swarm.invalidate(change)
        val added = after.versions > before.versions
        LOG.info("Swarm update: shelved $shelved files; review ${after.id} has ${after.versions} versions")
        return Result(change, after, swarm.reviewUrl(after.id), shelved, added,
            if (added) "Review ${after.id} updated to version ${after.versions}"
            else "Change $change re-shelved, but review ${after.id} shows no new version yet " +
                "(Swarm may still be processing it, or the shelf matches the latest version)")
    }

    private const val VERSION_POLLS = 15

    /** Shelves the open files of [change] and starts a Swarm review of them, like P4V's Request Review. */
    fun request(project: Project, change: String, description: String? = null): Result {
        val swarm = SwarmService.getInstance(project)
        val current = localChange(project, change)
        swarm.reviewOf(change, current)?.let { throw P4Exception("Change $change is already in review ${it.id}; update it instead") }
        val shelved = shelve(project, change)
        val review = swarm.requestReview(change, description)
        return Result(change, review, swarm.reviewUrl(review.id), shelved, message = "Review ${review.id} requested for change $change")
    }

    /** Checks that [change] is a numbered pending change of this workspace; returns its description. */
    private fun localChange(project: Project, change: String): String {
        if (change.toLongOrNull() == null) throw P4Exception("Swarm reviews need a numbered changelist, not '$change'")
        val details = P4Service.getInstance(project).describe(change, useCache = false)
        if (details.kind != ChangeKind.PENDING_LOCAL) throw P4Exception("Change $change is not pending in this workspace")
        return details.change.description
    }

    /** Shelves the open files of [change], replacing its shelf; returns how many. Keeps an existing shelf when nothing is open. */
    private fun shelve(project: Project, change: String): Int {
        val service = P4Service.getInstance(project)
        val opened = service.client.run("opened", "-c", change).size
        if (opened > 0) {
            P4Ops(service).shelveForReview(change)
        } else if (!service.describe(change, useCache = false).change.shelved) {
            throw P4Exception("Change $change has no open or shelved files")
        }
        service.changed()
        return opened
    }
}
