package com.pocketorca.bot.core.db

/** 建表 DDL：与 LLM 侧 ChatStore.createAll/createFacts 逐字节一致（常量 md5 门禁用本表比对）。 */
object BotDdl {
    const val VERSION = 1L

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
}
