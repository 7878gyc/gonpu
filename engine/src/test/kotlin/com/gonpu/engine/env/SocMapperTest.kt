package com.gonpu.engine.env

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SocMapperTest {

    @Test
    fun extractsSocTokenFromCandidates() {
        assertEquals("SM8550", SocMapper.extractSoc("SM8550"))
        assertEquals("SM8550", SocMapper.extractSoc("Qualcomm Technologies, Inc. SM8550-AB"))
        assertEquals("SM8650", SocMapper.extractSoc(null, "qcom", "SM8650"))
        assertEquals("SC8380XP", SocMapper.extractSoc("SC8380XP"))
        // 第一个候选里没有可识别 token 时继续看后面的
        assertEquals("SM8850", SocMapper.extractSoc("kalama", "SM8850"))
        assertNull(SocMapper.extractSoc(null, "", "kalama", "unknown"))
    }

    @Test
    fun mapsKnownSocToHtpVersion() {
        assertEquals(68, SocMapper.htpVersionForSoc("SM8350"))
        assertEquals(69, SocMapper.htpVersionForSoc("SM8450"))
        assertEquals(73, SocMapper.htpVersionForSoc("SM8550"))
        assertEquals(75, SocMapper.htpVersionForSoc("SM8650"))
        assertEquals(79, SocMapper.htpVersionForSoc("SM8750"))
        assertEquals(81, SocMapper.htpVersionForSoc("SM8850"))
        assertEquals(73, SocMapper.htpVersionForSoc("SC8380XP"))
        assertEquals(68, SocMapper.htpVersionForSoc("QCM6490"))
    }

    @Test
    fun tolerantToCaseAndSuffix() {
        assertEquals(73, SocMapper.htpVersionForSoc("sm8550"))
        assertEquals(73, SocMapper.htpVersionForSoc("SM8550-AB"))
        assertEquals(73, SocMapper.htpVersionForSoc("  sm8550  "))
        assertNull(SocMapper.htpVersionForSoc("SM9999"))
        assertNull(SocMapper.htpVersionForSoc(null))
        assertNull(SocMapper.htpVersionForSoc("kalama"))
    }

    @Test
    fun probeLibrariesChecksVendorAndAppDirs() {
        val present = setOf(
            "/vendor/lib64/libSNPE.so",
            "/vendor/lib64/libQnnHtpV73Stub.so",
            "/vendor/lib/rfsa/adsp/libQnnHtpV73Skel.so",
            "/app/runtimes/libtensorflowlite.so",
        )
        val result = EnvProbe.probeLibraries(
            htpVersion = 73,
            appSearchDirs = listOf("/app/runtimes", "/app/runtimes/hexagon"),
            exists = { present.contains(it) },
        )
        val byName = result.associateBy { it.name }
        assertTrue(byName.getValue("libSNPE.so").present)
        assertEquals("/vendor/lib64/libSNPE.so", byName.getValue("libSNPE.so").foundPath)
        assertFalse(byName.getValue("libcdsprpc.so").present)
        assertTrue(byName.getValue("libQnnHtpV73Stub.so").present)
        assertTrue(byName.getValue("libQnnHtpV73Skel.so").present)
        assertFalse(byName.getValue("libSnpeHtpV73Skel.so").present)
        assertTrue(byName.getValue("libtensorflowlite.so").present)
        assertFalse(byName.getValue("libQnnTFLiteDelegate.so").present)
    }

    @Test
    fun unknownHtpSkipsVersionSpecificLibraries() {
        val names = EnvProbe.probeLibraries(htpVersion = null, exists = { false }).map { it.name }
        assertFalse(names.any { it.contains("HtpV") })
        assertTrue(names.contains("libSNPE.so"))
        assertTrue(names.contains("libtensorflowlite.so"))
    }

    @Test
    fun skelMismatchDetection() {
        assertNull(EnvProbe.skelMismatchWarning("libSnpeHtpV73Skel.so", 73))
        assertNull(EnvProbe.skelMismatchWarning("libSnpeHtpV73Skel.so", null))
        assertNull(EnvProbe.skelMismatchWarning("readme.txt", 73))
        val w = EnvProbe.skelMismatchWarning("libQnnHtpV75Skel.so", 73)
        assertTrue(w != null && w.contains("v75") && w.contains("v73"))
    }
}
