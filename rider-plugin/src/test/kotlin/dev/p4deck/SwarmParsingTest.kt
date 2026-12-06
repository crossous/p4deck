package dev.p4deck

import dev.p4deck.swarm.SwarmService
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SwarmParsingTest {
    @Test
    fun parsesTicketLines() {
        val t = SwarmService.parseTicket("perforce.example.com:1666 (alice) 0123456789ABCDEF0123456789ABCDEF")!!
        assertEquals("perforce.example.com:1666", t.port)
        assertEquals("alice", t.user)
        assertEquals("0123456789ABCDEF0123456789ABCDEF", t.ticket)
        assertNull(SwarmService.parseTicket("User alice was authenticated by password."))
        assertNull(SwarmService.parseTicket(""))
    }

    @Test
    fun normalizesPorts() {
        assertEquals("perforce.example.com:1666", SwarmService.normalizePort("ssl:Perforce.Example.com:1666"))
        assertEquals("perforce.example.com:1666", SwarmService.normalizePort("tcp:perforce.example.com:1666"))
        assertEquals("perforce.example.com:1666", SwarmService.normalizePort(" perforce.example.com:1666 "))
    }

    @Test
    fun readsReviewTags() {
        assertEquals(1234L, SwarmService.reviewIdIn("Fix the widget\n\n#review-1234\n"))
        assertEquals(42L, SwarmService.reviewIdIn("Tidy up #review-42 #review-43"))
        assertNull(SwarmService.reviewIdIn("Fix the widget, see review 12"))
    }
}
