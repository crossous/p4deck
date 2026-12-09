package dev.p4deck.ui

import com.intellij.openapi.util.IconLoader
import com.intellij.ui.LayeredIcon
import dev.p4deck.p4.ChangeDetails
import dev.p4deck.p4.ChangeKind
import dev.p4deck.p4.Changelist
import dev.p4deck.swarm.SwarmReview
import javax.swing.Icon

/**
 * Changelist icons following P4V's conventions:
 *
 * - pending in your workspace: red with open files, blue without;
 * - pending in another workspace: black (light grey in dark themes);
 * - submitted: grey;
 * - a folder badge: the changelist has shelved files;
 * - a round badge top right: a Swarm review (purple needs review, orange needs revision, green approved, grey closed).
 */
object P4DeckIcons {
    private fun load(name: String) = IconLoader.getIcon("/icons/$name.svg", P4DeckIcons::class.java)

    val ToolWindow: Icon = load("toolWindow")
    private val withFiles = load("changeFiles")
    private val empty = load("changeEmpty")
    private val other = load("changeOther")
    private val unknown = load("changeUnknown")
    private val submitted = load("changeSubmitted")
    private val shelvedBadge = load("shelvedBadge")
    private val unresolvedBadge = load("unresolvedBadge")
    private val outdatedBadge = load("outdatedBadge")
    private val reviewBadges = mapOf(
        "needsReview" to load("reviewBadge"),
        "needsRevision" to load("reviewRevisionBadge"),
        "approved" to load("reviewApprovedBadge"),
    )
    private val closedReviewBadge = load("reviewClosedBadge")
    private val layered = HashMap<List<Icon>, Icon>()

    /** A file icon with P4V's red question mark for a file that needs resolving. */
    fun unresolved(fileIcon: Icon): Icon = layered.getOrPut(listOf(fileIcon, unresolvedBadge)) { LayeredIcon(fileIcon, unresolvedBadge) }

    /** A file icon with a warning badge for an open file that is not at the head revision. */
    fun outdated(fileIcon: Icon): Icon = layered.getOrPut(listOf(fileIcon, outdatedBadge)) { LayeredIcon(fileIcon, outdatedBadge) }

    /** The badge for a Swarm review in [state]. */
    fun reviewBadge(state: String): Icon = reviewBadges[state] ?: closedReviewBadge

    fun change(change: Changelist, details: ChangeDetails?, currentClient: String?, review: SwarmReview? = null): Icon {
        val kind = details?.kind
        val base = when {
            kind == ChangeKind.SUBMITTED || change.status == "submitted" -> submitted
            kind == ChangeKind.PENDING_LOCAL || change.isDefault || (currentClient != null && change.client == currentClient) -> when {
                // Open files are only listed for changes of this workspace (`p4 opened`).
                kind != ChangeKind.PENDING_LOCAL && !change.isDefault -> unknown
                details?.files?.isNotEmpty() == true -> withFiles
                else -> empty
            }
            else -> other
        }
        val layers = buildList {
            add(base)
            if (change.shelved && base !== submitted) add(shelvedBadge)
            review?.let { add(reviewBadge(it.state)) }
        }
        return if (layers.size == 1) base else layered.getOrPut(layers) { LayeredIcon(*layers.toTypedArray()) }
    }
}
