package com.gonpu.engine.gtp

import com.gonpu.engine.testing.FakeEndpoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GtpSessionTest {

    private fun session(ep: FakeEndpoint) = GtpSession(ep)

    @Test
    fun requestReturnsReplyLines() {
        val ep = FakeEndpoint()
        ep.onCommand = { cmd, e -> if (cmd == "name") e.emit("= KataGo", "") }
        val out = session(ep).request("name", 1000)
        assertEquals(GtpOutcome.Reply(listOf("KataGo")), out)
    }

    @Test
    fun emptyReplyIsEmptyLine() {
        val ep = FakeEndpoint()
        ep.onCommand = { cmd, e -> if (cmd == "boardsize 19") e.emit("=", "") }
        val out = session(ep).request("boardsize 19", 1000)
        assertEquals(GtpOutcome.Reply(emptyList<String>()), out)
    }

    @Test
    fun questionMarkIsFailure() {
        val ep = FakeEndpoint()
        ep.onCommand = { _, e -> e.emit("? unknown command", "") }
        val out = session(ep).request("bogus", 1000)
        assertEquals(GtpOutcome.Failure("unknown command"), out)
    }

    @Test
    fun multiLineReplyIsJoined() {
        val ep = FakeEndpoint()
        ep.onCommand = { _, e -> e.emit("= line1", "line2", "line3", "") }
        val out = session(ep).request("cmd", 1000)
        assertEquals(GtpOutcome.Reply(listOf("line1", "line2", "line3")), out)
    }

    @Test
    fun timeoutPoisonsSession() {
        val ep = FakeEndpoint()
        ep.onCommand = { _, _ -> /* never answers */ }
        val s = session(ep)
        val out = s.request("hang", 120)
        assertTrue(out is GtpOutcome.TimedOut)
        assertTrue(s.isBroken)
        // 之后任何请求都直接 Broken，不再排队等待
        val second = s.request("name", 120)
        assertTrue(second is GtpOutcome.Broken)
    }

    @Test
    fun writeFailureReturnsBroken() {
        val ep = FakeEndpoint()
        ep.failWrites = true
        val out = session(ep).request("name", 500)
        assertEquals(GtpOutcome.Broken("write failed"), out)
    }

    @Test
    fun exitDuringRequestReturnsBroken() {
        val ep = FakeEndpoint()
        ep.onCommand = { _, e -> e.crash(139) }
        val out = session(ep).request("name", 1000)
        assertTrue(out is GtpOutcome.Broken)
        assertTrue((out as GtpOutcome.Broken).reason.contains("139"))
    }

    @Test
    fun invalidCommandIsRejected() {
        val ep = FakeEndpoint()
        val s = session(ep)
        assertEquals(GtpOutcome.Failure("invalid command"), s.request("a\nb", 100))
        assertEquals(GtpOutcome.Failure("invalid command"), s.request("  ", 100))
        assertTrue(ep.written.isEmpty())
    }

    @Test
    fun streamReceivesLinesAndCompletesOnBlankLine() {
        val ep = FakeEndpoint()
        ep.onCommand = { cmd, e ->
            if (cmd.startsWith("kata-analyze")) {
                e.emit("=")
                e.emitLine("info move E4 visits 5 winrate 0.5")
                e.emitLine("rootInfo visits 10 winrate 0.5")
            }
        }
        val s = session(ep)
        val lines = mutableListOf<String>()
        var end: StreamEnd? = null
        val handle = s.startStream("kata-analyze b 10 rootInfo", { lines.add(it) }, { end = it })
        assertNotNull(handle)
        assertTrue(handle!!.isActive)
        assertEquals(2, lines.size)
        assertNull(end)

        ep.emitLine("info move D4 visits 3 winrate 0.4")
        assertEquals(3, lines.size)
        ep.emitBlank()

        assertFalse(handle.isActive)
        assertEquals(StreamEnd.Completed(null), end)
        assertEquals(3, lines.size)
    }

    @Test
    fun streamTerminalLineIsExposed() {
        val ep = FakeEndpoint()
        ep.onCommand = { _, e -> e.emit("="); e.emitLine("rootInfo visits 5 winrate 0.5") }
        val s = session(ep)
        var end: StreamEnd? = null
        s.startStream("kata-search_analyze_cancellable B 10", { }, { end = it })
        ep.emit("play Q16", "")
        assertEquals(StreamEnd.Completed("play Q16"), end)
    }

    @Test
    fun streamErrorIsReportedAsFailed() {
        val ep = FakeEndpoint()
        ep.onCommand = { _, e -> e.emit("? Could not parse analyze arguments", "") }
        val s = session(ep)
        var end: StreamEnd? = null
        s.startStream("kata-analyze bogus", { }, { end = it })
        assertTrue(end is StreamEnd.Failed)
        assertTrue((end as StreamEnd.Failed).message.contains("Could not parse"))
    }

    @Test
    fun requestWhileStreamActiveIsRejected() {
        val ep = FakeEndpoint()
        ep.onCommand = { cmd, e -> if (cmd.startsWith("kata-analyze")) e.emit("=") }
        val s = session(ep)
        s.startStream("kata-analyze b 10", { }, { })
        val out = s.request("name", 200)
        assertEquals(GtpOutcome.Broken("session busy"), out)
    }

    @Test
    fun cancelWritesBlankLineAndReturnsCompleted() {
        val ep = FakeEndpoint()
        ep.onCommand = { cmd, e -> if (cmd.startsWith("kata-analyze")) e.emit("=") }
        ep.onBlank = { it.emitBlank() } // 引擎收到空行后补一个换行结束 analyze 流
        val s = session(ep)
        val handle = s.startStream("kata-analyze b 10", { }, { })!!
        val result = s.cancelActive(500)
        assertEquals(CancelResult.Ended(StreamEnd.Completed(null)), result)
        assertEquals("", ep.written.last())
        assertFalse(handle.isActive)
    }

    @Test
    fun cancelDuringSearchReturnsPlayCancelled() {
        val ep = FakeEndpoint()
        ep.onCommand = { _, e -> e.emit("=") }
        ep.onBlank = { it.emit("play cancelled"); it.emitBlank() }
        val s = session(ep)
        var end: StreamEnd? = null
        s.startStream("kata-search_analyze_cancellable W 10", { }, { end = it })
        val result = s.cancelActive(500)
        assertTrue(result is CancelResult.Ended)
        assertEquals(StreamEnd.Completed("play cancelled"), (result as CancelResult.Ended).end)
        assertEquals(StreamEnd.Completed("play cancelled"), end)
    }

    @Test
    fun cancelWithoutResponseReportsGraceExpired() {
        val ep = FakeEndpoint()
        ep.onCommand = { _, e -> e.emit("=") }
        ep.onBlank = { /* 引擎无响应 */ }
        val s = session(ep)
        s.startStream("kata-analyze b 10", { }, { })
        assertEquals(CancelResult.GraceExpired, s.cancelActive(120))
        assertTrue(s.isBusy)
    }

    @Test
    fun cancelWhenIdleIsNotActive() {
        val ep = FakeEndpoint()
        val s = session(ep)
        assertEquals(CancelResult.NotActive, s.cancelActive(100))
    }

    @Test
    fun exitDuringStreamDeliversBrokenEnd() {
        val ep = FakeEndpoint()
        ep.onCommand = { _, e -> e.emit("=") }
        val s = session(ep)
        var end: StreamEnd? = null
        s.startStream("kata-analyze b 10", { }, { end = it })
        ep.emitLine("info move E4 visits 1")
        ep.crash(139)
        assertTrue(end is StreamEnd.Broken)
        assertTrue((end as StreamEnd.Broken).reason.contains("139"))
        assertFalse(s.isBusy)
        assertTrue(s.isBroken)
    }

    @Test
    fun exitObserverIsNotified() {
        val ep = FakeEndpoint()
        var observed: Int? = null
        val s = GtpSession(ep) { code -> observed = code }
        ep.crash(42)
        assertEquals(42, observed)
        // 已退出后不能再开流
        assertNull(s.startStream("kata-analyze b 10", { }, { }))
    }
}
