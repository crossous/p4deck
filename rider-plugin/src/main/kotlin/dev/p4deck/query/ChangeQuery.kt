package dev.p4deck.query

import dev.p4deck.p4.ChangeFile
import dev.p4deck.p4.Changelist
import java.text.SimpleDateFormat
import java.util.Locale

enum class Op(val label: String) {
    CONTAINS("contains"),
    NOT_CONTAINS("does not contain"),
    EQUALS("is"),
    NOT_EQUALS("is not"),
    STARTS_WITH("starts with"),
    REGEX("matches regex"),
    GREATER_OR_EQUAL("≥"),
    LESS_OR_EQUAL("≤"),
    UNDER("is under"),
    NOT_UNDER("is not under"),
    AFTER("on or after"),
    BEFORE("on or before"),
    YES("yes"),
    NO("no"),
    /** Internal: a comma-separated list of user names an Author "contains" resolved to. */
    ONE_OF("is one of"),
    NOT_ONE_OF("is none of");

    override fun toString() = label
}

enum class Field(val label: String, val ops: List<Op>, val hint: String) {
    DESCRIPTION("Description", listOf(Op.CONTAINS, Op.NOT_CONTAINS, Op.EQUALS, Op.NOT_EQUALS, Op.STARTS_WITH, Op.REGEX), "text"),
    USER("Author", listOf(Op.EQUALS, Op.NOT_EQUALS, Op.CONTAINS, Op.NOT_CONTAINS), "user or full name"),
    WORKSPACE("Workspace", listOf(Op.EQUALS, Op.NOT_EQUALS, Op.CONTAINS, Op.NOT_CONTAINS), "workspace name"),
    PATH("Path / Branch", listOf(Op.UNDER, Op.NOT_UNDER, Op.CONTAINS, Op.NOT_CONTAINS), "//depot/branch or file name"),
    NUMBER("Change", listOf(Op.EQUALS, Op.NOT_EQUALS, Op.GREATER_OR_EQUAL, Op.LESS_OR_EQUAL), "change number"),
    DATE("Date", listOf(Op.AFTER, Op.BEFORE), "yyyy-mm-dd"),
    SHELVED("Has shelved files", listOf(Op.YES, Op.NO), "");

    override fun toString() = label
}

data class Condition(val field: Field = Field.DESCRIPTION, val op: Op = Op.CONTAINS, val value: String = "") {
    val isComplete: Boolean get() = this.field == Field.SHELVED || value.isNotBlank()

    /** True when the condition needs each change's file list. */
    val needsFiles: Boolean get() = this.field == Field.PATH

    fun describe(): String = if (field == Field.SHELVED) "${field.label}: ${op.label}" else "${field.label} ${op.label} \"$value\""
}

/** Server-side arguments for `p4 changes` derived from a filter. */
data class Pushdown(
    val user: String? = null,
    /** Several authors, each queried with `-u` and merged; empty when no user can match. */
    val users: List<String>? = null,
    val client: String? = null,
    val path: String? = null,
    /** First day, `yyyy/MM/dd`. */
    val after: String? = null,
    /** Last day, `yyyy/MM/dd`. */
    val before: String? = null,
) {
    /** Path argument combining the path and the date range, or null when there is neither. */
    fun pathArgument(defaultPath: String?): String? {
        val end = before?.let { "$it:23:59:59" }
        val base = path ?: defaultPath ?: if (after != null || end != null) "//..." else return null
        return when {
            after != null -> "$base@$after,@${end ?: "now"}"
            // A single revision lists changes up to it; servers reject a lower bound of 1970/01/01.
            end != null -> "$base@$end"
            else -> base
        }
    }

    /**
     * Path argument for reading submitted history page by page: changes up to [belowChange], with
     * no dates, since date revisions make `p4 changes` slow on large servers. Date bounds are
     * applied by the caller ([startMillis]) and by [ChangeFilter.matches].
     */
    fun pagedPath(defaultPath: String?, belowChange: Long?): String? {
        val base = path ?: defaultPath ?: if (belowChange != null) "//..." else return null
        return if (belowChange != null) "$base@$belowChange" else base
    }

    /** Start of the first day, in local time, or null. */
    val startMillis: Long?
        get() = after?.let { runCatching { SimpleDateFormat("yyyy/MM/dd", Locale.ROOT).parse(it).time }.getOrNull() }
}

/**
 * A set of conditions combined with AND ([matchAll]) or OR. Evaluated client-side on every change;
 * with AND, equality on author/workspace, "is under" on a path and date bounds are also pushed to
 * `p4 changes` so the server returns the relevant changes instead of only the newest ones.
 */
data class ChangeFilter(val conditions: List<Condition> = emptyList(), val matchAll: Boolean = true) {
    val active: List<Condition> get() = conditions.filter { it.isComplete }
    val isEmpty: Boolean get() = active.isEmpty()
    val needsFiles: Boolean get() = active.any { it.needsFiles }

    fun summary(): String = active.joinToString(if (matchAll) " AND " else " OR ") { it.describe() }

    fun pushdown(): Pushdown {
        if (!matchAll) return Pushdown()
        val c = active
        var user = c.firstOrNull { it.field == Field.USER && it.op == Op.EQUALS }?.value?.trim()
        var users: List<String>? = null
        if (user == null) {
            c.firstOrNull { it.field == Field.USER && it.op == Op.ONE_OF }?.let { one ->
                val names = names(one.value)
                if (names.size == 1) user = names[0] else if (names.size <= MAX_AUTHOR_QUERIES) users = names
            }
        }
        val client = c.firstOrNull { it.field == Field.WORKSPACE && it.op == Op.EQUALS }?.value?.trim()
        val path = c.firstOrNull { it.field == Field.PATH && it.op == Op.UNDER }?.value?.let(::toPathSpec)
        val after = c.filter { it.field == Field.DATE && it.op == Op.AFTER }.mapNotNull { p4Date(it.value) }.maxOrNull()
        val before = c.filter { it.field == Field.DATE && it.op == Op.BEFORE }.mapNotNull { p4Date(it.value) }.minOrNull()
        return Pushdown(user, users, client, path, after, before)
    }

    fun matches(change: Changelist, files: List<ChangeFile>?): Boolean {
        val c = active
        if (c.isEmpty()) return true
        return if (matchAll) c.all { matches(it, change, files) } else c.any { matches(it, change, files) }
    }

    /**
     * Resolves Author "contains" / "does not contain" against the server's users: a user matches
     * when the text is part of the user name or the full name, so part of a person's name works.
     * The result says "is one of" / "is none of" those users, which the server can query.
     */
    fun resolveAuthors(users: List<Pair<String, String>>): ChangeFilter {
        if (conditions.none { it.field == Field.USER && (it.op == Op.CONTAINS || it.op == Op.NOT_CONTAINS) && it.isComplete }) return this
        return copy(conditions = conditions.map { c ->
            if (c.field != Field.USER || !c.isComplete || (c.op != Op.CONTAINS && c.op != Op.NOT_CONTAINS)) return@map c
            val v = c.value.trim()
            val ids = users.filter { (id, full) -> id.contains(v, ignoreCase = true) || full.contains(v, ignoreCase = true) }.map { it.first }
            // A lone comma keeps the condition complete when nobody matches.
            Condition(c.field, if (c.op == Op.CONTAINS) Op.ONE_OF else Op.NOT_ONE_OF, ids.joinToString(",").ifEmpty { "," })
        })
    }

    companion object {
        /** More authors than this are matched by reading history instead of one query each. */
        const val MAX_AUTHOR_QUERIES = 20

        fun names(list: String): List<String> = list.split(',').map { it.trim() }.filter { it.isNotEmpty() }

        fun matches(c: Condition, change: Changelist, files: List<ChangeFile>?): Boolean {
            val v = c.value.trim()
            return when (c.field) {
                Field.DESCRIPTION -> text(c.op, change.description, v)
                Field.USER -> text(c.op, change.user, v)
                Field.WORKSPACE -> text(c.op, change.client, v)
                Field.NUMBER -> number(c.op, change.number.toLongOrNull(), v.toLongOrNull())
                Field.DATE -> {
                    val day = parseDay(v) ?: return true
                    val t = change.time * 1000
                    if (c.op == Op.AFTER) t >= day else t < day + DAY_MS
                }
                Field.SHELVED -> (c.op == Op.YES) == change.shelved
                Field.PATH -> {
                    val paths = files?.map { it.depotPath } ?: return true
                    val prefix = v.removeSuffix("...").trimEnd('/')
                    when (c.op) {
                        Op.UNDER -> paths.any { it.startsWith("$prefix/", ignoreCase = true) || it.equals(prefix, true) }
                        Op.NOT_UNDER -> paths.none { it.startsWith("$prefix/", ignoreCase = true) || it.equals(prefix, true) }
                        Op.CONTAINS -> paths.any { it.contains(v, ignoreCase = true) }
                        Op.NOT_CONTAINS -> paths.none { it.contains(v, ignoreCase = true) }
                        else -> true
                    }
                }
            }
        }

        private fun text(op: Op, actual: String, v: String): Boolean = when (op) {
            Op.CONTAINS -> actual.contains(v, ignoreCase = true)
            Op.NOT_CONTAINS -> !actual.contains(v, ignoreCase = true)
            Op.EQUALS -> actual.trim().equals(v, ignoreCase = true)
            Op.NOT_EQUALS -> !actual.trim().equals(v, ignoreCase = true)
            Op.STARTS_WITH -> actual.trimStart().startsWith(v, ignoreCase = true)
            Op.REGEX -> runCatching { Regex(v, RegexOption.IGNORE_CASE).containsMatchIn(actual) }.getOrDefault(false)
            Op.ONE_OF -> names(v).any { actual.trim().equals(it, ignoreCase = true) }
            Op.NOT_ONE_OF -> names(v).none { actual.trim().equals(it, ignoreCase = true) }
            else -> true
        }

        private fun number(op: Op, actual: Long?, v: Long?): Boolean {
            if (v == null) return true
            if (actual == null) return op == Op.NOT_EQUALS
            return when (op) {
                Op.EQUALS -> actual == v
                Op.NOT_EQUALS -> actual != v
                Op.GREATER_OR_EQUAL -> actual >= v
                Op.LESS_OR_EQUAL -> actual <= v
                else -> true
            }
        }

        private const val DAY_MS = 24L * 3600 * 1000

        private fun parseDay(v: String): Long? = runCatching {
            SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).apply { isLenient = false }.parse(v.trim().replace('/', '-')).time
        }.getOrNull()

        private fun p4Date(v: String): String? = parseDay(v)?.let { SimpleDateFormat("yyyy/MM/dd", Locale.ROOT).format(it) }

        /** `//depot/main` → `//depot/main/...`; a path that already ends in `...` or names a file is kept. */
        fun toPathSpec(v: String): String {
            val t = v.trim().trimEnd('/')
            return when {
                t.endsWith("...") -> t
                t.substringAfterLast('/').contains('.') -> t
                else -> "$t/..."
            }
        }
    }
}
