package com.gonpu.engine.model

import java.io.File
import java.io.FileInputStream
import java.util.zip.GZIPInputStream

/** 引擎实际会走的后端（对齐 hybridbackend.cpp 的 detectBackend 顺序）。 */
enum class ModelBackend { EIGEN, SNPE, TFLITE }

/** `.bin.gz` 按引擎同款阈值（1,000,000 字节）分为真权重与存根。 */
enum class WeightKind { REAL_WEIGHTS, STUB }

data class ModelPackage(
    val stubFile: File,
    val acceleratorFile: File?,
    val backend: ModelBackend,
    val weightKind: WeightKind,
    /** 是否可被引擎加载：真权重（Eigen），或存根 + 同名加速文件。 */
    val runnable: Boolean,
    val sizeBytes: Long,
    /** 展示名：优先描述符首行，否则文件基名。 */
    val displayName: String,
    /** v1.0 仅 19 路；kata9x9 等专用模型为 false。 */
    val supports19: Boolean,
    /** humanv0 等需要 humanSLProfile 的模型。 */
    val requiresHumanProfile: Boolean,
    /** 50 路/大棋盘模型需要 gtpForceMaxNNSize = true（M2 系列）。 */
    val requiresForceMaxNNSize: Boolean,
    val warnings: List<String>,
)

sealed interface ValidationResult {
    data class Valid(val pkg: ModelPackage) : ValidationResult
    data class Invalid(val failure: ValidationFailure, val message: String) : ValidationResult
}

enum class ValidationFailure {
    NO_STUB,
    MULTIPLE_STUBS,
    NAME_MISMATCH,
    CORRUPT_STUB,
}

/**
 * 模型包校验（与引擎 `hybridbackend.cpp` 的 `detectBackend` 逐条对齐）：
 *
 * 1. `.bin.gz` ≥ 1,000,000 字节 → 真权重 → Eigen；
 * 2. 否则同名 `.dlc` 存在 → SNPE；
 * 3. 否则同名 `.tflite` 存在 → TFLite；
 * 4. 否则 → Eigen 回退（仅存根时无法加载，标 runnable=false 并给 warning）。
 *
 * 注意：阈值不可随意调整，必须与引擎一致；`.dlc` 与 `.tflite` 同时存在时按引擎顺序取 `.dlc`。
 */
object ModelValidator {

    const val REAL_WEIGHTS_MIN_BYTES = 1_000_000L
    private const val HEADER_READ_LIMIT = 4096

    fun validate(files: List<File>): ValidationResult {
        val stubs = files.filter { it.name.endsWith(".bin.gz") }
        val accelerators = files.filter { it.name.endsWith(".dlc") || it.name.endsWith(".tflite") }

        if (stubs.isEmpty()) {
            val hint = accelerators.firstOrNull()?.let { acc ->
                val base = acc.name.removeSuffix(".dlc").removeSuffix(".tflite")
                "缺少 .bin.gz 存根：需要 $base.bin.gz 与 ${acc.name} 同名配对"
            } ?: "未选择 .bin.gz 模型文件"
            return ValidationResult.Invalid(ValidationFailure.NO_STUB, hint)
        }
        if (stubs.size > 1) {
            return ValidationResult.Invalid(
                ValidationFailure.MULTIPLE_STUBS,
                "一次只选择一个模型包，但检测到多个 .bin.gz：${stubs.joinToString { it.name }}",
            )
        }

        val stub = stubs.first()
        if (!stub.isFile || !stub.canRead()) {
            return ValidationResult.Invalid(ValidationFailure.CORRUPT_STUB, "无法读取 ${stub.name}")
        }
        val base = stub.name.removeSuffix(".bin.gz")
        val dlc = files.firstOrNull { it.name == "$base.dlc" && it.isFile }
        val tflite = files.firstOrNull { it.name == "$base.tflite" && it.isFile }
        val stray = accelerators.filter { it.name != "$base.dlc" && it.name != "$base.tflite" }

        if (dlc == null && tflite == null && stray.isNotEmpty()) {
            return ValidationResult.Invalid(
                ValidationFailure.NAME_MISMATCH,
                "加速文件与存根不同名：拿到 ${stray.joinToString { it.name }}，期望 $base.dlc 或 $base.tflite",
            )
        }

        val header = readFirstLine(stub)
            ?: return ValidationResult.Invalid(
                ValidationFailure.CORRUPT_STUB,
                "${stub.name} 不是有效的 gzip 文件（或已损坏）",
            )

        val size = stub.length()
        val kind = if (size >= REAL_WEIGHTS_MIN_BYTES) WeightKind.REAL_WEIGHTS else WeightKind.STUB

        val accelerator: File? = when {
            kind == WeightKind.REAL_WEIGHTS -> null
            dlc != null -> dlc
            tflite != null -> tflite
            else -> null
        }
        val backend = when {
            kind == WeightKind.REAL_WEIGHTS -> ModelBackend.EIGEN
            dlc != null -> ModelBackend.SNPE
            tflite != null -> ModelBackend.TFLITE
            else -> ModelBackend.EIGEN
        }
        val runnable = kind == WeightKind.REAL_WEIGHTS || accelerator != null

        val warnings = ArrayList<String>()
        if (stray.isNotEmpty()) {
            warnings.add("忽略未配对的加速文件：${stray.joinToString { it.name }}（文件名需与存根完全一致）")
        }
        if (kind == WeightKind.STUB && accelerator == null) {
            warnings.add("存根缺少同名 .dlc/.tflite：引擎将回退 CPU 并因缺少权重无法加载")
        }
        if (kind == WeightKind.STUB && dlc != null && tflite != null) {
            warnings.add("同时存在 .dlc 与 .tflite：按引擎规则优先使用 .dlc")
        }
        if (kind == WeightKind.REAL_WEIGHTS && (dlc != null || tflite != null)) {
            warnings.add("真权重模型优先走 Eigen，同名加速文件不会生效")
        }

        val displayName = header?.trim()?.take(120)?.takeIf { it.isNotEmpty() } ?: base
        val fingerprint = (base + " " + header.orEmpty()).lowercase()

        return ValidationResult.Valid(
            ModelPackage(
                stubFile = stub,
                acceleratorFile = accelerator,
                backend = backend,
                weightKind = kind,
                runnable = runnable,
                sizeBytes = size + (accelerator?.length() ?: 0L),
                displayName = displayName,
                supports19 = !fingerprint.contains("kata9x9"),
                requiresHumanProfile = fingerprint.contains("humanv0") || fingerprint.contains("human-"),
                requiresForceMaxNNSize = base.startsWith("M2-", ignoreCase = true),
                warnings = warnings,
            ),
        )
    }

    /**
     * 读取 `.bin.gz` 描述符首行：先验 gzip magic（1f 8b），再解压读第一行。
     * 不是 gzip / 损坏 / 空文件返回 null。只解压到首行或 4KB，避免读整个大文件。
     */
    internal fun readFirstLine(file: File): String? {
        try {
            FileInputStream(file).use { fis ->
                val magic = ByteArray(2)
                var n = 0
                while (n < 2) {
                    val r = fis.read(magic, n, 2 - n)
                    if (r <= 0) return null
                    n += r
                }
                if (magic[0] != 0x1f.toByte() || magic[1] != 0x8b.toByte()) return null
            }
            return GZIPInputStream(FileInputStream(file)).use { gz ->
                val buf = ByteArray(HEADER_READ_LIMIT)
                var len = 0
                while (len < buf.size) {
                    val r = gz.read(buf, len, 1)
                    if (r <= 0) break
                    if (buf[len] == '\n'.code.toByte()) break
                    len++
                }
                if (len == 0) return null
                String(buf, 0, len, Charsets.UTF_8).trim()
            }
        } catch (_: Exception) {
            return null
        }
    }
}
