package com.pocketorca.bot.core.db

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 四门禁之一：常量 md5 对账（DDL）。
 *
 * 期望值由旧 LLM 侧源码 `rag/ChatStore.java` 的 createAll/createSeg/createFacts
 * 九条 execSQL 语句原样抽取后算得（142268e9…）——改一字即红。
 * S0 与抽取 prompt 的 md5 分别由 InjectGoldenTest.s0Md5 / ExtractGoldenTest.sysMd5 守。
 */
class DdlConstantTest {

    @Test
    fun ddlMatchesLegacyByteForByte() {
        assertEquals(9, BotDdl.MIGRATIONS.size, "DDL 语句条数与旧侧不一致")
        val md5 = java.security.MessageDigest.getInstance("MD5")
            .digest(BotDdl.MIGRATIONS.joinToString("\n").toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        assertEquals("142268e98ac02b5189f91ed01713b82b", md5, "DDL 常量 md5 对账失败")
    }
}
