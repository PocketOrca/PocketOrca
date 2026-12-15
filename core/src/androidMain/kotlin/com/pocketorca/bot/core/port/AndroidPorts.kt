package com.pocketorca.bot.core.port

import android.content.Context
import android.content.SharedPreferences
import java.io.File
import java.io.FileOutputStream

/**
 * Android 侧记忆文件层：`files/memo/`（与旧 LLM 侧同目录形态，但 bot 自有库不继承旧文件）。
 * 语义与 JVM [FileMemoFiles] 一致：缺失与读异常必须分得开。
 */
class AndroidMemoFiles(context: Context, dirName: String = MemoNames.DIR) : MemoFiles {

    private val dir: File = File(context.filesDir, dirName).apply { if (!exists()) mkdirs() }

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

/** Android 侧产物原文文件层（M2）：`files/artifacts/`，文件名=内容 hash。 */
class AndroidArtifactFiles(context: Context, dirName: String = "artifacts") : ArtifactFiles {

    private val dir: File = File(context.filesDir, dirName).apply { if (!exists()) mkdirs() }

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

/** Android 侧开关：SharedPreferences。 */
class PrefsFlagStore(private val prefs: SharedPreferences) : FlagStore {
    override fun getBool(key: String, def: Boolean): Boolean = try {
        prefs.getBoolean(key, def)
    } catch (t: Throwable) {
        def
    }

    override fun putBool(key: String, value: Boolean) {
        prefs.edit().putBoolean(key, value).apply()
    }
}
