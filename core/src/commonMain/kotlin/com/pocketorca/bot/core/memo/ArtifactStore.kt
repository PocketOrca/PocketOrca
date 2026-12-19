package com.pocketorca.bot.core.memo

import com.pocketorca.bot.core.db.Db
import com.pocketorca.bot.core.db.Row
import com.pocketorca.bot.core.port.ArtifactFiles
import com.pocketorca.bot.core.port.ReadOut
import com.pocketorca.bot.core.port.ReadStatus
import kotlinx.datetime.Clock

/**
 * M2（MEMORY-v2-1215）：产物层——内容寻址原文 + artifact 表索引。
 *
 * · 原文落文件（由平台层注入 [ArtifactFiles]，commonMain 只持接口）：文件名=内容 sha256（`<hash>.md`），
 *   同一内容重复保存只写一次文件；DB 行记录 id/title/kind/hash/path/cid/ts。
 * · 写库成功才算保存成功；文件已新写但 insert 失败 → 删文件，零残留。
 * · 确定性闭环：save 成功自动写一条 fact（ent=标题主题词, pred=产物, val=title, src_ref=artifact:<id>），
 *   模型不用记得再调 remember。
 */
class ArtifactStore(
    private val db: Db,
    private val files: ArtifactFiles?,
    private val facts: FactStore? = null,
    private val cid: () -> String = { "" },
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {

    class Item {
        var id: Long = 0L
        var hash: String = ""
        var kind: String = "doc"
        var title: String = ""
        var path: String = ""
        var cid: String = ""
        var msgId: Long = 0L
        var ts: Long = 0L
        var sensitivity: String = "local-only"
    }

    private var lastError: String = ""

    fun lastError(): String = lastError

    private fun msg(t: Throwable): String = t.message ?: t.toString()

    /* ---------------- 写 ---------------- */

    /**
     * 保存产物。成功返回 Item；失败 null 并置 lastError。
     * 文件层失败或 DB 失败都不得留残留（文件+行都不留）。
     */
    fun save(titleRaw: String?, kindRaw: String?, content: String?): Item? {
        val title = (titleRaw ?: "").trim()
        val text = content ?: ""
        if (title.isEmpty()) {
            lastError = "标题为空"
            return null
        }
        if (text.isEmpty()) {
            lastError = "内容为空"
            return null
        }
        if (files == null) {
            lastError = "文件层不可用"
            return null
        }
        val kind = kindRaw?.trim().orEmpty().ifEmpty { "doc" }
        val hash = Sha256.hex(text)
        // vc60：同标题同内容的重复保存 → 返回旧件（幂等），不再插一条重复行
        val dup = try {
            db.query("SELECT $COLS FROM artifact WHERE hash=? AND title=? ORDER BY id LIMIT 1", listOf(hash, title)) { item(it) }.firstOrNull()
        } catch (_: Throwable) {
            null
        }
        if (dup != null) {
            lastError = ""
            return dup
        }
        val path = "$hash.md"
        var createdFile = false
        if (!files.exists(path)) {
            val ok = try {
                files.write(path, text)
            } catch (t: Throwable) {
                false
            }
            if (!ok) {
                // 半截文件也要清掉（零残留）
                try {
                    files.delete(path)
                } catch (_: Throwable) {
                }
                lastError = "原文写入失败"
                return null
            }
            createdFile = true
        }
        val n = now()
        val item = Item().apply {
            this.hash = hash
            this.kind = kind
            this.title = title
            this.path = path
            this.cid = cid()
            this.ts = n
        }
        val id = try {
            db.insert(
                "artifact",
                listOf("hash", "kind", "title", "path", "cid", "msg_id", "ts"),
                listOf(hash, kind, title, path, item.cid, 0L, n),
                com.pocketorca.bot.core.db.Conflict.NONE,
            )
        } catch (t: Throwable) {
            if (createdFile) {
                try {
                    files.delete(path)
                } catch (_: Throwable) {
                }
            }
            lastError = "索引写入失败: " + msg(t)
            return null
        }
        if (id <= 0) {
            if (createdFile) {
                try {
                    files.delete(path)
                } catch (_: Throwable) {
                }
            }
            lastError = "索引写入失败"
            return null
        }
        item.id = id
        // 确定性闭环：无脑补一条 fact，指向 artifact:<id>
        try {
            facts?.put(
                entRaw = Norm.entity(title),
                predRaw = "产物",
                valRaw = title,
                alias = title,
                kind = "fact",
                src = "tool",
                srcRef = "artifact:$id",
                trust = 0.9,
                ts = 0L,
                nowMs = n,
            )
        } catch (_: Throwable) {
        }
        lastError = ""
        return item
    }

    /* ---------------- 查 ---------------- */

    fun byId(id: Long): Item? = try {
        db.query("SELECT $COLS FROM artifact WHERE id=? LIMIT 1", listOf(id)) { item(it) }.firstOrNull()
    } catch (t: Throwable) {
        lastError = "产物查询失败: " + msg(t)
        null
    }

    /** 列出产物（最近在前）；query 非空按标题关键词 LIKE 过滤。 */
    fun list(query: String?, max: Int = LIST_MAX): List<Item> {
        val lim = if (max <= 0) LIST_MAX else minOf(max, 100)
        val q = Norm.text(query)
        return try {
            if (q.isEmpty()) {
                db.query(
                    "SELECT $COLS FROM artifact ORDER BY ts DESC, id DESC LIMIT $lim",
                    emptyList(),
                ) { item(it) }
            } else {
                db.query(
                    "SELECT $COLS FROM artifact WHERE title LIKE ? ORDER BY ts DESC, id DESC LIMIT $lim",
                    listOf("%$q%"),
                ) { item(it) }
            }
        } catch (t: Throwable) {
            lastError = "产物列表失败: " + msg(t)
            emptyList()
        }
    }

    /** 读取原文（内容寻址）；返回 [ReadOut] 区分缺失/读异常。 */
    fun readFull(item: Item): ReadOut {
        val f = files ?: return ReadOut(ReadStatus.ERROR)
        return try {
            f.read(item.path)
        } catch (t: Throwable) {
            ReadOut(ReadStatus.ERROR)
        }
    }

    private fun item(c: Row): Item {
        val i = Item()
        i.id = c.long(0)
        i.hash = c.str(1)
        i.kind = c.str(2)
        i.title = c.str(3)
        i.path = c.str(4)
        i.cid = c.str(5)
        i.msgId = c.long(6)
        i.ts = c.long(7)
        i.sensitivity = c.str(8).ifEmpty { "local-only" }
        return i
    }

    companion object {
        /** read_artifact 一次最多返回的字数（超了给 offset 续读）。 */
        const val MAX_READ_CHARS = 1600
        const val LIST_MAX = 30
        private const val COLS = "id,hash,kind,title,path,cid,msg_id,ts,sensitivity"
    }
}
