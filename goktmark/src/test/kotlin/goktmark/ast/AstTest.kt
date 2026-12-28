package goktmark.ast

import go.testing.T
import gokotlin.testing.subtest
import goktmark.text.SingleLineValue
import kotlin.test.Test
import kotlin.test.assertEquals

// Port of ast/ast_test.go.
class AstTest {
    private class Case(val name: String, val node: Node, val want: List<NodeKind>, val action: Map<NodeKind, WalkStatus>)

    private fun tree(): Node = N(Document(), N(Heading(1, HeadingKindATX), ""), Link(SingleLineValue()))

    @Test
    fun walk(t: T) {
        val tests = listOf(
            Case(
                "visits all in depth first order",
                tree(),
                listOf(KindDocument, KindHeading, KindText, KindLink),
                mapOf(),
            ),
            Case(
                "stops after heading",
                tree(),
                listOf(KindDocument, KindHeading),
                mapOf(KindHeading to WalkStop),
            ),
            Case(
                "skip children",
                tree(),
                listOf(KindDocument, KindHeading, KindLink),
                mapOf(KindHeading to WalkSkipChildren),
            ),
        )
        for (tt in tests) {
            val kinds = ArrayList<NodeKind>()
            val collectKinds = { n: Node, entering: Boolean ->
                if (entering) {
                    kinds.add(n.kind)
                }
                tt.action[n.kind] ?: WalkContinue
            }
            t.subtest(tt.name) { st ->
                walk(tt.node, collectKinds)
                assertEquals(tt.want, kinds)
            }
        }
    }
}
