package com.gonpu.engine.log

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LogRingTest {

    @Test
    fun keepsNewestEntriesAndCountsDrops() {
        val ring = LogRing(capacity = 3, clock = { 100L })
        for (i in 1..5) ring.add(LogSource.APP, LogLevel.INFO, "line-$i")
        val snap = ring.snapshot()
        assertEquals(listOf("line-3", "line-4", "line-5"), snap.map { it.text })
        assertEquals(2, ring.droppedCount)
        assertEquals(100L, snap[0].atMs)
    }

    @Test
    fun clearResetsBufferAndCounter() {
        val ring = LogRing(capacity = 2, clock = { 1L })
        ring.add(LogSource.APP, LogLevel.INFO, "a")
        ring.add(LogSource.APP, LogLevel.INFO, "b")
        ring.add(LogSource.APP, LogLevel.INFO, "c")
        assertEquals(1, ring.droppedCount)
        ring.clear()
        assertTrue(ring.snapshot().isEmpty())
        assertEquals(0, ring.droppedCount)
    }

    @Test
    fun longLinesAreTruncated() {
        val ring = LogRing(capacity = 2, clock = { 1L })
        ring.add(LogSource.ENGINE_STDERR, LogLevel.ERROR, "x".repeat(10_000))
        assertEquals(4096, ring.snapshot()[0].text.length)
    }

    @Test
    fun levelClassification() {
        assertEquals(LogLevel.ERROR, LogRing.classifyLevel("ERROR: failed to load"))
        assertEquals(LogLevel.ERROR, LogRing.classifyLevel("Fatal error: aborting"))
        assertEquals(LogLevel.WARN, LogRing.classifyLevel("WARNING: using fallback"))
        assertEquals(LogLevel.INFO, LogRing.classifyLevel("GTP Engine starting..."))
    }
}
