package dev.p4deck

import dev.p4deck.p4.Changelist
import dev.p4deck.ui.ChangeSort
import kotlin.test.Test
import kotlin.test.assertEquals

class ChangeSortTest {
    private fun cl(n: String, desc: String) = Changelist(n, desc, "alice", "ws", "pending", 0, false)

    private val changes = listOf(cl("120", "beta fix"), cl("default", ""), cl("95", "Alpha"), cl("300", "gamma"), cl("110", "alpha"))

    private fun order(sort: ChangeSort) = sort.sort(changes) { it }.map { it.number }

    @Test
    fun `default stays on top and numbers sort numerically`() {
        assertEquals(listOf("default", "300", "120", "110", "95"), order(ChangeSort.NUMBER_DESC))
        assertEquals(listOf("default", "95", "110", "120", "300"), order(ChangeSort.NUMBER_ASC))
    }

    @Test
    fun `description sort ignores case and breaks ties by newest number`() {
        assertEquals(listOf("default", "110", "95", "120", "300"), order(ChangeSort.DESCRIPTION_ASC))
        assertEquals(listOf("default", "300", "120", "110", "95"), order(ChangeSort.DESCRIPTION_DESC))
    }

    @Test
    fun `recent keeps the incoming order`() {
        assertEquals(listOf("default", "120", "95", "300", "110"), order(ChangeSort.RECENT))
    }
}
