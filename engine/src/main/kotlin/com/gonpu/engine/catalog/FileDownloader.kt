package com.gonpu.engine.catalog

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * 文件下载器（PRD §5.2.3）：HTTP Range 断点续传、进度/速度回调、取消支持、
 * 大小/sha256/魔数校验、`.part` 临时文件 + 成功后原子改名。
 *
 * 多 URL（主源 + 镜像）按顺序尝试；换源后若 `.part` 与新源不匹配，
 * 由大小/校验失败自然暴露，或服务器不支持 Range 时重开全量。
 */
data class DownloadRequest(
    val urls: List<String>,
    val destFile: File,
    val expectedSize: Long,
    val sha256: String?,
    /** 校验文件头魔数（.gz → 1f 8b，其他 → ELF）。清单可信时开启。 */
    val validateMagic: Boolean = true,
    val connectTimeoutMs: Int = 15_000,
    val readTimeoutMs: Int = 30_000,
)

sealed class DownloadResult {
    data class Done(val bytes: Long) : DownloadResult()
    data class Failed(val message: String) : DownloadResult()
    data object Cancelled : DownloadResult()
}

data class DownloadProgress(
    val doneBytes: Long,
    val totalBytes: Long,
    /** 字节/秒（本次连接内的平滑值）。 */
    val speedBps: Long,
)

object FileDownloader {

    private val MAGIC_GZIP = byteArrayOf(0x1f, 0x1b.toByte())
    private val MAGIC_ELF = byteArrayOf(0x7f, 0x45, 0x4c, 0x46) // \x7fELF

    /**
     * 下载到 [DownloadRequest.destFile]。写入 `destFile + ".part"`，完成后校验并原子改名。
     * 取消时保留 `.part` 供下次续传。
     */
    fun download(
        request: DownloadRequest,
        progress: (DownloadProgress) -> Unit = {},
        isCancelled: () -> Boolean = { false },
        onLog: ((String) -> Unit)? = null,
    ): DownloadResult {
        if (request.urls.isEmpty()) return DownloadResult.Failed("没有可用下载地址")
        val part = File(request.destFile.parentFile, request.destFile.name + ".part")
        part.parentFile?.mkdirs()
        var lastError = "无地址"
        for (url in request.urls) {
            if (isCancelled()) return DownloadResult.Cancelled
            when (val r = tryUrl(url, request, part, progress, isCancelled, onLog)) {
                is DownloadResult.Done -> return r
                is DownloadResult.Cancelled -> return r
                is DownloadResult.Failed -> {
                    lastError = r.message
                    onLog?.invoke("下载失败: ${r.message}，尝试下一地址")
                }
            }
        }
        return DownloadResult.Failed(lastError)
    }

    private fun tryUrl(
        url: String,
        request: DownloadRequest,
        part: File,
        progress: (DownloadProgress) -> Unit,
        isCancelled: () -> Boolean,
        onLog: ((String) -> Unit)?,
    ): DownloadResult {
        var conn: HttpURLConnection? = null
        var raf: RandomAccessFile? = null
        try {
            val c = URL(url).openConnection() as HttpURLConnection
            conn = c
            c.connectTimeout = request.connectTimeoutMs
            c.readTimeout = request.readTimeoutMs
            c.instanceFollowRedirects = true
            val existing = if (part.isFile) part.length() else 0L
            val wantResume = existing in 1 until request.expectedSize
            if (wantResume) c.setRequestProperty("Range", "bytes=$existing-")
            val code = c.responseCode
            if (code !in 200..299) return DownloadResult.Failed("HTTP $code")
            val canResume = wantResume && code == 206
            val startOffset = if (canResume) existing else 0L

            raf = RandomAccessFile(part, "rw")
            if (canResume) raf.seek(startOffset) else raf.setLength(0)

            var done = startOffset
            val startAt = System.currentTimeMillis()
            var lastTickAt = startAt
            var lastTickBytes = done
            var speed = 0L
            val buf = ByteArray(64 shl 10)
            c.inputStream.use { input ->
                while (true) {
                    if (isCancelled()) return DownloadResult.Cancelled
                    val n = input.read(buf)
                    if (n < 0) break
                    raf.write(buf, 0, n)
                    done += n
                    val now = System.currentTimeMillis()
                    if (now - lastTickAt >= 500) {
                        speed = ((done - lastTickBytes) * 1000L) / (now - lastTickAt).coerceAtLeast(1)
                        lastTickAt = now
                        lastTickBytes = done
                        progress(DownloadProgress(done, request.expectedSize, speed))
                    }
                }
            }
            progress(DownloadProgress(done, request.expectedSize, speed))
            raf.close()
            raf = null
            if (isCancelled()) return DownloadResult.Cancelled
            if (done != request.expectedSize) {
                return DownloadResult.Failed("大小不符：得到 $done，期望 ${request.expectedSize}")
            }
            validate(part, request)?.let { return DownloadResult.Failed(it) }
            if (request.destFile.exists()) request.destFile.delete()
            if (!part.renameTo(request.destFile)) {
                part.copyTo(request.destFile, overwrite = true)
                part.delete()
            }
            val secs = (System.currentTimeMillis() - startAt) / 1000.0
            onLog?.invoke("下载完成 ${request.destFile.name}（$done 字节，%.1fs）".format(secs))
            return DownloadResult.Done(done)
        } catch (e: IOException) {
            return DownloadResult.Failed("IO 错误：${e.message ?: e.javaClass.simpleName}")
        } catch (e: Exception) {
            return DownloadResult.Failed("下载错误：${e.message ?: e.javaClass.simpleName}")
        } finally {
            runCatching { raf?.close() }
            conn?.disconnect()
        }
    }

    /** 校验大小/魔数/sha256；返回 null 表示通过。 */
    fun validate(file: File, request: DownloadRequest): String? {
        if (!file.isFile) return "文件不存在"
        val len = file.length()
        if (len != request.expectedSize) return "大小不符：$len != ${request.expectedSize}"
        if (request.validateMagic) {
            // 按目标文件名判断魔数（下载中文件名带 .part 后缀）
            val magic = if (request.destFile.name.endsWith(".gz")) MAGIC_GZIP else MAGIC_ELF
            val head = ByteArray(magic.size)
            var got = 0
            file.inputStream().use { i ->
                while (got < head.size) {
                    val n = i.read(head, got, head.size - got)
                    if (n < 0) break
                    got += n
                }
            }
            if (got < magic.size || !head.contentEquals(magic)) {
                return "文件头不符（期望 ${if (request.destFile.name.endsWith(".gz")) "gzip" else "ELF"}）"
            }
        }
        request.sha256?.let { expected ->
            val actual = sha256Hex(file)
            if (!actual.equals(expected, ignoreCase = true)) return "sha256 不符"
        }
        return null
    }

    fun sha256Hex(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
