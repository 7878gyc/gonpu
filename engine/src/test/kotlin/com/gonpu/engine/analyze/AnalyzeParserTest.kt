package com.gonpu.engine.analyze

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnalyzeParserTest {

    /** 取自 docs/GTP_Extensions.md 的真实输出样本（两个 info 段，无 rootInfo）。 */
    private val sampleTwoInfo =
        "info move E4 visits 487 utility -0.0408357 winrate 0.480018 scoreMean -0.611848 " +
            "scoreStdev 24.7058 scoreLead -0.611848 scoreSelfplay -0.515178 prior 0.221121 " +
            "lcb 0.477221 utilityLcb -0.0486664 order 0 pv E4 E3 F3 D3 F4 P4 P3 O3 Q3 O4 K3 Q6 S6 E16 E17 " +
            "info move P16 visits 470 utility -0.0414945 winrate 0.479712 scoreMean -0.63075 " +
            "scoreStdev 24.7179 scoreLead -0.63075 scoreSelfplay -0.5221 prior 0.220566 " +
            "lcb 0.47657 utilityLcb -0.0502929 order 1 " +
            "pv P16 P17 O17 Q17 O16 E17 H17 D15 C15 D14 C13 D13 C12 D12"

    private fun ownership361(): String =
        (0 until 361).joinToString(" ") { if (it % 2 == 0) "0.5" else "-0.5" }

    @Test
    fun parsesDocumentedTwoMoveLine() {
        val d = AnalyzeParser.parse(sampleTwoInfo)!!
        assertNull(d.root)
        assertNull(d.ownership)
        assertEquals(2, d.moves.size)

        val e4 = d.moves[0]
        assertEquals("E4", e4.move)
        assertEquals(0, e4.order)
        assertEquals(487, e4.visits)
        assertEquals(0.480018f, e4.winrate!!, 1e-6f)
        assertEquals(-0.611848f, e4.scoreLead!!, 1e-6f)
        assertEquals(0.221121f, e4.prior!!, 1e-6f)
        assertEquals(15, e4.pv.size)
        assertEquals("E4", e4.pv.first())
        assertEquals("E17", e4.pv.last())

        val p16 = d.moves[1]
        assertEquals("P16", p16.move)
        assertEquals(1, p16.order)
        assertEquals(470, p16.visits)
        assertEquals(14, p16.pv.size)
        assertEquals("D12", p16.pv.last())
    }

    @Test
    fun parsesRootInfoAndOwnership() {
        val line = "info move E4 visits 487 winrate 0.48 scoreLead -0.61 prior 0.22 order 0 pv E4 E3 " +
            "rootInfo visits 1101 winrate 0.479 scoreLead -0.62 utility -0.04 " +
            "ownership ${ownership361()}"
        val d = AnalyzeParser.parse(line)!!

        assertNotNull(d.root)
        assertEquals(1101, d.root!!.visits)
        assertEquals(0.479f, d.root!!.winrate!!, 1e-6f)
        assertEquals(-0.62f, d.root!!.scoreLead!!, 1e-6f)
        assertEquals(-0.04f, d.root!!.utility!!, 1e-6f)

        assertEquals(1, d.moves.size)
        assertEquals(listOf("E4", "E3"), d.moves[0].pv)

        val own = d.ownership!!
        assertEquals(361, own.size)
        assertEquals(0.5f, own[0], 0f)
        assertEquals(-0.5f, own[1], 0f)
        assertEquals(0.5f, own[360], 0f)
    }

    @Test
    fun parsesLzStyleLineWithoutRootInfo() {
        val d = AnalyzeParser.parse("info move Q16 visits 12 winrate 0.9 prior 0.5 pv Q16 D4")!!
        assertNull(d.root)
        assertNull(d.ownership)
        assertEquals(1, d.moves.size)
        assertEquals("Q16", d.moves[0].move)
        assertEquals(12, d.moves[0].visits)
        assertEquals(listOf("Q16", "D4"), d.moves[0].pv)
    }

    @Test
    fun toleratesUnknownFieldsAndOutOfOrderFields() {
        val line = "info foo bar order 0 move Q16 visits 12 winrate 0.9 pv Q16 D4 futureField abc " +
            "info order 1 move D4 visits 3 winrate 0.1 pv D4"
        val d = AnalyzeParser.parse(line)!!
        assertEquals(2, d.moves.size)

        val first = d.moves.first { it.move == "Q16" }
        assertEquals(0, first.order)
        assertEquals(12, first.visits)
        // 未知字段落进 pv 的值区间，但被合法性过滤掉
        assertEquals(listOf("Q16", "D4"), first.pv)

        val second = d.moves.first { it.move == "D4" }
        assertEquals(1, second.order)
        assertEquals(listOf("D4"), second.pv)
    }

    @Test
    fun missingOrderFallsBackToPosition() {
        val line = "info move Q16 visits 12 winrate 0.9 pv Q16 info move D4 visits 3 winrate 0.8 pv D4"
        val d = AnalyzeParser.parse(line)!!
        assertEquals(listOf(0, 1), d.moves.map { it.order })
    }

    @Test
    fun rejectsWrongLengthOwnershipButKeepsRest() {
        val shortOwnership = (0 until 360).joinToString(" ") { "0.5" }
        val d = AnalyzeParser.parse("rootInfo visits 10 winrate 0.5 ownership $shortOwnership")!!
        assertNotNull(d.root)
        assertEquals(10, d.root!!.visits)
        assertNull(d.ownership)
    }

    @Test
    fun parsesPvVisits() {
        val line = "info move E4 visits 10 winrate 0.5 order 0 pv E4 D4 pvVisits 9 8 " +
            "info move D4 visits 2 winrate 0.4 order 1 pv D4 pvVisits 1"
        val d = AnalyzeParser.parse(line)!!
        assertEquals(listOf(9, 8), d.moves[0].pvVisits)
        assertEquals(listOf(1), d.moves[1].pvVisits)
    }

    @Test
    fun wrongTypedFieldIsSkippedAndWinrateClamped() {
        val d = AnalyzeParser.parse("info move E4 visits abc winrate 1.5 order 0")!!
        val m = d.moves[0]
        assertNull(m.visits)
        assertEquals(1.0f, m.winrate!!, 0f)
    }

    @Test
    fun handlesPassAndResignInPv() {
        val d = AnalyzeParser.parse("info move pass visits 5 winrate 0.9 pv pass E4 resign")!!
        assertEquals("pass", d.moves[0].move)
        assertEquals(listOf("pass", "E4", "resign"), d.moves[0].pv)
    }

    @Test
    fun emptyOrKeylessInputReturnsNull() {
        assertNull(AnalyzeParser.parse(""))
        assertNull(AnalyzeParser.parse("   "))
        assertNull(AnalyzeParser.parse("hello world"))
        assertNull(AnalyzeParser.parse("info")) // 没有 move 的 info 段不产出任何内容

        val d = AnalyzeParser.parse("info move E4")!!
        assertEquals("E4", d.moves[0].move)
        assertTrue(d.moves[0].pv.isEmpty())
    }

    @Test
    fun lineWithTrailingWhitespaceParsesSame() {
        val a = AnalyzeParser.parse("$sampleTwoInfo   ")!!
        val b = AnalyzeParser.parse(sampleTwoInfo)!!
        assertEquals(b.moves.map { it.move }, a.moves.map { it.move })
    }
}
