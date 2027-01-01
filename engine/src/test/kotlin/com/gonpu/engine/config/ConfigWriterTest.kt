package com.gonpu.engine.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ConfigWriterTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun base() = EngineSettings(logDir = "/data/user/0/com.gonpu.app/files/logs/engine")

    @Test
    fun baselineContainsRequiredKeys() {
        val text = ConfigWriter.build(base())
        for (line in listOf(
            "logDir = /data/user/0/com.gonpu.app/files/logs/engine",
            "logAllGTPCommunication = false",
            "logSearchInfo = false",
            "logToStderr = true",
            "ponderingEnabled = false",
            "numSearchThreads = 2",
            "numNNServerThreadsPerModel = 1",
            "reportAnalysisWinratesAs = SIDETOMOVE",
            "nnCacheSizePowerOfTwo = 18",
            "analysisPVLen = 10",
            "rules = Chinese",
            "komi = 7.5",
        )) {
            assertTrue("missing: $line\n$text", text.contains(line))
        }
        // 未启用项不得出现
        assertFalse(text.contains("gtpForceMaxNNSize"))
        assertFalse(text.contains("humanSLProfile"))
        assertFalse(text.contains("maxVisits"))
    }

    @Test
    fun optionalKeysAppearOnlyWhenEnabled() {
        val text = ConfigWriter.build(
            base().copy(
                forceMaxNNSize = true,
                humanProfile = "rank_1d",
                maxVisits = 3000,
                threads = 4,
                pondering = true,
                rules = "Japanese",
                komi = 0.0,
            ),
        )
        assertTrue(text.contains("gtpForceMaxNNSize = true"))
        assertTrue(text.contains("humanSLProfile = rank_1d"))
        assertTrue(text.contains("maxVisits = 3000"))
        assertTrue(text.contains("numSearchThreads = 4"))
        assertTrue(text.contains("ponderingEnabled = true"))
        assertTrue(text.contains("rules = Japanese"))
        assertTrue(text.contains("komi = 0.0"))
    }

    @Test
    fun buildIsDeterministic() {
        val s = base().copy(forceMaxNNSize = true)
        assertEquals(ConfigWriter.build(s), ConfigWriter.build(s.copy()))
    }

    @Test
    fun rejectsInvalidValues() {
        val bad = listOf(
            base().copy(rules = "chinese"),        // 预设大小写敏感
            base().copy(rules = "Chinese\n# hack"),
            base().copy(threads = 0),
            base().copy(threads = 65),
            base().copy(komi = -1.0),
            base().copy(komi = 100.0),
            base().copy(nnCacheSizePowerOfTwo = 4),
            base().copy(analysisPVLen = 0),
            base().copy(humanProfile = "rank 1d"), // 空格非法
            base().copy(humanProfile = "rank_1d\nx"),
            base().copy(maxVisits = 0),
            base().copy(logDir = "relative/logs"),
            base().copy(logDir = "/tmp/a\nb"),
            base().copy(logDir = "/tmp/a\u0000b"),
        )
        for (s in bad) {
            try {
                ConfigWriter.build(s)
                throw AssertionError("expected IllegalArgumentException for $s")
            } catch (_: IllegalArgumentException) {
                // ok
            }
        }
    }

    @Test
    fun writeCreatesFileAndOverwritesAtomically() {
        val file = tmp.root.resolve("conf/gtp.cfg")
        ConfigWriter.write(base(), file)
        assertEquals(ConfigWriter.build(base()), file.readText())

        val updated = base().copy(threads = 6)
        ConfigWriter.write(updated, file)
        assertTrue(file.readText().contains("numSearchThreads = 6"))
        // 不留下临时文件
        assertFalse(file.resolveSibling("gtp.cfg.tmp").exists())
    }
}
