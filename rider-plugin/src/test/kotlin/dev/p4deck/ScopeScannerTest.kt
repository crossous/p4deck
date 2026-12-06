package dev.p4deck

import dev.p4deck.diff.ScopeScanner
import dev.p4deck.diff.ScopeScanner.Kind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ScopeScannerTest {
    private val cpp = """
        #include "Widget.h"
        #define BLOCK { not a scope }

        namespace Demo
        {
        UCLASS(Blueprintable)
        class DEMO_API UWidget : public UObject
        {
        public:
            void Tick(float Dt) override
            {
                // { comment brace
                const char* S = "}";
                for (int i = 0; i < 3; ++i)
                {
                    if (Dt > 0.f)
                    {
                        Run([&](int X) { return X + 1; });
                    }
                }
            }
        };

        int32 UWidget::Count(const TArray<int32>& Items) const
        {
            static const int Table[] = { 1, 2, 3 };
            return Items.Num();
        }

        UWidget::UWidget(int A)
            : Super(A), Value(1)
        {
        }
        } // namespace Demo
    """.trimIndent()

    private val scopes = ScopeScanner.scan(cpp)

    private fun names(kind: Kind) = scopes.filter { it.kind == kind }.map { it.name }

    @Test
    fun `finds types, functions and control blocks`() {
        assertEquals(listOf("namespace Demo"), names(Kind.NAMESPACE))
        assertEquals(listOf("class UWidget"), names(Kind.TYPE))
        assertEquals(listOf("Tick", "UWidget::Count", "UWidget::UWidget"), names(Kind.FUNCTION))
        assertEquals(listOf("for (int i = 0; i < 3; ++i)", "if (Dt > 0.f)"), names(Kind.CONTROL))
    }

    @Test
    fun `chain at a line lists enclosing scopes outermost first`() {
        val line = cpp.lines().indexOfFirst { it.contains("Run([&]") }
        val chain = ScopeScanner.chainAt(scopes, line, setOf(Kind.TYPE, Kind.FUNCTION, Kind.CONTROL))
        assertEquals(listOf("class UWidget", "Tick", "for (int i = 0; i < 3; ++i)", "if (Dt > 0.f)"), chain.map { it.name })
        assertEquals("Tick", ScopeScanner.symbolAt(scopes, line)?.name)
    }

    @Test
    fun `header line and end line cover a multi-line signature`() {
        val ctor = scopes.single { it.name == "UWidget::UWidget" }
        assertEquals(cpp.lines().indexOfFirst { it.startsWith("UWidget::UWidget(") }, ctor.headerLine)
        assertNull(ScopeScanner.symbolAt(scopes, 0))
    }

    @Test
    fun `shader functions are found`() {
        val usf = """
            float3 Shade(FMaterialInputs In, float2 UV : TEXCOORD0) : SV_Target
            {
                [branch] if (In.Mask > 0.5)
                {
                    return 1;
                }
                return 0;
            }
        """.trimIndent()
        val s = ScopeScanner.scan(usf)
        assertEquals(listOf("Shade"), s.filter { it.kind == Kind.FUNCTION }.map { it.name })
        assertEquals(listOf("if (In.Mask > 0.5)"), s.filter { it.kind == Kind.CONTROL }.map { it.name })
    }
}
