package com.gonpu.engine.env

/** 单条运行库/候选路径的探测结果。 */
data class LibCheck(
    val name: String,
    val candidates: List<String>,
    /** 命中的第一条路径；未命中为 null。 */
    val foundPath: String?,
    val present: Boolean,
)

/**
 * 运行库探测（只读 stat，不 dlopen；最终以引擎启动成功为准）。
 *
 * 路径候选来自上游 README §运行库与官方来源：
 * - 高通预装库通常在 /vendor/lib64、/vendor/lib/rfsa/adsp；
 * - App 导入的库放私有目录 [appSearchDirs]（如 filesDir/runtimes、filesDir/runtimes/hexagon）。
 */
object EnvProbe {

    private val VENDOR_LIB_DIRS = listOf("/vendor/lib64", "/system/lib64")
    private val VENDOR_ADSP_DIRS = listOf("/vendor/lib/rfsa/adsp", "/system/lib/rfsa/adsp")

    fun probeLibraries(
        htpVersion: Int?,
        appSearchDirs: List<String> = emptyList(),
        exists: (String) -> Boolean = { java.io.File(it).exists() },
    ): List<LibCheck> {
        val out = ArrayList<LibCheck>()

        fun check(name: String, dirs: List<String>, file: String) {
            val candidates = dirs.map { "$it/$file" }
            val hit = candidates.firstOrNull { exists(it) }
            out.add(LibCheck(name = name, candidates = candidates, foundPath = hit, present = hit != null))
        }

        check("libSNPE.so", VENDOR_LIB_DIRS, "libSNPE.so")
        check("libQnnHtp.so", VENDOR_LIB_DIRS, "libQnnHtp.so")
        check("libcdsprpc.so", VENDOR_LIB_DIRS, "libcdsprpc.so")

        val appLibDirs = appSearchDirs.filter { it.isNotEmpty() }
        check("libtensorflowlite.so", appLibDirs, "libtensorflowlite.so")
        check("libQnnTFLiteDelegate.so", appLibDirs, "libQnnTFLiteDelegate.so")

        if (htpVersion != null) {
            val stub = "libQnnHtpV${htpVersion}Stub.so"
            check(stub, VENDOR_LIB_DIRS, stub)
            val snpeSkel = "libSnpeHtpV${htpVersion}Skel.so"
            check(snpeSkel, VENDOR_ADSP_DIRS + appLibDirs, snpeSkel)
            val qnnSkel = "libQnnHtpV${htpVersion}Skel.so"
            check(qnnSkel, VENDOR_ADSP_DIRS + appLibDirs, qnnSkel)
        }

        return out
    }

    /**
     * 检查导入的 skel 文件名是否与本机 HTP 版本匹配（如 libSnpeHtpV73Skel.so）。
     * 返回 null 表示不冲突，否则返回提示文案。
     */
    fun skelMismatchWarning(fileName: String, htpVersion: Int?): String? {
        val m = Regex("HtpV(\\d+)").find(fileName) ?: return null
        val v = m.groupValues[1].toIntOrNull() ?: return null
        if (htpVersion == null) return null
        if (v == htpVersion) return null
        return "文件 $fileName 面向 HTP v$v，而本机检测为 HTP v$htpVersion，可能无法加载"
    }
}
