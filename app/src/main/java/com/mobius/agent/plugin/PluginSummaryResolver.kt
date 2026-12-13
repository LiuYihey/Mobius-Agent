package com.mobius.agent.plugin

import android.content.Context
import com.mobius.agent.data.local.dao.PluginStorageDao
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * 入口摘要解析器
 *
 * 为什么要有这一层
 * ----------------
 * 之前每次工作区列表重建，入口摘要都可能拉起一个 WebView 去问插件页面 ——
 * 又慢又要重复加载，插件一多就卡。
 *
 * 现在改成三级：
 * 1. **声明式聚合**（manifest 的 summaryFrom）—— 宿主直接读插件私有集合算，同步、零延迟；
 * 2. **宿主持久缓存** —— 上次算出来的文字存本地，冷启动先显示它；
 * 3. **页面兜底** —— 只有页面才知道的摘要，后台刷新一次，算完写缓存并通知列表重绘。
 *
 * 页面也可以主动推：`Mobius.setSummary('…')`，入口立刻刷新（见 [push]）。
 */
@Singleton
class PluginSummaryResolver @Inject constructor(
    @ApplicationContext context: Context,
    private val storageDao: PluginStorageDao,
    private val hostApi: PluginHostApi,
    private val poolLazy: dagger.Lazy<PluginWebViewPool>
) {

    companion object {
        private const val PREFS = "mobius_plugin_summary"
        private const val KEY_TEXT = "text_"
        private const val KEY_VERSION = "ver_"

        /** summaryTemplate 里可用的占位符（写进 plugin.guide 给模型看） */
        const val TEMPLATE_FIELDS =
            "{{latest}} {{prev}} {{delta}} {{first}} {{total}} {{count}} {{sum}} {{avg}}"
    }

    private data class Cached(val text: String, val dataVersion: Int)

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    // 主线程（resolve / push）与 IO 协程（refresh）都会读写，必须是并发安全的
    private val memory = ConcurrentHashMap<String, Cached>()
    private val refreshing = ConcurrentHashMap.newKeySet<String>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 摘要变化计数：工作区入口列表据此重建 */
    val revision = MutableStateFlow(0)

    /**
     * 解析一个槽位的摘要文字
     */
    suspend fun resolve(manifest: PluginManifest, slot: PluginSlotSpec): String {
        val cached = cached(manifest.id)
        val dataVersion = hostApi.dataVersion.value

        // 1. 声明式聚合：不经过页面，永远是最新的一手数据
        val source = slot.summaryFrom
        if (source != null) {
            val payload = aggregate(manifest.id, source)
            val text = payload?.let { render(slot.summaryTemplate, it) }
            if (!text.isNullOrBlank()) {
                store(manifest.id, text, dataVersion, bump = false)
                return text
            }
        }

        // 2. 宿主查询始终重算：日期变化、外部直接改库、事件提醒对账后，
        //    不能被同一份 dataVersion 下的旧缓存挡住。
        val query = slot.summaryQuery ?: return manifest.description
        if (manifest.tools.none { it.name == query }) {
            val text = queryHost(manifest, slot, query)
            if (!text.isNullOrBlank()) {
                store(manifest.id, text, dataVersion, bump = false)
                return text
            }
        }

        // 3. 只有页面知道的摘要：数据没变时先用缓存。
        if (cached != null && cached.dataVersion == dataVersion) return cached.text

        // 4. 缓存没有或数据已变：后台刷新，算完再通知一次。
        if (cached != null) {
            refresh(manifest, slot)
            return cached.text
        }
        refresh(manifest, slot)
        return manifest.description
    }

    /**
     * 页面主动推摘要（`Mobius.setSummary`）
     *
     * 页面最清楚自己刚写了什么，推上来比宿主再去问一遍快得多。
     */
    fun push(pluginId: String, text: String) {
        val clean = text.trim().take(120)
        if (clean.isEmpty()) return
        store(pluginId, clean, hostApi.dataVersion.value, bump = true)
    }

    /** 删插件 / 换版本时清掉旧摘要，避免入口显示上一版的话 */
    fun clear(pluginId: String) {
        memory.remove(pluginId)
        prefs.edit()
            .remove(KEY_TEXT + pluginId)
            .remove(KEY_VERSION + pluginId)
            .apply()
    }

    // ── 缓存 ──

    private fun cached(pluginId: String): Cached? {
        memory[pluginId]?.let { return it }
        val text = prefs.getString(KEY_TEXT + pluginId, null) ?: return null
        val version = prefs.getInt(KEY_VERSION + pluginId, -1)
        return Cached(text, version).also { memory[pluginId] = it }
    }

    private fun store(pluginId: String, text: String, dataVersion: Int, bump: Boolean) {
        val old = cached(pluginId)
        memory[pluginId] = Cached(text, dataVersion)
        prefs.edit()
            .putString(KEY_TEXT + pluginId, text)
            .putInt(KEY_VERSION + pluginId, dataVersion)
            .apply()
        if (bump && old?.text != text) revision.update { it + 1 }
    }

    // ── 声明式聚合 ──

    /**
     * 读插件私有集合算摘要
     *
     * 约定：doc 里 `deleted:true` 表示软删除，不参与统计。
     */
    private suspend fun aggregate(pluginId: String, source: PluginSummarySource): JSONObject? {
        // 全量读：latest / prev / first / count / sum 都要在整份集合上算，不能被分页截断
        val docs = storageDao.listAll(pluginId, source.collection)
            .mapNotNull { runCatching { JSONObject(it.docJson) }.getOrNull() }
            .filter { !it.optBoolean("deleted", false) }
        if (docs.isEmpty()) return null

        // 没有 sortBy 就用集合的写入顺序（DAO 已经是新的在前）
        val rows = if (source.sortBy.isNullOrBlank()) {
            docs.mapNotNull { doc -> numberAt(doc, source.field) }
        } else {
            docs.mapNotNull { doc ->
                val value = numberAt(doc, source.field) ?: return@mapNotNull null
                val order = numberAt(doc, source.sortBy) ?: 0.0
                order to value
            }.sortedByDescending { it.first }.map { it.second }
        }
        if (rows.isEmpty()) return null

        val latest = rows.first()
        val prev = rows.getOrNull(1)
        val first = rows.last()
        val count = rows.size
        val sum = rows.sum()
        val avg = sum / count

        return JSONObject()
            .put("latest", fmt(latest))
            .put("prev", prev?.let { fmt(it) } ?: "")
            .put("delta", prev?.let { fmtSigned(latest - it) } ?: "0")
            .put("first", fmt(first))
            .put("total", fmtSigned(latest - first))
            .put("count", count)
            .put("sum", fmt(sum))
            .put("avg", fmt(avg))
    }

    /** 支持点路径：{a:{b:1}} 用 "a.b" 取 */
    private fun numberAt(doc: JSONObject, path: String): Double? {
        var current: Any? = doc
        path.split('.').forEach { key ->
            current = (current as? JSONObject)?.opt(key)
        }
        val value: Any? = current
        return when (value) {
            is Number -> value.toDouble()
            is String -> value.toDoubleOrNull()
            else -> null
        }
    }

    private fun fmt(value: Double): String =
        if (value == value.toLong().toDouble()) {
            value.toLong().toString()
        } else {
            String.format(Locale.US, "%.1f", value)
        }

    private fun fmtSigned(value: Double): String = when {
        value > 0.000001 -> "+" + fmt(value)
        value < -0.000001 -> "-" + fmt(abs(value))
        else -> "0"
    }

    // ── 页面兜底 ──

    private suspend fun queryHost(
        manifest: PluginManifest,
        slot: PluginSlotSpec,
        query: String
    ): String? = runCatching {
        val raw = hostApi.query(manifest.id, manifest, query, JSONObject())
        val payload = JSONObject(raw)
        render(slot.summaryTemplate, payload)
    }.getOrNull()

    private fun refresh(manifest: PluginManifest, slot: PluginSlotSpec) {
        val query = slot.summaryQuery ?: return
        val page = manifest.slots.firstOrNull { it.slot == "workspace.page" }?.entry
            ?: manifest.slots.firstOrNull { it.slot == "chat.action" }?.entry
            ?: return
        if (!refreshing.add(manifest.id)) return

        scope.launch {
            try {
                val raw = runCatching {
                    poolLazy.get().callTool(manifest.id, page, query, "{}")
                }.getOrNull()
                val payload = raw?.let { runCatching { JSONObject(it) }.getOrNull() }
                val text = payload?.let { render(slot.summaryTemplate, it) }
                if (!text.isNullOrBlank()) {
                    store(manifest.id, text, hostApi.dataVersion.value, bump = true)
                }
            } finally {
                refreshing.remove(manifest.id)
            }
        }
    }

    // ── 模板 ──

    private fun render(template: String?, payload: JSONObject): String? {
        payload.optString("text").takeIf { it.isNotBlank() }?.let { return it }
        if (template.isNullOrBlank()) return null

        var out: String = template
        for ((key, value) in flatten(payload)) {
            out = out.replace("{{$key}}", value)
        }
        // 占位符没被替换掉说明数据里没这个字段 —— 不能把 {{x}} 露给用户
        return out.takeIf { !it.contains("{{") }
    }

    /** 把查询结果摊平：{{latest}} 取任意层级的 latest 字段 */
    private fun flatten(
        obj: JSONObject,
        prefix: String = "",
        out: MutableMap<String, String> = mutableMapOf()
    ): Map<String, String> {
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            when (val value = obj.opt(key)) {
                is JSONObject -> flatten(
                    value,
                    if (prefix.isEmpty()) key else "$prefix.$key",
                    out
                )

                is JSONArray -> out.putIfAbsent(key, "${value.length()} 条")
                null, JSONObject.NULL -> {}
                else -> {
                    val text = when (value) {
                        is Double -> if (value == value.toLong().toDouble()) {
                            value.toLong().toString()
                        } else {
                            value.toString()
                        }

                        else -> value.toString()
                    }
                    out.putIfAbsent(key, text)
                    if (prefix.isNotEmpty()) out.putIfAbsent("$prefix.$key", text)
                }
            }
        }
        return out
    }
}
