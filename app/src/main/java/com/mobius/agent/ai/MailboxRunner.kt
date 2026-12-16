package com.mobius.agent.ai

import android.util.Log
import com.mobius.agent.AppVisibility
import com.mobius.agent.data.local.dao.MailDao
import com.mobius.agent.data.local.entity.MailEntity
import com.mobius.agent.data.local.entity.MailKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 信箱的唯一消费者
 *
 * 对齐 Anthropic《Building always-on agents》：
 * - 「一个信箱同一时刻只有一个活跃 worker」→ 这里的 [mutex] + 数据库原子领取；
 * - 「把待处理的事件合并成一次 run」→ 同一批里的插件事件按插件合并；
 * - 「事件先落库再处理，崩了也不丢」→ 领走前信已经在 [MailEntity] 里；
 * - 「用户消息优先」→ 优先级 0，先处理。
 *
 * 三类主动消息在这里分流：
 * - **事件驱动**：插件页面里用户的写操作（[MailKind.PLUGIN_EVENT]）；
 * - **timer 到点**：agent 自己挂的 timer（[MailKind.TIMER_DUE]）；
 * - **抛硬币**：按作息窗口掷中的那一封（[MailKind.COIN_FLIP]）。
 * 另外还有不能漏的**事件提醒**（[MailKind.EVENT_DUE]）。
 *
 * 通知策略：只有用户**不在聊天页**时才弹系统通知，通知正文就是 agent 说的那句话。
 */
@Singleton
class MailboxRunner @Inject constructor(
    private val mailDao: MailDao,
    private val mailbox: Mailbox,
    private val fishBrain: FishBrain,
    private val notifier: FishNotifier,
    private val aiConfigStore: AiConfigStore,
    private val coinFlipPlanner: CoinFlipPlanner
) {

    /** 一次用户轮：firstReply 在首条可见消息落库后完成，done 等后台工作结束。 */
    private class UserTurn(
        val onChunk: (String) -> Unit,
        val onReset: () -> Unit,
        val onWorking: (Boolean) -> Unit,
        val firstReply: CompletableDeferred<String>,
        val done: CompletableDeferred<String>
    ) {
        /** 等待方已经超时离开：这一轮不能再往聊天页吐字 */
        @Volatile
        var dropped: Boolean = false
    }

    /** 一次插件构建：排在信箱里串行跑，结果回传给聊天页。 */
    private class BuildTurn(
        val onWorking: (Boolean) -> Unit,
        val done: CompletableDeferred<Boolean>
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutex = Mutex()
    private var loop: Job? = null
    private val waiters = ConcurrentHashMap<String, UserTurn>()
    private val buildWaiters = ConcurrentHashMap<String, BuildTurn>()

    /** 当前用户轮的实际 agent 任务；停止生成时取消，避免旧轮继续写数据。 */
    @Volatile
    private var activeUserWork: Job? = null

    /** 当前正在跑的造插件任务；停止生成时取消 */
    @Volatile
    private var activeBuildWork: Job? = null

    /** 已经投出去、还没被领取的用户信 sourceKey；停止生成时要把它终结掉 */
    @Volatile
    private var pendingUserSourceKey: String? = null

    /** 已经投出去、还没被领取的造插件信 sourceKey */
    @Volatile
    private var pendingBuildSourceKey: String? = null

    private class UserStoppedException : CancellationException("用户停止生成")

    fun stopCurrentUserWork() {
        val work = activeUserWork
        if (work != null) {
            work.cancel(UserStoppedException())
            return
        }
        val build = activeBuildWork
        if (build != null) {
            build.cancel(UserStoppedException())
            return
        }
        // 信还没被领取：只取消协程没用，等它被领走照样会回话。
        // 直接把那条 PENDING 信终结掉，并让等待方立刻收到「已停止」。
        val key = pendingUserSourceKey ?: pendingBuildSourceKey ?: return
        scope.launch {
            runCatching {
                mailDao.findBySourceKey(key)
                    ?.takeIf { it.state == MailEntity.STATE_PENDING }
                    ?.let { finish(it, MailEntity.STATE_DEAD, "用户停止生成") }
            }.onFailure { Log.w(TAG, "终止待处理信失败：${it.message}") }
            val stopped = UserStoppedException()
            waiters.remove(key)?.let {
                it.firstReply.completeExceptionally(stopped)
                it.done.completeExceptionally(stopped)
            }
            buildWaiters.remove(key)?.done?.completeExceptionally(stopped)
        }
    }

    /** 启动常驻消费者（App 进程活着时由它处理） */
    fun start() {
        if (loop?.isActive == true) return
        loop = scope.launch {
            Log.i(TAG, "信箱消费者已启动")
            while (isActive) {
                runCatching {
                    // 抛硬币到点了就掷：命中才投信（省额度）
                    coinFlipPlanner.due()?.let { flip ->
                        mailbox.postCoinFlip(
                            windowId = flip.windowId,
                            dayKey = flip.dayKey,
                            action = flip.action.name,
                            motive = flip.motive?.name ?: "",
                            hint = flip.hint
                        )
                    }
                    drain()
                }
                    .onFailure { Log.w(TAG, "处理信件异常：${it.message}") }
                withTimeoutOrNull(POLL_INTERVAL_MS) { mailbox.signals.first() }
            }
        }
    }

    /** 有新信了，醒一下 */
    fun kick() {
        scope.launch { runCatching { drain() } }
    }

    /**
     * 用户在聊天页发了一条消息
     *
     * 走信箱而不是直接调 agent：这样它和主动消息、timer、事件提醒排在同一条队里，
     * 不会两轮 agent 同时跑。回复照旧流式吐给聊天页。
     */
    suspend fun submitUserMessage(
        text: String,
        imageBase64: String? = null,
        imageMime: String = "image/jpeg",
        imagePath: String? = null,
        displayText: String? = null,
        onChunk: (String) -> Unit,
        onWorking: (Boolean) -> Unit,
        onReset: () -> Unit = {}
    ): String {
        val key = "user:${UUID.randomUUID()}"

        // 先登记等待句柄，再投信。waiter 由 handleUser 在整轮结束后移除，
        // 因为 firstReply 返回后后台 loop 可能仍在运行，不能让重复确认趁虚而入。
        val turn = UserTurn(onChunk, onReset, onWorking, CompletableDeferred(), CompletableDeferred())
        waiters.putIfAbsent(key, turn)?.let { existing ->
            return existing.firstReply.await()
        }
        try {
            mailbox.postUserMessage(
                sourceKey = key,
                text = text,
                imageBase64 = imageBase64,
                imageMime = imageMime,
                imagePath = imagePath,
                displayText = displayText
            )
            pendingUserSourceKey = key
            kick()
        } catch (e: Exception) {
            waiters.remove(key, turn)
            turn.firstReply.completeExceptionally(e)
            turn.done.completeExceptionally(e)
            throw e
        }
        // 等首条可见回复要有上限：信卡在队列里（前面的后台活儿没跑完）
        // 也不能让聊天页无限「思考中」。
        val reply = withTimeoutOrNull(USER_REPLY_TIMEOUT_MS) { turn.firstReply.await() }
        if (reply != null) return reply

        // 超时了：这条信要么还在排队、要么正在跑但一个字都没吐出来。
        // 不再把它判死 —— App 退后台被系统冻结时协程整体停摆，回到前台第一件事就是「超时」，
        // 把还在跑的信杀掉等于白白失败一次（用户看到的就是「切出去就失败，点再试试又行」）。
        // 改为只撤掉等待句柄：信照常跑完，回复会作为普通聊天消息落库。
        turn.dropped = true
        waiters.remove(key, turn)
        throw AiException("它还在忙这一条，回复稍后会出现在聊天里")
    }

    /**
     * 用户点了提案卡上的「让它做」：把造插件投进信箱排队，等它跑完
     *
     * 和用户消息 / 主动行为共用同一条队 —— 造插件不经过信箱锁的话，
     * 会和正在跑的 timer / 抛硬币主动行为同时调模型、同时写会话。
     *
     * 这里不设超时：造插件本来就是长任务，不能把还在干的活儿判死；
     * 用户点停止生成时由 [stopCurrentUserWork] 取消。
     */
    suspend fun submitPluginBuild(
        proposalId: String,
        name: String,
        reason: String,
        plan: String,
        onWorking: (Boolean) -> Unit = {}
    ): Boolean {
        val key = "build:${UUID.randomUUID()}"
        val turn = BuildTurn(onWorking, CompletableDeferred())
        buildWaiters[key] = turn
        try {
            mailbox.postPluginBuild(
                sourceKey = key,
                pluginId = proposalId,
                name = name,
                reason = reason,
                plan = plan
            )
            pendingBuildSourceKey = key
            kick()
        } catch (e: Exception) {
            buildWaiters.remove(key, turn)
            throw e
        }
        return try {
            turn.done.await()
        } finally {
            // 不在这里清 pendingBuildSourceKey：stopReplying 先取消等待协程、
            // 再调 stopCurrentUserWork，清早了它就找不到这封还没被领走的信。
            buildWaiters.remove(key, turn)
        }
    }

    /** 把信箱里能处理的都处理掉 */
    suspend fun drain() = mutex.withLock {
        val now = System.currentTimeMillis()
        val staleBefore = now - MailEntity.LEASE_TIMEOUT_MS
        mailDao.reclaimStale(staleBefore)
        // 不再 failStaleUserMessages：租约过期多半是进程被冻结，不是任务失败；
        // 判死只会让用户白等一趟。
        // 被判死的用户信（租约超时）没有 handler 会来收尾 ——
        // 等待方得立刻知道，否则聊天页会一直「思考中」直到超时
        waiters.keys.toList().forEach { key ->
            val row = mailDao.findBySourceKey(key)
            if (row == null || row.state == MailEntity.STATE_DEAD) {
                val turn = waiters.remove(key) ?: return@forEach
                val dead = AiException("这封信没送到，再发一次试试")
                turn.firstReply.completeExceptionally(dead)
                turn.done.completeExceptionally(dead)
            }
        }

        var guard = 0
        while (guard++ < MAX_ROUNDS) {
            // 一次只领一封：高优先级的用户消息不会排在已领取的整批后台事件后面。
            // 正在执行的那一轮无法安全打断，但下一轮一定先处理用户。
            val batch = mailDao.claim(limit = 1, now = System.currentTimeMillis())
            if (batch.isEmpty()) break

            val userMails = batch.filter { it.kind == MailKind.USER_MESSAGE }
            val buildMails = batch.filter { it.kind == MailKind.PLUGIN_BUILD }
            val eventMails = batch.filter { it.kind == MailKind.EVENT_DRIVEN }
            val rest = batch.filter {
                it.kind != MailKind.USER_MESSAGE && it.kind != MailKind.EVENT_DRIVEN &&
                    it.kind != MailKind.PLUGIN_BUILD
            }

            // 1) 用户消息最先，而且一封一封来（要流式回话）
            userMails.forEach { handleUser(it) }

            // 2) 造插件：用户确认后的长任务，和主动行为串行
            buildMails.forEach { handlePluginBuild(it) }

            // 3) 同一来源的多次事件合并成一次 agent 回合
            eventMails.groupBy { payloadSource(it) }.forEach { (source, mails) ->
                handleEventDriven(source, mails)
            }

            // 3) wakeup / 事件 timer / 抛硬币
            rest.forEach { handleOther(it) }
        }

        mailDao.purgeDone(now - DONE_RETENTION_MS)
    }

    // ── 各类信件 ──

    private suspend fun handleUser(mail: MailEntity) {
        val payload = runCatching { JSONObject(mail.payload) }.getOrDefault(JSONObject())
        val text = payload.optString("text")
        val turn = waiters[mail.sourceKey]
        if (pendingUserSourceKey == mail.sourceKey) pendingUserSourceKey = null
        try {
            coroutineScope {
                val work = async {
                    fishBrain.chat(
                        userInput = text,
                        onChunk = { delta -> if (turn?.dropped != true) turn?.onChunk?.invoke(delta) },
                        onReset = { if (turn?.dropped != true) turn?.onReset?.invoke() },
                        imageBase64 = payload.optString("imageBase64").takeIf { it.isNotBlank() },
                        imageMime = payload.optString("imageMime", "image/jpeg"),
                        imageLocalPath = payload.optString("imagePath").takeIf { it.isNotBlank() },
                        displayContent = if (payload.has("displayText")) {
                            payload.optString("displayText")
                        } else {
                            null
                        },
                        onWorkingChanged = { working ->
                            if (turn?.dropped != true) turn?.onWorking?.invoke(working)
                        },
                        onFirstReply = { first -> turn?.firstReply?.complete(first) },
                        recordInChat = true
                    )
                }
                activeUserWork = work
                try {
                    val reply = work.await()
                    finish(mail, MailEntity.STATE_DONE, null)
                    turn?.done?.complete(reply)
                } finally {
                    if (activeUserWork === work) activeUserWork = null
                }
            }
        } catch (e: UserStoppedException) {
            // 用户主动停止只结束这一封信，不能取消整个信箱消费者。
            finish(mail, MailEntity.STATE_DEAD, "用户停止生成")
            turn?.firstReply?.completeExceptionally(e)
            turn?.done?.completeExceptionally(e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 用户消息不重试：重跑会把同一句话再插一遍聊天记录
            finish(mail, MailEntity.STATE_DEAD, e.message)
            turn?.firstReply?.completeExceptionally(e)
            turn?.done?.completeExceptionally(e)
        } finally {
            waiters.remove(mail.sourceKey, turn)
        }
    }

    /** 执行一封造插件信（在信箱锁串行里跑） */
    private suspend fun handlePluginBuild(mail: MailEntity) {
        val payload = runCatching { JSONObject(mail.payload) }.getOrDefault(JSONObject())
        val pluginId = payload.optString("pluginId")
        val name = payload.optString("name")
        val reason = payload.optString("reason")
        val plan = payload.optString("plan")
        val turn = buildWaiters[mail.sourceKey]
        if (pendingBuildSourceKey == mail.sourceKey) pendingBuildSourceKey = null
        try {
            coroutineScope {
                val work = async {
                    fishBrain.buildPlugin(pluginId, name, reason, plan) { working ->
                        turn?.onWorking?.invoke(working)
                    }
                }
                activeBuildWork = work
                try {
                    val built = work.await()
                    finish(mail, MailEntity.STATE_DONE, null)
                    turn?.done?.complete(built)
                } finally {
                    if (activeBuildWork === work) activeBuildWork = null
                }
            }
        } catch (e: UserStoppedException) {
            finish(mail, MailEntity.STATE_DEAD, "用户停止生成")
            turn?.done?.completeExceptionally(e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            finish(mail, MailEntity.STATE_DEAD, e.message)
            turn?.done?.completeExceptionally(e)
        } finally {
            buildWaiters.remove(mail.sourceKey, turn)
        }
    }

    /**
     * ④ 事件驱动的主动消息
     *
     * - `workspace`：工作区状态更新 → 重新推理（改预测 / 挂 timer / 改页面 / 回应一句）
     * - `feed`：被投喂了大白饭 → 它开心地说两句
     */
    private suspend fun handleEventDriven(source: String, mails: List<MailEntity>) {
        if (!aiReady()) {
            mails.forEach { finish(it, MailEntity.STATE_DONE, "没配 AI，跳过") }
            return
        }
        val events = mails.mapNotNull { mail ->
            runCatching {
                val root = JSONObject(mail.payload)
                val arr = root.optJSONArray("events") ?: return@runCatching null
                (0 until arr.length()).map { arr.getJSONObject(it) }
            }.getOrNull()
        }.flatten()

        val message = runCatching {
            fishBrain.runEventDriven(source, events)
        }.getOrElse {
            Log.w(TAG, "事件驱动推理失败：${it.message}")
            null
        }
        mails.forEach { finish(it, MailEntity.STATE_DONE, null) }
        if (message != null) {
            notifyIfAway("大肥鱼", message.content, NOTIFICATION_ID_EVENT_DRIVEN)
        }
    }

    private suspend fun handleOther(mail: MailEntity) {
        val payload = runCatching { JSONObject(mail.payload) }.getOrDefault(JSONObject())
        when (mail.kind) {
            // ② 自己 set 的 wakeup 到点（会被用户消息插队顶掉，所以这里可能已经没有它了）
            MailKind.WAKEUP_DUE -> {
                if (!aiReady()) {
                    finish(mail, MailEntity.STATE_DONE, "没配 AI，跳过")
                    return
                }
                val name = payload.optString("name").ifBlank { "看看情况" }
                val reason = payload.optString("reason")
                val message = runCatching {
                    fishBrain.runProactive(
                        action = ProactiveAction.CHECKIN,
                        extraHint = buildString {
                            append("【这次醒来的由头】你给自己定的 timer「$name」到点了。")
                            if (reason.isNotBlank()) append("你留的由头：$reason。")
                            append("先围绕这件事看一眼真实情况，说一句和它有关的话；")
                            append("这次醒来已经决定开口，不要沉默。")
                        },
                        motive = null
                    )
                }.getOrNull()
                finish(mail, MailEntity.STATE_DONE, null)
                if (message != null) notifyIfAway("大肥鱼 · $name", message.content, NOTIFICATION_ID_WAKEUP)
            }

            // ③ 自己为事件设的 timer 到点：不能漏，必须说话
            MailKind.EVENT_TIMER_DUE -> {
                val title = payload.optString("title")
                val note = payload.optString("note").takeIf { it.isNotBlank() }
                // atMillis 已经是「提前后」的时刻：提前量要还回去，否则到点那句永远说「到点了」
                val lead = payload.optInt("notifyBeforeMin", 0)
                val hint = buildString {
                    when {
                        lead >= 24 * 60 -> append("还有 ${lead / (24 * 60)} 天就是「$title」，提前提醒一下。")
                        lead > 0 -> append("还有 $lead 分钟就是「$title」，提前提醒一下。")
                        else -> append("现在是提醒时间，事件是「$title」。")
                    }
                    if (note != null) append("你之前记着：$note。")
                    append("用你自己的话说一句，20 字以内，不要通知腔。")
                }
                val message = runCatching { fishBrain.speakForEvent(title, hint) }.getOrNull()
                    ?.takeIf { it.isNotBlank() }
                if (message != null) {
                    runCatching { fishBrain.pushAssistantMessage(message, "EVENT") }
                    notifyIfAway("大肥鱼", message, NOTIFICATION_ID_EVENT_TIMER)
                } else {
                    // AI 没配 / 关了 / 生成失败：到点必须找你，不能静默吞掉。
                    // 用事件标题兜底 —— 规则文案不好看，但提醒一定送到。
                    val fallback = "到点了：$title"
                    runCatching { fishBrain.pushAssistantMessage(fallback, "EVENT") }
                    notifier.notifyProactive(
                        title = "大肥鱼",
                        body = fallback,
                        id = NOTIFICATION_ID_EVENT_TIMER
                    )
                }
                finish(mail, MailEntity.STATE_DONE, null)
            }

            MailKind.COIN_FLIP -> {
                if (!aiReady()) {
                    finish(mail, MailEntity.STATE_DONE, "没配 AI，跳过")
                    return
                }
                val action = ProactiveAction.entries
                    .firstOrNull { it.name == payload.optString("action") }
                    ?: ProactiveAction.CHAT
                // 待办催办一天只催一次：已经催过就别再调模型了
                if (action == ProactiveAction.TODO_NAG && notifier.wasTodoNagSentToday()) {
                    finish(mail, MailEntity.STATE_DONE, "今天已经催过待办")
                    return
                }
                val motive = ProactiveMotive.entries
                    .firstOrNull { it.name == payload.optString("motive") }
                val message = runCatching {
                    fishBrain.runProactive(
                        action = action,
                        extraHint = payload.optString("hint"),
                        motive = motive
                    )
                }.getOrNull()
                finish(mail, MailEntity.STATE_DONE, null)
                if (message != null) {
                    val notified = notifyIfAway("大肥鱼", message.content, NOTIFICATION_ID_COIN)
                    // 送达了才记账：通知发出去了，或者用户就在聊天页（这句话直接摆在他眼前）。
                    // 只认通知的话，用户开着聊天页时一天会被催好几次；
                    // 完全不记账的话，用户没给通知权限就永远收不到提醒。
                    if (action == ProactiveAction.TODO_NAG && (notified || AppVisibility.isOnChatPage)) {
                        notifier.markTodoNagSentToday()
                    }
                }
            }

            MailKind.PROPOSAL -> {
                // 提案不调模型：只是把「我想给你造个东西」摆到聊天里，等用户点确认
                val id = payload.optString("id")
                val name = payload.optString("name")
                val reason = payload.optString("reason")
                val plan = payload.optString("plan")
                val marker = JSONObject()
                    .put("id", id)
                    .put("name", name)
                    .put("reason", reason)
                    .put("plan", plan)
                    .toString()
                // 只有卡片，没有写死的开场白；确认/拒绝都在卡片上完成。
                val text = "⟦plugin-proposal:$marker⟧"
                runCatching { fishBrain.pushAssistantMessage(text, "PROPOSAL") }
                finish(mail, MailEntity.STATE_DONE, null)
            }

            else -> finish(mail, MailEntity.STATE_DONE, "不认识的信件种类：${mail.kind}")
        }
    }

    // ── 工具方法 ──

    private suspend fun finish(mail: MailEntity, state: String, note: String?) {
        mailDao.finish(mail.id, state, System.currentTimeMillis(), note)
    }

    private fun aiReady(): Boolean {
        val config = aiConfigStore.config.value
        return config.isValid && config.enabled
    }

    /**
     * 用户不在聊天页才弹通知
     *
     * 人正盯着聊天页的时候再弹一条通知是纯打扰；
     * 人不在的时候不弹就等于没说。
     *
     * @return 通知是否真的发出去了（没发出去就不该记账）
     */
    private fun notifyIfAway(title: String, body: String, id: Int): Boolean {
        if (AppVisibility.isOnChatPage) {
            Log.d(TAG, "用户正在聊天页，不弹通知")
            return false
        }
        return notifier.notifyProactive(title = title, body = body, id = id)
    }

    private fun payloadSource(mail: MailEntity): String =
        runCatching { JSONObject(mail.payload).optString("source") }.getOrDefault("workspace")

    companion object {
        private const val TAG = "MailboxRunner"

        /** 一轮最多处理几批（防止被新信饿死） */
        private const val MAX_ROUNDS = 20

        /** 没有新信时多久自己看一眼（跨进程投递靠这个兜底） */
        private const val POLL_INTERVAL_MS = 30_000L

        /** 等首条可见回复的上限：超时就不让聊天页一直「思考中」 */
        private const val USER_REPLY_TIMEOUT_MS = 120_000L

        /** 处理完的信留多久 */
        private const val DONE_RETENTION_MS = 3 * 24 * 60 * 60 * 1000L

        /** 五类消息各用各的通知 ID，互不覆盖 */
        const val NOTIFICATION_ID_EVENT_DRIVEN = 2011
        const val NOTIFICATION_ID_WAKEUP = 2012
        const val NOTIFICATION_ID_EVENT_TIMER = 2013
        const val NOTIFICATION_ID_COIN = 2014
    }
}
