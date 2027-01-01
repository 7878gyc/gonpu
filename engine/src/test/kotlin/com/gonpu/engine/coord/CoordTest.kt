package com.gonpu.engine.coord

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoordTest {

    @Test
    fun gtpMatchesKnownCorners() {
        assertEquals("A19", Coord.toGtp(0, 0))
        assertEquals("T19", Coord.toGtp(18, 0))
        assertEquals("A1", Coord.toGtp(0, 18))
        assertEquals("T1", Coord.toGtp(18, 18))
        // 第 9 列跳过 I
        assertEquals("J19", Coord.toGtp(8, 0))
        assertEquals("H19", Coord.toGtp(7, 0))
        assertEquals("K19", Coord.toGtp(9, 0))
        // 天元
        assertEquals("K10", Coord.toGtp(9, 9))
    }

    @Test
    fun gtpRoundTripAllPoints() {
        for (y in 0 until Coord.SIZE) {
            for (x in 0 until Coord.SIZE) {
                val vertex = Coord.toGtp(x, y)
                assertEquals(x to y, Coord.fromGtp(vertex))
                assertTrue(Coord.isPlacement(vertex))
            }
        }
    }

    @Test
    fun gtpRejectsInvalidAndNonPlacements() {
        assertNull(Coord.fromGtp("I5")) // I 列不存在
        assertNull(Coord.fromGtp("A0"))
        assertNull(Coord.fromGtp("A20"))
        assertNull(Coord.fromGtp("U1"))
        assertNull(Coord.fromGtp("pass"))
        assertNull(Coord.fromGtp("resign"))
        assertNull(Coord.fromGtp(""))
        assertNull(Coord.fromGtp("5"))
        assertFalse(Coord.isPlacement("pass"))
        assertTrue(Coord.isPlacement("q16")) // 大小写不敏感
    }

    @Test
    fun sgfRoundTripAllPoints() {
        for (y in 0 until Coord.SIZE) {
            for (x in 0 until Coord.SIZE) {
                val sgf = Coord.toSgf(x, y)
                assertEquals(2, sgf.length)
                assertEquals(x to y, Coord.fromSgf(sgf))
            }
        }
        assertEquals("aa", Coord.toSgf(0, 0))
        assertEquals("ss", Coord.toSgf(18, 18))
        assertNull(Coord.fromSgf("tt"))
        assertNull(Coord.fromSgf("a"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun toGtpRejectsOutOfRange() {
        Coord.toGtp(19, 0)
    }
}
