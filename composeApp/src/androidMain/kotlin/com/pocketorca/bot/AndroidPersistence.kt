package com.pocketorca.bot

import android.content.Context
import com.pocketorca.bot.core.Conversation
import com.pocketorca.bot.core.Persistence
import com.pocketorca.bot.core.Settings
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * SharedPreferences 实现（对应 web 端 localStorage 两份键：settings / conversations）。
 * api key 明文存本机，加密属上架前加固项（与 MODULE-A 偏差记录一致）。
 */
class AndroidPersistence(private val appContext: Context) : Persistence {
    private val prefs = appContext.getSharedPreferences("pocketorca.settings", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    override fun loadSettings(): Settings? = prefs.getString(KEY_SETTINGS, null)?.let {
        runCatching { json.decodeFromString(Settings.serializer(), it) }.getOrNull()
    }?.let { s ->
        // vc37 迁移：旧默认 8192 是「人为上限」，现改为 0=自动（跟随模型窗口）。
        // 只迁移一次，避免把用户后来手动填的 8192 再改掉。
        if (!prefs.getBoolean(KEY_CTX_MIGRATED, false)) {
            prefs.edit().putBoolean(KEY_CTX_MIGRATED, true).apply()
            if (s.contextWindow == 8192) s.copy(contextWindow = 0) else s
        } else {
            s
        }
    }

    override fun saveSettings(s: Settings) {
        prefs.edit().putString(KEY_SETTINGS, json.encodeToString(Settings.serializer(), s)).apply()
    }

    override fun loadConversations(): List<Conversation> {
        val raw = prefs.getString(KEY_CONVS, null) ?: return emptyList()
        return runCatching {
            json.decodeFromString(ListSerializer(Conversation.serializer()), raw)
        }.getOrDefault(emptyList())
    }

    override fun saveConversations(list: List<Conversation>) {
        val raw = json.encodeToString(ListSerializer(Conversation.serializer()), list)
        prefs.edit().putString(KEY_CONVS, raw).apply()
    }

    override fun lastCrash(): String = CrashGuard.lastCrash(appContext)

    override fun clearCrash() = CrashGuard.clearCrash(appContext)

    private companion object {
        const val KEY_SETTINGS = "settings"
        const val KEY_CONVS = "conversations"
        const val KEY_CTX_MIGRATED = "ctx.window.auto.migrated"
    }
}
