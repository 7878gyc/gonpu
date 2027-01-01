package com.gonpu.engine.testing

import com.gonpu.engine.process.ProcessEndpoint
import java.util.Collections

/**
 * 可脚本化的假引擎端点：同步投递 stdout 行/退出事件，用来在 JVM 单测里驱动
 * GtpSession 与 EngineFacade，而不需要真实进程。
 */
class FakeEndpoint(val pidValue: Long = 4242L) : ProcessEndpoint {

    @Volatile
    var alive: Boolean = true

    @Volatile
    var failWrites: Boolean = false

    private var onStdout: ((String) -> Unit)? = null
    private var onExit: ((Int) -> Unit)? = null
    private var onStderr: ((String) -> Unit)? = null

    val written: MutableList<String> = Collections.synchronizedList(mutableListOf())

    /** 收到一行命令时触发（在调用 writeLine 的线程上同步执行）。 */
    var onCommand: (String, FakeEndpoint) -> Unit = { _, _ -> }

    /** 收到空行（取消流）时触发。 */
    var onBlank: (FakeEndpoint) -> Unit = { }

    override val isAlive: Boolean get() = alive
    override val pid: Long get() = pidValue

    override fun writeLine(line: String): Boolean {
        if (!alive || failWrites) return false
        written.add(line)
        onCommand(line, this)
        return true
    }

    override fun writeBlankLine(): Boolean {
        if (!alive || failWrites) return false
        written.add("")
        onBlank(this)
        return true
    }

    override fun destroyForcibly() {
        if (alive) {
            alive = false
            onExit?.invoke(137)
        }
    }

    override fun setLineListener(onStdout: (String) -> Unit, onExit: (Int) -> Unit) {
        this.onStdout = onStdout
        this.onExit = onExit
    }

    override fun setStderrListener(onStderr: (String) -> Unit) {
        this.onStderr = onStderr
    }

    fun emit(vararg lines: String) {
        lines.forEach { onStdout?.invoke(it) }
    }

    fun emitLine(line: String) {
        onStdout?.invoke(line)
    }

    fun emitBlank() {
        onStdout?.invoke("")
    }

    fun stderrLine(line: String) {
        onStderr?.invoke(line)
    }

    /** 模拟进程崩溃（退出码默认 139 即 SIGSEGV 的 shell 约定值）。 */
    fun crash(code: Int = 139) {
        if (alive) {
            alive = false
            onExit?.invoke(code)
        }
    }
}
