package com.gonpu.engine.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GoGameTest {

    @Test
    fun alternatesTurnsAndRejectsOccupiedPoint() {
        val g = GoGame()
        assertEquals(Stone.BLACK, g.sideToMove)
        val r1 = g.play(3, 3)
        assertTrue(r1 is PlayResult.Ok)
        assertEquals(Stone.WHITE, g.sideToMove)
        val r2 = g.play(3, 3)
        assertTrue(r2 is PlayResult.Illegal)
        assertEquals(Stone.WHITE, g.sideToMove)
        assertEquals(1, g.moveCount)
    }

    @Test
    fun capturesAdjacentGroupAndCountsPrisoners() {
        val g = GoGame()
        // B (0,1), W (1,1), B (1,0), W (10,10), B (2,1), W (10,11), B (1,2) captures W(1,1)
        assertTrue(g.play(0, 1) is PlayResult.Ok)
        assertTrue(g.play(1, 1) is PlayResult.Ok)
        assertTrue(g.play(1, 0) is PlayResult.Ok)
        assertTrue(g.play(10, 10) is PlayResult.Ok)
        assertTrue(g.play(2, 1) is PlayResult.Ok)
        assertTrue(g.play(10, 11) is PlayResult.Ok)
        val r = g.play(1, 2)
        assertTrue(r is PlayResult.Ok)
        assertEquals(1, (r as PlayResult.Ok).move.captured)
        val snap = g.snapshot()
        assertEquals(0, snap.cells[1 * 19 + 1])
        assertEquals(1, snap.blackCaptured)
        assertEquals(0, snap.whiteCaptured)
    }

    @Test
    fun rejectsSuicide() {
        val g = GoGame()
        assertTrue(g.play(1, 0) is PlayResult.Ok)   // B
        assertTrue(g.play(10, 10) is PlayResult.Ok) // W
        assertTrue(g.play(0, 1) is PlayResult.Ok)   // B
        // 白在 (0,0) 落子：邻点是黑 (1,0),(0,1)，自身无气且不能提子 → 自杀
        val r = g.play(0, 0)
        assertTrue(r is PlayResult.Illegal)
        assertEquals(0, g.snapshot().cells[0])
        assertEquals(Stone.WHITE, g.sideToMove)
    }

    @Test
    fun superkoForbidsImmediateRecapture() {
        val g = GoGame()
        // 右上角经典劫形（x=16..18, y=0..2）：
        //   y=0:  .   W   .   ← (18,0) 是黑提劫点
        //   y=1:  .   B   W   ← 白子 (18,1) 仅剩 (18,0) 一气
        //   y=2:  .   .   B
        g.setStoneForTest(17, 0, Stone.WHITE)
        g.setStoneForTest(17, 1, Stone.BLACK)
        g.setStoneForTest(18, 1, Stone.WHITE)
        g.setStoneForTest(18, 2, Stone.BLACK)
        g.setToMoveForTest(Stone.BLACK)
        // 黑 (18,0) 提白 (18,1)
        val cap = g.play(18, 0)
        assertTrue(cap is PlayResult.Ok)
        assertEquals(1, (cap as PlayResult.Ok).move.captured)
        assertEquals(0, g.snapshot().cells[1 * 19 + 18])
        // 白立即回提 (18,1) 会恢复到提子前局面 → 超级劫禁止
        val ko = g.play(18, 1)
        assertTrue(ko is PlayResult.Illegal)
        assertEquals(Stone.BLACK.code, g.snapshot().cells[0 * 19 + 18])
        // 白脱先 (5,5)，黑也脱先 (6,6)，白再回提就合法（局面已不同）
        assertTrue(g.play(5, 5) is PlayResult.Ok)
        assertTrue(g.play(6, 6) is PlayResult.Ok)
        val recount = g.play(18, 1)
        assertTrue(recount is PlayResult.Ok)
        assertEquals(1, (recount as PlayResult.Ok).move.captured)
    }

    @Test
    fun passSwitchesTurnAndUndoRestoresEverything() {
        val g = GoGame()
        assertTrue(g.play(3, 3) is PlayResult.Ok)
        val mv = g.pass()
        assertEquals("pass", mv.vertex)
        assertEquals(Stone.BLACK, g.sideToMove)
        assertEquals(2, g.moveCount)
        assertTrue(g.undo())
        assertEquals(Stone.WHITE, g.sideToMove)
        assertEquals(1, g.moveCount)
        assertTrue(g.undo())
        assertEquals(Stone.BLACK, g.sideToMove)
        assertEquals(0, g.moveCount)
        assertFalse(g.undo())
        assertEquals(0, g.snapshot().cells[3 * 19 + 3])
    }

    @Test
    fun playVertexAcceptsPassAndCoordinates() {
        val g = GoGame()
        assertTrue(g.playVertex("D4") is PlayResult.Ok)
        assertEquals(Stone.WHITE, g.sideToMove)
        assertEquals(3, g.snapshot().lastX)
        assertEquals(15, g.snapshot().lastY)
        assertTrue(g.playVertex("pass") is PlayResult.Ok)
        assertEquals(Stone.BLACK, g.sideToMove)
        assertTrue(g.playVertex("Z99") is PlayResult.Illegal)
    }

    @Test
    fun resetClearsBoard() {
        val g = GoGame()
        g.play(0, 0)
        g.pass()
        g.reset()
        assertEquals(0, g.moveCount)
        assertEquals(Stone.BLACK, g.sideToMove)
        assertTrue(g.snapshot().cells.all { it == 0 })
    }

    @Test
    fun setupStonesPlacesHandicapAndWhiteMovesFirst() {
        val g = GoGame()
        g.setupStones(listOf(3 to 3, 15 to 15), Stone.BLACK)
        val snap = g.snapshot()
        assertEquals(Stone.BLACK.code, snap.cells[3 * 19 + 3])
        assertEquals(Stone.BLACK.code, snap.cells[15 * 19 + 15])
        assertEquals(Stone.WHITE, snap.toMove)
        assertEquals(0, snap.moveCount) // 摆子不计入手数
        // 白先落子，黑不能直接连走
        val r = g.play(9, 9)
        assertTrue(r is PlayResult.Ok)
        assertEquals(Stone.BLACK, g.sideToMove)
        // 悔棋只撤着法，撤不掉初始摆子
        g.undo()
        assertEquals(Stone.WHITE, g.sideToMove)
        assertEquals(Stone.BLACK.code, g.snapshot().cells[3 * 19 + 3])
    }
}
