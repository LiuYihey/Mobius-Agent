package com.mobius.agent.plugin

import android.content.Context
import com.mobius.agent.data.local.dao.PluginDao
import com.mobius.agent.data.local.entity.PluginEntity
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
) : PluginLocations {

    companion object {
        private const val PREFS = "mobius_plugins"

        const val ROOT_DIR = "plugins"

        /** 内置插件白名单 */
        val BUILTIN_IDS = setOf(
            "com.mobius.todo",
            "com.mobius.ledger",
            "com.mobius.important-days",
            "com.mobius.weight"
        )

        /** 不可删除的插件（待办是每天都要用的，删了工作区就缺一块） */
        val PROTECTED_IDS = setOf("com.mobius.todo")

        /** 演示插件所在 assets 目录（不预装，按需安装） */
        const val DEMO_ASSET_DIR = "plugins-demo"

        /** 内置 skill 所在 assets 目录 */
        const val SKILL_ASSET_DIR = "skills"
    }

    /** 这个插件是不是内置的 */
    fun isBuiltin(pluginId: String): Boolean = pluginId in BUILTIN_IDS

    /** 这个插件能不能删 */
    fun isDeletable(pluginId: String): Boolean = pluginId !in PROTECTED_IDS

    /** 插件根目录 */
    override fun pluginsDir(): File = File(context.filesDir, ROOT_DIR)

    /** 某个插件的目录 */
    override fun dirOf(pluginId: String): File = File(pluginsDir(), pluginId)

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
     * 释放 / 升级内置插件
     *
     * 三条规则：
     * 1. **只释放白名单里的三件**（[BUILTIN_IDS]）—— assets 里多放目录也不会被装上；
     * 2. **按版本升级**：assets 里的版本号比已装的新，就整份覆盖（预装件也要能改版）；
     * 3. **删除是唯一控制手段**：用户删掉的预装件记 `deleted_<id>`，升级也不复活。
     */
    suspend fun ensurePreinstalledReleased() = withContext(Dispatchers.IO) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val assets = context.assets

        // 旧版本把预装三件放在 com.deepfocus.* 下，改名后会和新 com.mobius.* 并存。
        // 只迁移这三个明确的预装 ID；用户/agent 自己造的咖啡、喝水、体重等绝不动。
        if (!prefs.getBoolean("legacy_builtin_ids_cleaned", false)) {
            val legacy = listOf(
                "com.deepfocus.todo" to "com.mobius.todo",
                "com.deepfocus.ledger" to "com.mobius.ledger",
                "com.deepfocus.important-days" to "com.mobius.important-days"
            )
            legacy.forEach { (oldId, newId) ->
                if (pluginDao.getById(newId) != null) {
                    pluginDao.deleteById(oldId)
                    dirOf(oldId).deleteRecursively()
                    File(pluginsDir(), "_prev/$oldId").deleteRecursively()
                    // 这些旧预装件使用宿主 todo / ledger / important_days 表，
                    // 不删 plugin_storage，避免误删同 ID 下可能存在的用户数据。
                }
            }
            prefs.edit().putBoolean("legacy_builtin_ids_cleaned", true).apply()
        }

        BUILTIN_IDS.forEach { id ->
            if (prefs.getBoolean("deleted_$id", false)) return@forEach

            val ok = runCatching {
                val manifestText = assets.open("plugins/$id/manifest.json")
                    .bufferedReader().use { it.readText() }
                val manifest = PluginManifests.parse(manifestText) ?: return@runCatching false
                val validationError = PluginManifests.validate(manifest)
                if (validationError != null) {
                    android.util.Log.w("PluginRegistry", "预装插件 $id 校验失败：$validationError")
                    return@runCatching false
                }

                val releasedVersion = prefs.getString("released_ver_$id", null)
                val row = pluginDao.getById(id)
                val needsRelease = row == null || releasedVersion != manifest.version
                if (!needsRelease) return@runCatching true

                dirOf(id).deleteRecursively()
                copyAssetDir("plugins/$id", dirOf(id))
                pluginDao.upsert(
                    PluginEntity(
                        id = manifest.id,
                        version = manifest.version,
                        manifestJson = manifestText,
                        installedAt = row?.installedAt ?: System.currentTimeMillis()
                    )
                )
                summaryResolver.clear(id)
                prefs.edit().putString("released_ver_$id", manifest.version).apply()
                true
            }.getOrDefault(false)

            if (ok) prefs.edit().putBoolean("released_$id", true).apply()
        }
    }

    /** 记下「用户删了这个内置件」—— 之后升级也不复活 */
    fun markDeleted(pluginId: String) {
        if (!isBuiltin(pluginId)) return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean("deleted_$pluginId", true).apply()
    }

    /** 可用的演示插件 id（assets/plugins-demo 下的目录名） */
    fun demoCases(): List<String> = runCatching {
        context.assets.list(DEMO_ASSET_DIR)?.toList().orEmpty()
    }.getOrDefault(emptyList())

    /** 读演示插件的 manifest + 页面（安装时用） */
    fun readDemoCase(pluginId: String): Pair<String, String>? = runCatching {
        val manifestText = context.assets.open("$DEMO_ASSET_DIR/$pluginId/manifest.json")
            .bufferedReader().use { it.readText() }
        val html = context.assets.open("$DEMO_ASSET_DIR/$pluginId/ui/index.html")
            .bufferedReader().use { it.readText() }
        manifestText to html
    }.getOrNull()

    /** 读内置 skill（给 agent 的可视化指南） */
    fun readSkill(name: String): String? = runCatching {
        val file = if (name.endsWith(".md")) name else "$name.md"
        context.assets.open("$SKILL_ASSET_DIR/$file").bufferedReader().use { it.readText() }
    }.getOrNull()

    /** 内置 skill 清单 */
    fun skills(): List<String> = runCatching {
        context.assets.list(SKILL_ASSET_DIR)?.toList().orEmpty()
    }.getOrDefault(emptyList())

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
