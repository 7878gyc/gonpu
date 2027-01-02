package com.gonpu.engine.catalog

/**
 * 模型目录（PRD §5.2.3）：远端 `models.json` 的数据模型与解析。
 *
 * 清单字段：`schemaVersion`、`updatedAt`、`models[]`：`id`、`name`、`desc`、`releaseTag`、
 * `board`、`backend`（snpe/tflite/eigen）、`requires[]`、`humanProfile`、
 * `files[]`（`name`、`size`、`sha256`、`urls[]` 主源 + 镜像）、`license`/`source`。
 */
data class CatalogFile(
    /** 落盘文件名（如 `kata1-....bin.gz`）。禁止路径分隔符。 */
    val name: String,
    /** 期望字节数；> 0。下载后校验。 */
    val size: Long,
    /** 可选 sha256（hex，64 位）；提供则下载后校验。 */
    val sha256: String?,
    /** 下载地址（主源在前，镜像在后），按顺序尝试。 */
    val urls: List<String>,
)

data class CatalogModel(
    val id: String,
    val name: String,
    val desc: String,
    val releaseTag: String,
    val board: String,
    /** snpe / tflite / eigen */
    val backend: String,
    /** 运行库需求标记（如 `snpe`、`tflite`），向导按此过滤/置灰路线。 */
    val requires: List<String>,
    /** humanv0 人味模型（启动必须配 humanSLProfile）。 */
    val humanProfile: Boolean,
    /** 大棋盘模型（需 gtpForceMaxNNSize）。 */
    val needsForceMaxNNSize: Boolean,
    val files: List<CatalogFile>,
    val license: String?,
    val source: String?,
) {
    val totalBytes: Long get() = files.sumOf { it.size }
}

data class CatalogParseResult(
    val schemaVersion: Long,
    val updatedAt: String,
    val models: List<CatalogModel>,
)

object ModelCatalog {
    /** App 支持的清单版本；高于此值提示"请更新 App"并只读展示缓存。 */
    const val SUPPORTED_SCHEMA = 1

    val VALID_BACKENDS = setOf("snpe", "tflite", "eigen")

    /**
     * 解析清单。字段不完整的模型条目会被跳过（其余条目照常可用）；
     * 整体结构非法或没有任何可用模型时抛 [IllegalArgumentException]。
     */
    fun parse(text: String): CatalogParseResult {
        val root = Json.parse(text).asObjOrNull() ?: throw IllegalArgumentException("清单根必须是对象")
        val schema = root["schemaVersion"]?.asLongOrNull()
            ?: throw IllegalArgumentException("缺少 schemaVersion")
        if (schema > SUPPORTED_SCHEMA) {
            throw CatalogSchemaTooNewException(schema, SUPPORTED_SCHEMA)
        }
        if (schema < 1) throw IllegalArgumentException("schemaVersion 非法：$schema")
        val updatedAt = root["updatedAt"]?.asStringOrNull().orEmpty()
        val rawModels = root["models"]?.asArrayOrNull()
            ?: throw IllegalArgumentException("缺少 models 数组")
        val models = ArrayList<CatalogModel>()
        for ((i, item) in rawModels.withIndex()) {
            val m = item.asObjOrNull() ?: continue
            val model = parseModel(m) ?: continue // 无效条目跳过
            models.add(model)
            check(model.id.isNotBlank()) { "第 $i 个模型 id 为空" }
        }
        if (models.isEmpty()) throw IllegalArgumentException("清单中没有可用模型")
        return CatalogParseResult(schema, updatedAt, models)
    }

    /** 单个模型条目解析；字段不完整返回 null（调用方跳过）。 */
    private fun parseModel(m: Map<String, Json>): CatalogModel? {
        val id = m["id"]?.asStringOrNull()?.takeIf { it.isNotBlank() } ?: return null
        val name = m["name"]?.asStringOrNull()?.takeIf { it.isNotBlank() } ?: return null
        val backend = m["backend"]?.asStringOrNull()?.lowercase()?.takeIf { it in VALID_BACKENDS } ?: return null
        val filesRaw = m["files"]?.asArrayOrNull()?.takeIf { it.isNotEmpty() } ?: return null
        val files = ArrayList<CatalogFile>()
        for (f in filesRaw) {
            val fo = f.asObjOrNull() ?: continue
            val fname = fo["name"]?.asStringOrNull()?.takeIf {
                it.isNotBlank() && !it.contains('/') && !it.contains('\\') && !it.contains("..")
            } ?: continue
            val size = fo["size"]?.asLongOrNull()?.takeIf { it > 0 } ?: continue
            val urls = fo["urls"]?.asArrayOrNull()
                ?.mapNotNull { it.asStringOrNull() }
                ?.filter { it.startsWith("http://") || it.startsWith("https://") }
                ?.takeIf { it.isNotEmpty() } ?: continue
            files.add(
                CatalogFile(
                    name = fname,
                    size = size,
                    sha256 = fo["sha256"]?.asStringOrNull()?.takeIf { it.length == 64 },
                    urls = urls,
                ),
            )
        }
        if (files.isEmpty()) return null
        return CatalogModel(
            id = id,
            name = name,
            desc = m["desc"]?.asStringOrNull().orEmpty(),
            releaseTag = m["releaseTag"]?.asStringOrNull().orEmpty(),
            board = m["board"]?.asStringOrNull().orEmpty(),
            backend = backend,
            requires = m["requires"]?.asArrayOrNull()?.mapNotNull { it.asStringOrNull() }.orEmpty(),
            humanProfile = m["humanProfile"]?.asBoolOrNull() ?: false,
            needsForceMaxNNSize = m["needsForceMaxNNSize"]?.asBoolOrNull() ?: false,
            files = files,
            license = m["license"]?.asStringOrNull(),
            source = m["source"]?.asStringOrNull(),
        )
    }
}

/** 清单版本高于 App 支持范围：提示更新 App，缓存只读展示。 */
class CatalogSchemaTooNewException(val found: Long, val supported: Int) :
    IllegalArgumentException("清单 schemaVersion $found 高于 App 支持的 $supported，请更新 App")
