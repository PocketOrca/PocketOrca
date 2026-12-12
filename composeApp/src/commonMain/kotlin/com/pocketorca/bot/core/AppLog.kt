package com.pocketorca.bot.core

/**
 * 诊断埋点（纯内存环形缓冲，无 IO、无平台依赖）。
 * 崩溃时由 UncaughtExceptionHandler 读取 dump() 附到崩溃报告里，用于定位"闪退前走到哪一步"。
 */
object AppLog {
    private const val CAPACITY = 80
    private val buf = ArrayDeque<String>()

    fun mark(tag: String) {
        synchronized(buf) {
            buf.addLast("$tag")
            while (buf.size > CAPACITY) buf.removeFirst()
        }
    }

    fun dump(): String = synchronized(buf) { buf.joinToString("\n") }

    fun clear() = synchronized(buf) { buf.clear() }
}
