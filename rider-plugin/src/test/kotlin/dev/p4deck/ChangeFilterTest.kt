package dev.p4deck

import dev.p4deck.p4.ChangeFile
import dev.p4deck.p4.Changelist
import dev.p4deck.p4.P4Ops
import dev.p4deck.p4.TimeRange
import dev.p4deck.query.Pushdown
import dev.p4deck.query.ChangeFilter
import dev.p4deck.query.Condition
import dev.p4deck.query.Field
import dev.p4deck.query.Op
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChangeFilterTest {
    private val change = Changelist("1200", "Fix shading bug\n\nDetails here", "alice", "alice_ws", "submitted", 1_700_000_000, false)
    private val files = listOf(ChangeFile("//depot/main/Engine/Shaders/Base.usf", "edit", 3, "text"))

    @Test
    fun `text conditions are case-insensitive`() {
        assertTrue(ChangeFilter(listOf(Condition(Field.DESCRIPTION, Op.CONTAINS, "SHADING"))).matches(change, null))
        assertFalse(ChangeFilter(listOf(Condition(Field.DESCRIPTION, Op.NOT_CONTAINS, "shading"))).matches(change, null))
        assertTrue(ChangeFilter(listOf(Condition(Field.USER, Op.EQUALS, "Alice"))).matches(change, null))
        assertTrue(ChangeFilter(listOf(Condition(Field.USER, Op.NOT_EQUALS, "bob"))).matches(change, null))
    }

    @Test
    fun `all and any combine conditions`() {
        val conditions = listOf(Condition(Field.USER, Op.EQUALS, "bob"), Condition(Field.DESCRIPTION, Op.CONTAINS, "fix"))
        assertFalse(ChangeFilter(conditions, matchAll = true).matches(change, null))
        assertTrue(ChangeFilter(conditions, matchAll = false).matches(change, null))
    }

    @Test
    fun `path conditions use the file list`() {
        assertTrue(ChangeFilter(listOf(Condition(Field.PATH, Op.UNDER, "//depot/main"))).matches(change, files))
        assertFalse(ChangeFilter(listOf(Condition(Field.PATH, Op.UNDER, "//depot/rel"))).matches(change, files))
        assertTrue(ChangeFilter(listOf(Condition(Field.PATH, Op.NOT_UNDER, "//depot/rel/..."))).matches(change, files))
        assertTrue(ChangeFilter(listOf(Condition(Field.PATH, Op.CONTAINS, "base.usf"))).matches(change, files))
    }

    @Test
    fun `incomplete conditions are ignored`() {
        assertTrue(ChangeFilter(listOf(Condition(Field.DESCRIPTION, Op.CONTAINS, " "))).isEmpty)
    }

    @Test
    fun `pushdown only for AND filters`() {
        val conditions = listOf(
            Condition(Field.USER, Op.EQUALS, "alice"),
            Condition(Field.PATH, Op.UNDER, "//depot/main"),
            Condition(Field.DATE, Op.AFTER, "2026-01-02"),
        )
        val push = ChangeFilter(conditions).pushdown()
        assertEquals("alice", push.user)
        assertEquals("//depot/main/...@2026/01/02,@now", push.pathArgument(null))
        assertNull(ChangeFilter(conditions, matchAll = false).pushdown().user)
        assertEquals("//depot/main/a.cpp", ChangeFilter.toPathSpec("//depot/main/a.cpp"))
    }

    @Test
    fun `time range and paging narrow the revision range`() {
        val push = ChangeFilter(listOf(Condition(Field.DATE, Op.AFTER, "2026-01-02"), Condition(Field.DATE, Op.BEFORE, "2026-03-01"))).pushdown()
        assertEquals("//...@2026/01/02,@2026/03/01:23:59:59", push.pathArgument(null))
        // Without a start, a single revision: servers reject 1970/01/01 as a lower bound.
        val before = ChangeFilter(listOf(Condition(Field.DATE, Op.BEFORE, "2026-03-01"))).pushdown()
        assertEquals("//...@2026/03/01:23:59:59", before.pathArgument(null))
        // Paging uses change numbers only; the start date is checked on the results.
        assertEquals("//ws/...@4199", push.pagedPath("//ws/...", 4199))
        assertEquals("//ws/...", push.pagedPath("//ws/...", null))
        assertEquals("//...@4199", Pushdown().pagedPath(null, 4199))
        assertNull(Pushdown().pagedPath(null, null))
        assertEquals(java.text.SimpleDateFormat("yyyy/MM/dd").parse("2026/01/02").time, push.startMillis)
        val now = 1_800_000_000_000L
        assertEquals(now - 7L * 24 * 3600 * 1000, TimeRange.WEEK.since(now))
        assertNull(TimeRange.ANY.since())
    }

    @Test
    fun `description replacement keeps other spec sections`() {
        val spec = """
            # comment
            Change:	42

            Client:	ws

            Description:
            	old line 1
            	old line 2

            Files:
            	//depot/a.cpp	# edit
        """.trimIndent()
        val out = P4Ops.replaceDescription(spec, "new text\nsecond")
        assertTrue(out.contains("Description:\n\tnew text\n\tsecond"))
        assertFalse(out.contains("old line"))
        assertTrue(out.contains("Files:\n\t//depot/a.cpp"))
        assertFalse(P4Ops.withoutSection(spec, "Files").contains("//depot/a.cpp"))
    }

    private val users = listOf("alice" to "Alice Liddell", "bob" to "Robert Smith", "carol" to "Carol Bobbins")

    @Test
    fun `author contains matches part of a user name or full name`() {
        val f = ChangeFilter(listOf(Condition(Field.USER, Op.CONTAINS, "bob"))).resolveAuthors(users)
        assertEquals(Condition(Field.USER, Op.ONE_OF, "bob,carol"), f.conditions.single())
        assertEquals(listOf("bob", "carol"), f.pushdown().users)
        assertFalse(f.matches(change, null))
        assertTrue(ChangeFilter(listOf(Condition(Field.USER, Op.CONTAINS, "liddell"))).resolveAuthors(users).matches(change, null))
        assertEquals("alice", ChangeFilter(listOf(Condition(Field.USER, Op.CONTAINS, "lid"))).resolveAuthors(users).pushdown().user)
        assertFalse(ChangeFilter(listOf(Condition(Field.USER, Op.NOT_CONTAINS, "Alice"))).resolveAuthors(users).matches(change, null))
    }

    @Test
    fun `author contains with no matching user matches nothing`() {
        val f = ChangeFilter(listOf(Condition(Field.USER, Op.CONTAINS, "zed"))).resolveAuthors(users)
        assertFalse(f.isEmpty)
        assertFalse(f.matches(change, null))
        assertEquals(emptyList(), f.pushdown().users)
    }

    @Test
    fun `many matching authors are left to the history scan`() {
        val many = (1..ChangeFilter.MAX_AUTHOR_QUERIES + 1).map { "user$it" to "" }
        val push = ChangeFilter(listOf(Condition(Field.USER, Op.CONTAINS, "user"))).resolveAuthors(many).pushdown()
        assertNull(push.users)
        assertNull(push.user)
    }
}
