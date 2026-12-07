package dev.p4deck

import dev.p4deck.review.ReviewDocument
import dev.p4deck.review.ReviewMarkdown
import dev.p4deck.review.ReviewSide
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReviewModelTest {
    private val diff = """
        {"schema":"p4deck.diff/v1","change":"1001","kind":"submitted","user":"bob","futureField":1,"files":[
          {"depotPath":"//depot/main/Source/Game/Ship.cpp","action":"edit","type":"text","baseRev":3,"binary":false,"hunks":[
            {"id":"h-aaaaaaaaaa","oldStart":10,"oldLines":6,"newStart":10,"newLines":7,
             "lines":[" void Ship::Tick(float Dt)"," {","     Velocity += Thrust * Dt;","+    Velocity = ClampLength(Velocity, MaxSpeed);","     Position += Velocity * Dt;"," }"," "]},
            {"id":"h-bbbbbbbbbb","oldStart":40,"oldLines":4,"newStart":41,"newLines":4,
             "lines":[" float Ship::GetSpeed() const"," {","-    return Velocity.Length();","+    return Velocity.Size();"," }"]}]},
          {"depotPath":"//depot/main/Source/Game/ship_icon.png","action":"edit","type":"binary+F","binary":true,"hunks":[]}]}
    """.trimIndent()

    private val review = """
        {"schema":"p4deck.review/v1","change":"1001","title":"Clamp ship speed","risk":"low","summary":"Clamps velocity.",
         "chapters":[{"id":"speed","title":"Speed","intent":"Keep ships slow.","items":[
           {"id":"clamp","title":"Clamp","importance":"important","evidence":"from-code","anchors":[{"file":"//depot/main/Source/Game/Ship.cpp","line":13}]},
           {"id":"icon","title":"Icon","importance":"context","anchors":[{"file":"//depot/main/Source/Game/ship_icon.png"}]}]}],
         "findings":[
           {"id":"n1","title":"Naming","severity":"nit","anchors":[{"hunk":"h-aaaaaaaaaa"}]},
           {"id":"q1","title":"Size vs Length","severity":"question","evidence":"inference","anchors":[{"file":"//depot/main/Source/Game/Ship.cpp","side":"old","line":42},{"hunk":"h-bbbbbbbbbb"}]}],
         "mechanical":{"note":"none","hunks":[]}}
    """.trimIndent()

    private fun merged() = ReviewDocument.parseMerged("""{"review":$review,"diff":$diff,"source":null}""")

    @Test
    fun parsesMergedDocuments() {
        val doc = merged()
        assertEquals("1001", doc.change)
        assertNull(doc.source)
        assertEquals(listOf("question", "nit"), doc.review.findings().map { it.severity })
        assertEquals(2, doc.diff.files().first().hunks().size)
        assertEquals(listOf("h-aaaaaaaaaa", "h-bbbbbbbbbb"), doc.allHunkIds)
    }

    @Test
    fun resolvesAnchors() {
        val doc = merged()
        val clamp = doc.review.chapters()[0].items()[0]
        val t = doc.targets(clamp.anchors()).single()
        assertEquals("h-aaaaaaaaaa", t.hunk?.id)
        assertEquals(ReviewSide.NEW to 13, t.openAt())

        // An old-side line and the same hunk by id count once.
        val q = doc.review.findings().first()
        val qt = doc.targets(q.anchors()).single()
        assertEquals(ReviewSide.OLD to 42, qt.openAt())

        // A binary file without hunks is a target of its own.
        val icon = doc.targets(doc.review.chapters()[0].items()[1].anchors()).single()
        assertNull(icon.hunk)
        assertEquals("entry:icon", doc.readKey(doc.review.chapters()[0].items()[1]))
        // Entries sharing a hunk keep read states of their own.
        val clampItem = doc.review.chapters()[0].items()[0]
        val nit = doc.review.findings().first { it.id == "n1" }
        assertTrue(doc.readKey(clampItem).startsWith("entry:clamp:"))
        assertTrue(doc.readKey(clampItem) != doc.readKey(nit))
    }

    @Test
    fun opensHunksAtTheFirstChange() {
        val doc = merged()
        assertEquals(ReviewSide.NEW to 13, doc.hunk("h-aaaaaaaaaa")!!.second.firstChange())
        assertEquals(ReviewSide.OLD to 42, doc.hunk("h-bbbbbbbbbb")!!.second.firstChange())
        assertTrue(doc.hunk("h-bbbbbbbbbb")!!.second.covers(ReviewSide.NEW, 44))
        assertFalse(doc.hunk("h-bbbbbbbbbb")!!.second.covers(ReviewSide.NEW, 45))
    }

    @Test
    fun loadsFilesWithTheDiffNextToThem() {
        val dir = Files.createTempDirectory("p4deck-review")
        try {
            Files.writeString(dir.resolve("diff.json"), diff)
            Files.writeString(dir.resolve("review.json"), review)
            val doc = ReviewDocument.load(dir.resolve("review.json"))
            assertEquals("Clamp ship speed", doc.review.title)
            assertEquals(dir.resolve("review.json").toAbsolutePath().toString(), doc.source)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    private val withFigures = review.replaceFirst(
        "\"mechanical\"",
        """"figures":[{"id":"flow","title":"Flow","evidence":"from-code","at":"clamp","mermaid":"flowchart LR"},
           {"id":"xray","title":"X-ray","evidence":"inference","demo":{}}],"mechanical"""",
    )

    @Test
    fun figuresShowOnlyWhereThereIsAPage() {
        val doc = ReviewDocument.parseMerged("""{"review":$withFigures,"diff":$diff,"figurePages":{"":"<html>o</html>","clamp":"<html>c</html>"}}""")
        assertEquals(listOf("xray"), doc.figuresAt("").map { it.id })
        assertEquals(listOf("flow"), doc.figuresAt("clamp").map { it.id })
        assertTrue(doc.figuresAt("speed").isEmpty())
        // Without pages (an older p4review), nothing is shown.
        assertTrue(ReviewDocument.parseMerged("""{"review":$withFigures,"diff":$diff}""").figuresAt("").isEmpty())
        assertTrue(merged().figuresAt("").isEmpty())
    }

    @Test
    fun loadsFigurePagesWrittenNextToTheReview() {
        val dir = Files.createTempDirectory("p4deck-review")
        try {
            Files.writeString(dir.resolve("diff.json"), diff)
            Files.writeString(dir.resolve("review.json"), withFigures)
            Files.createDirectories(dir.resolve("figures"))
            Files.writeString(dir.resolve("figures").resolve(ReviewDocument.figurePageName("clamp")), "<html>c</html>")
            val doc = ReviewDocument.load(dir.resolve("review.json"))
            assertEquals("<html>c</html>", doc.figurePages["clamp"])
            assertEquals(listOf("flow"), doc.figuresAt("clamp").map { it.id })
            assertTrue(doc.figuresAt("").isEmpty())
            assertEquals("at-a_b.html", ReviewDocument.figurePageName("a.b"))
            assertEquals("overview.html", ReviewDocument.figurePageName(""))
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun rendersTheMarkdownSubsetSafely() {
        assertEquals("<p>a &lt;b&gt; <code>x&lt;y&gt;</code> <b>bold</b></p>", ReviewMarkdown.toHtml("a <b> `x<y>` **bold**"))
        assertEquals("<ul><li>one</li><li>two</li></ul>", ReviewMarkdown.toHtml("- one\n- two"))
        assertEquals("<pre>if (a &lt; b)</pre>", ReviewMarkdown.toHtml("```cpp\nif (a < b)\n```"))
        assertFalse(ReviewMarkdown.toHtml("[x](javascript:alert(1))").contains("href"))
        assertTrue(ReviewMarkdown.toHtml("[docs](https://example.com/a)").contains("<a href=\"https://example.com/a\">docs</a>"))
    }
}
