package dev.p4deck.review

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.util.messages.Topic
import java.nio.file.Files
import java.nio.file.Path

/**
 * The reviews shown in the Review tab, one per changelist, most recently shown first, and what has
 * been read. Read state is kept per change and entry (see [ReviewDocument.readKey]).
 */
@Service(Service.Level.PROJECT)
@State(name = "P4DeckReview", storages = [Storage(StoragePathMacros.WORKSPACE_FILE)])
class ReviewStore(private val project: Project) : PersistentStateComponent<ReviewStore.StateBean> {
    class StateBean {
        var read: MutableList<String> = mutableListOf()
        /** The review.json files shown, reloaded on start. */
        var sources: MutableList<String> = mutableListOf()
        /** Before several reviews could be shown: the one review.json. */
        var source: String? = null
    }

    fun interface Listener {
        /** [shown] is the change just shown, if that is what happened. */
        fun changed(shown: String?)
    }

    private var state = StateBean()
    private val read = LinkedHashSet<String>()
    private val docs = mutableListOf<ReviewDocument>()

    val documents: List<ReviewDocument> get() = docs.toList()

    override fun getState(): StateBean = state.also {
        it.read = read.toMutableList()
        it.sources = docs.mapNotNull { d -> d.source?.takeIf { s -> Files.isRegularFile(Path.of(s)) } }.toMutableList()
        it.source = null
    }

    override fun loadState(loaded: StateBean) {
        state = loaded
        read.clear()
        read += loaded.read
    }

    /** Shows a review, replacing an earlier one of the same change; called on the EDT. */
    fun show(document: ReviewDocument) {
        docs.removeAll { it.change == document.change }
        docs.add(0, document)
        publish(document.change)
    }

    fun close(change: String) {
        if (docs.removeAll { it.change == change }) publish(null)
    }

    /** Loads the reviews shown last time, once. */
    fun restore() {
        if (docs.isNotEmpty()) return
        val sources = state.sources.ifEmpty { listOfNotNull(state.source) }
        for (s in sources) {
            val doc = runCatching { ReviewDocument.load(Path.of(s)) }.getOrNull() ?: continue
            if (docs.none { it.change == doc.change }) docs += doc
        }
    }

    fun isRead(change: String, key: String): Boolean = "$change:$key" in read

    fun setRead(change: String, keys: Collection<String>, value: Boolean) {
        val full = keys.map { "$change:$it" }
        if (value) {
            read += full
            // Keep the list bounded: the oldest marks go first.
            while (read.size > MAX_READ) read.remove(read.first())
        } else read -= full.toSet()
        publish(null)
    }

    private fun publish(shown: String?) = project.messageBus.syncPublisher(TOPIC).changed(shown)

    companion object {
        private const val MAX_READ = 20000
        val TOPIC = Topic.create("P4Deck review", Listener::class.java)
        fun getInstance(project: Project): ReviewStore = project.service()

        /** Where `p4review collect` puts the review of a change by default. */
        fun defaultReviewFile(change: String): Path =
            Path.of(System.getProperty("user.home"), ".p4deck", "reviews", change, "review.json")
    }
}
