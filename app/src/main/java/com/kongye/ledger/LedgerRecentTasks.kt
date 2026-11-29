package com.kongye.ledger

import android.app.ActivityManager
import android.content.Context

internal class LedgerRecentTasks(context:Context) {
    private val app=context.applicationContext
    private val preferences=app.getSharedPreferences("ledger_recent_tasks",Context.MODE_PRIVATE)
    val hidden:Boolean get()=preferences.getBoolean("hidden",false)

    fun applySaved() {
        app.getSystemService(ActivityManager::class.java).appTasks.forEach { it.setExcludeFromRecents(hidden) }
    }

    fun setHidden(value:Boolean) {
        val old=hidden
        try {
            val tasks=app.getSystemService(ActivityManager::class.java).appTasks
            check(tasks.isNotEmpty()) { "当前任务尚未就绪，请稍后重试。" }
            tasks.forEach { it.setExcludeFromRecents(value) }
            check(preferences.edit().putBoolean("hidden",value).commit()) { "隐藏设置保存失败，请重试。" }
        } catch(error:Exception) {
            runCatching { app.getSystemService(ActivityManager::class.java).appTasks.forEach { it.setExcludeFromRecents(old) } }
            throw error
        }
    }
}
