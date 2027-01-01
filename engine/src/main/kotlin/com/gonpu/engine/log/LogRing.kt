package com.gonpu.engine.log

enum class LogSource { ENGINE_STDERR, ENGINE_STDOUT, APP, GTP }

enum class LogLevel { ERROR, WARN, INFO }

data class LogEntry(
    val atMs: Long,
    val source: LogSource,
    val level: LogLevel,
    val text: String,
)

/**
 * 固定容量的环形日志缓冲：满则覆盖最旧并计数，供 UI/诊断页读取快照。
 * 写入永不阻塞调用方（读线程依赖这一点，防止反压管道）。
 */
class LogRing(
    private val capacity: Int = 2000,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()
    private val buf = ArrayDeque<LogEntry>(capacity.coerceAtLeast(1))
    private var dropped = 0

    fun add(source: LogSource, level: LogLevel, text: String) {
        val entry = LogEntry(clock(), source, level, text.take(4096))
        synchronized(lock) {
            if (buf.size >= capacity) {
                buf.removeFirst()
                dropped++
            }
            buf.addLast(entry)
        }
    }

    fun snapshot(): List<LogEntry> = synchronized(lock) { buf.toList() }

    fun clear() = synchronized(lock) { buf.clear(); dropped = 0 }

    val droppedCount: Int get() = synchronized(lock) { dropped }

    companion object {
        /** 粗略按文本判断 stderr 行的级别（不依赖引擎日志级别配置）。 */
        fun classifyLevel(line: String): LogLevel {
            val l = line.lowercase()
            return when {
                l.contains("error") || l.contains("fatal") || l.contains("exception") ||
                    l.contains("failed") || l.contains("abort") -> LogLevel.ERROR
                l.contains("warn") -> LogLevel.WARN
                else -> LogLevel.INFO
            }
        }
    }
}
