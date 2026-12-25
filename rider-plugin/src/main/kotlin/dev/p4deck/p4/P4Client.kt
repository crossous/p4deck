package dev.p4deck.p4

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit

class P4Exception(message: String) : RuntimeException(message)

/**
 * Thin wrapper around the `p4` command-line client.
 *
 * Structured commands run with `-ztag -Mj`, which prints one JSON object per record. Connection
 * settings come from the usual P4CONFIG / P4ENVIRO / environment lookup, starting at [workDir];
 * [clientName] overrides the workspace.
 */
class P4Client(
    private val workDir: File,
    private val executable: String = "p4",
    private val clientName: String? = null,
    private val timeoutSeconds: Long = 120,
) {
    private val globalArgs: List<String> get() = if (clientName.isNullOrBlank()) emptyList() else listOf("-c", clientName)

    /**
     * Runs a tagged command and returns its data records. Server errors throw [P4Exception].
     * [program] overrides the program name the server sees (`-zprog`), which triggers may check.
     */
    fun run(vararg args: String, stdinLines: List<String>? = null, program: String? = null): List<JsonObject> {
        val prefix = (if (program != null) listOf("-zprog=$program") else emptyList()) +
            (if (stdinLines != null) listOf("-x", "-") else emptyList())
        val stdin = stdinLines?.joinToString("") { it + "\n" }?.toByteArray(Charsets.UTF_8)
        val output = exec(listOf("-ztag", "-Mj") + prefix + args, stdin)
        return parseRecords(String(output, Charsets.UTF_8))
    }

    /** Runs an untagged command (optionally feeding [stdin]) and returns its text output. */
    fun runText(vararg args: String, stdin: String? = null): String {
        val out = exec(args.toList(), stdin?.toByteArray(Charsets.UTF_8), failOnStderr = true)
        return String(out, Charsets.UTF_8)
    }

    /** A Perforce setting as configured for this folder (`p4 set`), or "" when it is not set. */
    fun setting(name: String): String =
        runText("set", "-q", name).lineSequence().firstOrNull { it.startsWith("$name=") }?.substringAfter('=')?.trim().orEmpty()

    /** Runs `p4 print -q` for one file revision and returns the raw bytes. */
    fun print(fileSpec: String): ByteArray = exec(listOf("print", "-q", fileSpec), null)

    private fun exec(args: List<String>, stdin: ByteArray?, failOnStderr: Boolean = false): ByteArray {
        val process = ProcessBuilder(listOf(executable) + globalArgs + args)
            .directory(workDir)
            .redirectErrorStream(false)
            .start()
        val stdout = ByteArrayOutputStream()
        val stderr = ByteArrayOutputStream()
        val outReader = Thread { process.inputStream.use { it.copyTo(stdout) } }.apply { isDaemon = true; start() }
        val errReader = Thread { process.errorStream.use { it.copyTo(stderr) } }.apply { isDaemon = true; start() }
        process.outputStream.use { out -> stdin?.let(out::write) }
        if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            throw P4Exception("p4 ${args.joinToString(" ")} timed out after ${timeoutSeconds}s")
        }
        outReader.join()
        errReader.join()
        val err = String(stderr.toByteArray(), Charsets.UTF_8).trim()
        val failed = process.exitValue() != 0 && (stdout.size() == 0 || failOnStderr)
        if (failed || (failOnStderr && err.isNotEmpty() && !isBenign(err))) {
            throw P4Exception(err.ifEmpty { "p4 ${args.firstOrNull()} failed with exit code ${process.exitValue()}" })
        }
        return stdout.toByteArray()
    }

    private fun isBenign(stderr: String): Boolean =
        stderr.lineSequence().all { it.isBlank() || it.contains("file(s) not opened", true) || it.contains("no file(s)", true) }

    companion object {
        private const val SEVERITY_ERROR = 3

        /**
         * Splits `-Mj` output into data records. Message records carry a `generic` field; errors
         * throw, warnings such as "no such file" are dropped.
         */
        fun parseRecords(text: String): List<JsonObject> {
            val records = mutableListOf<JsonObject>()
            val errors = mutableListOf<String>()
            for (line in text.lineSequence()) {
                val trimmed = line.trim()
                if (!trimmed.startsWith("{")) continue
                val obj = JsonParser.parseString(trimmed).asJsonObject
                if (obj.has("generic")) {
                    val severity = obj.get("severity")?.asInt ?: 0
                    if (severity >= SEVERITY_ERROR) errors += obj.get("data")?.asString?.trim().orEmpty()
                    continue
                }
                records += obj
            }
            if (errors.isNotEmpty() && records.isEmpty()) throw P4Exception(errors.joinToString("\n"))
            return records
        }
    }
}

fun JsonObject.str(key: String): String = get(key)?.takeUnless { it.isJsonNull }?.asString.orEmpty()
