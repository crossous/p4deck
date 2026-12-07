package dev.p4deck.p4

/**
 * Changelist operations, mirroring the P4V changelist context menu. Callers confirm destructive
 * operations with the user first; every function runs p4 synchronously (call off the UI thread).
 */
class P4Ops(private val clientProvider: () -> P4Client) {
    constructor(service: P4Service) : this({ service.client })

    private val client get() = clientProvider()

    /** Creates an empty pending changelist and returns its number. */
    fun newChange(description: String): String {
        val spec = withoutSection(client.runText("change", "-o"), "Files")
        val out = client.runText("change", "-i", stdin = replaceDescription(spec, description))
        return Regex("""Change (\d+) created""").find(out)?.groupValues?.get(1)
            ?: throw P4Exception(out.trim().ifEmpty { "p4 change -i did not report a change number" })
    }

    /** Replaces the description of a pending changelist, keeping its files and other fields. */
    fun editDescription(number: String, description: String) {
        val spec = client.runText("change", "-o", number)
        client.runText("change", "-i", stdin = replaceDescription(spec, description))
    }

    /** Shelves all files of the change, replacing an existing shelf (`p4 shelve -f`). */
    fun shelve(number: String) {
        client.run("shelve", "-f", "-c", number)
    }

    /**
     * Re-shelves the open files of a change that is in a Swarm review, as P4V's Update Review does
     * (`p4 shelve -f`, sent with P4V's program name). Swarm builds the new review version from
     * this shelve through its server trigger; some servers only act on shelves that come from P4V.
     */
    fun shelveForReview(number: String) {
        client.run("shelve", "-f", "-c", number, program = SWARM_SHELVE_PROGRAM)
    }

    /** Shelves only the given files into the change's shelf. */
    fun shelveFiles(number: String, depotPaths: List<String>) {
        client.run("shelve", "-f", "-c", number, *depotPaths.toTypedArray())
    }

    fun deleteShelf(number: String) {
        client.run("shelve", "-d", "-c", number)
    }

    /** Unshelves into [target] (a pending change of this workspace, or `default`). */
    fun unshelve(number: String, target: String) {
        client.run("unshelve", "-s", number, "-c", target)
    }

    fun revertUnchanged(number: String) {
        client.run("revert", "-a", "-c", number)
    }

    fun revert(number: String, depotPaths: List<String>? = null) {
        if (depotPaths == null) client.run("revert", "-c", number, "//...") else client.run("revert", "-c", number, *depotPaths.toTypedArray())
    }

    /** Moves opened files to another pending change (`p4 reopen`). */
    fun move(depotPaths: List<String>, target: String) {
        client.run("reopen", "-c", target, *depotPaths.toTypedArray())
    }

    /** Deletes an empty pending changelist. */
    fun deleteChange(number: String) {
        client.runText("change", "-d", number)
    }

    /** Submits a pending changelist; returns the submitted change number. */
    fun submit(number: String): String {
        val records = client.run("submit", "-c", number)
        return records.firstNotNullOfOrNull { r -> r.str("submittedChange").takeIf { it.isNotEmpty() } } ?: number
    }

    companion object {
        /** The program name P4V uses; review updates shelve under it. */
        const val SWARM_SHELVE_PROGRAM = "P4V"

        /** Spec field headers start at column 0 and end with a colon, e.g. `Files:`. */
        private val fieldHeader = Regex("""^[A-Za-z]+:""")

        fun replaceDescription(spec: String, description: String): String {
            val body = description.trimEnd().lines().joinToString("\n") { "\t$it" }
            return replaceSection(spec, "Description", "Description:\n$body\n")
        }

        fun withoutSection(spec: String, name: String): String = replaceSection(spec, name, "")

        /** Replaces a multi-line spec section (header plus tab-indented lines) with [replacement]. */
        fun replaceSection(spec: String, name: String, replacement: String): String {
            val lines = spec.replace("\r\n", "\n").lines()
            val start = lines.indexOfFirst { it.startsWith("$name:") }
            if (start < 0) return if (replacement.isEmpty()) spec else spec.trimEnd() + "\n\n" + replacement
            var end = start + 1
            while (end < lines.size && !fieldHeader.containsMatchIn(lines[end])) end++
            val before = lines.subList(0, start).joinToString("\n")
            val after = lines.subList(end, lines.size).joinToString("\n")
            return listOf(before, replacement.trimEnd(), after).filter { it.isNotBlank() }.joinToString("\n\n") + "\n"
        }
    }
}
