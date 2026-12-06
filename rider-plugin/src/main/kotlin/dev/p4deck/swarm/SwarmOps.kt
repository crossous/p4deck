package dev.p4deck.swarm

import com.google.gson.JsonObject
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

    /** Re-shelves the open files of [change] and adds them to its review as a new version, like P4V's Update Review. */
    fun update(project: Project, change: String): Result {
        val swarm = SwarmService.getInstance(project)
        val description = localChange(project, change)
        val before = swarm.reviewOf(change, description)
            ?: throw P4Exception("Change $change has no Swarm review yet; request one first")
        val shelved = shelve(project, change)
        swarm.updateReview(before.id, change)
        // Swarm adds the version in a background task; wait a little for it to show.
        var after = swarm.review(before.id)
        repeat(10) {
            if (after.versions > before.versions) return@repeat
            Thread.sleep(2000)
            after = swarm.review(before.id)
        }
        val added = after.versions > before.versions
        return Result(change, after, swarm.reviewUrl(after.id), shelved, added,
            if (added) "Review ${after.id} updated to version ${after.versions}"
            else "Review ${after.id} update requested; Swarm has not shown the new version yet")
    }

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
            P4Ops(service).shelve(change)
        } else if (!service.describe(change, useCache = false).change.shelved) {
            throw P4Exception("Change $change has no open or shelved files")
        }
        service.changed()
        return opened
    }
}
