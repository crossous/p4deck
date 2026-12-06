package dev.p4deck.diff

import com.intellij.openapi.Disposable
import com.intellij.openapi.editor.DefaultLanguageHighlighterColors
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.colors.EditorColors
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.event.CaretEvent
import com.intellij.openapi.editor.event.CaretListener
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.editor.ex.MarkupModelEx
import com.intellij.openapi.editor.ex.RangeHighlighterEx
import com.intellij.openapi.editor.impl.DocumentMarkupModel
import com.intellij.openapi.editor.impl.event.MarkupModelListener
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.util.Disposer
import com.intellij.util.Alarm

/**
 * Extra highlighting for diff editors:
 *
 * - semantic-style colors for macros, types, enums, functions, methods and fields guessed by
 *   [SymbolTokens], using the color scheme's own C++ keys so they match the main editor. Only on
 *   sides Rider has not analyzed: the base revision always, the workspace file of a pending change
 *   until Rider's own symbol colors arrive;
 * - the identifier under the caret marked everywhere on both sides, with marks on the scrollbar.
 */
class DiffSymbolHighlighter private constructor(
    private val editors: List<Editor>,
    /** Editors that get the guessed symbol colors (the others are colored by Rider itself). */
    private val colorEditors: List<Editor>,
    parent: Disposable,
    private val colors: Boolean,
    private val caretOccurrences: Boolean,
) {
    private val recolorAlarm = Alarm(Alarm.ThreadToUse.SWING_THREAD, parent)
    private val caretAlarm = Alarm(Alarm.ThreadToUse.SWING_THREAD, parent)
    private val riderAlarm = Alarm(Alarm.ThreadToUse.SWING_THREAD, parent)
    private val semantic = HashMap<Editor, List<RangeHighlighter>>()
    /** Editors whose document currently has Rider's own symbol highlighting (no guessing there). */
    private val riderColored = HashMap<Editor, Boolean>()
    private val occurrences = ArrayList<RangeHighlighter>()
    private var currentWord: String? = null

    init {
        for (editor in editors) {
            editor.document.addDocumentListener(object : DocumentListener {
                override fun documentChanged(event: DocumentEvent) {
                    recolorAlarm.cancelAllRequests()
                    recolorAlarm.addRequest(::recolorAll, 400)
                }
            }, parent)
            editor.caretModel.addCaretListener(object : CaretListener {
                override fun caretPositionChanged(event: CaretEvent) {
                    caretAlarm.cancelAllRequests()
                    caretAlarm.addRequest({ markOccurrences(editor) }, 150)
                }
            }, parent)
        }
        Disposer.register(parent) {
            semantic.values.flatten().forEach { it.dispose() }
            occurrences.forEach { it.dispose() }
        }
        if (colors) watchRiderHighlighting(parent)
        recolorAll()
    }

    private fun recolorAll() = colorEditors.forEach(::recolor)

    private fun watchRiderHighlighting(parent: Disposable) {
        for (editor in colorEditors) {
            val project = editor.project ?: continue
            val markup = DocumentMarkupModel.forDocument(editor.document, project, true) as? MarkupModelEx ?: continue
            markup.addMarkupModelListener(parent, object : MarkupModelListener {
                override fun afterAdded(highlighter: RangeHighlighterEx) = check()
                override fun afterRemoved(highlighter: RangeHighlighterEx) = check()
                private fun check() {
                    riderAlarm.cancelAllRequests()
                    riderAlarm.addRequest({ colorEditors.filter { hasRiderColors(it) != riderColored[it] }.forEach(::recolor) }, 500)
                }
            })
        }
    }

    /**
     * Rider analyzes the workspace file of a pending change and its symbol colors (`*_IDENTIFIER`
     * keys, at [HighlighterLayer.SYNTAX] or below) show in the diff too; the guessed colors, one
     * layer above, would cover them.
     */
    private fun hasRiderColors(editor: Editor): Boolean {
        val project = editor.project ?: return false
        var found = 0
        for (h in DocumentMarkupModel.forDocument(editor.document, project, true).allHighlighters) {
            val key = h.textAttributesKey?.externalName ?: continue
            if (key.startsWith("ReSharper.") && key.endsWith("_IDENTIFIER") && h.layer <= HighlighterLayer.SYNTAX &&
                h.editorFilter.avaliableIn(editor) && ++found >= MIN_RIDER_HIGHLIGHTERS) return true
        }
        return false
    }

    private fun recolor(editor: Editor) {
        if (editor.isDisposed || !colors) return
        semantic.remove(editor)?.forEach { it.dispose() }
        val rider = hasRiderColors(editor)
        riderColored[editor] = rider
        if (rider) return
        val markup = editor.markupModel
        val keys = Kind.entries.associateWith { resolveKey(editor, it) }
        semantic[editor] = SymbolTokens.scan(editor.document.immutableCharSequence).map { t ->
            markup.addRangeHighlighter(keys.getValue(Kind.valueOf(t.kind.name)), t.start, t.end,
                HighlighterLayer.SYNTAX + 1, HighlighterTargetArea.EXACT_RANGE)
        }
    }

    private fun markOccurrences(source: Editor) {
        if (source.isDisposed || !caretOccurrences) return
        val text = source.document.immutableCharSequence
        val range = SymbolTokens.identifierAt(text, source.caretModel.offset)
        val word = range?.let { text.substring(it.first, it.last + 1) }
        if (word == currentWord) return
        currentWord = word
        occurrences.forEach { it.dispose() }
        occurrences.clear()
        if (word == null || word.length < 2) return
        val pattern = Regex("""(?<![\w])${Regex.escape(word)}(?![\w])""")
        for (editor in editors) {
            if (editor.isDisposed) continue
            val stripe = editor.colorsScheme.getAttributes(EditorColors.IDENTIFIER_UNDER_CARET_ATTRIBUTES)?.errorStripeColor
            for (m in pattern.findAll(editor.document.immutableCharSequence)) {
                if (occurrences.size > MAX_OCCURRENCES) return
                occurrences += editor.markupModel.addRangeHighlighter(EditorColors.IDENTIFIER_UNDER_CARET_ATTRIBUTES,
                    m.range.first, m.range.last + 1, HighlighterLayer.SELECTION - 1, HighlighterTargetArea.EXACT_RANGE).apply {
                    setErrorStripeMarkColor(stripe)
                    isThinErrorStripeMark = true
                }
            }
        }
    }

    /** Mirrors [SymbolTokens.Kind]; each maps to Rider's C++ key first, then a generic fallback. */
    private enum class Kind(val candidates: List<String>, val fallback: TextAttributesKey) {
        MACRO(listOf("ReSharper.CPP_PREPROCESSOR_MACRO_IDENTIFIER"), DefaultLanguageHighlighterColors.METADATA),
        TYPE(listOf("ReSharper.CPP_CLASS_IDENTIFIER", "ReSharper.CPP_STRUCT_IDENTIFIER"), DefaultLanguageHighlighterColors.CLASS_NAME),
        ENUM(listOf("ReSharper.CPP_ENUM_IDENTIFIER"), DefaultLanguageHighlighterColors.CLASS_NAME),
        ENUMERATOR(listOf("ReSharper.CPP_ENUM_ENUMERATOR_IDENTIFIER"), DefaultLanguageHighlighterColors.STATIC_FIELD),
        NAMESPACE(listOf("ReSharper.NAMESPACE_IDENTIFIER", "ReSharper.CSHARP_NAMESPACE_IDENTIFIER"), DefaultLanguageHighlighterColors.CLASS_NAME),
        FUNCTION(listOf("ReSharper.CPP_GLOBAL_FUNCTION_IDENTIFIER"), DefaultLanguageHighlighterColors.FUNCTION_CALL),
        METHOD(listOf("ReSharper.METHOD_IDENTIFIER", "ReSharper.CSHARP_METHOD_IDENTIFIER", "ReSharper.CPP_GLOBAL_FUNCTION_IDENTIFIER"),
            DefaultLanguageHighlighterColors.INSTANCE_METHOD),
        FIELD(listOf("ReSharper.CPP_CLASS_FIELD_IDENTIFIER", "ReSharper.CPP_STRUCT_FIELD_IDENTIFIER"), DefaultLanguageHighlighterColors.INSTANCE_FIELD),
    }

    /** The first candidate key the editor's color scheme actually colors, else the fallback. */
    private fun resolveKey(editor: Editor, kind: Kind): TextAttributesKey {
        val scheme = editor.colorsScheme
        for (name in kind.candidates) {
            val key = TextAttributesKey.find(name)
            if (scheme.getAttributes(key)?.foregroundColor != null) return key
        }
        return kind.fallback
    }

    companion object {
        private const val MAX_OCCURRENCES = 2000
        private const val MIN_RIDER_HIGHLIGHTERS = 20

        fun install(editors: List<Editor>, colorEditors: List<Editor>, parent: Disposable, colors: Boolean, caretOccurrences: Boolean) {
            if (colors || caretOccurrences) DiffSymbolHighlighter(editors, colorEditors, parent, colors, caretOccurrences)
        }
    }
}
