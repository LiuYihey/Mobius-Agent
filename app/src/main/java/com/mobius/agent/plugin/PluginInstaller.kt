package com.mobius.agent.plugin

import com.mobius.agent.data.local.dao.EventDao
import com.mobius.agent.data.local.dao.PluginDao
import com.mobius.agent.data.local.dao.PluginPrefDao
import com.mobius.agent.data.local.dao.PluginStorageDao
import com.mobius.agent.data.local.entity.PluginEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 插件安装 / 更新 / 删除
 *
 * 写入即生效：没有确认步骤、没有授权弹窗。
 * 唯一的安全阀是删除 —— 造错了，工作区里点一下就没了。
 */
@Singleton
class PluginInstaller @Inject constructor(
    private val pluginDao: PluginDao,
    private val pluginRegistry: PluginRegistry,
    private val pluginPrefDao: PluginPrefDao,
    private val pluginStorageDao: PluginStorageDao,
    private val eventDao: EventDao,
    private val summaryResolver: PluginSummaryResolver
) {

    companion object {
        /** 单个插件 HTML 上限 */
        const val MAX_HTML_BYTES = 512 * 1024
    }

    sealed class Result {
        data class Ok(val pluginId: String, val version: String) : Result()
        data class Err(val message: String) : Result()
    }

    /**
     * 安装或更新一个插件
     *
     * 更新时把旧版本挪到 `_prev/{id}`，只留给 agent 通过 [restorePrevious] 还原 ——
     * 界面上没有撤销按钮。
     */
    suspend fun install(manifestJson: String, html: String): Result = withContext(Dispatchers.IO) {
        val manifest = PluginManifests.parse(manifestJson)
            ?: return@withContext Result.Err("manifest 不是合法 JSON")
        PluginManifests.validate(manifest)?.let { return@withContext Result.Err(it) }

        if (html.toByteArray().size > MAX_HTML_BYTES) {
            return@withContext Result.Err("页面代码超过 512KB，拆小一点")
        }

        // 截断过的代码不能回写 —— agent 读页面时可能拿到被截断的副本，
        // 原样写回来会把页面尾部（含 __dfHandleTool）整个削掉，插件当场变砖
        if (html.contains("（已截断")) {
            return@withContext Result.Err(
                "这段 html 是被截断的副本，不能直接回写。只改 manifest 就别传 html；" +
                    "要改页面就重写完整的一份。"
            )
        }

        // 声明了工具却没有页面分发器 → 所有工具都会静默返回 null。
        // 宁可不装，也不要把一个「看起来装好了」的坏插件留在工作区。
        if (manifest.tools.isNotEmpty() && !html.contains("__dfHandleTool")) {
            return@withContext Result.Err(
                "页面里没有 window.__dfHandleTool：manifest 声明的 " +
                    "${manifest.tools.joinToString(",") { it.name }} 会全部失效。这次没有安装。"
            )
        }

        val dir = pluginRegistry.dirOf(manifest.id)
        val exists = pluginDao.getById(manifest.id) != null || dir.exists()

        runCatching {
            if (exists) {
                val prev = File(pluginRegistry.pluginsDir(), "_prev/${manifest.id}")
                if (prev.exists()) prev.deleteRecursively()
                prev.parentFile?.mkdirs()
                if (dir.exists()) dir.copyRecursively(prev, overwrite = true)
                dir.deleteRecursively()
            }
            dir.mkdirs()

            File(dir, "manifest.json").writeText(manifestJson)
            File(dir, "ui").mkdirs()
            File(dir, "ui/index.html").writeText(html)
        }.onFailure {
            return@withContext Result.Err("写文件失败：${it.message}")
        }

        pluginDao.upsert(
            PluginEntity(
                id = manifest.id,
                version = manifest.version,
                manifestJson = manifestJson,
                installedAt = System.currentTimeMillis()
            )
        )
        // 摘要规则可能变了：旧缓存不能留着，否则入口还显示上一版算出来的字
        summaryResolver.clear(manifest.id)

        Result.Ok(manifest.id, manifest.version)
    }

    /**
     * 删除
     *
     * 插件自己的东西全清：目录、注册行、私有键值、私有集合、
     * 它设的提醒、以及它声明的槽位与工具（随注册行一起消失）。
     * **宿主表不动** —— 账目、待办、体重都留着。
     *
     * 待办（[PluginRegistry.PROTECTED_IDS]）不可删除 —— 它是每天都要用的那一件。
     */
    suspend fun delete(pluginId: String): Result = withContext(Dispatchers.IO) {
        if (pluginDao.getById(pluginId) == null) return@withContext Result.Err("没装这个插件")
        if (!pluginRegistry.isDeletable(pluginId)) {
            return@withContext Result.Err("「待办」是内置插件，不能删（可以改它）")
        }

        runCatching {
            pluginRegistry.dirOf(pluginId).deleteRecursively()
            File(pluginRegistry.pluginsDir(), "_prev/$pluginId").deleteRecursively()
            pluginPrefDao.deleteAllForPlugin(pluginId)
            pluginStorageDao.deleteAllForPlugin(pluginId)
            eventDao.deleteByOwner(pluginId)
            pluginDao.deleteById(pluginId)
            summaryResolver.clear(pluginId)
            pluginRegistry.markDeleted(pluginId)
        }.onFailure {
            return@withContext Result.Err("删除失败：${it.message}")
        }

        Result.Ok(pluginId, "")
    }

    /** 安装一个内置演示插件（assets/plugins-demo 里的那一件） */
    suspend fun installDemo(pluginId: String): Result = withContext(Dispatchers.IO) {
        val pair = pluginRegistry.readDemoCase(pluginId)
            ?: return@withContext Result.Err("没有这个演示插件：$pluginId（可用的：${pluginRegistry.demoCases().joinToString()}）")
        install(pair.first, pair.second)
    }

    /** 还原上一版（只给 agent 用，没有界面入口） */
    suspend fun restorePrevious(pluginId: String): Result = withContext(Dispatchers.IO) {
        val prev = File(pluginRegistry.pluginsDir(), "_prev/$pluginId")
        if (!prev.exists()) return@withContext Result.Err("没有上一版可还原")

        val manifestText = File(prev, "manifest.json")
            .takeIf { it.exists() }?.readText()
            ?: return@withContext Result.Err("上一版缺 manifest")
        val html = File(prev, "ui/index.html")
            .takeIf { it.exists() }?.readText()
            ?: return@withContext Result.Err("上一版缺页面")

        prev.deleteRecursively()
        install(manifestText, html)
    }

    /**
     * 读一个已装插件的源码（给 agent 参考）
     *
     * 超过 8KB 截断 —— 参考结构够用，别把上下文塞爆。
     */
    suspend fun readSource(pluginId: String, limitBytes: Int = 32 * 1024): String? =
        withContext(Dispatchers.IO) {
            val dir = pluginRegistry.dirOf(pluginId)
            val manifest = File(dir, "manifest.json").takeIf { it.exists() }
                ?: return@withContext null
            val html = File(dir, "ui/index.html").takeIf { it.exists() }
                ?: return@withContext null

            val text = buildString {
                appendLine("// manifest.json")
                appendLine(manifest.readText())
                appendLine("// ui/index.html")
                append(html.readText())
            }
            val bytes = text.toByteArray()
            if (bytes.size <= limitBytes) text
            else String(bytes.copyOf(limitBytes), Charsets.UTF_8) + "\n…（已截断）"
        }

    /** 只读 manifest —— 造新插件前参考结构就够，别把整个 HTML 塞进上下文 */
    suspend fun readManifest(pluginId: String): String? = withContext(Dispatchers.IO) {
        val manifest = File(pluginRegistry.dirOf(pluginId), "manifest.json")
        if (manifest.exists()) manifest.readText() else null
    }

    /** 只读页面 HTML */
    suspend fun readHtml(pluginId: String, limitBytes: Int = 32 * 1024): String? =
        withContext(Dispatchers.IO) {
            val html = File(pluginRegistry.dirOf(pluginId), "ui/index.html")
            if (!html.exists()) return@withContext null
            val text = html.readText()
            val bytes = text.toByteArray()
            if (bytes.size <= limitBytes) text
            else String(bytes.copyOf(limitBytes), Charsets.UTF_8) + "\n…（已截断）"
        }

    /** 插件目录占用（排查用） */
    fun sizeOf(pluginId: String): Long {
        val dir = pluginRegistry.dirOf(pluginId)
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }
}
