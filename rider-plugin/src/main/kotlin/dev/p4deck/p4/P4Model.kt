package dev.p4deck.p4

import com.google.gson.JsonObject

data class P4Info(val user: String, val client: String, val clientRoot: String)

enum class ChangeKind {
    /** Pending in the current workspace; the right side of a diff is the local file. */
    PENDING_LOCAL,
    /** Pending in another workspace with shelved files; content comes from the shelf. */
    SHELVED,
    /** Pending in another workspace without a shelf; file content is not reachable. */
    PENDING_REMOTE,
    SUBMITTED,
}

data class Changelist(
    /** Change number, or `default` for the default changelist. */
    val number: String,
    val description: String,
    val user: String,
    val client: String,
    val status: String,
    val time: Long,
    val shelved: Boolean,
) {
    val isDefault: Boolean get() = number == "default"
    val title: String get() = description.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()

    companion object {
        fun fromRecord(r: JsonObject) = Changelist(
            number = r.str("change"),
            description = r.str("desc"),
            user = r.str("user"),
            client = r.str("client"),
            status = r.str("status"),
            time = r.str("time").toLongOrNull() ?: 0,
            shelved = r.has("shelved"),
        )
    }
}

data class ChangeFile(
    val depotPath: String,
    val action: String,
    /** Have revision for pending files, the submitted revision for submitted ones. */
    val rev: Int,
    val type: String,
    /** Head revision of an opened file, when known (0 otherwise). */
    val headRev: Int = 0,
    /** An opened file that needs resolving (after a sync, integrate or unshelve). */
    val unresolved: Boolean = false,
) {
    /** An opened file whose have revision is older than the head. */
    val isOutdated: Boolean get() = headRev > 0 && rev in 1 until headRev
    val fileName: String get() = depotPath.substringAfterLast('/')
    val directory: String get() = depotPath.substringBeforeLast('/')
    val isAdd: Boolean get() = action == "add" || action == "branch" || action == "move/add" || action == "import"
    val isDelete: Boolean get() = action == "delete" || action == "move/delete" || action == "purge" || action == "archive"
    val isBinary: Boolean get() = type.contains("binary") || type.startsWith("apple") || type.startsWith("resource")
}

/** One revision of a file, as listed by `p4 filelog`. */
data class FileRevision(
    val rev: Int,
    val change: String,
    val action: String,
    val user: String,
    val client: String,
    val time: Long,
    val description: String,
) {
    val title: String get() = description.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
}

/** A changelist and its files, as returned by `p4 describe`. */
data class ChangeDetails(val change: Changelist, val kind: ChangeKind, val files: List<ChangeFile>)

object DescribeParser {
    /** Reads the indexed `depotFileN`/`actionN`/`revN`/`typeN` fields of a describe record. */
    fun files(r: JsonObject): List<ChangeFile> {
        val files = mutableListOf<ChangeFile>()
        var i = 0
        while (r.has("depotFile$i")) {
            files += ChangeFile(
                depotPath = r.str("depotFile$i"),
                action = r.str("action$i"),
                rev = r.str("rev$i").toIntOrNull() ?: 0,
                type = r.str("type$i"),
            )
            i++
        }
        return files
    }
}
