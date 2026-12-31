package com.pocketorca.bot.core.memo

import com.pocketorca.bot.core.db.createJvmDb
import com.pocketorca.bot.core.port.FileMemoFiles
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * v0.1.1 #1 到期便签查询：dueNotes 只出 until>0 且 until<=now 的 note 行，
 * superseded/deleted/pending 一律不出现；无 until 的普通便签不进到期清单。
 */
class DueNotesTest {

    // 2026-12-30 12:00 CST（vc90 实测校正：旧值 1797681600000 实为 20:00，坑）
    private val now = 1798603200000L
    private val day = 86_400_000L
    private val tmp: File = createTempDir()
    private val store = FactStore(createJvmDb(), null) { now }

    @AfterTest
    fun cleanup() {
        tmp.deleteRecursively()
    }

    private fun addNote(text: String, until: Long = 0L): String =
        store.put(null, null, text, null, "note", "user", "", 1.0, 0L, now, until)

    @Test
    fun onlyExpiredNotesReturned() {
        val past = addNote("还冬天电费", until = now - day)      // 已过期
        val today = addNote("周五买牛奶", until = now)           // 到期日=今天
        val todayEnd = addNote("今天到期", until = now + 6 * 3600_000L) // vc90：今天末前都算到期
        val future = addNote("下周三交报告", until = now + 3 * day) // 未到期
        addNote("没有期限的便签")                                  // until=0
        addNote("已作废的过期便签", until = now - day)
        store.tombstone(store.noteRows(10).first { it.value == "已作废的过期便签" }.id)

        val rows = store.dueNotes(8)
        assertEquals(listOf("还冬天电费", "周五买牛奶", "今天到期"), rows.map { it.value })
        assertTrue(rows.all { it.kind == "note" && it.until > 0 && it.until <= now + day })
        assertEquals(past, rows[0].id) // until 升序：先过期的在前
    }

    @Test
    fun emptyWhenNothingDue() {
        addNote("下周三交报告", until = now + day)
        assertTrue(store.dueNotes(8).isEmpty())
        assertTrue(store.lastError().isEmpty())
    }
}
