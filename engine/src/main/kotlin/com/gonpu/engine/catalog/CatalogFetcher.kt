package com.gonpu.engine.catalog

import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

/**
 * 目录拉取（PRD §5.2.3）：请求带 `If-None-Match`（ETag），304 沿用缓存，200 写缓存；
 * 失败一律回退本地缓存且**不清空**缓存；无缓存时返回 Unavailable。
 */
data class CatalogRequest(
    /** 清单地址（App 设置中的"模型目录地址"）。 */
    val url: String,
    /** 镜像前缀（可空）：将替换原地址的 `scheme://host` 部分，如 `https://mirror.example.com/gh/`。 */
    val mirrorPrefix: String? = null,
    /** 本地缓存文件（存清单 JSON 文本）。 */
    val cacheFile: File,
    /** ETag 缓存文件。 */
    val etagFile: File,
    val connectTimeoutMs: Int = 10_000,
    val readTimeoutMs: Int = 15_000,
)

sealed class CatalogFetchResult {
    /** 拉到新清单（200）。 */
    data class Fresh(val catalog: CatalogParseResult) : CatalogFetchResult()

    /** 304：沿用缓存。 */
    data class NotModified(val catalog: CatalogParseResult) : CatalogFetchResult()

    /** 拉取失败：附带回退缓存（可能为 null）。 */
    data class Unavailable(val message: String, val cached: CatalogParseResult?) : CatalogFetchResult()

    /** 清单版本高于 App：仅能展示缓存（若解析同版本失败则 cached 为 null）。 */
    data class SchemaTooNew(val message: String, val cached: CatalogParseResult?) : CatalogFetchResult()
}

object CatalogFetcher {

    fun fetch(request: CatalogRequest, onLog: ((String) -> Unit)? = null): CatalogFetchResult {
        val log: (String) -> Unit = { onLog?.invoke(it) }
        val target = applyMirror(request.url, request.mirrorPrefix)
        val cachedText = readIfExists(request.cacheFile)
        val etag = readIfExists(request.etagFile)?.trim()?.takeIf { it.isNotEmpty() }
        var conn: HttpURLConnection? = null
        try {
            val c = URL(target).openConnection() as HttpURLConnection
            conn = c
            c.connectTimeout = request.connectTimeoutMs
            c.readTimeout = request.readTimeoutMs
            c.instanceFollowRedirects = true
            c.setRequestProperty("Accept", "application/json")
            if (cachedText != null && etag != null) {
                c.setRequestProperty("If-None-Match", etag)
            }
            val code = c.responseCode
            if (code == 304 && cachedText != null) {
                log("目录 304：沿用缓存")
                val parsed = runCatching { ModelCatalog.parse(cachedText) }.getOrNull()
                return if (parsed != null) {
                    CatalogFetchResult.NotModified(parsed)
                } else {
                    CatalogFetchResult.Unavailable("缓存内容无法解析", null)
                }
            }
            if (code !in 200..299) {
                return unavailable("HTTP $code", cachedText, log)
            }
            val body = c.inputStream.use { it.readBytes().toString(StandardCharsets.UTF_8) }
            if (body.isBlank()) return unavailable("响应为空", cachedText, log)
            // 先解析成功再落缓存：坏清单不覆盖旧缓存
            val parsed = try {
                ModelCatalog.parse(body)
            } catch (e: CatalogSchemaTooNewException) {
                log("清单版本过高：${e.message}")
                val cached = cachedText?.let { runCatching { ModelCatalog.parse(it) }.getOrNull() }
                return CatalogFetchResult.SchemaTooNew(e.message ?: "schemaVersion 过高", cached)
            } catch (e: Exception) {
                return unavailable("清单解析失败：${e.message}", cachedText, log)
            }
            // 原子写缓存与 ETag
            writeAtomic(request.cacheFile, body)
            val newEtag = c.getHeaderField("ETag")
            if (newEtag.isNullOrBlank()) {
                request.etagFile.delete()
            } else {
                writeAtomic(request.etagFile, newEtag)
            }
            log("目录已更新（${parsed.models.size} 个模型）")
            return CatalogFetchResult.Fresh(parsed)
        } catch (e: Exception) {
            return unavailable("网络错误：${e.message ?: e.javaClass.simpleName}", cachedText, log)
        } finally {
            conn?.disconnect()
        }
    }

    private fun unavailable(message: String, cachedText: String?, log: (String) -> Unit): CatalogFetchResult {
        log("目录拉取失败：$message（尝试回退缓存）")
        val cached = cachedText?.let { runCatching { ModelCatalog.parse(it) }.getOrNull() }
        return CatalogFetchResult.Unavailable(message, cached)
    }

    /**
     * 应用镜像前缀：`https://host/a/b` → `<mirror>/a/b`（mirror 去尾部斜杠）。
     * 对清单拉取与文件下载均生效。
     */
    fun applyMirror(url: String, mirrorPrefix: String?): String {
        val m = mirrorPrefix?.trim()?.takeIf { it.isNotEmpty() } ?: return url
        val idx = url.indexOf("://")
        if (idx < 0) return url
        val afterHostStart = idx + 3
        val pathStart = url.indexOf('/', afterHostStart)
        val path = if (pathStart < 0) "" else url.substring(pathStart + 1)
        return m.trimEnd('/') + "/" + path
    }

    private fun readIfExists(f: File): String? =
        if (f.isFile) runCatching { f.readText(StandardCharsets.UTF_8) }.getOrNull() else null

    private fun writeAtomic(f: File, text: String) {
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(text, StandardCharsets.UTF_8)
        if (f.exists()) f.delete()
        if (!tmp.renameTo(f)) {
            tmp.copyTo(f, overwrite = true)
            tmp.delete()
        }
    }
}
