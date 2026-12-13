package com.mobius.agent.data

import android.content.Context

/**
 * 品牌改名时的本地 SharedPreferences 兼容迁移。
 *
 * 只复制旧 `deep_focus_*` 文件里当前缺失的键，不覆盖用户在新版里改过的值。
 * 数据库文件与安装 ID 另有兼容约束，不在这里处理。
 */
object LegacyPrefsMigrator {

    /** 迁移标记自己的 prefs 文件（与被迁移的那些业务文件分开） */
    private const val MIGRATION_PREFS = "mobius_migration"

    /** 已迁移过一次的标记 */
    private const val KEY_LEGACY_PREFS_MIGRATED = "legacy_prefs_migrated"

    private val FILES = listOf(
        "deep_focus_ai" to "mobius_ai",
        "deep_focus_chat" to "mobius_chat",
        "deep_focus_notifier" to "mobius_notifier",
        "deep_focus_image_api" to "mobius_image_api",
        "deep_focus_mood" to "mobius_mood",
        "deep_focus_outfit" to "mobius_outfit",
        "deep_focus_prefs" to "mobius_prefs",
        "deep_focus_feed_limit" to "mobius_feed_limit",
        "deep_focus_pet" to "mobius_pet",
        "deep_focus_plugins" to "mobius_plugins",
        "deep_focus_plugin_summary" to "mobius_plugin_summary",
        "deep_focus_keepalive" to "mobius_keepalive"
    )

    fun migrate(context: Context) {
        // 一次性标记：已经迁过就直接返回。
        // 否则每次启动都会把旧文件里缺的键补回来 ——
        // 用户在新版里删掉的值会被「复活」。
        val migrationPrefs = context.getSharedPreferences(MIGRATION_PREFS, Context.MODE_PRIVATE)
        if (migrationPrefs.getBoolean(KEY_LEGACY_PREFS_MIGRATED, false)) return

        FILES.forEach { (oldName, newName) ->
            val old = runCatching {
                context.getSharedPreferences(oldName, Context.MODE_PRIVATE)
            }.getOrNull() ?: return@forEach
            if (old.all.isEmpty()) return@forEach

            val new = context.getSharedPreferences(newName, Context.MODE_PRIVATE)
            val editor = new.edit()
            var changed = false
            old.all.forEach { (key, value) ->
                if (new.contains(key) || value == null) return@forEach
                when (value) {
                    is String -> editor.putString(key, value)
                    is Int -> editor.putInt(key, value)
                    is Long -> editor.putLong(key, value)
                    is Float -> editor.putFloat(key, value)
                    is Boolean -> editor.putBoolean(key, value)
                    is Set<*> -> {
                        @Suppress("UNCHECKED_CAST")
                        editor.putStringSet(key, value as? Set<String> ?: emptySet())
                    }
                }
                changed = true
            }
            if (changed) editor.apply()
        }

        // 迁完就打标记，之后再启动不再补键
        migrationPrefs.edit().putBoolean(KEY_LEGACY_PREFS_MIGRATED, true).apply()
    }
}
