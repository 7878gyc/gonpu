package com.gonpu.engine.failure

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FailureClassifierTest {

    @Test
    fun missingRuntimeWins() {
        val v = FailureClassifier.classify(
            listOf("GTP Engine starting...", "dlopen failed: library \"libSNPE.so\" not found"),
            exitCode = 1,
        )
        assertEquals(ClassifiedFailure.MISSING_RUNTIME, v.kind)
        assertEquals(1, v.exitCode)
        assertTrue(v.matchedLine!!.contains("libSNPE.so"))
        assertTrue(v.hint.contains("运行库"))
    }

    @Test
    fun humanProfileRequired() {
        val v = FailureClassifier.classify(
            listOf("Did you specify humanSLProfile=... in katago's config or via overrides?"),
        )
        assertEquals(ClassifiedFailure.HUMAN_PROFILE_REQUIRED, v.kind)
        assertTrue(v.hint.contains("humanSLProfile"))
    }

    @Test
    fun boardMismatch() {
        val v = FailureClassifier.classify(listOf("nnXLen 19 is larger than the model's 9"), exitCode = 1)
        assertEquals(ClassifiedFailure.BOARD_MISMATCH, v.kind)
        assertTrue(v.hint.contains("gtpForceMaxNNSize"))
    }

    @Test
    fun modelProblem() {
        val v = FailureClassifier.classify(listOf("Could not open model file: /x/model.bin.gz"), 1)
        assertEquals(ClassifiedFailure.MODEL_PROBLEM, v.kind)
    }

    @Test
    fun configError() {
        val v = FailureClassifier.classify(listOf("Failed to parse config line 12"), 1)
        assertEquals(ClassifiedFailure.CONFIG_ERROR, v.kind)
    }

    @Test
    fun outOfMemory() {
        val v = FailureClassifier.classify(listOf("std::bad_alloc"), 134)
        assertEquals(ClassifiedFailure.OUT_OF_MEMORY, v.kind)
    }

    @Test
    fun unknownFallsBackToLastLineAndExitCode() {
        val v = FailureClassifier.classify(listOf("GTP Engine starting...", "Segmentation fault"), 139)
        assertEquals(ClassifiedFailure.UNKNOWN, v.kind)
        assertEquals("Segmentation fault", v.matchedLine)
        assertEquals(139, v.exitCode)
        assertTrue(v.hint.contains("139"))
    }

    @Test
    fun emptyStderrIsUnknown() {
        val v = FailureClassifier.classify(emptyList(), null)
        assertEquals(ClassifiedFailure.UNKNOWN, v.kind)
        assertTrue(v.hint.contains("未知"))
    }
}
