package com.mobius.agent.ai

import android.content.Context
import android.content.SharedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 大肥鱼此刻的心里话（首页气泡显示的那一句）
 *
 * 和 [MoodStore] 的区别：
 * - [MoodStore] 是它**给自己定的状态词**（2~12 个字），只在生成心里话时当素材用；
 * - 这里存的是一整句**心理活动**，写出来是给对方看的（虽然 prompt 里告诉它对方看不到）。
 *
 * 为什么要有缓存：心里话要真调模型（首 token 1~3 秒），
 * 冷启动先显示上一次的，进首页后再在后台换一句新的 —— 气泡不能空着等网络。
 */
@Singleton
class InnerThoughtStore @Inject constructor(
    @ApplicationContext context: Context
) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val _thought = MutableStateFlow(prefs.getString(KEY_THOUGHT, null))

    /** 当前这句心里话（null = 还没有过） */
    val thought: StateFlow<String?> = _thought.asStateFlow()

    /** 上次生成的时间戳（0 = 从没生成过） */
    var generatedAt: Long = prefs.getLong(KEY_GENERATED_AT, 0L)
        private set

    /** 记下新的一句；空串忽略 */
    fun set(value: String?) {
        val v = value?.trim().orEmpty()
        if (v.isEmpty()) return
        generatedAt = System.currentTimeMillis()
        prefs.edit()
            .putString(KEY_THOUGHT, v)
            .putLong(KEY_GENERATED_AT, generatedAt)
            .apply()
        _thought.value = v
    }

    /**
     * 标记「这句话过期了」：保留旧句子先顶着气泡，下次进首页立刻重生成
     *
     * 聊天刚回复完 / 主动消息写入后调用 —— 首页气泡要能接上刚才聊的内容，
     * 不能因为 5 分钟缓存还热着就一直显示聊天前那句。
     */
    fun invalidate() {
        if (generatedAt == 0L) return
        generatedAt = 0L
        prefs.edit().putLong(KEY_GENERATED_AT, 0L).apply()
    }

    companion object {
        private const val PREFS = "mobius_inner_thought"
        private const val KEY_THOUGHT = "thought"
        private const val KEY_GENERATED_AT = "generated_at"

        /** 隔多久自动换一句（进首页时判断） */
        const val REFRESH_INTERVAL_MS = 5 * 60 * 1000L
    }
}

/**
 * 工具写入的心里话：去引号 / 压成一行 / 限长（纯逻辑，便于单测）
 *
 * 和模型自动生成那条共用同一套上限 [FishBrain.MAX_INNER_THOUGHT_LENGTH]，
 * 保证气泡里永远是「一句」而不是一段。
 */
internal fun sanitizeInnerThoughtInput(raw: String): String? {
    val cleaned = raw.trim()
        .replace(Regex("[\\r\\n]+"), "")
        .replace(Regex("\\s+"), " ")
        .removeSurrounding("「", "」")
        .removeSurrounding("“", "”")
        .removeSurrounding("\"")
        .trim()
    if (cleaned.isEmpty()) return null
    return cleaned.take(FishBrain.MAX_INNER_THOUGHT_LENGTH)
}
