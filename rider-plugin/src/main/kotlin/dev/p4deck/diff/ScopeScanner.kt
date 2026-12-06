package dev.p4deck.diff

/**
 * Finds brace scopes (namespaces, types, functions, control blocks) in C-family source such as
 * C++, HLSL/USF/USH, C# or Java, without a parser. Comments, string and character literals and
 * preprocessor lines are skipped, so braces inside them do not count.
 *
 * Rider's C++ analysis runs in the backend and is not reachable from a diff document, so this
 * lexical scan is what feeds the sticky scope header and the changed-symbols list.
 */
object ScopeScanner {
    enum class Kind { NAMESPACE, TYPE, FUNCTION, CONTROL, OTHER }

    data class Scope(
        val kind: Kind,
        /** Short name: `Foo::Bar` for a function, `class FFoo` for a type, `if (x)` for a block. */
        val name: String,
        /** The text before the brace, whitespace collapsed. */
        val header: String,
        /** 0-based line where the header starts. */
        val headerLine: Int,
        /** 0-based line of the opening brace. */
        val openLine: Int,
        /** 0-based line of the closing brace (last line if unclosed). */
        val endLine: Int,
        val depth: Int,
    ) {
        fun contains(line: Int) = line in headerLine..endLine
    }

    private val cFamily = setOf(
        "c", "cc", "cpp", "cxx", "c++", "h", "hh", "hpp", "hxx", "inl", "ipp", "tpp",
        "usf", "ush", "hlsl", "hlsli", "fx", "fxh", "glsl", "vert", "frag", "comp", "cginc", "compute", "shader",
        "cs", "java", "kt", "js", "ts", "go", "rs", "swift", "m", "mm",
    )

    fun supports(fileName: String) = fileName.substringAfterLast('.', "").lowercase() in cFamily

    private val controlWords = Regex("""^(?:\}\s*)?(if|else|for|foreach|while|switch|do|try|catch|__try|__except|__finally|finally|using|lock|unsafe|fixed|checked)\b""")
    private val namespaceRe = Regex("""^(?:inline\s+)?namespace\b\s*([\w:]*)""")
    private val typeRe = Regex("""\b(class|struct|union|interface|enum(?:\s+class|\s+struct)?|record)\s+(?:alignas\s*\([^)]*\)\s*)?(?:[A-Z][A-Z0-9_]*_API\s+)?(\w+)""")
    private val functionNameRe = Regex("""(~?[A-Za-z_][\w]*(?:\s*::\s*~?[A-Za-z_][\w]*)*(?:\s*::\s*operator\s*[^\s(]+|operator\s*[^\s(]+)?)\s*(?:<[^<>()]*>)?\s*\($""")
    /** Access labels, `case x:` labels and HLSL attributes such as `[branch]` before a block header. */
    private val labelRe = Regex("""^(?:(?:public|private|protected|internal|signals|slots|default)\s*:(?!:)|case\b[^:]*:(?!:)|\[\w+(?:\([^)]*\))?\](?!\s*\())\s*""")

    private class Frame(val header: String, val headerLine: Int, val openLine: Int, val depth: Int, val savedBuffer: StringBuilder?, val savedStart: Int, val savedParens: Int)

    fun scan(text: CharSequence): List<Scope> {
        val scopes = ArrayList<Scope>()
        val stack = ArrayList<Frame>()
        var buffer = StringBuilder()
        var bufferStartLine = -1
        var parens = 0
        var line = 0
        var atLineStart = true
        var i = 0
        val n = text.length

        fun append(c: Char) {
            if (bufferStartLine < 0 && !c.isWhitespace()) bufferStartLine = line
            if (c.isWhitespace()) {
                if (buffer.isNotEmpty() && buffer.last() != ' ') buffer.append(' ')
            } else buffer.append(c)
        }
        fun resetBuffer() { buffer = StringBuilder(); bufferStartLine = -1 }

        while (i < n) {
            val c = text[i]
            val next = if (i + 1 < n) text[i + 1] else '\u0000'
            when {
                c == '\n' -> { line++; atLineStart = true; append(' '); i++; continue }
                atLineStart && c == '#' -> {
                    // Preprocessor directive, including backslash continuations.
                    while (i < n && text[i] != '\n') {
                        if (text[i] == '\\' && i + 1 < n && text[i + 1] == '\n') { line++; i++ }
                        i++
                    }
                    continue
                }
                c == '/' && next == '/' -> { while (i < n && text[i] != '\n') i++; continue }
                c == '/' && next == '*' -> {
                    i += 2
                    while (i < n && !(text[i] == '*' && i + 1 < n && text[i + 1] == '/')) { if (text[i] == '\n') line++; i++ }
                    i += 2; append(' '); continue
                }
                c == '"' || c == '\'' -> {
                    val raw = c == '"' && i > 0 && text[i - 1] == 'R'
                    if (raw) {
                        // C++ raw string R"delim( ... )delim"
                        val open = text.indexOf('(', i)
                        val delim = if (open > i) text.substring(i + 1, open) else ""
                        val close = text.indexOf(")$delim\"", maxOf(open, i))
                        val end = if (close < 0) n else close + delim.length + 2
                        for (k in i until end) if (text[k] == '\n') line++
                        i = end
                    } else {
                        i++
                        while (i < n && text[i] != c && text[i] != '\n') { if (text[i] == '\\') i++; i++ }
                        i++
                    }
                    append('"'); append('"'); atLineStart = false; continue
                }
            }
            if (!c.isWhitespace()) atLineStart = false
            when (c) {
                '(' -> { parens++; append(c) }
                ')' -> { if (parens > 0) parens--; append(c) }
                ';' -> if (parens == 0) resetBuffer() else append(c)
                '{' -> {
                    val header = buffer.toString().trim()
                    val headerLine = if (bufferStartLine >= 0) bufferStartLine else line
                    val inExpression = parens > 0
                    stack += Frame(header, headerLine, line, stack.size, if (inExpression) buffer else null, bufferStartLine, parens)
                    resetBuffer()
                    parens = 0
                }
                '}' -> {
                    val frame = stack.removeLastOrNull()
                    if (frame != null) {
                        scopes += classify(frame.header, frame.headerLine, frame.openLine, line, frame.depth)
                        if (frame.savedBuffer != null) {
                            buffer = frame.savedBuffer.append("{}")
                            bufferStartLine = frame.savedStart
                            parens = frame.savedParens
                        } else {
                            resetBuffer()
                            parens = 0
                        }
                    } else resetBuffer()
                }
                else -> append(c)
            }
            i++
        }
        // Unclosed scopes (a truncated or broken file) run to the end.
        while (stack.isNotEmpty()) {
            val frame = stack.removeAt(stack.lastIndex)
            scopes += classify(frame.header, frame.headerLine, frame.openLine, line, frame.depth)
        }
        scopes.sortWith(compareBy<Scope> { it.headerLine }.thenBy { it.depth })
        return scopes
    }

    private fun classify(rawHeader: String, headerLine: Int, openLine: Int, endLine: Int, depth: Int): Scope {
        var header = rawHeader
        while (true) {
            val m = labelRe.find(header) ?: break
            header = header.substring(m.range.last + 1)
        }
        header = header.trim()
        val kind: Kind
        var name = header
        when {
            header.isEmpty() || header.endsWith("=") || header.endsWith(",") || header.endsWith("return") ||
                header.endsWith("(") || header.endsWith("[") -> kind = Kind.OTHER
            controlWords.containsMatchIn(header) -> {
                kind = Kind.CONTROL
                name = header.removePrefix("}").trim()
            }
            namespaceRe.containsMatchIn(header) -> {
                kind = Kind.NAMESPACE
                name = "namespace " + namespaceRe.find(header)!!.groupValues[1]
            }
            header.startsWith("[") -> kind = Kind.OTHER // lambda
            else -> {
                // A header ending in a parameter list is a function (even `void F(enum E e)`);
                // otherwise look for a type keyword (`UCLASS() class X : public Y`).
                val signatureEnd = topLevelSignatureEnd(header)
                val type = if (signatureEnd < 0) typeRe.find(header) else null
                val fn = if (signatureEnd >= 0) functionNameRe.find(header.substring(0, signatureEnd + 1)) else null
                when {
                    fn != null -> {
                        kind = Kind.FUNCTION
                        name = fn.groupValues[1].replace(Regex("""\s+"""), "")
                    }
                    type != null -> {
                        kind = Kind.TYPE
                        name = "${type.groupValues[1].replace(Regex("""\s+"""), " ")} ${type.groupValues[2]}"
                    }
                    else -> kind = Kind.OTHER
                }
            }
        }
        return Scope(kind, name.take(160), header.take(300), headerLine, openLine, endLine, depth)
    }

    /**
     * Index of the `(` that opens the parameter list of a function header, or -1. The header must
     * end with that list's `)`, optionally followed by qualifiers, a trailing return type or a
     * constructor initializer list.
     */
    private fun topLevelSignatureEnd(header: String): Int {
        // Strip a constructor initializer list: `Foo(int a) : Base(a), x(1)`.
        var depth = 0
        var cut = header.length
        for ((k, ch) in header.withIndex()) {
            when (ch) {
                '(' , '<' -> depth++
                ')', '>' -> depth--
                ':' -> if (depth == 0 && header.getOrNull(k + 1) != ':' && header.getOrNull(k - 1) != ':') { cut = k; break }
            }
        }
        val sig = header.substring(0, cut).trim()
            .replace(Regex("""\s*(->\s*[\w:<>,\s*&]+)$"""), "")
            .replace(Regex("""(\s+(const|override|final|noexcept|volatile|mutable|constexpr|throw\s*\(\s*\)|&&?|[A-Z][A-Z0-9_]*))+$"""), "")
            .trim()
        if (!sig.endsWith(")")) return -1
        var level = 0
        for (k in sig.indices.reversed()) {
            when (sig[k]) {
                ')' -> level++
                '(' -> { level--; if (level == 0) return k }
            }
        }
        return -1
    }

    /** Innermost scopes of the given kinds containing [line], outermost first. */
    fun chainAt(scopes: List<Scope>, line: Int, kinds: Set<Kind>): List<Scope> =
        scopes.filter { it.kind in kinds && it.contains(line) }.sortedBy { it.depth }

    /** Innermost type or function containing [line], if any. */
    fun symbolAt(scopes: List<Scope>, line: Int): Scope? =
        scopes.filter { (it.kind == Kind.FUNCTION || it.kind == Kind.TYPE) && it.contains(line) }.maxByOrNull { it.depth }
}
