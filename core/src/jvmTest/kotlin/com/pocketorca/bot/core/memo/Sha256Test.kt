package com.pocketorca.bot.core.memo

import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals

/** common 侧 SHA-256 必须与 JDK MessageDigest 逐位一致（旧 MemoStore.sha256 用后者）。 */
class Sha256Test {

    private fun jdk(s: String): String {
        val d = MessageDigest.getInstance("SHA-256").digest(s.encodeToByteArray())
        val sb = StringBuilder()
        for (b in d) sb.append(String.format("%02x", b))
        return sb.toString()
    }

    @Test
    fun matchesJdkAcrossBlockBoundaries() {
        // 长度跨过 55/56/64/120 几个关键边界（padding 分支全打到）
        for (n in listOf(0, 1, 3, 55, 56, 63, 64, 65, 119, 120, 128, 1000)) {
            val s = "a".repeat(n)
            assertEquals(jdk(s), Sha256.hex(s), "len=$n")
        }
        val zh = "- [事实] 12-12 妈妈：生日 = 四月一号 (src:chat)\n设定.md 版本号\n"
        assertEquals(jdk(zh), Sha256.hex(zh))
        assertEquals(jdk(""), Sha256.hex(""))
    }
}
