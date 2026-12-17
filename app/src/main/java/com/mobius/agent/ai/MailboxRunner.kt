package com.mobius.agent.ai

import android.content.Context
import android.util.Log
import com.mobius.agent.AppVisibility
import com.mobius.agent.data.local.dao.MailDao
import com.mobius.agent.data.local.entity.MailEntity
import com.mobius.agent.data.local.entity.MailKind
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

/**
 * 信箱的唯一消费者
 *
 * 对齐 Anthropic《Building always-on agents》：
 * - 「一个信箱同一时刻只有一个活跃 worker」→ 这里的 [mutex] + 数据库原子领取；
 * - 「把待处理的事件合并成一次 run」→ 同一批里的插件事件按插件合并；
 * - 「事件先落库再处理，崩了也不丢」→ 领走前信已经在 [MailEntity] 里；
 * - 「用户消息优先」→ 优先级 0，先处理。
 *
 * 用户消息和造插件都由信箱协程跑完并落库，聊天页只负责观察 [AgentTurnState]：
 * 切会话 / 退后台 / Activity 重建都不影响正在进行的输出；
 * 用户在别的会话发的消息继续投信排队，轮到时再流式推进原会话。
 *
 * 通知策略：只有用户**不在聊天页**时才弹系统通知，通知正文就是 agent 说的那句话。
 */
@Singleton
class MailboxRunner @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val mailDao: MailDao,
    private val mailbox: Mailbox,
    private val fishBrain: FishBrain,
    private val notifier: FishNotifier,
    private val aiConfigStore: AiConfigStore,
    private val coinFlipPlanner: CoinFlipPlanner,
    private val turnState: AgentTurnState
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutex = Mutex()
    private var loop: Job? = null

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

    /**
     * 已收到停止信号的 sourceKey。
     * 堵住「信已 claim、activeWork 尚未注册、pendingKey 又还没清」的窗口：
     * handler 的 async 体一进来先查这个集合，命中就立刻以停止退出。
     */
    private val stoppedSourceKeys = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** 保证「注册 active 句柄 / 清 pendingKey」与 stop 的快照判断互为原子 */
    private val registrationLock = Any()

    private class UserStoppedException : CancellationException("用户停止生成")

    fun stopCurrentUserWork() {
        // 先在同一把锁里拍快照并登记停止信号，避免与 handler 的注册顺序错位。
        val snapshot = synchronized(registrationLock) {
            val pendingKey = pendingUserSourceKey ?: pendingBuildSourceKey
            if (pendingKey != null) stoppedSourceKeys.add(pendingKey)
            Triple(activeUserWork, activeBuildWork, pendingKey)
        }
        val (userWork, buildWork, pendingKey) = snapshot
        Log.i(
            TAG,
            "停止当前工作：userActive=${userWork != null}, buildActive=${buildWork != null}, pendingKey=$pendingKey"
        )
        // 两类句柄都取消，不能因为一个理论上已结束但尚未清空的旧句柄提前 return，
        // 否则真正在跑的造插件任务会收不到取消信号。
        // 先主动断开阻塞中的 HTTP socket：协程 cancel 对 Java blocking read 不一定及时生效。
        userWork?.let {
            LlmClient.cancelRequestsForJob(it)
            it.cancel(UserStoppedException())
        }
        buildWork?.let {
            LlmClient.cancelRequestsForJob(it)
            it.cancel(UserStoppedException())
        }
        if (userWork != null || buildWork != null) return
        // 信还没被领取（或正卡在领取后的注册窗口）：只取消协程没用，等它继续跑照样会回话。
        // 直接把那条 PENDING 信终结掉。
        val key = pendingKey ?: return
        scope.launch {
            runCatching {
                mailDao.findBySourceKey(key)
                    ?.takeIf { it.state == MailEntity.STATE_PENDING }
                    ?.let { finish(it, MailEntity.STATE_DEAD, "用户停止生成") }
            }.onFailure { Log.w(TAG, "终止待处理信失败：${it.message}") }
            synchronized(registrationLock) {
                if (pendingUserSourceKey == key) pendingUserSourceKey = null
                if (pendingBuildSourceKey == key) pendingBuildSourceKey = null
            }
            stoppedSourceKeys.remove(key)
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
     * 用户发了一条消息：只负责投信，不等模型回复
     *
     * 回复由信箱协程在后台独立跑完并落库；界面订阅 [AgentTurnState] 和数据库，
     * 切会话 / 退后台 / 页面重建都不会打断这一轮。
     */
    suspend fun enqueueUserMessage(
        text: String,
        imageBase64: String? = null,
        imageMime: String = "image/jpeg",
        imagePath: String? = null,
        displayText: String? = null,
        conversationId: Long = 0L
    ): String {
        val key = "user:${UUID.randomUUID()}"
        // 用户点发送时 App 一定在前台，此时拉起前台保活最稳
        AgentRunService.start(appContext)
        return try {
            mailbox.postUserMessage(
                sourceKey = key,
                text = text,
                imageBase64 = imageBase64,
                imageMime = imageMime,
                imagePath = imagePath,
                displayText = displayText,
                conversationId = conversationId
            )
            synchronized(registrationLock) { pendingUserSourceKey = key }
            kick()
            key
        } catch (e: Exception) {
            if (turnState.active.value == null) AgentRunService.stop(appContext)
            throw e
        }
    }

    /**
     * 用户确认了提案卡：投一封造插件信，排在当前任务后面串行执行
     *
     * 失败 / 停止时由信箱侧把提案卡回退成可再点，不再依赖聊天页协程存活。
     */
    suspend fun enqueuePluginBuild(
        pluginId: String,
        name: String,
        reason: String,
        plan: String,
        conversationId: Long = 0L,
        messageId: Long = 0L,
        originalContent: String = ""
    ): String {
        val key = "build:${UUID.randomUUID()}"
        AgentRunService.start(appContext)
        return try {
            mailbox.postPluginBuild(
                sourceKey = key,
                pluginId = pluginId,
                name = name,
                reason = reason,
                plan = plan,
                conversationId = conversationId,
                messageId = messageId,
                originalContent = originalContent
            )
            synchronized(registrationLock) { pendingBuildSourceKey = key }
            kick()
            key
        } catch (e: Exception) {
            if (turnState.active.value == null) AgentRunService.stop(appContext)
            throw e
        }
    }

    /** 把信箱里能处理的都处理掉 */
    suspend fun drain() = mutex.withLock {
        try {
            val now = System.currentTimeMillis()
            val staleBefore = now - MailEntity.LEASE_TIMEOUT_MS
            mailDao.reclaimStale(staleBefore)
            // 不再 failStaleUserMessages：租约过期多半是进程被冻结，不是任务失败；
            // 判死只会让用户白等一趟。

            var guard = 0
            while (guard++ < MAX_ROUNDS) {
                // 一次只领一封：高优先级的用户消息不会排在已领取的整批后台事件后面。
                // 正在执行的那一轮无法安全打断，但下一轮一定先处理用户。
                val batch = mailDao.claim(limit = 1, now = System.currentTimeMillis())
                if (batch.isEmpty()) break

                if (batch.any {
                        it.kind == MailKind.USER_MESSAGE || it.kind == MailKind.PLUGIN_BUILD
                    }
                ) {
                    // 兜底：进程被 Worker 拉起等场景，同样让生成持续到结束
                    AgentRunService.start(appContext)
                }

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
        } finally {
            if (turnState.active.value == null) AgentRunService.stop(appContext)
        }
    }

    // ── 各类信件 ──

    private suspend fun handleUser(mail: MailEntity) {
        val payload = runCatching { JSONObject(mail.payload) }.getOrDefault(JSONObject())
        val text = payload.optString("text")
        // 造插件期间排队的消息会带上发送时的会话 id；旧信没有该字段时退回 0（由 FishBrain 用当前会话）
        val requestedConversationId = payload.optLong("conversationId", 0L)
        val displayText = if (payload.has("displayText")) {
            payload.optString("displayText")
        } else {
            null
        }
        val hasImage = payload.optString("imageBase64").isNotBlank() ||
            payload.optString("imagePath").isNotBlank()
        var token = 0L
        try {
            val conversationId = fishBrain.resolveTurnConversationId(requestedConversationId)
            token = turnState.startConversationTurn(
                conversationId = conversationId,
                userText = displayText ?: text,
                hasImage = hasImage
            )
            coroutineScope {
                // LAZY：先把句柄注册到 activeUserWork、清掉 pendingKey，再 start()。
                // 否则 async 可能在注册前就跑起来，stop 既拿不到 active 句柄、
                // pendingKey 又已被清，停止信号落空、旧轮继续写数据。
                val work = async(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                    try {
                        // 注册窗口内已收到停止：干活前直接退出
                        if (stoppedSourceKeys.contains(mail.sourceKey)) throw UserStoppedException()
                        fishBrain.chat(
                            userInput = text,
                            onChunk = { delta -> turnState.appendChunk(token, delta) },
                            onReset = { turnState.resetStream(token) },
                            imageBase64 = payload.optString("imageBase64").takeIf { it.isNotBlank() },
                            imageMime = payload.optString("imageMime", "image/jpeg"),
                            imageLocalPath = payload.optString("imagePath").takeIf { it.isNotBlank() },
                            displayContent = displayText,
                            onWorkingChanged = { working -> turnState.setWorking(token, working) },
                            recordInChat = true,
                            conversationId = conversationId,
                            onUserMessagePersisted = { turnState.markUserMessagePersisted(token) }
                        )
                    } finally {
                        turnState.finish(token)
                    }
                }
                synchronized(registrationLock) {
                    activeUserWork = work
                    if (pendingUserSourceKey == mail.sourceKey) pendingUserSourceKey = null
                }
                work.start()
                try {
                    work.await()
                    finish(mail, MailEntity.STATE_DONE, null)
                } finally {
                    synchronized(registrationLock) {
                        if (activeUserWork === work) activeUserWork = null
                    }
                }
            }
        } catch (e: UserStoppedException) {
            Log.i(TAG, "用户停止普通消息 ${mail.sourceKey}")
            // 用户主动停止只结束这一封信，不能取消整个信箱消费者。
            finish(mail, MailEntity.STATE_DEAD, "用户停止生成")
            if (token != 0L) turnState.finish(token)
        } catch (e: CancellationException) {
            // work 被停止句柄取消时，Kotlin 可能把 cause 规范成普通 JobCancellationException。
            // 外层信箱消费协程仍活，说明这是单封信的停止，必须把信终结，不能留 LEASED 僵尸。
            Log.i(TAG, "普通消息收到取消 ${mail.sourceKey}; outerActive=${coroutineContext[Job]?.isActive}", e)
            if (coroutineContext[Job]?.isActive != true) throw e
            finish(mail, MailEntity.STATE_DEAD, "用户停止生成")
            if (token != 0L) turnState.finish(token)
        } catch (e: Exception) {
            // 用户消息不重试：重跑会把同一句话再插一遍聊天记录。
            // 失败原因已由 FishBrain 写进工作日志，agent 事后可以查 work_history。
            Log.w(TAG, "用户消息处理失败：${e.message}")
            finish(mail, MailEntity.STATE_DEAD, e.message)
            if (token != 0L) turnState.finish(token)
        } finally {
            stoppedSourceKeys.remove(mail.sourceKey)
        }
    }

    /** 执行一封造插件信（在信箱锁串行里跑） */
    private suspend fun handlePluginBuild(mail: MailEntity) {
        val payload = runCatching { JSONObject(mail.payload) }.getOrDefault(JSONObject())
        val pluginId = payload.optString("pluginId")
        val name = payload.optString("name")
        val reason = payload.optString("reason")
        val plan = payload.optString("plan")
        // 提案原会话：旧信件 / 异常 payload 里没有该字段时退回 0，由 FishBrain 决定兜底
        val originConversationId = payload.optLong("conversationId", 0L)
        val messageId = payload.optLong("messageId", 0L)
        val originalContent = payload.optString("originalContent")
        val liveConversationId =
            if (originConversationId > 0L) originConversationId else fishBrain.currentConversationId.value
        var token = 0L
        var built = false
        try {
            token = turnState.startPluginBuild(liveConversationId, name)
            coroutineScope {
                // 同 handleUser：先注册可取消句柄再启动，堵住停止竞态窗口
                val work = async(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                    try {
                        if (stoppedSourceKeys.contains(mail.sourceKey)) throw UserStoppedException()
                        built = fishBrain.buildPlugin(
                            pluginId,
                            name,
                            reason,
                            plan,
                            originConversationId
                        ) { working ->
                            turnState.setWorking(token, working)
                        }
                    } finally {
                        turnState.finish(token)
                    }
                }
                synchronized(registrationLock) {
                    activeBuildWork = work
                    if (pendingBuildSourceKey == mail.sourceKey) pendingBuildSourceKey = null
                }
                work.start()
                try {
                    work.await()
                } finally {
                    synchronized(registrationLock) {
                        if (activeBuildWork === work) activeBuildWork = null
                    }
                }
            }
            if (built) {
                finish(mail, MailEntity.STATE_DONE, null)
            } else {
                rollbackProposal(messageId, originalContent)
                finish(mail, MailEntity.STATE_DEAD, "构建没有产出结果")
            }
        } catch (e: UserStoppedException) {
            Log.i(TAG, "用户停止造插件 ${mail.sourceKey}")
            rollbackProposal(messageId, originalContent)
            finish(mail, MailEntity.STATE_DEAD, "用户停止生成")
        } catch (e: CancellationException) {
            // 同 handleUser：单封信的取消要落 DEAD；只有整个信箱 scope 被取消才继续上抛。
            Log.i(TAG, "造插件收到取消 ${mail.sourceKey}; outerActive=${coroutineContext[Job]?.isActive}", e)
            if (coroutineContext[Job]?.isActive != true) throw e
            rollbackProposal(messageId, originalContent)
            finish(mail, MailEntity.STATE_DEAD, "用户停止生成")
        } catch (e: Exception) {
            Log.w(TAG, "造插件失败：${e.message}")
            rollbackProposal(messageId, originalContent)
            finish(mail, MailEntity.STATE_DEAD, e.message)
        } finally {
            if (token != 0L) turnState.finish(token)
            stoppedSourceKeys.remove(mail.sourceKey)
        }
    }

    /** 构建失败 / 被停止：把提案卡片回退成可再点状态，用户能直接重试 */
    private suspend fun rollbackProposal(messageId: Long, originalContent: String) {
        if (messageId <= 0L || originalContent.isBlank()) return
        runCatching { fishBrain.updateMessageContent(messageId, originalContent) }
            .onFailure { Log.w(TAG, "回退提案卡片失败：${it.message}") }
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

            // ③ 自己为事件设的 timer 到点：只由 agent 自己生成一句话，不用写死文案兜底
            MailKind.EVENT_TIMER_DUE -> {
                if (!aiReady()) {
                    finish(mail, MailEntity.STATE_DONE, "没配 AI，跳过")
                    return
                }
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
                // 聊天页必须只出现 agent 自己生成的消息：不用「到点了：标题」这类写死文案兜底。
                // 瞬时失败（网络抖动等）保留上下文重试一次，仍失败就不落库、记 DEAD 供排查。
                var message: String? = null
                repeat(2) { attempt ->
                    message = runCatching { fishBrain.speakForEvent(title, hint) }
                        .onFailure { Log.w(TAG, "事件提醒生成失败（第 ${attempt + 1} 次）：${it.message}") }
                        .getOrNull()
                        ?.takeIf { it.isNotBlank() }
                    if (message != null) return@repeat
                    if (attempt == 0) kotlinx.coroutines.delay(1500)
                }
                val spoken = message
                if (spoken != null) {
                    runCatching { fishBrain.pushAssistantMessage(spoken, "EVENT") }
                    notifyIfAway("大肥鱼", spoken, NOTIFICATION_ID_EVENT_TIMER)
                    finish(mail, MailEntity.STATE_DONE, null)
                } else {
                    Log.w(TAG, "事件提醒未生成可见回复，不写入聊天：$title")
                    finish(mail, MailEntity.STATE_DEAD, "AI 未生成回复，未写入聊天")
                }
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

        /** 处理完的信留多久 */
        private const val DONE_RETENTION_MS = 3 * 24 * 60 * 60 * 1000L

        /** 五类消息各用各的通知 ID，互不覆盖 */
        const val NOTIFICATION_ID_EVENT_DRIVEN = 2011
        const val NOTIFICATION_ID_WAKEUP = 2012
        const val NOTIFICATION_ID_EVENT_TIMER = 2013
        const val NOTIFICATION_ID_COIN = 2014
    }
}
