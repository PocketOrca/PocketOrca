package com.pocketorca.bot.core.port

import java.io.File
import java.io.FileOutputStream

/**
 * JVM 侧记忆文件层（测试/桌面）：一个目录 + 逻辑名。
 * 语义对齐旧 android 侧：写前不需备份（备份在 MemoStore.writeAtomic 里做），rename 覆盖前须先删目标。
 */
class FileMemoFiles(private val dir: File) : MemoFiles {

    init {
        if (!dir.exists()) dir.mkdirs()
    }

    private fun f(name: String) = File(dir, name)

    override fun exists(name: String): Boolean = f(name).exists()

    override fun length(name: String): Long = f(name).length()

    override fun read(name: String): ReadOut {
        val file = f(name)
        if (!file.exists()) return ReadOut(ReadStatus.MISSING)
        return try {
            ReadOut(ReadStatus.OK, file.readBytes())
        } catch (t: Throwable) {
            ReadOut(ReadStatus.ERROR)
        }
    }

    override fun write(name: String, bytes: ByteArray, sync: Boolean): Boolean = try {
        val file = f(name)
        file.parentFile?.let { if (!it.exists()) it.mkdirs() }
        FileOutputStream(file).use { out ->
            out.write(bytes)
            out.flush()
            if (sync) out.fd.sync()
        }
        true
    } catch (t: Throwable) {
        false
    }

    override fun delete(name: String): Boolean = try {
        val file = f(name)
        !file.exists() || file.delete()
    } catch (t: Throwable) {
        false
    }

    override fun rename(from: String, to: String): Boolean = try {
        f(from).renameTo(f(to))
    } catch (t: Throwable) {
        false
    }
}

/** JVM 侧产物原文文件层（M2）：一个目录 + 内容寻址文件名。 */
class FileArtifactFiles(private val dir: File) : ArtifactFiles {

    init {
        if (!dir.exists()) dir.mkdirs()
    }

    private fun f(name: String) = File(dir, name)

    override fun exists(name: String): Boolean = f(name).exists()

    override fun write(name: String, text: String): Boolean = try {
        val file = f(name)
        file.parentFile?.let { if (!it.exists()) it.mkdirs() }
        FileOutputStream(file).use { out ->
            out.write(text.encodeToByteArray())
            out.flush()
            out.fd.sync()
        }
        true
    } catch (t: Throwable) {
        false
    }

    override fun read(name: String): ReadOut {
        val file = f(name)
        if (!file.exists()) return ReadOut(ReadStatus.MISSING)
        return try {
            ReadOut(ReadStatus.OK, file.readBytes())
        } catch (t: Throwable) {
            ReadOut(ReadStatus.ERROR)
        }
    }

    override fun delete(name: String): Boolean = try {
        val file = f(name)
        !file.exists() || file.delete()
    } catch (t: Throwable) {
        false
    }
}

/** JVM 侧开关（内存态）。默认值语义由调用方（MemoStore.flag）决定。 */
class MapFlagStore(initial: Map<String, Boolean> = emptyMap()) : FlagStore {
    private val map = HashMap<String, Boolean>(initial)

    override fun getBool(key: String, def: Boolean): Boolean = map[key] ?: def

    override fun putBool(key: String, value: Boolean) {
        map[key] = value
    }
}
