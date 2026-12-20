package com.mobius.agent.plugin

import android.util.Log
import com.mobius.agent.ai.LedgerClassifier
import com.mobius.agent.data.TodoZones
import com.mobius.agent.data.local.dao.CycleDao
import com.mobius.agent.data.local.dao.EventDao
import com.mobius.agent.data.local.dao.ImportantDayDao
import com.mobius.agent.data.local.dao.LedgerDao
import com.mobius.agent.data.local.dao.PluginPrefDao
import com.mobius.agent.data.local.dao.PluginStorageDao
import com.mobius.agent.data.local.dao.WeightDao
import com.mobius.agent.data.local.entity.CycleEntity
import com.mobius.agent.data.local.entity.EventEntity
import com.mobius.agent.data.local.entity.ImportantDayEntity
import com.mobius.agent.data.local.entity.LedgerEntryEntity
import com.mobius.agent.data.local.entity.PluginPrefEntity
import com.mobius.agent.data.local.entity.PluginStorageEntity
import com.mobius.agent.data.local.entity.TodoEntity
import com.mobius.agent.data.local.entity.WeightEntity
import com.mobius.agent.data.repository.TodoRepository
import com.mobius.agent.events.CyclePredictor
import com.mobius.agent.events.EventScheduler
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 宿主数据接口
 *
 * 插件页面不能直连数据库，只能走这里 ——
 * **读**要同时满足「manifest 的 queries 里声明过」+「能力里申请过」；
 * **写**只校验「能力里申请过」（四个预装插件的写接口都没列进 queries，
 * 强行收紧会让它们全部失效，所以这一层只有能力这一道闸）。
 *
 * 这是沙箱的最后一层：UI 随便写，读写必须经过校验。
 */
@Singleton
class PluginHostApi @Inject constructor(
    private val todoRepository: TodoRepository,
    private val ledgerDao: LedgerDao,
    private val ledgerClassifier: LedgerClassifier,
    private val weightDao: WeightDao,
    private val importantDayDao: ImportantDayDao,
    private val cycleDao: CycleDao,
    private val eventDao: EventDao,
    private val eventScheduler: EventScheduler,
    private val cyclePredictor: CyclePredictor,
    private val pluginPrefDao: PluginPrefDao,
    private val pluginStorageDao: PluginStorageDao,
    private val mailbox: com.mobius.agent.ai.Mailbox,
    private val deletionConfirmer: PluginDeletionConfirmer,
    private val aiConfigStore: com.mobius.agent.ai.AiConfigStore
) {

    /**
     * 数据版本号
     *
     * 每次写入 +1，工作区入口摘要据此重算 ——
     * 否则插件页里勾掉一条待办，退回工作区时入口还显示旧数字。
     * 可见页面也靠它收到 `__dfOnChange` 刷新。
     */
    val dataVersion = MutableStateFlow(0)

    companion object {
        /** 只读查询白名单（agent 直连时用来决定走 query 还是 mutate） */
        private val READ_QUERIES = setOf(
            "todo.todaySummary", "todo.listToday", "todo.listByDay",
            "ledger.summary", "ledger.sumByCategory", "ledger.list",
            "weight.summary", "weight.list", "day.list", "day.summary",
            "cycle.prediction", "cycle.status",
            "events.list", "events.get",
            "prefs.get", "storage.list"
        )

        /** 写入来源：页面上的用户手势 */
        const val ORIGIN_USER = "user"

        /** 写入来源：agent 自己调工具 */
        const val ORIGIN_AGENT = "agent"

        /** agent 自造工具配方执行时的虚拟插件 id（不归属任何已装插件） */
        const val RECIPE_PLUGIN_ID = "agent.recipes"

        // 所有页面脚本都走同一个原生确认；不信任页面传入的“已确认”参数。
    }

    /** 这个名字是不是只读查询 */
    fun isReadQuery(name: String): Boolean = name in READ_QUERIES

    /** 这个查询要申请哪项能力；宿主不认识这个名字就返回 null */
    fun readCapabilityOf(name: String): String? = readCapability(name)

    /** 这个写入要申请哪项能力；宿主不认识这个名字就返回 null */
    fun writeCapabilityOf(name: String): String? = writeCapability(name)

    /** 查询（只读，页面侧）：要求 manifest queries 声明过 + 能力允许 */
    suspend fun query(pluginId: String, manifest: PluginManifest, name: String, params: JSONObject): String {
        requireDeclared(manifest, name)
        requireCapability(manifest, readCapability(name) ?: fail("不认识的查询：$name"))
        return queryInternal(pluginId, name, params)
    }

    /**
     * agent 直连查询：只要插件能力允许就能读，不要求 manifest 逐条列出 actions
     *
     * 权限边界是 capabilities，不是「我们预先替 agent 设计好的动作清单」。
     */
    suspend fun queryForAgent(pluginId: String, manifest: PluginManifest, name: String, params: JSONObject): String {
        requireCapability(manifest, readCapability(name) ?: fail("不认识的查询：$name"))
        return queryInternal(pluginId, name, params)
    }

    private suspend fun queryInternal(pluginId: String, name: String, params: JSONObject): String =
        when (name) {
            "todo.todaySummary" -> todoSummary()
            "todo.listToday" -> todoList()
            "todo.listByDay" -> todoListByDay(params)
            "ledger.summary" -> ledgerSummary(params)
            "ledger.sumByCategory" -> ledgerSumByCategory(params)
            "ledger.list" -> ledgerList(params)
            "weight.summary" -> weightSummary()
            "weight.list" -> weightList()
            "day.list" -> dayList()
            "day.summary" -> daySummary()
            "cycle.prediction" -> cyclePrediction()
            "cycle.status" -> cycleStatus()
            "events.list" -> eventsList(params)
            "events.get" -> eventsGet(params)
            "prefs.get" -> JSONObject()
                .put("value", pluginPrefDao.get(pluginId, params.optString("key")))
                .toString()
            "storage.list" -> storageList(pluginId, params)
            else -> fail("不认识的查询：$name")
        }

    /**
     * 写入
     *
     * @param origin 谁写的：[ORIGIN_USER] = 页面上用户自己动手，[ORIGIN_AGENT] = agent 调工具。
     *        用户写的每一条都会作为事件投进 agent 信箱（去抖合并），
     *        agent 收到后可以重新推理；agent 自己写的不投递，避免自己触发自己。
     */
    suspend fun mutate(
        pluginId: String,
        manifest: PluginManifest,
        name: String,
        params: JSONObject,
        origin: String = ORIGIN_AGENT
    ): String {
        requireCapability(manifest, writeCapability(name) ?: fail("不认识的写入：$name"))
        if (origin == ORIGIN_USER) {
            confirmUserDeletionIfNeeded(pluginId, manifest, name, params)
        }
        val result = mutateInternal(pluginId, name, params, origin)
        dataVersion.update { it + 1 }
        if (origin == ORIGIN_USER) {
            mailbox.postEventDrivenAsync(
                source = "workspace",
                event = name,
                payload = JSONObject()
                    .put("pluginId", pluginId)
                    .put("pluginName", manifest.name)
                    .put("interface", name)
                    .put("params", params)
                    .put("result", runCatching { JSONObject(result) }.getOrDefault(JSONObject()))
            )
        }
        return result
    }

    /**
     * 页面显式上报一次用户动作（`Mobius.emit(event, payload)`）
     *
     * 和 mutate 的自动上报走同一条信箱通道：同一插件短时间内的多次操作会合并成一封信，
     * agent 收到后重新推理（可以改预测、挂 timer、改页面，并回应一句）。
     */
    fun postPageEvent(pluginId: String, pluginName: String, event: String, payload: JSONObject) {
        mailbox.postEventDrivenAsync(
            source = "workspace",
            event = event,
            payload = JSONObject()
                .put("pluginId", pluginId)
                .put("pluginName", pluginName)
                .put("detail", payload)
        )
    }

    private suspend fun mutateInternal(
        pluginId: String,
        name: String,
        params: JSONObject,
        origin: String = ORIGIN_AGENT
    ): String {
        return when (name) {
            "todo.add" -> {
                val content = params.optString("content").trim()
                if (content.isEmpty()) fail("todo.add 需要 content")
                // zone 可选：hot / chill；不传就留空，之后按关键词推导
                val zone = params.optString("zone").trim().takeIf { it.isNotEmpty() }
                val id = todoRepository.add(content, zone)
                JSONObject().put("id", id).toString()
            }

            "todo.setZone" -> {
                val id = params.optLong("id", 0L)
                if (id <= 0) fail("todo.setZone 需要 id")
                // zone 传 hot / chill；传空串 = 恢复成按关键词推导
                val zone = params.optString("zone").trim().takeIf { it.isNotEmpty() }
                todoRepository.setZone(id, zone)
                JSONObject().toString()
            }

            "todo.update" -> {
                val id = params.optLong("id", 0L)
                if (id <= 0) fail("todo.update 需要 id")
                val content = params.optString("content").trim()
                if (content.isEmpty()) fail("todo.update 需要 content")
                todoRepository.updateContent(id, content)
                JSONObject().put("ok", true).put("id", id).toString()
            }

            "todo.setDone" -> {
                val id = params.optLong("id", 0L)
                if (id <= 0) fail("todo.setDone 需要 id")
                todoRepository.setDone(id, params.optBoolean("done", true))
                JSONObject().toString()
            }

            "todo.remove" -> {
                val id = params.optLong("id", 0L)
                if (id <= 0) fail("todo.remove 需要 id")
                todoRepository.delete(id)
                JSONObject().toString()
            }

            "ledger.add" -> {
                val cents = if (params.has("amountCents")) {
                    params.optLong("amountCents")
                } else {
                    Math.round(params.optDouble("amount", 0.0) * 100)
                }
                if (cents == 0L) fail("ledger.add 需要 amount 或 amountCents")
                val note = params.optString("note").trim()
                val requested = params.optString("category").trim()
                val category = when {
                    requested.isNotEmpty() -> normalizeCustomCategory(requested)
                    note.isEmpty() -> "其他"
                    else -> ledgerClassifier.classify(note)
                }
                val id = ledgerDao.insertEntry(
                    LedgerEntryEntity(
                        amountCents = cents,
                        note = note,
                        category = category,
                        occurredAt = params.optLong("occurredAt", System.currentTimeMillis())
                    )
                )
                JSONObject().put("id", id).put("category", category).toString()
            }

            "ledger.setCategory" -> {
                val id = params.optLong("id", 0L)
                if (id <= 0) fail("ledger.setCategory 需要 id")
                val category = normalizeCustomCategory(params.optString("category"))
                val entry = ledgerDao.entryById(id) ?: fail("没有这笔账")
                ledgerDao.updateCategory(id, category)
                // 用户纠正过就记住：下次同一个备注不再问模型
                ledgerClassifier.rememberRule(entry.note, category)
                JSONObject().put("ok", true).toString()
            }

            "ledger.update" -> {
                val id = params.optLong("id", 0L)
                if (id <= 0) fail("ledger.update 需要 id")
                val entry = ledgerDao.entryById(id) ?: fail("没有这笔账")
                val cents = when {
                    params.has("amountCents") -> params.optLong("amountCents", entry.amountCents)
                    params.has("amount") -> Math.round(params.optDouble("amount", entry.amountCents / 100.0) * 100)
                    else -> entry.amountCents
                }
                if (cents == 0L) fail("金额不能为 0")
                val note = if (params.has("note")) params.optString("note").trim() else entry.note
                val category = if (params.has("category")) {
                    normalizeCustomCategory(params.optString("category"))
                } else {
                    entry.category
                }
                val occurredAt = if (params.has("occurredAt")) {
                    params.optLong("occurredAt", entry.occurredAt)
                } else {
                    entry.occurredAt
                }
                ledgerDao.updateEntry(id, cents, note, category, occurredAt)
                if (params.has("category") && note.isNotEmpty()) {
                    ledgerClassifier.rememberRule(note, category)
                }
                JSONObject().put("ok", true).put("id", id).toString()
            }

            "ledger.remove" -> {
                val id = params.optLong("id", 0L)
                if (id <= 0) fail("ledger.remove 需要 id")
                ledgerDao.entryById(id) ?: fail("没有这笔账")
                ledgerDao.deleteEntryById(id)
                JSONObject().put("ok", true).toString()
            }

            "weight.add" -> {
                val kg = params.optDouble("kg", 0.0)
                if (kg <= 0.0) fail("weight.add 需要 kg")
                val id = weightDao.insert(
                    WeightEntity(
                        kg = kg,
                        recordedAt = params.optLong("recordedAt", System.currentTimeMillis()),
                        note = params.optString("note").takeIf { it.isNotBlank() }
                    )
                )
                JSONObject().put("id", id).toString()
            }

            "weight.update" -> {
                val id = params.optLong("id", 0L)
                if (id <= 0) fail("weight.update 需要 id")
                val existing = weightDao.getById(id) ?: fail("没有这条体重记录")
                val kg = if (params.has("kg")) params.optDouble("kg", existing.kg) else existing.kg
                if (kg <= 0.0) fail("weight.update 需要大于 0 的 kg")
                val recordedAt = if (params.has("recordedAt")) {
                    params.optLong("recordedAt", existing.recordedAt)
                } else {
                    existing.recordedAt
                }
                val note = if (params.has("note")) {
                    params.optString("note").trim().takeIf { it.isNotEmpty() }
                } else {
                    existing.note
                }
                weightDao.update(id, kg, recordedAt, note)
                JSONObject().put("ok", true).put("id", id).toString()
            }

            "weight.remove" -> {
                val id = params.optLong("id", 0L)
                if (id <= 0) fail("weight.remove 需要 id")
                weightDao.deleteById(id)
                JSONObject().put("ok", true).toString()
            }

            "day.add" -> addImportantDay(pluginId, params)

            "day.remove" -> {
                val id = params.optLong("id", 0L)
                if (id <= 0) fail("day.remove 需要 id")
                val day = importantDayDao.getAll().firstOrNull { it.id == id }
                importantDayDao.deleteById(id)
                if (day != null) {
                    eventDao.findByTitle(day.title, day.type)?.let {
                        if (it.ownerPluginId == pluginId) {
                            eventScheduler.cancel(it.id)
                            eventDao.deleteById(it.id)
                        }
                    }
                }
                JSONObject().put("ok", true).toString()
            }

            "cycle.add" -> {
                val startDate = params.optString("startDate").trim()
                if (!startDate.matches(Regex("\\d{4}-\\d{2}-\\d{2}"))) {
                    fail("cycle.add 的 startDate 要是 yyyy-MM-dd")
                }
                val id = cycleDao.insert(
                    CycleEntity(
                        startDate = startDate,
                        periodDays = params.optInt("periodDays", 5).coerceIn(1, 15),
                        cycleLength = params.optInt("cycleLength", 28).coerceIn(15, 90)
                    )
                )
                cyclePredictor.reconcile()
                eventScheduler.scheduleAllAsync()
                JSONObject().put("id", id).toString()
            }

            "cycle.remove" -> {
                val id = params.optLong("id", 0L)
                if (id <= 0) fail("cycle.remove 需要 id")
                cycleDao.deleteById(id)
                cyclePredictor.reconcile()
                eventScheduler.scheduleAllAsync()
                JSONObject().put("ok", true).toString()
            }

            "events.add" -> {
                val title = params.optString("title").trim()
                if (title.isEmpty()) fail("events.add 需要 title")
                val atMillis = params.optLong("atMillis", 0L)
                if (atMillis <= 0L) fail("events.add 需要 atMillis（下一次触发时刻，毫秒时间戳）")
                val kind = params.optString("kind").trim().ifBlank { EventEntity.KIND_CUSTOM }
                if (kind == EventEntity.KIND_CYCLE) {
                    fail("经期提醒由经期记录自动推算，不能通过 events.add 创建")
                }
                val repeatRule = normalizeEventRepeat(params.optString("repeatRule"), EventEntity.REPEAT_NONE)
                val notifyBeforeMin = params.optInt("notifyBeforeMin", 0).coerceIn(0, 7 * 24 * 60)
                val note = params.optString("note").trim().takeIf { it.isNotEmpty() }
                val id = eventDao.insert(
                    EventEntity(
                        title = title,
                        kind = kind,
                        atMillis = atMillis,
                        repeatRule = repeatRule,
                        notifyBeforeMin = notifyBeforeMin,
                        note = note,
                        // 插件页面建的提醒归插件管（删插件一起清）；agent 配方建的是宿主级提醒
                        ownerPluginId = pluginId.takeIf { it != RECIPE_PLUGIN_ID },
                        createdBy = if (origin == ORIGIN_USER) "user" else "agent"
                    )
                )
                eventScheduler.scheduleAllAsync()
                val saved = eventDao.getById(id) ?: fail("提醒写入后读不到：$id")
                JSONObject()
                    .put("id", id)
                    .put("event", eventJson(saved))
                    .toString()
            }

            "events.update" -> {
                val id = params.optLong("id", 0L)
                if (id <= 0) fail("events.update 需要 id")
                val existing = eventDao.getById(id) ?: fail("没有这条提醒")
                if (existing.kind == EventEntity.KIND_CYCLE) {
                    fail("经期提醒是按经期记录自动推算的，不能直接改；请改经期记录")
                }
                val title = if (params.has("title")) {
                    params.optString("title").trim().ifBlank { fail("title 不能为空") }
                } else {
                    existing.title
                }
                val atMillis = if (params.has("atMillis")) {
                    params.optLong("atMillis", 0L).also { if (it <= 0L) fail("atMillis 必须大于 0") }
                } else {
                    existing.atMillis
                }
                val repeatRule = if (params.has("repeatRule")) {
                    normalizeEventRepeat(params.optString("repeatRule"), existing.repeatRule)
                } else {
                    existing.repeatRule
                }
                val notifyBeforeMin = if (params.has("notifyBeforeMin")) {
                    params.optInt("notifyBeforeMin", 0).coerceIn(0, 7 * 24 * 60)
                } else {
                    existing.notifyBeforeMin
                }
                val note = if (params.has("note")) {
                    params.optString("note").trim().takeIf { it.isNotEmpty() }
                } else {
                    existing.note
                }
                eventDao.updateEvent(id, title, atMillis, repeatRule, notifyBeforeMin, note)
                eventScheduler.scheduleAllAsync()
                val saved = eventDao.getById(id) ?: fail("提醒更新后读不到：$id")
                JSONObject()
                    .put("ok", true)
                    .put("id", id)
                    .put("event", eventJson(saved))
                    .toString()
            }

            "events.remove" -> {
                val id = params.optLong("id", 0L)
                if (id <= 0) fail("events.remove 需要 id")
                val existing = eventDao.getById(id) ?: fail("没有这条提醒")
                if (existing.kind == EventEntity.KIND_CYCLE) {
                    fail("经期提醒是按经期记录自动推算的，不能直接删；请改经期记录")
                }
                eventScheduler.cancel(id)
                eventDao.deleteById(id)
                eventScheduler.scheduleAllAsync()
                JSONObject().put("ok", true).put("id", id).toString()
            }

            "prefs.set" -> {
                val key = params.optString("key").trim()
                if (key.isEmpty()) fail("prefs.set 需要 key")
                pluginPrefDao.put(
                    PluginPrefEntity(
                        pluginId = pluginId,
                        prefKey = key,
                        value = params.optString("value")
                    )
                )
                JSONObject().toString()
            }

            "storage.put" -> {
                val collection = params.optString("collection").trim()
                if (collection.isEmpty()) fail("storage.put 需要 collection")
                // 非对象写进去之后 storage.list 解析不出来会被跳过 —— 写入时就拒掉
                val doc = params.optJSONObject("doc") ?: fail("doc 要是 JSON 对象")
                val id = pluginStorageDao.insert(
                    PluginStorageEntity(
                        pluginId = pluginId,
                        collection = collection,
                        docJson = doc.toString()
                    )
                )
                JSONObject().put("id", id).toString()
            }

            "storage.remove" -> {
                val id = params.optLong("id", 0L)
                if (id <= 0) fail("storage.remove 需要 id")
                val removed = pluginStorageDao.deleteById(pluginId, id)
                if (removed == 0) fail("没有这一行：$id")
                JSONObject().put("ok", true).toString()
            }

            else -> fail("不认识的写入：$name")
        }
    }

    /**
     * 可见页面上的永久删除先经过原生统一确认。
     * Agent 走 [ORIGIN_AGENT]，仍可按用户已经下达的指令执行后台任务。
     */
    private suspend fun confirmUserDeletionIfNeeded(
        pluginId: String,
        manifest: PluginManifest,
        name: String,
        params: JSONObject
    ) {
        val softDelete = name == "storage.put" &&
            params.optJSONObject("doc")?.optBoolean("deleted", false) == true
        val destructiveName = isDestructiveMutationName(name)
        if (!softDelete && !destructiveName) return

        val details = deletionDetails(pluginId, manifest, name, params)
        val approved = deletionConfirmer.awaitConfirmation(
            pluginId = pluginId,
            pluginName = manifest.name,
            title = details.first,
            message = details.second
        )
        if (!approved) throw PluginDeletionCancelledException()
    }

    private fun isDestructiveMutationName(name: String): Boolean {
        val action = name.substringAfterLast('.').lowercase()
        return action in setOf(
            "remove", "delete", "clear", "destroy", "purge",
            "removeall", "deleteall", "clearall"
        )
    }

    private suspend fun deletionDetails(
        pluginId: String,
        manifest: PluginManifest,
        name: String,
        params: JSONObject
    ): Pair<String, String> {
        val genericObject = "「${manifest.name}」里的这条记录"
        val objectDescription = when (name) {
            "todo.remove" -> {
                val id = params.optLong("id", 0L)
                val todo = todoRepository.getById(id)
                todo?.content?.let { "待办「${brief(it)}」" } ?: "这条待办"
            }

            "weight.remove" -> {
                val id = params.optLong("id", 0L)
                val weight = weightDao.getAll().firstOrNull { it.id == id }
                weight?.let { "%.1f kg 的体重记录".format(it.kg) } ?: "这条体重记录"
            }

            "day.remove" -> {
                val id = params.optLong("id", 0L)
                val day = importantDayDao.getAll().firstOrNull { it.id == id }
                day?.title?.let { "重要日子「${brief(it)}」" } ?: "这个重要日子"
            }

            "cycle.remove" -> {
                val id = params.optLong("id", 0L)
                val cycle = cycleDao.getAll().firstOrNull { it.id == id }
                cycle?.startDate?.let { "$it 的经期记录" } ?: "这次经期记录"
            }

            "events.remove" -> {
                val id = params.optLong("id", 0L)
                val event = eventDao.getById(id)
                event?.title?.let { "提醒「${brief(it)}」" } ?: "这条提醒"
            }

            "storage.remove" -> {
                val collection = params.optString("collection").trim()
                val id = params.optLong("id", 0L)
                val doc = if (collection.isNotEmpty() && id > 0) {
                    pluginStorageDao.getById(pluginId, collection, id)
                        ?.let { runCatching { JSONObject(it.docJson) }.getOrNull() }
                } else {
                    null
                }
                storageObjectDescription(doc, manifest.name)
            }

            "storage.put" -> storageObjectDescription(
                params.optJSONObject("doc"),
                manifest.name
            )

            else -> genericObject
        }

        val title = when (name) {
            "todo.remove" -> "删掉这条待办？"
            "weight.remove" -> "删掉这条体重记录？"
            "day.remove" -> "删掉这个重要日子？"
            "cycle.remove" -> "删掉这次经期记录？"
            "events.remove" -> "删掉这条提醒？"
            else -> "删掉这条记录？"
        }
        val consequence = when (name) {
            "day.remove" -> "它对应的提醒也会一起取消"
            else -> "删除后无法恢复"
        }
        return title to "$objectDescription 会被永久删除，$consequence。确定要继续吗？"
    }

    private fun storageObjectDescription(doc: JSONObject?, pluginName: String): String {
        if (doc == null) return "「$pluginName」里的这条记录"
        val label = listOf("title", "name", "content", "food", "note", "startDate")
            .firstNotNullOfOrNull { key ->
                doc.optString(key).trim().takeIf { it.isNotEmpty() }
            }
        return if (label.isNullOrBlank()) {
            "「$pluginName」里的这条记录"
        } else {
            "「$pluginName」的「${brief(label)}」"
        }
    }

    private fun brief(text: String, maxLength: Int = 42): String =
        text.replace(Regex("\\s+"), " ").trim().let {
            if (it.length <= maxLength) it else it.take(maxLength - 1) + "…"
        }

    // ── 具体查询 ──

    private suspend fun todoSummary(): String {
        val all = todoRepository.getToday()
        val undone = all.count { !it.done }
        val text = when {
            all.isEmpty() -> "今天还没安排"
            undone == 0 -> "今天都做完了"
            else -> "今天 $undone 件没做"
        }
        return JSONObject().put("text", text).toString()
    }

    private suspend fun todoList(): String {
        val today = todoRepository.todayKey()
        val items = JSONArray()
        todoRepository.getToday().forEach { items.put(todoJson(it, today)) }
        return JSONObject()
            .put("dayKey", today)
            .put("isToday", true)
            .put("items", items)
            .toString()
    }

    /** 查某一天原本的待办清单（历史回看：完成状态保留，未完成的已经顺延到今天的列表里） */
    private suspend fun todoListByDay(params: JSONObject): String {
        val dayKey = params.optString("dayKey").trim()
        if (!dayKey.matches(Regex("\\d{8}"))) {
            fail("todo.listByDay 需要 yyyyMMdd 格式的 dayKey")
        }
        val today = todoRepository.todayKey()
        val items = JSONArray()
        todoRepository.getByDay(dayKey).forEach { items.put(todoJson(it, today)) }
        return JSONObject()
            .put("dayKey", dayKey)
            .put("isToday", dayKey == today)
            .put("items", items)
            .toString()
    }

    private fun todoJson(todo: TodoEntity, todayKey: String): JSONObject = JSONObject()
        .put("id", todo.id)
        .put("content", todo.content)
        .put("done", todo.done)
        // 实际落在哪个区（手动分区优先，否则按关键词推导）
        .put("zone", TodoZones.zoneOf(todo.content, todo.zone))
        // 是不是用户手动分的区
        .put("zoneManual", todo.zone != null)
        .put("dayKey", todo.dayKey)
        .put("doneAt", todo.doneAt)
        .put("createdAt", todo.createdAt)
        // 是不是从更早的日子顺延过来的（界面可据此标「顺延」）
        .put("carried", todo.dayKey < todayKey)

    private suspend fun ledgerSummary(params: JSONObject): String {
        val (from, to) = monthRange(params)
        val total = ledgerDao.totalBetween(from, to)
        val yuan = total / 100.0
        val calendar = Calendar.getInstance().apply { timeInMillis = from }
        val isCurrentMonth = currentMonthRange().first == from
        val label = if (isCurrentMonth) "本月" else "${calendar.get(Calendar.MONTH) + 1} 月"
        val text = if (total == 0L) "$label 还没记账" else "$label %,.0f 元".format(yuan)
        return JSONObject()
            .put("text", text)
            .put("totalCents", total)
            .put("from", from)
            .put("to", to)
            .put("aiClassifyAvailable", aiConfigStore.config.value.isValid)
            .toString()
    }

    private suspend fun ledgerSumByCategory(params: JSONObject): String {
        val (from, to) = monthRange(params)
        val items = JSONArray()
        ledgerDao.sumByCategory(from, to).forEach { row ->
            items.put(JSONObject().put("category", row.category).put("totalCents", row.total))
        }
        return JSONObject()
            .put("items", items)
            .put("totalCents", ledgerDao.totalBetween(from, to))
            .toString()
    }

    private suspend fun ledgerList(params: JSONObject): String {
        val (from, to) = monthRange(params)
        val items = JSONArray()
        ledgerDao.entriesBetween(from, to).take(200).forEach { entry ->
            items.put(
                JSONObject()
                    .put("id", entry.id)
                    .put("amountCents", entry.amountCents)
                    .put("note", entry.note)
                    .put("category", entry.category)
                    .put("occurredAt", entry.occurredAt)
            )
        }
        return JSONObject()
            .put("items", items)
            .put("from", from)
            .put("to", to)
            .toString()
    }

    private suspend fun weightSummary(): String {
        val latest = weightDao.latest()
            ?: return JSONObject().put("text", "还没记过体重").toString()
        val all = weightDao.getAll()
        val first = all.firstOrNull()
        val change = if (first != null && first.id != latest.id) latest.kg - first.kg else null
        val text = buildString {
            append("最新 %.1f kg".format(latest.kg))
            if (change != null) {
                append("，比第一次 %+.1f kg".format(change))
            }
        }
        return JSONObject()
            .put("text", text)
            .put("latestKg", latest.kg)
            .put("count", all.size)
            .put("firstKg", first?.kg ?: latest.kg)
            .put("changeKg", change ?: 0.0)
            .put("latestAt", latest.recordedAt)
            .toString()
    }

    private suspend fun weightList(): String {
        val items = JSONArray()
        weightDao.getAll().forEach { row ->
            items.put(
                JSONObject()
                    .put("id", row.id)
                    .put("kg", row.kg)
                    .put("recordedAt", row.recordedAt)
                    .put("note", row.note)
            )
        }
        return JSONObject().put("items", items).toString()
    }

    private suspend fun eventsList(params: JSONObject): String {
        val includeCycle = params.optBoolean("includeCycle", true)
        val items = JSONArray()
        eventDao.getAll()
            .filter { it.atMillis > 0 && (includeCycle || it.kind != EventEntity.KIND_CYCLE) }
            .forEach { items.put(eventJson(it)) }
        return JSONObject().put("items", items).toString()
    }

    private suspend fun eventsGet(params: JSONObject): String {
        val id = params.optLong("id", 0L)
        if (id <= 0) fail("events.get 需要 id")
        val event = eventDao.getById(id) ?: fail("没有这条提醒")
        return eventJson(event).toString()
    }

    private fun eventJson(event: EventEntity): JSONObject = JSONObject()
        .put("id", event.id)
        .put("title", event.title)
        .put("kind", event.kind)
        .put("atMillis", event.atMillis)
        .put("repeatRule", event.repeatRule)
        .put("notifyBeforeMin", event.notifyBeforeMin)
        .put("note", event.note ?: JSONObject.NULL)
        .put("ownerPluginId", event.ownerPluginId ?: JSONObject.NULL)
        .put("createdBy", event.createdBy)
        .put("lastFiredAt", event.lastFiredAt)

    private fun normalizeEventRepeat(raw: String, fallback: String): String {
        val rule = raw.trim().ifBlank { fallback }
        val allowed = setOf(
            EventEntity.REPEAT_NONE,
            EventEntity.REPEAT_DAILY,
            EventEntity.REPEAT_YEARLY,
            EventEntity.REPEAT_MONTHLY
        )
        if (rule !in allowed) fail("repeatRule 只能是 none / daily / yearly / monthly")
        return rule
    }

    private suspend fun storageList(pluginId: String, params: JSONObject): String {
        val collection = params.optString("collection").trim()
        if (collection.isEmpty()) fail("storage.list 需要 collection")
        val offset = params.optInt("offset", 0).coerceAtLeast(0)
        val limit = params.optInt("limit", 500).coerceIn(1, 500)
        val items = JSONArray()
        pluginStorageDao.list(pluginId, collection, limit, offset).forEach { row ->
            val doc = runCatching { JSONObject(row.docJson) }.getOrElse { error ->
                Log.w("PluginHostApi", "storage.list 跳过解析不了的行：$pluginId/$collection#${row.id}", error)
                return@forEach
            }
            // `_id` 是这一行在宿主里的 id —— 页面要靠它删掉某一条
            doc.put("_id", row.id)
            items.put(doc)
        }
        return JSONObject()
            .put("items", items)
            .put("total", pluginStorageDao.count(pluginId, collection))
            .toString()
    }

    // ── 能力映射 ──

    private fun readCapability(name: String): String? = when {
        name.startsWith("todo.") -> "db:read:todo"
        name.startsWith("ledger.") -> "db:read:ledger"
        name.startsWith("weight.") -> "db:read:weight"
        name.startsWith("day.") -> "db:read:important_days"
        name.startsWith("cycle.") -> "db:read:cycles"
        name.startsWith("events.") -> "db:read:events"
        name.startsWith("prefs.") -> "prefs"
        name.startsWith("storage.") -> "storage"
        else -> null
    }

    private fun writeCapability(name: String): String? = when {
        name.startsWith("todo.") -> "db:write:todo"
        name.startsWith("ledger.") -> "db:write:ledger"
        name.startsWith("weight.") -> "db:write:weight"
        name.startsWith("day.") -> "db:write:important_days"
        name.startsWith("cycle.") -> "db:write:cycles"
        name.startsWith("events.") -> "db:write:events"
        name.startsWith("prefs.") -> "prefs"
        name.startsWith("storage.") -> "storage"
        else -> null
    }

    private fun requireDeclared(manifest: PluginManifest, name: String) {
        if (name !in manifest.queries) fail("manifest 没声明查询：$name")
    }

    private fun requireCapability(manifest: PluginManifest, cap: String) {
        if (cap !in manifest.capabilities) fail("没申请能力：$cap")
    }

    private fun fail(message: String): Nothing = throw PluginException(message)

    // ── 重要日子 / 经期 ──

    private suspend fun dayList(): String {
        val today = java.time.LocalDate.now()
        val items = JSONArray()
        importantDayDao.getAll().forEach { day ->
            val isCountUp = day.direction == ImportantDayEntity.DIRECTION_COUNTUP && day.year != null
            val startDate = day.year?.let { year ->
                runCatching { java.time.LocalDate.of(year, day.month, day.day) }.getOrNull()
            }
            val nextDate = if (isCountUp && startDate != null) {
                startDate
            } else {
                nextOccurrenceDate(day.month, day.day, today)
            }
            items.put(
                JSONObject()
                    .put("id", day.id)
                    .put("title", day.title)
                    .put("type", day.type)
                    .put("month", day.month)
                    .put("day", day.day)
                    .put("year", day.year)
                    .put("note", day.note)
                    .put("remindBeforeDays", day.remindBeforeDays)
                    .put("direction", if (isCountUp) "countup" else "countdown")
                    .put("daysLeft", daysUntil(day))
                    .put(
                        "daysSince",
                        if (isCountUp && startDate != null) {
                            java.time.temporal.ChronoUnit.DAYS.between(startDate, today).toInt()
                        } else {
                            0
                        }
                    )
                    .put("nextDate", nextDate.toString())
                    .put("weekday", nextDate.dayOfWeek.value)
            )
        }
        return JSONObject().put("items", items).toString()
    }

    private suspend fun daySummary(): String {
        val all = importantDayDao.getAll()
        if (all.isEmpty()) {
            return JSONObject().put("text", "还没记重要的日子").toString()
        }
        val nearest = all.minByOrNull { daysUntil(it) } ?: return JSONObject().put("text", "").toString()
        val left = daysUntil(nearest)
        val text = if (left <= 0) "今天是${nearest.title}" else "${nearest.title}还有 $left 天"
        return JSONObject().put("text", text).toString()
    }

    private suspend fun cyclePrediction(): String {
        val next = cyclePredictor.nextStartMillis()
            ?: return JSONObject().put("nextStart", 0L).put("averageLength", 0)
                .put("text", "还没记录").toString()

        val text = runCatching {
            "下次 %s".format(
                java.text.SimpleDateFormat("M月d日", java.util.Locale.CHINA)
                    .format(java.util.Date(next))
            )
        }.getOrDefault("已记录")

        return JSONObject()
            .put("nextStart", next)
            .put("averageLength", cyclePredictor.averageLength())
            .put("text", text)
            .toString()
    }

    private suspend fun cycleStatus(): String {
        val records = cycleDao.recent(6)
        val items = JSONArray()
        records.forEach { record ->
            items.put(
                JSONObject()
                    .put("id", record.id)
                    .put("startDate", record.startDate)
                    .put("periodDays", record.periodDays)
                    .put("cycleLength", record.cycleLength)
            )
        }
        val next = cyclePredictor.nextStartMillis()
        val nextDate = next?.let {
            java.time.Instant.ofEpochMilli(it)
                .atZone(java.time.ZoneId.systemDefault())
                .toLocalDate()
                .toString()
        }.orEmpty()
        val daysUntilNext = if (nextDate.isNotEmpty()) {
            java.time.temporal.ChronoUnit.DAYS
                .between(java.time.LocalDate.now(), java.time.LocalDate.parse(nextDate))
                .toInt()
        } else {
            0
        }
        val reminders = JSONArray()
        eventDao.getAll().filter { it.kind == EventEntity.KIND_CYCLE }.forEach { event ->
            reminders.put(
                JSONObject()
                    .put("id", event.id)
                    .put("title", event.title)
                    .put("atMillis", event.atMillis)
            )
        }
        val text = when {
            records.isEmpty() -> "还没记录"
            nextDate.isEmpty() -> "有记录，但算不出下次"
            daysUntilNext <= 0 -> "就是今天"
            else -> "下次 $nextDate，还有 $daysUntilNext 天"
        }
        return JSONObject()
            .put("records", items)
            .put("averageLength", cyclePredictor.averageLength())
            .put("nextStart", next ?: 0L)
            .put("nextStartDate", nextDate)
            .put("daysUntilNext", daysUntilNext)
            .put("reminders", reminders)
            .put("text", text)
            .toString()
    }

    private suspend fun addImportantDay(pluginId: String, params: JSONObject): String {
        val title = params.optString("title").trim()
        if (title.isEmpty()) fail("day.add 需要 title")
        val type = params.optString("type").trim().ifBlank { ImportantDayEntity.TYPE_OTHER }
        val month = params.optInt("month", 0)
        val dayOfMonth = params.optInt("day", 0)
        if (month !in 1..12) fail("day.add 的 month 要是 1-12")
        if (dayOfMonth !in 1..31) fail("day.add 的 day 要是 1-31")

        val direction = params.optString("direction").trim()
            .let { if (it == ImportantDayEntity.DIRECTION_COUNTUP) it else ImportantDayEntity.DIRECTION_COUNTDOWN }
        val year = params.optInt("year", 0).takeIf { it > 1900 }
        if (direction == ImportantDayEntity.DIRECTION_COUNTUP && year == null) {
            fail("正数日（countup）需要 year，否则算不出已经多少天")
        }

        val remindBeforeDays = params.optInt("remindBeforeDays", 3).coerceIn(0, 30)
        val id = importantDayDao.upsert(
            ImportantDayEntity(
                title = title,
                type = type,
                month = month,
                day = dayOfMonth,
                year = year,
                note = params.optString("note").takeIf { it.isNotBlank() },
                remindBeforeDays = remindBeforeDays,
                direction = direction
            )
        )

        // 倒数日默认每年提醒；正数日只有显式要求才每年提醒
        val remindYearly = params.optBoolean(
            "remindYearly",
            direction == ImportantDayEntity.DIRECTION_COUNTDOWN
        )
        val at = nextOccurrenceMillis(month, dayOfMonth, remindBeforeDays)
        val existing = eventDao.findByTitle(title, type)
        if (!remindYearly) {
            existing?.let {
                if (it.ownerPluginId == pluginId) {
                    eventScheduler.cancel(it.id)
                    eventDao.deleteById(it.id)
                }
            }
            return JSONObject().put("id", id).put("remindAt", 0L).toString()
        }
        if (existing != null) {
            eventDao.reschedule(
                id = existing.id,
                atMillis = at,
                // 提前量已经体现在 atMillis 里；这里记下来是让到点那句提醒能说「还有 N 天」
                notifyBeforeMin = remindBeforeDays * 24 * 60,
                note = params.optString("note").takeIf { it.isNotBlank() }
            )
        } else {
            eventDao.insert(
                EventEntity(
                    title = title,
                    kind = type,
                    atMillis = at,
                    repeatRule = EventEntity.REPEAT_YEARLY,
                    notifyBeforeMin = remindBeforeDays * 24 * 60,
                    note = params.optString("note").takeIf { it.isNotBlank() },
                    ownerPluginId = pluginId,
                    createdBy = "agent"
                )
            )
        }
        eventScheduler.scheduleAllAsync()

        return JSONObject().put("id", id).put("remindAt", at).toString()
    }

    private fun daysUntil(day: ImportantDayEntity): Int {
        val today = java.time.LocalDate.now()
        val occurrence = nextOccurrenceDate(day.month, day.day, today)
        return java.time.temporal.ChronoUnit.DAYS.between(today, occurrence).toInt()
    }

    private fun nextOccurrenceDate(month: Int, day: Int, today: java.time.LocalDate): java.time.LocalDate {
        fun safeDate(year: Int): java.time.LocalDate {
            val safeDay = day.coerceAtMost(
                java.time.LocalDate.of(year, month, 1).lengthOfMonth()
            )
            return java.time.LocalDate.of(year, month, safeDay)
        }
        val thisYear = safeDate(today.year)
        return if (thisYear.isBefore(today)) safeDate(today.year + 1) else thisYear
    }

    private fun nextOccurrenceMillis(month: Int, day: Int, remindBeforeDays: Int): Long {
        val date = nextOccurrenceDate(month, day, java.time.LocalDate.now())
            .minusDays(remindBeforeDays.toLong())
        return date.atTime(9, 0)
            .atZone(java.time.ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()
    }

    private fun normalizeCustomCategory(raw: String): String {
        val category = raw.trim().take(12)
        if (category.isEmpty()) fail("category 不能为空")
        return category
    }

    private fun monthRange(params: JSONObject): Pair<Long, Long> {
        val (currentFrom, currentTo) = currentMonthRange()
        val from = params.optLong("from", currentFrom)
        val to = params.optLong("to", currentTo)
        if (from >= to) fail("时间区间无效")
        return from to to
    }

    private fun currentMonthRange(): Pair<Long, Long> {
        val start = Calendar.getInstance().apply {
            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val from = start.timeInMillis
        start.add(Calendar.MONTH, 1)
        return from to start.timeInMillis
    }
}

/** 插件调用出错（参数不合法 / 越权 / 未知接口） */
open class PluginException(message: String) : IllegalArgumentException(message)
