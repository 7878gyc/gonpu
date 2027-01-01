package com.gonpu.engine.analyze

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnalyzeStateTest {

    private fun move(name: String, visits: Int = 10) = MoveInfo(move = name, visits = visits, order = 0)

    @Test
    fun appliesDeltasAndKeepsLatestNonNullFields() {
        val state = AnalyzeState(361)

        val s1 = state.apply(
            FrameDelta(
                root = RootInfo(visits = 100, winrate = 0.55f, scoreLead = -1.5f, utility = 0.1f),
                moves = listOf(move("E4", 50)),
                ownership = List(361) { 0.1f },
            ),
            nowMs = 1_000L,
        )
        assertEquals(100, s1.rootVisits)
        assertEquals("E4", s1.moves[0].move)
        assertEquals(361, s1.ownership!!.size)
        assertEquals(1_000L, s1.updatedAtMs)

        // 只带 moves 的增量：root/ownership 应保留
        val s2 = state.apply(FrameDelta(moves = listOf(move("D4", 30), move("Q16", 20))), nowMs = 2_000L)
        assertEquals(100, s2.rootVisits)
        assertEquals(0.55f, s2.rootWinrate!!, 0f)
        assertEquals(-1.5f, s2.rootScoreLead!!, 0f)
        assertEquals(listOf("D4", "Q16"), s2.moves.map { it.move })
        assertNotNull(s2.ownership)

        // 只带 root 的增量：moves/ownership 保留
        val s3 = state.apply(FrameDelta(root = RootInfo(visits = 400, winrate = 0.6f)), nowMs = 3_000L)
        assertEquals(400, s3.rootVisits)
        assertEquals(listOf("D4", "Q16"), s3.moves.map { it.move })
        assertEquals(361, s3.ownership!!.size)
        assertEquals(3_000L, s3.updatedAtMs)
    }

    @Test
    fun resetClearsEverything() {
        val state = AnalyzeState(361)
        state.apply(FrameDelta(root = RootInfo(visits = 1), moves = listOf(move("E4")), ownership = List(361) { 0f }))
        state.reset()
        val s = state.snapshot(9L)
        assertNull(s.root)
        assertTrue(s.moves.isEmpty())
        assertNull(s.ownership)
    }

    @Test
    fun snapshotIsStableAfterReturn() {
        val state = AnalyzeState(361)
        val snap = state.apply(FrameDelta(root = RootInfo(visits = 5), moves = listOf(move("E4"))))
        state.apply(FrameDelta(moves = listOf(move("D4"))))
        // 旧快照不被后续更新修改
        assertEquals(listOf("E4"), snap.moves.map { it.move })
        assertEquals(5, snap.rootVisits)
    }
}
