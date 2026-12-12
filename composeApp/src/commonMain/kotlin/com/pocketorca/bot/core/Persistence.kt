package com.pocketorca.bot.core

/** 持久化接口（对应 web 端 services/settings.ts；平台实现走 SharedPreferences）。 */
interface Persistence {
    fun loadSettings(): Settings?
    fun saveSettings(s: Settings)
    fun loadConversations(): List<Conversation>
    fun saveConversations(list: List<Conversation>)

    /** 上次未捕获崩溃的堆栈（诊断用，无实现时返回空串）。 */
    fun lastCrash(): String = ""
    fun clearCrash() {}
}
