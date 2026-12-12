package com.pocketorca.bot.core.memo

import com.pocketorca.bot.core.json.JArr
import com.pocketorca.bot.core.json.JObj
import com.pocketorca.bot.core.memo.GoldenSupport.bool
import com.pocketorca.bot.core.memo.GoldenSupport.int
import com.pocketorca.bot.core.memo.GoldenSupport.md5
import com.pocketorca.bot.core.memo.GoldenSupport.strOrNull
import com.pocketorca.bot.core.memo.GoldenSupport.stringListOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 端到端块字节对拍：拿旧端口（MemoPort→MemoStore→FactStore）跑出的 5 例 golden，
 * 用「注入输入的落盘快照」重放 InjectLogic+MemoLogic，比对块文本与最终 messages 字符串。
 *
 * 诚实边界：Recall/FactStore 尚未平移，hits/resident 是旧实现算好后落盘的输入；
 * 这里证明的是注入链（S0 放置 → 块组装 → 块放置）的字节等价。
 */
class InjectE2EGoldenTest {

    private val cases = listOf("hit_resident", "no_hit", "inject_off", "facts_off", "empty_setting")

    @Test
    fun replaysLegacyInjectionByteForByte() {
        for (name in cases) {
            val text = requireNotNull(javaClass.getResourceAsStream("/golden/e2e/$name.json")) {
                "缺少 golden/e2e/$name.json，先跑 tools/golden/record.sh"
            }.bufferedReader().use { it.readText() }
            val o = Json.parseToJsonElement(text).jsonObject
            val s0 = o.strOrNull("s0")!!
            val query = o.strOrNull("query")!!
            val expectedMsgs = o.strOrNull("messagesStr")!!
            val expectedBlock = o.strOrNull("block")!!
            val injectOn = o["injectOn"]!!.jsonPrimitive.content.toBoolean()

            val msgs = JArr().put(JObj().put("role", "user").put("content", query))

            if (!injectOn) {
                InjectLogic.removeAll(msgs, s0, null)
            } else {
                InjectLogic.ensureSystem(msgs, s0, null)
                if (expectedBlock.isNotEmpty()) {
                    val built = MemoLogic.build(
                        o.strOrNull("settingTrimmed"),
                        null,
                        o.stringListOrNull("resident"),
                        o.stringListOrNull("hits"),
                        (o["ver"] ?: return).jsonPrimitive.content.toInt(),
                        o.strOrNull("today"),
                    )
                    assertEquals(expectedBlock, built.text, "$name 块文本不一致")
                    InjectLogic.ensureBlock(msgs, built.text)
                } else {
                    InjectLogic.removeBlock(msgs)
                }
            }

            assertEquals(expectedMsgs, msgs.toString(), "$name messages 不一致")
            assertEquals(o.strOrNull("messagesMd5"), md5(msgs.toString()), "$name messagesMd5 不一致")
        }
    }
}
