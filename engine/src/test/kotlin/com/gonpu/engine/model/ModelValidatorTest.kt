package com.gonpu.engine.model

import java.io.File
import java.io.FileOutputStream
import java.util.Random
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModelValidatorTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun stub(name: String, header: String = "{\"name\":\"kata1-b18c384nbt-s9996604416\"}\n"): File {
        val f = File(tmp.root, name)
        GZIPOutputStream(FileOutputStream(f)).use { it.write(header.toByteArray()) }
        return f
    }

    private fun accel(name: String, bytes: Int = 64): File {
        val f = File(tmp.root, name)
        f.writeBytes(ByteArray(bytes) { 7 })
        return f
    }

    private fun realWeights(name: String, header: String = "{\"name\":\"kata1-b18c384nbt\"}\n"): File {
        val f = File(tmp.root, name)
        val rnd = Random(42)
        val data = ByteArray(1_100_000).also { rnd.nextBytes(it) }
        GZIPOutputStream(FileOutputStream(f)).use {
            it.write(header.toByteArray())
            it.write(data)
        }
        return f
    }

    private fun valid(files: List<File>): ModelPackage {
        val r = ModelValidator.validate(files)
        assertTrue("expected valid but $r", r is ValidationResult.Valid)
        return (r as ValidationResult.Valid).pkg
    }

    private fun invalid(files: List<File>): ValidationResult.Invalid {
        val r = ModelValidator.validate(files)
        assertTrue("expected invalid but $r", r is ValidationResult.Invalid)
        return r as ValidationResult.Invalid
    }

    @Test
    fun stubWithDlcIsSnpe() {
        val pkg = valid(listOf(stub("model.bin.gz"), accel("model.dlc")))
        assertEquals(ModelBackend.SNPE, pkg.backend)
        assertEquals(WeightKind.STUB, pkg.weightKind)
        assertTrue(pkg.runnable)
        assertEquals("model.dlc", pkg.acceleratorFile!!.name)
        assertTrue(pkg.supports19)
        assertFalse(pkg.requiresHumanProfile)
        assertFalse(pkg.requiresForceMaxNNSize)
        assertTrue(pkg.warnings.isEmpty())
        assertEquals("{\"name\":\"kata1-b18c384nbt-s9996604416\"}", pkg.displayName)
        assertTrue(pkg.sizeBytes > 0)
    }

    @Test
    fun stubWithTfliteIsTflite() {
        val pkg = valid(listOf(stub("m.bin.gz"), accel("m.tflite")))
        assertEquals(ModelBackend.TFLITE, pkg.backend)
        assertEquals("m.tflite", pkg.acceleratorFile!!.name)
    }

    @Test
    fun stubWithoutAcceleratorIsValidButNotRunnable() {
        val pkg = valid(listOf(stub("m.bin.gz")))
        assertEquals(ModelBackend.EIGEN, pkg.backend)
        assertEquals(WeightKind.STUB, pkg.weightKind)
        assertFalse(pkg.runnable)
        assertNull(pkg.acceleratorFile)
        assertTrue(pkg.warnings.any { it.contains("缺少同名") })
    }

    @Test
    fun bothAcceleratorsPreferDlc() {
        val pkg = valid(listOf(stub("m.bin.gz"), accel("m.dlc"), accel("m.tflite")))
        assertEquals(ModelBackend.SNPE, pkg.backend)
        assertEquals("m.dlc", pkg.acceleratorFile!!.name)
        assertTrue(pkg.warnings.any { it.contains("优先") })
    }

    @Test
    fun missingStubIsInvalidWithExpectedName() {
        val r = invalid(listOf(accel("m.dlc")))
        assertEquals(ValidationFailure.NO_STUB, r.failure)
        assertTrue(r.message.contains("m.bin.gz"))
    }

    @Test
    fun mismatchNameIsInvalid() {
        val r = invalid(listOf(stub("model.bin.gz"), accel("other.dlc")))
        assertEquals(ValidationFailure.NAME_MISMATCH, r.failure)
        assertTrue(r.message.contains("model.dlc"))
    }

    @Test
    fun corruptStubIsInvalid() {
        val f = File(tmp.root, "bad.bin.gz")
        f.writeText("this is not gzip")
        val r = invalid(listOf(f))
        assertEquals(ValidationFailure.CORRUPT_STUB, r.failure)
    }

    @Test
    fun multipleStubsAreInvalid() {
        val r = invalid(listOf(stub("a.bin.gz"), stub("b.bin.gz")))
        assertEquals(ValidationFailure.MULTIPLE_STUBS, r.failure)
    }

    @Test
    fun noFilesIsInvalidNoStub() {
        assertEquals(ValidationFailure.NO_STUB, invalid(emptyList()).failure)
    }

    @Test
    fun realWeightsWinsOverSiblingAccelerator() {
        val real = realWeights("model.bin.gz")
        assertTrue(real.length() >= ModelValidator.REAL_WEIGHTS_MIN_BYTES)
        val pkg = valid(listOf(real, accel("model.dlc")))
        assertEquals(WeightKind.REAL_WEIGHTS, pkg.weightKind)
        assertEquals(ModelBackend.EIGEN, pkg.backend)
        assertTrue(pkg.runnable)
        assertNull(pkg.acceleratorFile)
        assertTrue(pkg.warnings.any { it.contains("真权重") })
    }

    @Test
    fun featureDetectionFromNamesAndHeader() {
        val human = valid(listOf(stub("b18c384nbt-humanv0.bin.gz")))
        assertTrue(human.requiresHumanProfile)

        val nine = valid(listOf(stub("kata9x9-b18c384nbt-s6603587840-d252232394.bin.gz")))
        assertFalse(nine.supports19)

        val m2 = valid(listOf(stub("M2-b28c512nbt-s40190750-d164645490.bin.gz")))
        assertTrue(m2.requiresForceMaxNNSize)

        // 判定同时看文件名与描述符首行
        val byHeader = valid(listOf(stub("model.bin.gz", "{\"name\":\"b18c384nbt-humanv0\"}\n")))
        assertTrue(byHeader.requiresHumanProfile)

        val normal = valid(listOf(stub("model.bin.gz")))
        assertTrue(normal.supports19)
        assertFalse(normal.requiresHumanProfile)
    }
}
