package com.pocketorca.bot.core

import com.pocketorca.bot.core.memo.ActionIntent
import com.pocketorca.bot.core.memo.WriteIntent
import com.pocketorca.bot.core.skills.Skills
import com.pocketorca.bot.core.web.WebIntent
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * i18n Beta（1223）：英文触发词回归。
 * 中文档（english=false）不碰——golden 与既有单测已覆盖；这里只锁英文档行为。
 */
class I18nEnTriggerTest {
    @AfterTest fun reset() { AppLang.english = false }

    @Test fun writeIntentMatchesEnglishVerbs() {
        AppLang.english = true
        val w = WriteIntent.parse("Remember that my car is a black Tiguan")
        assertEquals("my car is a black Tiguan", w?.content)
        // 问句不写
        assertEquals(null, WriteIntent.parse("Remember, what color is my car?"))
        // 提醒类固定文案
        val r = WriteIntent.parse("Remind me to buy milk")
        assertTrue(r?.unsupported == true)
    }

    @Test fun webIntentHitsEnglish() {
        AppLang.english = true
        assertTrue(WebIntent.explicit("Search for the latest Fed decision"))
        assertTrue(WebIntent.timely("What is the latest news about Hikvision"))
        assertTrue(WebIntent.factLike("Who invented the telephone"))
        // 人称问句不联网
        assertTrue(!WebIntent.factLike("Who are you"))
        assertTrue(!WebIntent.hit("Translate this: the weather is nice today"))
    }

    @Test fun actionIntentMatchesEnglish() {
        AppLang.english = true
        // 时间问句（确定性短路）
        assertTrue(ActionIntent.isTimeQuestion("What time is it?"))
        assertTrue(ActionIntent.isTimeQuestion("what time is it"))
        // 便签读取（确定性短路）
        assertTrue(ActionIntent.isNoteRead("Show my notes"))
        // 算式（≥2 数字门控）
        assertTrue(ActionIntent.calc("Calculate 1280+360 times 0.8") != null)
    }

    @Test fun skillsTriggerOnEnglish() {
        AppLang.english = true
        val hits = Skills.matchAll("Search for the latest news about Nvidia")
        assertTrue(hits.any { it.id == "web_lookup" })
    }

    @Test fun resolveEnglishMatrix() {
        assertEquals(true, resolveEnglish(LANG_EN, false))
        assertEquals(false, resolveEnglish(LANG_ZH, true))
        assertEquals(true, resolveEnglish(LANG_SYSTEM, true))
        assertEquals(false, resolveEnglish(LANG_SYSTEM, false))
    }
}
