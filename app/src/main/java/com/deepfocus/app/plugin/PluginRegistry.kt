package com.deepfocus.app.plugin

import android.content.Context
import com.deepfocus.app.data.local.dao.PluginDao
import com.deepfocus.app.data.local.entity.PluginEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 工作区入口（工作区只认这一种视图）
 */
data class WorkspaceEntry(
    val pluginId: String,
    val name: String,
    val description: String,
    val label: String,
    val summary: String,
    val order: Int,
    val installedAt: Long,
    val pageEntry: String?,
    /** 这个插件申请的能力（管理态只读展示，没有开关） */
    val capabilities: Set<String> = emptySet()
)

/**
 * 聊天页的快捷动作（chat.action 槽位）
 */
data class ChatActionSpec(
    val pluginId: String,
    val label: String,
    val pageEntry: String
)

/**
 * 插件注册表
 *
 * 两个职责：
 * 1. **首启释放预装插件** —— assets/plugins 里的三件复制到 filesDir/plugins
 * 2. **把注册行 + manifest 变成工作区能直接用的入口列表**
 *
 * 注册行是入口的唯一真源：有行 = 入口出现，删行 = 入口消失。
 * 没有 enabled / 隐藏这类中间态。
 */
@Singleton
class PluginRegistry @Inject constructor(
    @ApplicationContext private val context: Context,
    private val pluginDao: PluginDao,
    private val hostApi: PluginHostApi,
    private val summaryResolver: PluginSummaryResolver
) {

    companion object {
        private const val PREFS = "deep_focus_plugins"

        const val ROOT_DIR = "plugins"
    }

    /** 插件根目录 */
    fun pluginsDir(): File = File(context.filesDir, ROOT_DIR)

    /** 某个插件的目录 */
    fun dirOf(pluginId: String): File = File(pluginsDir(), pluginId)

    /** 读取某个插件 manifest */
    suspend fun manifestOf(pluginId: String): PluginManifest? {
        val row = pluginDao.getById(pluginId) ?: return null
        return PluginManifests.parse(row.manifestJson)
    }

    /** 全部注册行 */
    suspend fun rows(): List<PluginEntity> = pluginDao.getAll()

    /** 全部已装插件的 manifest */
    suspend fun manifests(): List<PluginManifest> =
        rows().mapNotNull { PluginManifests.parse(it.manifestJson) }

    /** 读页面 HTML（单文件，进来直接 loadData） */
    suspend fun pageHtml(pluginId: String, entry: String): String? = withContext(Dispatchers.IO) {
        val dir = dirOf(pluginId)
        val file = safeChild(dir, entry) ?: return@withContext null
        if (!file.exists()) return@withContext null
        runCatching { file.readText() }.getOrNull()
    }

    /** 工作区入口（按 order 排，同序按安装时间） */
    fun observeEntries(): Flow<List<WorkspaceEntry>> =
        combine(
            pluginDao.observeAll(),
            hostApi.dataVersion,
            summaryResolver.revision
        ) { rows, _, _ ->
            rows.mapNotNull { buildEntry(it) }
                .sortedWith(compareBy({ it.order }, { it.installedAt }))
        }

    /** 聊天页快捷动作（按安装顺序） */
    fun observeChatActions(): Flow<List<ChatActionSpec>> =
        combine(pluginDao.observeAll(), hostApi.dataVersion) { rows, _ ->
            rows.mapNotNull { row ->
                val manifest = PluginManifests.parse(row.manifestJson) ?: return@mapNotNull null
                val slot = manifest.slots.firstOrNull { it.slot == "chat.action" }
                    ?: return@mapNotNull null
                val entry = slot.entry ?: return@mapNotNull null
                ChatActionSpec(
                    pluginId = manifest.id,
                    label = slot.label ?: manifest.name,
                    pageEntry = entry
                )
            }
        }

    private suspend fun buildEntry(row: PluginEntity): WorkspaceEntry? {
        val manifest = PluginManifests.parse(row.manifestJson) ?: return null
        val entrySlot = manifest.slots.firstOrNull { it.slot == "workspace.entry" } ?: return null
        val pageSlot = manifest.slots.firstOrNull { it.slot == "workspace.page" }

        return WorkspaceEntry(
            pluginId = manifest.id,
            name = manifest.name,
            description = manifest.description,
            label = entrySlot.label ?: manifest.name,
            summary = summaryResolver.resolve(manifest, entrySlot),
            order = entrySlot.order,
            installedAt = row.installedAt,
            pageEntry = pageSlot?.entry,
            capabilities = manifest.capabilities
        )
    }

    /**
     * 首启释放预装插件
     *
     * **按插件记标记**（`released_<id>`），不是一次性总开关：
     * 新版本多带一个预装件时，它会被释放；而用户删掉的旧预装件
     * 因为标记还在，不会跟着复活 —— 删除是唯一的控制手段。
     */
    suspend fun ensurePreinstalledReleased() = withContext(Dispatchers.IO) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        val assets = context.assets
        val ids = runCatching { assets.list("plugins")?.toList().orEmpty() }.getOrDefault(emptyList())
        ids.forEach { id ->
            if (prefs.getBoolean("released_$id", false)) return@forEach

            val ok = runCatching {
                val manifestText = assets.open("plugins/$id/manifest.json")
                    .bufferedReader().use { it.readText() }
                val manifest = PluginManifests.parse(manifestText) ?: return@runCatching false
                if (PluginManifests.validate(manifest) != null) return@runCatching false

                copyAssetDir("plugins/$id", dirOf(id))

                pluginDao.upsert(
                    PluginEntity(
                        id = manifest.id,
                        version = manifest.version,
                        manifestJson = manifestText,
                        installedAt = System.currentTimeMillis()
                    )
                )
                true
            }.getOrDefault(false)

            if (ok) prefs.edit().putBoolean("released_$id", true).apply()
        }
    }

    private fun copyAssetDir(assetPath: String, target: File) {
        val children = context.assets.list(assetPath).orEmpty()
        if (children.isEmpty()) {
            // 是文件
            target.parentFile?.mkdirs()
            context.assets.open(assetPath).use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
            return
        }
        target.mkdirs()
        children.forEach { child ->
            copyAssetDir("$assetPath/$child", File(target, child))
        }
    }

    /** 防止插件用 ../ 跳出自己的目录 */
    fun safeChild(dir: File, relative: String): File? {
        if (relative.isBlank() || relative.contains("..")) return null
        val child = File(dir, relative)
        return if (child.canonicalPath.startsWith(dir.canonicalPath + File.separator)) child else null
    }
}
