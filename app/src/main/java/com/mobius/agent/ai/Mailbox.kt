package com.mobius.agent.ai

import android.util.Log
import com.mobius.agent.data.local.dao.MailDao
import com.mobius.agent.data.local.entity.MailEntity
import com.mobius.agent.data.local.entity.MailKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * agent 信箱 —— 所有消息的唯一入口
 *
 * agent 的五种消息全部先落库，再由**唯一一个**消费者（[MailboxRunner]）按顺序处理：
 *
 * | # | 消息 | 触发源 | 优先级 | 会被用户消息顶掉吗 |
 * |---|---|---|---|---|
 * | ① | 回复用户 | 聊天页发消息 | 0 | —— |
 * | ② | 自己 set 的 wakeup | [TimerScheduler] | 3 | **会** |
 * | ③ | 自己为事件设的 timer | [com.mobius.agent.events.EventScheduler] | 1 | 不会（不能漏） |
 * | ④ | 事件驱动（工作区更新 / 被投喂） | 插件写操作、投喂 | 2 | 不会 |
 * | ⑤ | 随机抛硬币 | [CoinFlipPlanner] | 4 | 不会 |
 *
 * 这样做的理由（对齐 Anthropic《Building always-on agents》的 event inbox）：
 * - 两个事件同时到达时，不会跑出两轮互相踩的 agent；
 * - 进程被杀，正在排队的事件不会丢；
 * - 用户消息可以**插队**：它正在回话时，wakeup 就别再插嘴了。
 */
@Singleton
class Mailbox @Inject constructor(
    private val mailDao: MailDao
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _signals = MutableSharedFlow<Unit>(extraBufferCapacity = 16)
    /** 有新信了：消费者被唤醒 */
    val signals: SharedFlow<Unit> = _signals.asSharedFlow()

    /**
     * ① 用户在聊天页说了话
     *
     * 顺手把排队的 **wakeup** 顶掉 —— 用户既然开口了，
     * 「我等会儿自己再看一眼」那一眼就没必要单独看。
     * 事件 timer 不动：那是不能漏的事。
     */
    suspend fun postUserMessage(
        sourceKey: String,
        text: String,
        imageBase64: String? = null,
        imageMime: String = "image/jpeg",
        imagePath: String? = null,
        displayText: String? = null,
        conversationId: Long = 0L
    ): String {
        val superseded = mailDao.supersedePendingWakeups(System.currentTimeMillis())
        if (superseded > 0) {
            Log.i(TAG, "用户消息插队，顶掉 $superseded 个 wakeup")
        }
        val payload = JSONObject()
            .put("text", text)
            .put("imageMime", imageMime)
        imageBase64?.let { payload.put("imageBase64", it) }
        imagePath?.let { payload.put("imagePath", it) }
        // 落库用的气泡正文；只发图时是空串（不能省，省了就退回模型那句提示语了）
        displayText?.let { payload.put("displayText", it) }
        // 绑定发送时所在会话：造插件期间消息会在信箱排队，处理时用户可能已切到别的会话，
        // 不能再用「处理时的当前会话」落库 / 回复，否则会串会话。
        if (conversationId > 0L) payload.put("conversationId", conversationId)
        insert(
            MailEntity(
                kind = MailKind.USER_MESSAGE,
                sourceKey = sourceKey,
                payload = payload.toString(),
                priority = MailKind.priorityOf(MailKind.USER_MESSAGE)
            )
        )
        return sourceKey
    }

    /** ② 自己 set 的 wakeup 到点 */
    suspend fun postWakeupDue(timerId: Long, atMillis: Long, name: String, reason: String) {
        insert(
            MailEntity(
                kind = MailKind.WAKEUP_DUE,
                sourceKey = "wakeup:$timerId:$atMillis",
                payload = JSONObject()
                    .put("timerId", timerId)
                    .put("name", name)
                    .put("reason", reason)
                    .toString(),
                priority = MailKind.priorityOf(MailKind.WAKEUP_DUE)
            )
        )
    }

    /** ③ 自己为事件设的 timer 到点（生日、交房租、经期……不能漏） */
    suspend fun postEventTimerDue(
        eventId: Long,
        atMillis: Long,
        title: String,
        kind: String,
        note: String?,
        notifyBeforeMin: Int = 0
    ) {
        insert(
            MailEntity(
                kind = MailKind.EVENT_TIMER_DUE,
                sourceKey = "eventtimer:$eventId:$atMillis",
                payload = JSONObject()
                    .put("eventId", eventId)
                    .put("title", title)
                    .put("kind", kind)
                    .put("note", note ?: "")
                    .put("notifyBeforeMin", notifyBeforeMin)
                    .toString(),
                priority = MailKind.priorityOf(MailKind.EVENT_TIMER_DUE)
            )
        )
    }

    /**
     * ④ 事件驱动的主动消息
     *
     * @param source `workspace`（工作区状态更新）或 `feed`（被投喂了大白饭）
     */
    suspend fun postEventDriven(source: String, event: String, payload: JSONObject) {
        val bucket = System.currentTimeMillis() / MERGE_WINDOW_MS
        val key = "event:$source:$bucket"
        val existing = mailDao.findBySourceKey(key)
        if (existing != null && existing.state == MailEntity.STATE_PENDING) {
            // 同一来源短时间内的多次变化合并成一封信
            val events = JSONArray()
            runCatching {
                val old = JSONObject(existing.payload).optJSONArray("events")
                if (old != null) for (i in 0 until old.length()) events.put(old.get(i))
            }
            events.put(JSONObject().put("event", event).put("payload", payload))
            val merged = JSONObject()
                .put("source", source)
                .put("events", events)
            if (mailDao.updatePayload(existing.id, merged.toString()) > 0) {
                Log.i(TAG, "合并进已有事件信：$source / $event")
                return
            }
        }
        // 同一桶里的第二封不能复用 sourceKey：那一封已经被领走 / 处理完了，
        // insertIgnore 会把这批操作**静默吞掉**。换一个新 key 重新投。
        val insertKey = if (existing != null) "$key:${UUID.randomUUID()}" else key
        insert(
            MailEntity(
                kind = MailKind.EVENT_DRIVEN,
                sourceKey = insertKey,
                payload = JSONObject()
                    .put("source", source)
                    .put("events", JSONArray().put(JSONObject().put("event", event).put("payload", payload)))
                    .toString(),
                priority = MailKind.priorityOf(MailKind.EVENT_DRIVEN)
            )
        )
    }

    /** ⑤ 随机抛硬币命中：只说明时机，内容由统一的 agent loop 自己判断 */
    suspend fun postCoinFlip(windowId: String, dayKey: String) {
        insert(
            MailEntity(
                kind = MailKind.COIN_FLIP,
                sourceKey = "coin:$windowId:$dayKey",
                payload = JSONObject()
                    .put("window", windowId)
                    .toString(),
                priority = MailKind.priorityOf(MailKind.COIN_FLIP)
            )
        )
    }

    /** 插件提案：只写一条带标记的聊天消息，等用户点「让它做」 */
    suspend fun postProposal(
        id: String,
        name: String,
        reason: String,
        plan: String,
        /** 提案所在会话；避免用户中途切会话后卡片落错地方。0 = 退回当前会话 */
        conversationId: Long = 0L
    ) {
        insert(
            MailEntity(
                kind = MailKind.PROPOSAL,
                sourceKey = "proposal:$id:${UUID.randomUUID()}",
                payload = JSONObject()
                    .put("id", id)
                    .put("name", name)
                    .put("reason", reason)
                    .put("plan", plan)
                    .put("conversationId", conversationId)
                    .toString(),
                priority = MailKind.priorityOf(MailKind.PROPOSAL)
            )
        )
    }

    /**
     * 用户确认了插件提案：排队造插件
     *
     * 造插件也走信箱，是为了和用户消息 / 主动行为共用同一把串行锁 ——
     * 不走信箱的话，会和 timer / 抛硬币的主动行为同时调模型、同时写会话。
     */
    suspend fun postPluginBuild(
        sourceKey: String,
        pluginId: String,
        name: String,
        reason: String,
        plan: String,
        /** 提案卡所在会话：构建汇报固定落回这里，0 表示调用方未指定（退回当前会话） */
        conversationId: Long = 0L,
        /** 提案气泡的消息 id 与原始正文：构建失败 / 停止时由信箱侧把卡片回退成可再点 */
        messageId: Long = 0L,
        originalContent: String = ""
    ) {
        insert(
            MailEntity(
                kind = MailKind.PLUGIN_BUILD,
                sourceKey = sourceKey,
                payload = JSONObject()
                    .put("pluginId", pluginId)
                    .put("name", name)
                    .put("reason", reason)
                    .put("plan", plan)
                    .put("conversationId", conversationId)
                    .put("messageId", messageId)
                    .put("originalContent", originalContent)
                    .toString(),
                priority = MailKind.priorityOf(MailKind.PLUGIN_BUILD)
            )
        )
    }

    /** 非 suspend 场景（插件写入、Worker、UI 事件） */
    fun postEventDrivenAsync(source: String, event: String, payload: JSONObject) {
        scope.launch { runCatching { postEventDriven(source, event, payload) } }
    }

    private suspend fun insert(mail: MailEntity) {
        val id = mailDao.insertIgnore(mail)
        if (id > 0) {
            Log.i(TAG, "投信 ${mail.kind} ${mail.sourceKey}")
            _signals.tryEmit(Unit)
        } else {
            Log.d(TAG, "重复信件已忽略：${mail.sourceKey}")
        }
    }

    companion object {
        private const val TAG = "Mailbox"

        /** 同一来源这段时间内的多次变化合并成一封信 */
        const val MERGE_WINDOW_MS = 30_000L
    }
}
