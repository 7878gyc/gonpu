package com.gonpu.engine.game

import com.gonpu.engine.analyze.MoveInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GameTreeTest {

    @Test
    fun playAlternatesAndUndoNavWorks() {
        val t = GameTree()
        assertEquals(Stone.BLACK, t.colorToMove())
        t.playAt("D4")
        assertEquals(Stone.WHITE, t.colorToMove())
        t.playAt("Q16")
        assertEquals(2, t.depth())
        assertEquals("Q16", t.currentNode().vertex)
        assertTrue(t.undo())
        assertEquals(1, t.depth())
        assertEquals(Stone.WHITE, t.colorToMove())
        t.last()
        assertEquals(2, t.depth())
        t.first()
        assertEquals(0, t.depth())
        assertFalse(t.undo())
    }

    @Test
    fun sameMoveReusesChildDifferentMoveCreatesBranch() {
        val t = GameTree()
        val a = t.playAt("D4")
        t.undo()
        val again = t.playAt("D4")
        assertEquals(a, again)
        assertEquals(1, t.get(0).children.size)
        t.undo()
        val b = t.playAt("Q16")
        assertTrue(a != b)
        assertEquals(2, t.get(0).children.size)
        assertEquals(2, t.branchPos().second)
        assertTrue(t.branchPrev())
        assertEquals(a, t.currentId)
        assertEquals(1, t.branchPos().first)
        assertTrue(t.branchNext())
        assertEquals(b, t.currentId)
    }

    @Test
    fun positionReplaysCapturesAndLastMove() {
        val t = GameTree()
        t.playAt("A19") // B (x=0,y=0)
        t.playAt("A18") // W (x=0,y=1)
        t.playAt("B19") // B (x=1,y=0)
        t.playAt("T1")  // W 脱先
        t.playAt("B18") // B (x=1,y=1)
        val snap = t.position()
        assertEquals(5, snap.moveCount)
        assertEquals(1, snap.cells[0])        // A19 黑
        assertEquals(2, snap.cells[1 * 19 + 0]) // A18 白
        assertEquals(1, snap.cells[1 * 19 + 1]) // B18 黑（最后一手）
        assertEquals(1, snap.lastX)
        assertEquals(1, snap.lastY)
    }

    @Test
    fun sgfRoundTripPreservesBranches() {
        val t = GameTree()
        t.playAt("Q16") // B
        t.playAt("D4")  // W
        t.undo()
        t.playAt("Q4")  // 第二分支：W Q4
        val sgf = t.toSgf(includeAnalysis = false)
        assertTrue(sgf.startsWith("(;GM[1]"))
        val back = GameTree.fromSgf(sgf)
        // root 只有 Q16 一个子；分支在 Q16 节点上（D4 / Q4 两个子）
        assertEquals(1, back.get(0).children.size)
        val q16 = back.get(back.get(0).children[0])
        assertEquals("Q16", q16.vertex)
        assertEquals(2, q16.children.size)
        val first = back.get(q16.children[0])
        assertEquals("D4", first.vertex)
        assertEquals(Stone.WHITE, first.color)
        val second = back.get(q16.children[1])
        assertEquals("Q4", second.vertex)
        assertEquals(Stone.WHITE, second.color)
    }

    @Test
    fun sgfPassAndAnalysisExportAndReimport() {
        val t = GameTree()
        val n1 = t.playAt("D4")
        val n2 = t.playAt("pass")
        t.get(n1).analysis = NodeAnalysis(
            winrateStm = 0.62f,
            scoreLeadStm = 3.5f,
            visits = 1234,
            candidates = listOf(
                MoveInfo(move = "E5", visits = 900, winrate = 0.61f, prior = 0.22f, scoreLead = 3.2f, pv = listOf("E5", "D4")),
                MoveInfo(move = "Q16", visits = 300, winrate = 0.58f, prior = 0.15f, scoreLead = 1.0f),
            ),
        )
        val analyzed = t.toSgf(includeAnalysis = true, komi = 7.5)
        assertTrue(analyzed.contains("LZ[KataGo"))
        assertTrue(analyzed.contains("WV["))
        assertTrue(analyzed.contains("DM["))
        assertTrue(analyzed.contains("C["))
        assertTrue(analyzed.contains(";W[]"))
        val back = GameTree.fromSgf(analyzed)
        val b1 = back.get(back.get(0).children[0])
        assertEquals("D4", b1.vertex)
        assertNotNull(b1.analysis)
        assertEquals(0.62f, b1.analysis!!.winrateStm!!, 0.02f)
        assertEquals(1234, b1.analysis!!.visits)
        // 第二手 pass 恢复
        val b2 = back.get(b1.children[0])
        assertEquals("pass", b2.vertex)
    }

    @Test
    fun sgfImportFromLizzieStyleVariationsAndComments() {
        val sgf = "(;GM[1]FF[4]SZ[19]KM[7.5]C[root note];B[pd];W[dd](;B[pq]C[good];W[dp])(;B[dq];W[pp]))"
        val t = GameTree.fromSgf(sgf)
        assertEquals("root note", t.root.comment)
        assertEquals(1, t.get(0).children.size)
        val b = t.get(t.get(0).children[0])
        assertEquals("Q16", b.vertex)
        val w = t.get(b.children[0])
        assertEquals("D16", w.vertex)
        assertEquals(2, w.children.size)
        val c1 = t.get(w.children[0])
        assertEquals("Q3", c1.vertex) // SGF pq => x=15(Q), y=16 → 行 19-16=3
    }

    @Test
    fun treeRowsListsBranchesWithWinrateAndCurrentFlags() {
        val t = GameTree()
        t.playAt("Q16")
        t.get(t.currentId).analysis = NodeAnalysis(winrateStm = 0.6f, visits = 100) // 白方视角（白走=Q16后轮白）
        t.playAt("D4")
        t.undo()
        t.playAt("Q4")
        val rows = t.treeRows()
        assertEquals(3, rows.size)
        assertEquals(1, rows[0].depth)
        assertEquals("Q16", rows[0].vertex)
        assertEquals(0.4f, rows[0].blackWinrate!!, 0.001f) // 白方 60% → 黑 40%
        // 当前在 Q4（Q16 的第二个子节点），应标 isCurrent
        assertTrue(rows[2].isCurrent)
        assertTrue(rows[1].isOnCurrentPath.not())
        assertTrue(rows[0].hasBranch)
    }

    @Test
    fun deleteCurrentRemovesSubtree() {
        val t = GameTree()
        t.playAt("D4")
        t.playAt("Q16")
        assertTrue(t.deleteCurrent())
        assertEquals(1, t.depth())
        assertEquals(2, t.nodeCount()) // root + 第一手
        assertTrue(t.deleteCurrent())  // 继续删除第一手
        assertEquals(1, t.nodeCount())
        assertFalse(t.deleteCurrent()) // root 不可删
    }
}
