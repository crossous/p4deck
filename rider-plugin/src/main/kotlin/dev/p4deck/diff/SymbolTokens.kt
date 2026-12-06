package dev.p4deck.diff

/**
 * Guesses the role of identifiers in C-family source (C++, HLSL/USF/USH) from their surroundings,
 * so diff editors, which only get lexer colors, can color types, macros, functions and members the
 * way the main editor does. It is a heuristic tuned to Unreal Engine naming:
 *
 * - `ALL_CAPS` names (and `ALL_CAPS(`) are macros: `UPROPERTY`, `TEXT`, `check`-style lower-case
 *   macros are not recognised.
 * - `UObject`, `AActor`, `FVector`, `TArray`, `IInterface`, `SWidget` are types; `EFoo` is an enum.
 * - `Name::` is a type (upper case) or a namespace (lower case); `EFoo::Bar` is an enumerator.
 * - `name(` is a function call or definition, `.name(` / `->name(` a method, `.name` / `->name` a field.
 */
object SymbolTokens {
    enum class Kind { MACRO, TYPE, ENUM, ENUMERATOR, NAMESPACE, FUNCTION, METHOD, FIELD }

    data class Token(val start: Int, val end: Int, val kind: Kind)

    private val keywords = setOf(
        "alignas", "alignof", "and", "asm", "auto", "bool", "break", "case", "catch", "char", "char8_t", "char16_t", "char32_t",
        "class", "concept", "const", "consteval", "constexpr", "constinit", "const_cast", "continue", "co_await", "co_return",
        "co_yield", "decltype", "default", "delete", "do", "double", "dynamic_cast", "else", "enum", "explicit", "export",
        "extern", "false", "float", "for", "friend", "goto", "if", "inline", "int", "long", "mutable", "namespace", "new",
        "noexcept", "not", "nullptr", "operator", "or", "private", "protected", "public", "register", "reinterpret_cast",
        "requires", "return", "short", "signed", "sizeof", "static", "static_assert", "static_cast", "struct", "switch",
        "template", "this", "thread_local", "throw", "true", "try", "typedef", "typeid", "typename", "union", "unsigned",
        "using", "virtual", "void", "volatile", "wchar_t", "while", "override", "final",
        // HLSL
        "in", "out", "inout", "uniform", "groupshared", "cbuffer", "tbuffer", "half", "uint", "min16float", "precise",
        "linear", "nointerpolation", "centroid", "sample", "discard",
    )
    private val hlslVector = Regex("""^(?:float|half|int|uint|bool|double|min16float|min16int)[1-4](?:x[1-4])?$""")
    private val macroName = Regex("""^[A-Z][A-Z0-9_]+$""")
    private val ueType = Regex("""^[UAFTIS][A-Z][A-Za-z0-9_]*$""")
    private val ueEnum = Regex("""^E[A-Z][A-Za-z0-9_]*$""")

    fun scan(text: CharSequence): List<Token> {
        val tokens = ArrayList<Token>()
        val n = text.length
        var i = 0
        var atLineStart = true
        var inDirective = false
        while (i < n) {
            val c = text[i]
            when {
                c == '\n' -> {
                    if (!(i > 0 && text[i - 1] == '\\')) inDirective = false
                    atLineStart = true; i++; continue
                }
                c == ' ' || c == '\t' || c == '\r' -> { i++; continue }
                atLineStart && c == '#' -> { inDirective = true; atLineStart = false; i++; continue }
                c == '/' && i + 1 < n && text[i + 1] == '/' -> { while (i < n && text[i] != '\n') i++; continue }
                c == '/' && i + 1 < n && text[i + 1] == '*' -> {
                    i += 2
                    while (i + 1 < n && !(text[i] == '*' && text[i + 1] == '/')) i++
                    i += 2; continue
                }
                c == '"' || c == '\'' -> {
                    i++
                    while (i < n && text[i] != c && text[i] != '\n') { if (text[i] == '\\') i++; i++ }
                    i++; atLineStart = false; continue
                }
            }
            atLineStart = false
            if (c.isLetter() || c == '_') {
                val start = i
                while (i < n && (text[i].isLetterOrDigit() || text[i] == '_')) i++
                val word = text.substring(start, i)
                classify(text, start, i, word, inDirective)?.let { tokens += Token(start, i, it) }
                continue
            }
            if (c.isDigit()) {
                while (i < n && (text[i].isLetterOrDigit() || text[i] == '.' || text[i] == '\'')) i++
                continue
            }
            i++
        }
        return tokens
    }

    private fun classify(text: CharSequence, start: Int, end: Int, word: String, inDirective: Boolean): Kind? {
        if (word in keywords || hlslVector.matches(word)) return null
        val before = previousNonSpace(text, start)
        val after = nextNonSpace(text, end)
        val prev2 = text.substring(maxOf(0, before.second - 1), before.second + 1)
        val memberAccess = before.first == '.' || prev2 == "->"
        // `Cast<UFoo>(x)`, `Ptr->SpawnActor<AActor>(...)`: a template argument list right after the name.
        val templateCall = text.getOrNull(end) == '<'
        val call = after.first == '(' || templateCall
        val scope = after.first == ':' && text.getOrNull(after.second + 1) == ':'
        val afterScope = prev2 == "::"
        // A directive's own name (`define`, `include`) is colored by the lexer; the defined name is a macro.
        if (inDirective) {
            val directive = previousWord(text, start)
            return if (directive == "define" || directive == "ifdef" || directive == "ifndef" || directive == "undef") Kind.MACRO else null
        }
        return when {
            macroName.matches(word) && word.length >= 2 && !(afterScope && ueEnumBefore(text, start)) -> Kind.MACRO
            memberAccess && call -> Kind.METHOD
            memberAccess -> Kind.FIELD
            afterScope && ueEnumBefore(text, start) -> Kind.ENUMERATOR
            scope -> if (word[0].isUpperCase()) (if (ueEnum.matches(word)) Kind.ENUM else Kind.TYPE) else Kind.NAMESPACE
            call && afterScope -> Kind.METHOD
            ueEnum.matches(word) -> Kind.ENUM
            ueType.matches(word) && !call -> Kind.TYPE
            call -> if (ueType.matches(word) || ueEnum.matches(word)) Kind.TYPE else Kind.FUNCTION
            else -> null
        }
    }

    /** True when the identifier ending right before `::` at [start] is an `EFoo` enum name. */
    private fun ueEnumBefore(text: CharSequence, start: Int): Boolean {
        var k = start - 1
        while (k >= 0 && (text[k] == ':' || text[k].isWhitespace())) k--
        val end = k + 1
        while (k >= 0 && (text[k].isLetterOrDigit() || text[k] == '_')) k--
        return end > k + 1 && ueEnum.matches(text.substring(k + 1, end))
    }

    private fun previousWord(text: CharSequence, start: Int): String {
        var k = start - 1
        while (k >= 0 && text[k].isWhitespace() && text[k] != '\n') k--
        val end = k + 1
        while (k >= 0 && text[k].isLetter()) k--
        return text.substring(k + 1, end)
    }

    private fun previousNonSpace(text: CharSequence, start: Int): kotlin.Pair<Char, Int> {
        var k = start - 1
        while (k >= 0 && text[k].isWhitespace()) k--
        return (if (k >= 0) text[k] else '\u0000') to k
    }

    private fun nextNonSpace(text: CharSequence, end: Int): kotlin.Pair<Char, Int> {
        var k = end
        while (k < text.length && text[k].isWhitespace()) k++
        return (if (k < text.length) text[k] else '\u0000') to k
    }

    /** The identifier around [offset], or null when the caret is not on one. */
    fun identifierAt(text: CharSequence, offset: Int): IntRange? {
        fun isId(ch: Char) = ch.isLetterOrDigit() || ch == '_'
        var s = offset.coerceIn(0, text.length)
        if ((s >= text.length || !isId(text[s])) && s > 0 && isId(text[s - 1])) s--
        if (s >= text.length || !isId(text[s])) return null
        var e = s
        while (s > 0 && isId(text[s - 1])) s--
        while (e < text.length && isId(text[e])) e++
        if (text[s].isDigit()) return null
        return s until e
    }
}
