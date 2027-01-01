package com.gonpu.engine.env

/** ELF 目标架构分类（只用于把运行库文件归位，不做完整 ELF 解析）。 */
enum class ElfKind {
    /** 64 位 AArch64 动态库：宿主侧（libSNPE.so、libSnpeHtpPrepare.so、libQnnSystem.so …）。 */
    AARCH64,

    /** 32 位 Qualcomm DSP6（Hexagon）ELF：要放进 hexagon 目录给 DSP 加载。 */
    HEXAGON_DSP,

    /** ELF 但不是上面两种（例如 x86 库，导入时应跳过）。 */
    OTHER_ELF,

    /** 不是 ELF 文件（例如 .cat 签名/清单文件）。 */
    NOT_ELF,
}

/**
 * 运行库文件归类。
 *
 * runtime.7z 里有两类同名文件（例如 libQnnSystem.so 在 lib/arm64-v8a 与 hexagon/v73 下各有一份），
 * 只看文件名无法区分；这里按 ELF 头（Class + Machine）判断，避免把 DSP 库放进宿主库目录或反之。
 */
object ElfArch {
    const val EM_AARCH64 = 183
    const val EM_QDSP6 = 164

    fun classify(header: ByteArray): ElfKind {
        if (header.size < 20) return ElfKind.NOT_ELF
        if (header[0] != 0x7f.toByte() || header[1] != 'E'.code.toByte() ||
            header[2] != 'L'.code.toByte() || header[3] != 'F'.code.toByte()
        ) {
            return ElfKind.NOT_ELF
        }
        val elfClass = header[4].toInt() and 0xFF
        // 只支持小端（Android/Hexagon 均为小端）
        val eData = header[5].toInt() and 0xFF
        val machine = (header[18].toInt() and 0xFF) or ((header[19].toInt() and 0xFF) shl 8)
        if (eData != 1) return ElfKind.OTHER_ELF
        return when {
            elfClass == 2 && machine == EM_AARCH64 -> ElfKind.AARCH64
            elfClass == 1 && machine == EM_QDSP6 -> ElfKind.HEXAGON_DSP
            else -> ElfKind.OTHER_ELF
        }
    }
}
