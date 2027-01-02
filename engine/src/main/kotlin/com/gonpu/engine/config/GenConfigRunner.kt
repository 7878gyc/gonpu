package com.gonpu.engine.config

import java.io.File
import java.util.concurrent.TimeUnit

/** genconfig 调优任务参数（独立子进程，不占用 GTP 引擎进程）。 */
data class GenConfigRequest(
    val enginePath: String,
    val modelPath: String,
    val outputPath: String,
    val workDir: String,
    val env: Map<String, String> = emptyMap(),
    /** 性能调优时使用的 visits 数（越小越快）。 */
    val tuningVisits: Int = 30,
    /** 每模型缓存大约多少 GB（换算 nnCacheSizePowerOfTwo；手机默认 1GB）。 */
    val cacheGb: String = "1",
    val timeoutMs: Long = 600_000L,
)

sealed interface GenConfigResult {
    data class Success(val cfgPath: String, val logTail: String) : GenConfigResult
    data class Failed(val message: String, val logTail: String) : GenConfigResult
}

/**
 * genconfig 交互提示应答器（纯函数，便于单测）。
 *
 * 上游 `genconfig` 是交互式工具：按提示从 stdin 读一行。这里根据已输出的缓冲文本
 * 判断当前停在哪个提示，并给出预设答案（不依赖提示出现的固定顺序/次数）：
 *  - 规则 → chinese；单步限制/思考 → n；读秒默认；缓存 → cacheGb；
 *  - 调优 visits → tuningVisits；每步秒数/GPU 设备等 → 默认（空行）；
 *  - 覆盖确认/跳过调优 → y / n。
 */
object GenConfigPrompter {

    fun answer(buffer: String, tuningVisits: Int = 30, cacheGb: String = "1"): String? {
        val t = buffer.trimEnd()
        if (!t.endsWith(":") && !t.endsWith(")") && !t.endsWith("?")) return null
        return when {
            t.contains("What rules should KataGo use") && t.endsWith(":") -> "chinese"
            t.contains("Add a limit?") && t.endsWith(":") -> "n"
            t.contains("press enter to continue") && t.endsWith(")") -> ""
            t.contains("Enable pondering?") && t.endsWith(":") -> "n"
            (t.contains("Specify devices/GPUs") || t.contains("Specify devices")) && t.endsWith(":") -> ""
            t.contains("Specify a different max in GB") && t.endsWith(":") -> cacheGb
            t.contains("already exists, okay to overwrite") && (t.endsWith(":") || t.endsWith("?")) -> "y"
            t.contains("Skip performance tuning") && (t.endsWith(":") || t.endsWith("?")) -> "n"
            t.contains("Specify number of visits to use test/tune") && t.endsWith(":") ->
                tuningVisits.coerceIn(1, 1_000_000).toString()
            t.contains("Specify number of seconds/move") && t.endsWith(":") -> ""
            t.contains("Run this test?") && t.endsWith(":") -> "n"
            t.contains("KataGo should ponder") && t.endsWith(":") -> ""
            else -> null
        }
    }
}

/**
 * 调用引擎自带 `genconfig` 生成并调优 cfg（`libkatago.so genconfig -model ... -output ...`）。
 *
 * - 独立子进程：合并 stdout/stderr，字符级读取；遇到交互提示立即写答案（stdin 保持打开到进程退出）；
 * - 输出先写临时文件，成功并校验关键项后才原子替换到 [GenConfigRequest.outputPath]；
 * - 支持取消与超时（均会杀掉子进程并清理临时文件）；日志通过 [onLog] 逐行回调。
 */
object GenConfigRunner {

    fun run(
        req: GenConfigRequest,
        onLog: (String) -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ): GenConfigResult {
        val out = File(req.outputPath)
        out.parentFile?.mkdirs()
        val tmpOut = File(out.parentFile, out.name + ".tmp")
        if (tmpOut.exists()) tmpOut.delete()

        val logLines = ArrayDeque<String>()
        val logLock = Any()
        fun emit(line: String) {
            synchronized(logLock) {
                logLines.addLast(line)
                while (logLines.size > 400) logLines.removeFirst()
            }
            runCatching { onLog(line) }
        }

        val cmd = listOf(
            req.enginePath, "genconfig",
            "-model", req.modelPath,
            "-output", tmpOut.absolutePath,
        )
        val pb = ProcessBuilder(cmd)
            .directory(File(req.workDir))
            .redirectErrorStream(true)
        if (req.env.isNotEmpty()) pb.environment().putAll(req.env)
        val proc = try {
            pb.start()
        } catch (e: Exception) {
            return GenConfigResult.Failed("无法启动 genconfig：${e.message}", "")
        }

        val writer = runCatching { proc.outputStream.bufferedWriter(Charsets.UTF_8) }.getOrNull()
        val reader = Thread({
            try {
                proc.inputStream.bufferedReader(Charsets.UTF_8).use { r ->
                    val buf = CharArray(1024)
                    val promptBuf = StringBuilder()
                    val lineBuf = StringBuilder()
                    while (true) {
                        val n = r.read(buf)
                        if (n < 0) break
                        for (i in 0 until n) {
                            val ch = buf[i]
                            if (ch == '\n') {
                                val line = lineBuf.toString()
                                lineBuf.setLength(0)
                                if (line.isNotEmpty()) emit(line)
                            } else if (ch != '\r') {
                                lineBuf.append(ch)
                            }
                            if (promptBuf.length < 4000) promptBuf.append(ch)
                            val ans = GenConfigPrompter.answer(promptBuf.toString(), req.tuningVisits, req.cacheGb)
                            if (ans != null) {
                                promptBuf.setLength(0)
                                if (writer != null) {
                                    try {
                                        writer.write(ans)
                                        writer.write("\n")
                                        writer.flush()
                                    } catch (_: Exception) {
                                    }
                                }
                                emit("[reply] " + if (ans.isEmpty()) "<enter>" else ans)
                            }
                        }
                    }
                    if (lineBuf.isNotEmpty()) emit(lineBuf.toString())
                }
            } catch (_: Exception) {
            }
        }, "genconfig-reader").also {
            it.isDaemon = true
            it.start()
        }

        val deadline = System.currentTimeMillis() + req.timeoutMs
        var cancelled = false
        var timedOut = false
        while (proc.isAlive) {
            if (isCancelled()) {
                cancelled = true
                runCatching { proc.destroy() }
                break
            }
            if (System.currentTimeMillis() > deadline) {
                timedOut = true
                runCatching { proc.destroyForcibly() }
                break
            }
            try {
                Thread.sleep(100L)
            } catch (_: InterruptedException) {
                runCatching { proc.destroyForcibly() }
                cancelled = true
                break
            }
        }
        runCatching { proc.waitFor(3, TimeUnit.SECONDS) }
        reader.join(500L)
        runCatching { writer?.close() }
        val code = runCatching { proc.exitValue() }.getOrDefault(-1)
        val tail = synchronized(logLock) { logLines.joinToString("\n") }

        if (cancelled) {
            runCatching { tmpOut.delete() }
            return GenConfigResult.Failed("已取消调优", tail)
        }
        if (timedOut) {
            runCatching { tmpOut.delete() }
            return GenConfigResult.Failed("调优超时（${req.timeoutMs / 1000}s）", tail)
        }
        if (code != 0) {
            runCatching { tmpOut.delete() }
            return GenConfigResult.Failed("genconfig 退出码 $code", tail)
        }
        if (!tmpOut.isFile || tmpOut.length() < 200) {
            runCatching { tmpOut.delete() }
            return GenConfigResult.Failed("genconfig 未生成有效配置文件", tail)
        }
        val text = runCatching { tmpOut.readText() }.getOrDefault("")
        if (!configLooksValid(text)) {
            runCatching { tmpOut.delete() }
            return GenConfigResult.Failed("生成的 cfg 缺少关键项（numSearchThreads / nnCacheSizePowerOfTwo）", tail)
        }
        if (out.exists()) out.delete()
        if (!tmpOut.renameTo(out)) {
            runCatching { tmpOut.copyTo(out, overwrite = true); tmpOut.delete() }
        }
        return GenConfigResult.Success(out.absolutePath, tail)
    }

    /** 校验 cfg 中至少包含有效的 numSearchThreads 与 nnCacheSizePowerOfTwo。 */
    fun configLooksValid(text: String): Boolean {
        fun hasKey(key: String): Boolean = text.lineSequence().any { raw ->
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) return@any false
            if (!line.startsWith(key)) return@any false
            line.substring(key.length).trimStart().startsWith("=")
        }
        return hasKey("numSearchThreads") && hasKey("nnCacheSizePowerOfTwo")
    }
}
