package dev.p4deck

import dev.p4deck.p4.P4Client
import dev.p4deck.p4.P4Ops
import dev.p4deck.p4.str
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Runs the changelist operations against a real server. Skipped unless both are set:
 *
 * - `P4DECK_IT_DIR`  – a directory inside a workspace (P4CONFIG / P4CLIENT resolve from it)
 * - `P4DECK_IT_FILE` – a depot path in that workspace that is synced and not opened
 *
 * The test creates a temporary changelist, opens the file for edit without changing it, and
 * removes everything again (revert, delete shelf, delete changelist), even when a step fails.
 * Nothing is submitted.
 */
class P4OpsIntegrationTest {
    private val dir = System.getenv("P4DECK_IT_DIR")
    private val file = System.getenv("P4DECK_IT_FILE")

    @Test
    fun `changelist operations round trip`() {
        assumeTrue(!dir.isNullOrBlank() && !file.isNullOrBlank(), "integration settings not provided")
        val client = P4Client(File(dir))
        val ops = P4Ops { client }

        fun describe(n: String, shelved: Boolean = false) =
            client.run(*(listOf("describe", "-s") + (if (shelved) listOf("-S") else emptyList()) + n).toTypedArray()).first()
        fun openedIn(n: String) = client.run("opened", "-c", n).map { it.str("depotFile") }
        fun log(step: String) = println("[it] $step")

        val n = ops.newChange("P4Deck integration test\nline two")
        log("created change $n")
        try {
            assertTrue(describe(n).str("desc").startsWith("P4Deck integration test"))
            assertTrue(openedIn(n).isEmpty(), "new change must be empty")

            ops.editDescription(n, "P4Deck integration test (edited)\nsecond line")
            assertEquals("P4Deck integration test (edited)\nsecond line", describe(n).str("desc").trimEnd())
            log("edited description")

            client.run("edit", "-c", n, file)
            assertEquals(listOf(file), openedIn(n))
            ops.editDescription(n, "P4Deck integration test (edited twice)")
            assertEquals(listOf(file), openedIn(n), "editing the description must keep the files")
            log("opened $file in $n; description edit kept it")

            ops.move(listOf(file), "default")
            assertTrue(openedIn(n).isEmpty())
            ops.move(listOf(file), n)
            assertEquals(listOf(file), openedIn(n))
            log("moved file to default and back")

            ops.shelve(n)
            assertEquals(file, describe(n, shelved = true).str("depotFile0"))
            log("shelved")

            ops.revert(n, listOf(file))
            assertTrue(openedIn(n).isEmpty())
            ops.unshelve(n, n)
            assertEquals(listOf(file), openedIn(n))
            log("reverted, then unshelved back into $n")

            ops.revertUnchanged(n)
            assertTrue(openedIn(n).isEmpty(), "unchanged file must be reverted")
            log("revert unchanged")

            ops.deleteShelf(n)
            assertTrue(describe(n, shelved = true).str("depotFile0").isEmpty())
            ops.deleteChange(n)
            val gone = runCatching { client.run("describe", "-s", n) }.getOrNull().orEmpty()
            assertTrue(gone.isEmpty(), "change must be deleted")
            log("deleted shelf and change")
        } finally {
            runCatching { client.run("revert", "-c", n, "//...") }
            runCatching { client.run("shelve", "-d", "-c", n) }
            runCatching { client.runText("change", "-d", n) }
        }
    }
}
