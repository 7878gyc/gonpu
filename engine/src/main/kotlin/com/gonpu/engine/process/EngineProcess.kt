package com.gonpu.engine.process

import java.io.File
import java.io.IOException

/**
 * 真实引擎进程：`libkatago.so gtp -model ... -config ...`。
 *
 * - stdout / stderr 各一个专用 daemon 读线程，持续消费直到 EOF（防 64KB 管道写满死锁）；
 * - stdin 写入加锁串行化，每行 `\n` 结尾并 flush；
 * - 单行上限 [MAX_LINE_LENGTH]，超长截断（防异常行撑爆内存）；
 * - 退出码在 stdout reader 结束（最多等 500ms）后上报一次。
 */
class EngineProcess(
    private val command: List<String>,
    private val workDir: File,
    private val env: Map<String, String> = emptyMap(),
    onStderrLine: (String) -> Unit = {},
) : ProcessEndpoint {

    @Volatile
    private var stderrHandler: (String) -> Unit = onStderrLine

    private val writeLock = Any()
    private var process: Process? = null
    private var stdoutThread: Thread? = null
    private var stderrThread: Thread? = null
    private var waiterThread: Thread? = null

    @Volatile
    private var stdoutHandler: ((String) -> Unit)? = null

    @Volatile
    private var exitHandler: ((Int) -> Unit)? = null

    @Volatile
    private var exitCode: Int? = null

    override val pid: Long
        get() = process?.let { pidOf(it) } ?: -1L

    /**
     * 取子进程 pid。Android 的 java.lang.Process 没有 Java 9 的 pid() 方法
     * （直接调用会 NoSuchMethodError，且 Error 不受 catch(Exception) 保护），
     * 这里改用反射尝试；取不到返回 -1（UI 显示「—」，不影响功能）。
     */
    private fun pidOf(p: Process): Long {
        try {
            val m = p.javaClass.getMethod("pid")
            (m.invoke(p) as? Number)?.let { return it.toLong() }
        } catch (_: Throwable) {
        }
        try {
            val f = p.javaClass.getDeclaredField("pid")
            f.isAccessible = true
            (f.get(p) as? Number)?.let { return it.toLong() }
        } catch (_: Throwable) {
        }
        return -1L
    }

    override val isAlive: Boolean
        get() = process?.let { runCatching { it.isAlive }.getOrDefault(false) } ?: false

    /**
     * 启动进程并开始读取管道。失败抛 [IOException]（不存在的可执行文件、无权限、cwd 不存在等），
     * 由调用方（EngineFacade）归因为 SPAWN_FAILED。
     */
    @Throws(IOException::class)
    fun start() {
        check(process == null) { "EngineProcess already started" }
        val pb = ProcessBuilder(command)
            .directory(workDir)
            .redirectErrorStream(false)
        if (env.isNotEmpty()) pb.environment().putAll(env)
        val p = pb.start()
        process = p

        stdoutThread = Thread({ pumpStdout(p) }, "engine-stdout").also {
            it.isDaemon = true
            it.start()
        }
        stderrThread = Thread({ pumpStderr(p) }, "engine-stderr").also {
            it.isDaemon = true
            it.start()
        }
        waiterThread = Thread({
            val code = try {
                p.waitFor()
            } catch (_: InterruptedException) {
                -1
            }
            // 给 stdout reader 一点时间把剩余行交付出去，再上报退出
            val reader = stdoutThread
            if (reader != null) {
                try {
                    reader.join(500L)
                } catch (_: InterruptedException) {
                }
            }
            reportExit(code)
        }, "engine-waiter").also {
            it.isDaemon = true
            it.start()
        }
    }

    private fun pumpStdout(p: Process) {
        try {
            p.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                while (true) {
                    val raw = reader.readLine() ?: break
                    val line = if (raw.length > MAX_LINE_LENGTH) raw.substring(0, MAX_LINE_LENGTH) else raw
                    val handler = stdoutHandler
                    if (handler != null) {
                        try {
                            handler(line)
                        } catch (t: Throwable) {
                            // 回调异常不能杀死读线程（否则 stdout 无人消费，引擎会被管道写满卡死）
                            runCatching { System.err.println("[GoNPU] stdout handler error: $t") }
                        }
                    }
                }
            }
        } catch (_: Exception) {
            // 进程退出/流关闭：交给 waiter 线程上报退出
        }
    }

    private fun pumpStderr(p: Process) {
        try {
            p.errorStream.bufferedReader(Charsets.UTF_8).use { reader ->
                while (true) {
                    val raw = reader.readLine() ?: break
                    val line = if (raw.length > MAX_LINE_LENGTH) raw.substring(0, MAX_LINE_LENGTH) else raw
                    try {
                        stderrHandler(line)
                    } catch (_: Exception) {
                        // 消费者异常不能中断读取
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun reportExit(code: Int) {
        if (exitCode != null) return
        exitCode = code
        exitHandler?.invoke(code)
    }

    override fun writeLine(line: String): Boolean {
        if (line.indexOf('\n') >= 0 || line.indexOf('\r') >= 0) return false
        val p = process ?: return false
        return synchronized(writeLock) {
            try {
                p.outputStream.write((line + "\n").toByteArray(Charsets.UTF_8))
                p.outputStream.flush()
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    override fun writeBlankLine(): Boolean {
        val p = process ?: return false
        return synchronized(writeLock) {
            try {
                p.outputStream.write('\n'.code)
                p.outputStream.flush()
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    override fun destroyForcibly() {
        try {
            process?.destroyForcibly()
        } catch (_: Exception) {
        }
    }

    override fun setLineListener(onStdout: (String) -> Unit, onExit: (Int) -> Unit) {
        stdoutHandler = onStdout
        exitHandler = onExit
        // 若进程在注册之前就已退出，立即补发退出事件
        exitCode?.let { onExit(it) }
    }

    override fun setStderrListener(onStderr: (String) -> Unit) {
        stderrHandler = onStderr
    }

    companion object {
        const val MAX_LINE_LENGTH = 256 * 1024
    }
}
