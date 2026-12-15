package com.pocketorca.bot.core.db

/** 建表 DDL：与 LLM 侧 ChatStore.createAll/createFacts 逐字节一致（常量 md5 门禁用本表比对）。
 *  P0-1/1b（1214 FIXPLAN §1.2）：v2 起 bot 侧 facts 唯一索引按 kind 分流（V2 迁移），
 *  不再与 LLM 侧逐字节一致——偏差记 docs/BC-3c-CHATSTORE.md，对拍只到 v1。 */
object BotDdl {
    const val VERSION = 3L

    val MIGRATIONS: List<String> = listOf(
        "CREATE TABLE IF NOT EXISTS msg(" +
            "id INTEGER PRIMARY KEY AUTOINCREMENT," +
            "cid TEXT NOT NULL," +
            "role TEXT NOT NULL," +
            "content TEXT NOT NULL," +
            "ts INTEGER NOT NULL," +
            "seg INTEGER NOT NULL DEFAULT 0," +
            "branch_of INTEGER NOT NULL DEFAULT 0," +
            "stale INTEGER NOT NULL DEFAULT 0," +
            "n_tok INTEGER NOT NULL DEFAULT 0," +
            "n_ms INTEGER NOT NULL DEFAULT 0," +
            "f_ms INTEGER NOT NULL DEFAULT 0)",
        "CREATE INDEX IF NOT EXISTS idx_msg_cid ON msg(cid,id)",
        "CREATE INDEX IF NOT EXISTS idx_msg_seg ON msg(cid,seg,id)",
        "CREATE INDEX IF NOT EXISTS idx_msg_ts ON msg(ts)",
        "CREATE TABLE IF NOT EXISTS seg(" +
            "id INTEGER PRIMARY KEY AUTOINCREMENT," +
            "cid TEXT NOT NULL," +
            "started_ts INTEGER NOT NULL," +
            "model TEXT DEFAULT ''," +
            "engine TEXT DEFAULT ''," +
            "ctx INTEGER DEFAULT 0," +
            "maxtok INTEGER DEFAULT 0," +
            "caps TEXT DEFAULT '')",
        "CREATE INDEX IF NOT EXISTS idx_seg_cid ON seg(cid,id)",
        "CREATE TABLE IF NOT EXISTS facts(" +
            "id TEXT PRIMARY KEY," +
            "ent TEXT NOT NULL," +
            "pred TEXT NOT NULL," +
            "val TEXT NOT NULL," +
            "ts INTEGER NOT NULL DEFAULT 0," +
            "alias TEXT NOT NULL DEFAULT ''," +
            "kind TEXT NOT NULL DEFAULT 'fact'," +
            "tags TEXT NOT NULL DEFAULT ''," +
            "src TEXT NOT NULL DEFAULT 'user'," +
            "src_ref TEXT NOT NULL DEFAULT ''," +
            "trust REAL NOT NULL DEFAULT 0.5," +
            "superseded INTEGER NOT NULL DEFAULT 0," +
            "pending INTEGER NOT NULL DEFAULT 0," +
            "conflict_of TEXT NOT NULL DEFAULT ''," +
            "created INTEGER NOT NULL," +
            "updated INTEGER NOT NULL," +
            "last_hit INTEGER NOT NULL DEFAULT 0," +
            "hits INTEGER NOT NULL DEFAULT 0," +
            "deleted INTEGER NOT NULL DEFAULT 0," +
            "deleted_at INTEGER NOT NULL DEFAULT 0)",
        "CREATE UNIQUE INDEX IF NOT EXISTS uq_facts_live" +
            " ON facts(ent,pred) WHERE superseded=0 AND deleted=0 AND pending=0",
        "CREATE INDEX IF NOT EXISTS idx_facts_scan ON facts(deleted,superseded,last_hit)",
    )

    fun create(db: Db) = db.tx { db.execAll(MIGRATIONS) }

    /**
     * v1→v2：note 成为无结构事实容器后，原 `uq_facts_live(ent,pred)` 会让同库只能存一条
     * note 行（ent/pred 恒空串），第二条被 IGNORE 静默吞掉。索引按 kind 分流：
     * 事实键 (ent,pred)；note 键 val。幂等：user_version>=2 直接返回 0。
     * 失败不抛（记 -1，调用方留痕）——保留旧索引，功能退化为「同键覆盖」，不崩。
     */
    val V2: List<String> = listOf(
        "DROP INDEX IF EXISTS uq_facts_live",
        "CREATE UNIQUE INDEX IF NOT EXISTS uq_facts_live" +
            " ON facts(ent,pred) WHERE superseded=0 AND deleted=0 AND pending=0 AND kind<>'note'",
        "CREATE UNIQUE INDEX IF NOT EXISTS uq_facts_note" +
            " ON facts(val) WHERE superseded=0 AND deleted=0 AND pending=0 AND kind='note'",
        "PRAGMA user_version=2",
    )

    /**
     * v2→v3（MEMORY-v2-1215 M1）五层定案落列：
     *   fact/ episode/ note 同住 facts 表，按 kind 分流——
     *   · fact（含 pref/habit/profile）：去时间化，只能 superseded 取代 → 唯一键 (ent,pred)
     *   · episode：带时间戳、追加后不可改 → 唯一键 (ts,val)，永不 supersede
     *   · note：可过期 → until（毫秒时间戳，0=不过期），唯一键 val
     *   · until/sensitivity：sensitivity 只存列位不路由（恒 local-only，工具层不暴露该参数）
     */
    val V3: List<String> = listOf(
        "ALTER TABLE facts ADD COLUMN until INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE facts ADD COLUMN sensitivity TEXT NOT NULL DEFAULT 'local-only'",
        "DROP INDEX IF EXISTS uq_facts_live",
        "CREATE UNIQUE INDEX IF NOT EXISTS uq_facts_live" +
            " ON facts(ent,pred) WHERE superseded=0 AND deleted=0 AND pending=0" +
            " AND kind<>'note' AND kind<>'episode'",
        "CREATE UNIQUE INDEX IF NOT EXISTS uq_facts_episode" +
            " ON facts(ts,val) WHERE superseded=0 AND deleted=0 AND pending=0 AND kind='episode'",
        // M2：产物层索引表（原文在文件层，文件名=内容 sha256）
        "CREATE TABLE IF NOT EXISTS artifact(" +
            "id INTEGER PRIMARY KEY AUTOINCREMENT," +
            "hash TEXT NOT NULL," +
            "kind TEXT NOT NULL," +
            "title TEXT NOT NULL," +
            "path TEXT NOT NULL," +
            "cid TEXT NOT NULL DEFAULT ''," +
            "msg_id INTEGER NOT NULL DEFAULT 0," +
            "ts INTEGER NOT NULL," +
            "sensitivity TEXT NOT NULL DEFAULT 'local-only')",
        "CREATE INDEX IF NOT EXISTS idx_artifact_ts ON artifact(ts)",
        "PRAGMA user_version=3",
    )

    /** 已有 v1 库（facts 表存在且 user_version<2）→ 迁移前必须先备份文件。 */
    fun needsMigrate(db: Db): Boolean = try {
        val hasFacts = db.query(
            "SELECT 1 FROM sqlite_master WHERE type='table' AND name='facts' LIMIT 1",
            emptyList(),
        ) { 1 }.isNotEmpty()
        val ver = db.query("PRAGMA user_version", emptyList()) { it.long(0) }.firstOrNull() ?: 0L
        hasFacts && ver < VERSION
    } catch (_: Throwable) {
        false
    }

    /** 按版本逐级迁移（v1→v2→v3，单事务）。返回执行条数；失败 -1。 */
    fun migrate(db: Db): Int = try {
        val ver = db.query("PRAGMA user_version", emptyList()) { it.long(0) }.firstOrNull() ?: 0L
        if (ver >= VERSION) 0 else {
            var n = 0
            db.tx {
                if (ver < 2) { db.execAll(V2); n += V2.size }
                if (ver < 3) { db.execAll(V3); n += V3.size }
            }
            n
        }
    } catch (_: Throwable) {
        -1
    }
}
