package dev.p4deck.review

import com.google.gson.Gson
import com.google.gson.JsonParser
import java.nio.file.Files
import java.nio.file.Path

/*
 * The review documents written by the `p4review` CLI (see review/schema in the repository):
 * diff.json (`p4deck.diff/v1`, collected from Perforce) and review.json (`p4deck.review/v1`,
 * written by an agent). Unknown fields are ignored; missing lists read as empty.
 */

class Hunk(
    val id: String = "",
    val oldStart: Int = 0,
    val oldLines: Int = 0,
    val newStart: Int = 0,
    val newLines: Int = 0,
    private val lines: List<String>? = null,
) {
    fun lines(): List<String> = lines.orEmpty()

    fun covers(side: ReviewSide, line: Int): Boolean {
        val start = if (side == ReviewSide.OLD) oldStart else newStart
        val count = if (side == ReviewSide.OLD) oldLines else newLines
        return count > 0 && line >= start && line < start + count
    }

    /** The first added or removed line, where a diff viewer should open. */
    fun firstChange(): Pair<ReviewSide, Int> {
        var old = oldStart
        var new = newStart
        for (l in lines()) {
            when (l.firstOrNull()) {
                '+' -> return ReviewSide.NEW to new
                '-' -> return ReviewSide.OLD to old
                else -> { old++; new++ }
            }
        }
        return ReviewSide.NEW to newStart
    }
}

class DiffFile(
    val depotPath: String = "",
    val action: String = "",
    val type: String = "",
    val baseRev: Int? = null,
    val binary: Boolean = false,
    private val hunks: List<Hunk>? = null,
    val note: String? = null,
) {
    fun hunks(): List<Hunk> = hunks.orEmpty()
    val fileName: String get() = depotPath.substringAfterLast('/')
}

class ReviewDiff(
    val change: String = "",
    val kind: String = "",
    val description: String = "",
    val user: String = "",
    private val files: List<DiffFile>? = null,
) {
    fun files(): List<DiffFile> = files.orEmpty()
}

enum class ReviewSide { OLD, NEW }

class Anchor(
    val hunk: String? = null,
    val file: String? = null,
    private val side: String? = null,
    val line: Int? = null,
    val endLine: Int? = null,
) {
    fun side(): ReviewSide = if (side == "old") ReviewSide.OLD else ReviewSide.NEW
}

/** A chapter item or a finding. */
open class Entry(
    val id: String = "",
    val title: String = "",
    val body: String? = null,
    val evidence: String? = null,
    private val anchors: List<Anchor>? = null,
) {
    fun anchors(): List<Anchor> = anchors.orEmpty()
}

class Item(val importance: String? = null) : Entry()

class Finding(val severity: String? = null) : Entry()

class Chapter(
    val id: String = "",
    val title: String = "",
    val intent: String? = null,
    private val items: List<Item>? = null,
) {
    fun items(): List<Item> = items.orEmpty()
}

class Mechanical(val note: String? = null, private val hunks: List<String>? = null) {
    fun hunks(): List<String> = hunks.orEmpty()
}

/**
 * A figure of the review. Only what the panel needs: the views are drawn by the pages `p4review`
 * renders (see [ReviewDocument.figurePages]).
 */
class Figure(val id: String = "", val title: String = "", val at: String? = null) {
    /** Where the figure is placed: "" for the overview, else a chapter, item or finding id. */
    val place: String get() = at.orEmpty()
}

class Review(
    val change: String = "",
    val title: String = "",
    val summary: String? = null,
    val risk: String? = null,
    private val chapters: List<Chapter>? = null,
    private val findings: List<Finding>? = null,
    val mechanical: Mechanical? = null,
    private val figures: List<Figure>? = null,
) {
    fun chapters(): List<Chapter> = chapters.orEmpty()

    fun figures(): List<Figure> = figures.orEmpty()

    /** Most severe first. */
    fun findings(): List<Finding> = findings.orEmpty().sortedBy { SEVERITIES.indexOf(it.severity).let { i -> if (i < 0) SEVERITIES.size else i } }

    companion object {
        val SEVERITIES = listOf("blocker", "major", "minor", "question", "nit")
    }
}

/** Where an anchor points: a hunk of a file, or a whole file without hunks (binary, unchanged). */
data class Target(val file: DiffFile, val hunk: Hunk?, val side: ReviewSide, val line: Int?, val endLine: Int?) {
    /** The line to open: the anchored one, or the first change of the hunk. */
    fun openAt(): Pair<ReviewSide, Int?> = when {
        line != null -> side to line
        hunk != null -> hunk.firstChange()
        else -> side to null
    }
}

/**
 * A review, its diff, and the figure pages rendered by `p4review`: one HTML page per place that has
 * figures, keyed like [Figure.place].
 */
class ReviewDocument(
    val review: Review,
    val diff: ReviewDiff,
    val source: String?,
    val figurePages: Map<String, String> = emptyMap(),
) {
    private val hunksById: Map<String, Pair<DiffFile, Hunk>> =
        diff.files().flatMap { f -> f.hunks().map { h -> h.id to (f to h) } }.toMap()

    val change: String get() = review.change.ifBlank { diff.change }

    fun hunk(id: String): Pair<DiffFile, Hunk>? = hunksById[id]

    val allHunkIds: List<String> get() = hunksById.keys.toList()

    /** The targets of an entry's anchors, each hunk once. */
    fun targets(anchors: List<Anchor>): List<Target> {
        val out = mutableListOf<Target>()
        for (a in anchors) {
            for (t in resolve(a)) {
                if (t.hunk != null && out.any { it.hunk?.id == t.hunk.id }) continue
                out += t
            }
        }
        return out
    }

    fun resolve(a: Anchor): List<Target> {
        a.hunk?.let { id ->
            val (file, hunk) = hunksById[id] ?: return emptyList()
            return listOf(Target(file, hunk, ReviewSide.NEW, null, null))
        }
        val file = diff.files().firstOrNull { it.depotPath == a.file } ?: return emptyList()
        val side = a.side()
        val line = a.line ?: return file.hunks().map { Target(file, it, side, null, null) }
            .ifEmpty { listOf(Target(file, null, side, null, null)) }
        val end = a.endLine ?: line
        return file.hunks().filter { h -> (line..end).any { h.covers(side, it) } }
            .map { Target(file, it, side, line, end) }
    }

    /** Figures placed at a chapter, item or finding id ("" for the overview) that have a page to show. */
    fun figuresAt(place: String): List<Figure> =
        if (figurePages.containsKey(place)) review.figures().filter { it.place == place } else emptyList()

    /**
     * The read-state key of an entry: its id plus the hunks it covers. Each entry is ticked off on its
     * own, even when it shares hunks with another; and hunk ids follow content, so an entry whose code
     * changes is unread again.
     */
    fun readKey(entry: Entry): String {
        val hunks = targets(entry.anchors()).mapNotNull { it.hunk?.id }.sorted()
        return if (hunks.isEmpty()) "entry:${entry.id}" else "entry:${entry.id}:" + hunks.joinToString(",").hashCode().toUInt().toString(16)
    }

    companion object {
        private val gson = Gson()

        /** Parses the body of `POST /api/p4deck/review`: `{review, diff, source, figurePages?}`. */
        fun parseMerged(json: String): ReviewDocument {
            val root = JsonParser.parseString(json).asJsonObject
            val review = gson.fromJson(root.get("review") ?: error("review is missing"), Review::class.java)
            val diff = gson.fromJson(root.get("diff") ?: error("diff is missing"), ReviewDiff::class.java)
            val source = root.get("source")?.takeUnless { it.isJsonNull }?.asString
            val pages = root.get("figurePages")?.takeIf { it.isJsonObject }?.asJsonObject?.entrySet()
                ?.filter { it.value.isJsonPrimitive }?.associate { it.key to it.value.asString }.orEmpty()
            return ReviewDocument(review, diff, source, pages)
        }

        /** File name `p4review open` gives the figure page of a place. */
        fun figurePageName(place: String): String =
            if (place.isEmpty()) "overview.html" else "at-" + place.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".html"

        /** Reads a review.json and the diff it names (default: diff.json next to it). */
        fun load(reviewFile: Path): ReviewDocument {
            val root = JsonParser.parseString(Files.readString(reviewFile)).asJsonObject
            val diffName = root.get("diff")?.takeIf { it.isJsonPrimitive }?.asString ?: "diff.json"
            val diffFile = reviewFile.toAbsolutePath().parent.resolve(diffName)
            val review = gson.fromJson(root, Review::class.java)
            val diff = gson.fromJson(Files.readString(diffFile), ReviewDiff::class.java)
            val figureDir = reviewFile.toAbsolutePath().parent.resolve("figures")
            val pages = review.figures().map { it.place }.distinct().mapNotNull { place ->
                figureDir.resolve(figurePageName(place)).takeIf { Files.isRegularFile(it) }?.let { place to Files.readString(it) }
            }.toMap()
            return ReviewDocument(review, diff, reviewFile.toAbsolutePath().toString(), pages)
        }
    }
}
