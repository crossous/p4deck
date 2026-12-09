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

    /** Deletes the whole shelf of a change, or only [depotPaths] from it. */
    fun deleteShelf(number: String, depotPaths: List<String>? = null) {
        client.run("shelve", "-d", "-c", number, *depotPaths.orEmpty().toTypedArray())
    }

    /** Unshelves into [target] (a pending change of this workspace, or `default`); all files or only [depotPaths]. */
    fun unshelve(number: String, target: String, depotPaths: List<String>? = null) {
        client.run("unshelve", "-s", number, "-c", target, *depotPaths.orEmpty().toTypedArray())
    }

    /** Syncs files to their head revision (`p4 sync`); open files that changed then need resolving. */
    fun sync(depotPaths: List<String>) {
        client.run("sync", stdinLines = depotPaths)
    }

    /**
     * Finishes the resolves a sync left that need no decision, as P4V does: a safe auto-resolve
     * (`-as`, takes the side that changed when only one did), then `-ay` for text files whose
     * workspace content already equals the new revision (the same change submitted elsewhere).
     * Returns how many of [depotPaths] still need resolving.
     */
    fun resolveTrivial(depotPaths: List<String>): Int {
        if (depotPaths.isEmpty()) return 0
        client.run("resolve", "-as", stdinLines = depotPaths)
        val open = client.run("fstat", "-Ol", "-T", "depotFile,clientFile,digest,headType,unresolved", stdinLines = depotPaths)
            .filter { it.has("unresolved") }
        val same = open.filter { r -> r.str("headType").contains("text") && sameContent(r.str("clientFile"), r.str("digest")) }
            .map { it.str("depotFile") }
        if (same.isNotEmpty()) client.run("resolve", "-ay", stdinLines = same)
        return open.size - same.size
    }

    /** Whether a workspace text file (line endings ignored) has the MD5 [digest] of a depot revision. */
    private fun sameContent(localPath: String, digest: String): Boolean {
        if (digest.isEmpty()) return false
        val file = java.io.File(localPath)
        if (!file.isFile) return false
        val bytes = file.readBytes().filter { it != CR }.toByteArray()
        val md5 = java.security.MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02X".format(it) }
        return md5.equals(digest, ignoreCase = true)
    }

    /** Resolves files with one of `-am` (auto), `-at` (accept theirs) or `-ay` (accept yours). */
    /**
     * Resolves files with [mode] and returns those that still need resolving: `p4 resolve -am`
     * skips files with conflicting changes without reporting an error.
     */
    fun resolve(depotPaths: List<String>, mode: String): List<String> {
        require(mode in RESOLVE_MODES) { "Unknown resolve mode $mode" }
        client.run("resolve", mode, stdinLines = depotPaths)
        return client.run("fstat", "-T", "depotFile,unresolved", stdinLines = depotPaths)
            .filter { it.has("unresolved") }.map { it.str("depotFile") }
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
        val RESOLVE_MODES = setOf("-am", "-at", "-ay")
        private const val CR: Byte = 13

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
