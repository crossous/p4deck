package dev.p4deck

import dev.p4deck.diff.SymbolTokens
import dev.p4deck.diff.SymbolTokens.Kind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SymbolTokensTest {
    private val code = """
        #define DEMO_LIMIT 4
        UCLASS()
        class UDemoComponent : public UActorComponent
        {
            UPROPERTY(EditAnywhere)
            TArray<FVector> Points;

            void Tick(float Dt)
            {
                // Ignored(): comment
                const FString Name = TEXT("Literal()");
                if (Owner->IsValid() && Points.Num() < DEMO_LIMIT)
                {
                    AActor* Spawned = GetWorld()->SpawnActor<AActor>(Owner->Location);
                    EWorldType::Type Kind = EWorldType::Game;
                    float3 Color = FMath::Abs(Dt);
                    UpdateBounds(Spawned, std::move(Kind));
                    Cast<UDemoComponent>(Spawned);
                }
            }
        };
    """.trimIndent()

    private val tokens = SymbolTokens.scan(code).associate { code.substring(it.start, it.end) + "@" + it.start to it.kind }

    private fun kindsOf(word: String): Set<Kind> = tokens.filterKeys { it.substringBefore('@') == word }.values.toSet()

    @Test
    fun `macros types and enums`() {
        assertEquals(setOf(Kind.MACRO), kindsOf("DEMO_LIMIT"))
        assertEquals(setOf(Kind.MACRO), kindsOf("UCLASS"))
        assertEquals(setOf(Kind.MACRO), kindsOf("UPROPERTY"))
        assertEquals(setOf(Kind.MACRO), kindsOf("TEXT"))
        assertEquals(setOf(Kind.TYPE), kindsOf("UDemoComponent"))
        assertEquals(setOf(Kind.TYPE), kindsOf("TArray"))
        assertEquals(setOf(Kind.TYPE), kindsOf("FVector"))
        assertEquals(setOf(Kind.TYPE), kindsOf("AActor"))
        assertEquals(setOf(Kind.TYPE), kindsOf("FMath"))
        assertEquals(setOf(Kind.ENUM), kindsOf("EWorldType"))
        assertEquals(setOf(Kind.ENUMERATOR), kindsOf("Game"))
        assertEquals(setOf(Kind.NAMESPACE), kindsOf("std"))
    }

    @Test
    fun `calls and members`() {
        assertEquals(setOf(Kind.FUNCTION), kindsOf("Tick"))
        assertEquals(setOf(Kind.FUNCTION), kindsOf("GetWorld"))
        assertEquals(setOf(Kind.FUNCTION), kindsOf("UpdateBounds"))
        assertEquals(setOf(Kind.FUNCTION), kindsOf("Cast"))
        assertEquals(setOf(Kind.METHOD), kindsOf("IsValid"))
        assertEquals(setOf(Kind.METHOD), kindsOf("Num"))
        assertEquals(setOf(Kind.METHOD), kindsOf("SpawnActor"))
        assertEquals(setOf(Kind.METHOD), kindsOf("Abs"))
        assertEquals(setOf(Kind.FIELD), kindsOf("Location"))
    }

    @Test
    fun `keywords, comments, strings and locals stay uncolored`() {
        assertEquals(emptySet(), kindsOf("Ignored"))
        assertEquals(emptySet(), kindsOf("Literal"))
        assertEquals(emptySet(), kindsOf("float3"))
        assertEquals(emptySet(), kindsOf("Spawned"))
        assertEquals(emptySet(), kindsOf("const"))
    }

    @Test
    fun `identifier at caret`() {
        val at = code.indexOf("Points.Num") + 3
        assertEquals("Points", SymbolTokens.identifierAt(code, at)?.let { code.substring(it.first, it.last + 1) })
        assertEquals("Points", SymbolTokens.identifierAt(code, code.indexOf("Points.Num") + 6)?.let { code.substring(it.first, it.last + 1) })
        assertNull(SymbolTokens.identifierAt(code, code.indexOf("4\n")))
    }
}
