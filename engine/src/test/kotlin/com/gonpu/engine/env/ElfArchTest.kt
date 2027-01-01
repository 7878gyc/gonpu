package com.gonpu.engine.env

import org.junit.Assert.assertEquals
import org.junit.Test

class ElfArchTest {

    private fun header(elfClass: Int, machine: Int): ByteArray {
        val b = ByteArray(20)
        b[0] = 0x7f
        b[1] = 'E'.code.toByte()
        b[2] = 'L'.code.toByte()
        b[3] = 'F'.code.toByte()
        b[4] = elfClass.toByte()
        b[5] = 1 // little-endian
        b[18] = (machine and 0xFF).toByte()
        b[19] = ((machine shr 8) and 0xFF).toByte()
        return b
    }

    @Test
    fun aarch64SharedObjectIsHost() {
        assertEquals(ElfKind.AARCH64, ElfArch.classify(header(2, ElfArch.EM_AARCH64)))
    }

    @Test
    fun qdsp6SharedObjectIsHexagon() {
        assertEquals(ElfKind.HEXAGON_DSP, ElfArch.classify(header(1, ElfArch.EM_QDSP6)))
    }

    @Test
    fun otherElfAndGarbage() {
        assertEquals(ElfKind.OTHER_ELF, ElfArch.classify(header(1, 40))) // ARM 32-bit
        assertEquals(ElfKind.NOT_ELF, ByteArray(20).also { it[0] = 0x7f; it[1] = 0x4d }.let {
            ElfArch.classify(it)
        })
        assertEquals(ElfKind.NOT_ELF, ElfArch.classify(byteArrayOf(1, 2, 3)))
    }
}
