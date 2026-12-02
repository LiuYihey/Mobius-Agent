package com.deepfocus.app.ai

import android.content.Context
import android.util.Log
import com.deepfocus.app.data.local.dao.ChatDao
import com.deepfocus.app.data.local.dao.FishMemoryDao
import com.deepfocus.app.data.local.entity.ChatMessageEntity
import com.deepfocus.app.data.local.entity.FishMemoryEntity
import com.deepfocus.app.util.FocusSessionState
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Calendar
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 主动行为调度器
 *
 * 对齐 DSH 生态的两类主动机制：
 * - **dsh-proactive**（john-walks-slow）：模型自己排 timer，到点醒来、可以说话也可以静默收尾；
 * - **dsh-heartbeat / dsh-suinian**：低频随机心跳（20 分钟一跳 / 120 分钟窗口 3~4 次），
 *   到点先本地掷骰，命中了才调模型。
 *
 * 这里把两者合起来：
 * - 随机心跳：30 分钟一跳（±20% 抖动），先掷骰，命中才说话；
 * - agent timer：它自己用 set_wakeup 排的时刻，到点必醒，但**说不说由它决定**
 *   （不想说就调用 stay_silent，对应 dsh-proactive 的 proactive_reclaim）。
 *
 * 掷骰判定完全本地，命中了才调模型 —— 省电省额度。
 */
@Singleton
class ProactiveScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val engine: ProactiveEngine,
    private val fishBrain: FishBrain,
    private val chatDao: ChatDao,
    private val fishStateEngine: FishStateEngine,
    private val aiConfigStore: AiConfigStore,
    private val memoryDao: FishMemoryDao,
    private val notifier: FishNotifier,
    private val todoRepository: com.deepfocus.app.data.repository.TodoRepository,
    private val conversationManager: ConversationManager
) {

    companion object {
        private const val TAG = "ProactiveScheduler"

        /**
         * 随机心跳：每 3 小时一次，每次 50%
         *
         * 这是**在 dsh-proactive 的模型自排 timer 之外额外加的**随机启动，
         * 所以间隔拉得很长；白天最多也就几次，不再有「每小时都在冒泡」的感觉。
         * 01:00–07:00 睡眠时间内不触发（见 [SleepWindow]）。
         */
        private const val HEARTBEAT_INTERVAL_MS = 3 * 60 * 60 * 1000L

        /** 每次心跳的触发概率 */
        private const val HEARTBEAT_HIT_RATE = 50f

        private const val PREFS = "infinite_agent_day"
        private const val KEY_LAST_SPEAK = "last_proactive_at"
        private const val KEY_LAST_CHECK = "last_check_at"
    }

    /**
     * 计数与冷却落盘
     *
     * WorkManager 拉起的是新进程 —— 只放内存的话，
     * 「上次检查 / 上次说话」会被忘掉，频率会失控。
     */
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 当前调度 Job */
    private var job: Job? = null

    /** 连续没掷中的次数（用于命中线加成） */
    private var missStreak = 0

    /** 上次检查时间 */
    private var lastCheckAt = prefs.getLong(KEY_LAST_CHECK, 0L)

    /** 上次真正开口时间 */
    private var lastProactiveAt = prefs.getLong(KEY_LAST_SPEAK, 0L)

    /** 已触发的动作记录（用于冷却判定） */
    private val recentActions = mutableListOf<Pair<ProactiveAction, Long>>()

    /**
     * 启动调度
     */
    fun start(scope: CoroutineScope) {
        if (job?.isActive == true) return
        job = scope.launch {
            Log.i(TAG, "主动行为调度器已启动（每 3 小时一次，50%）")
            while (isActive) {
                delay(HEARTBEAT_INTERVAL_MS)
                try {
                    tick()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "主动行为检查异常: ${e.message}")
                }
            }
        }
    }

    /**
     * 停止调度
     */
    fun stop() {
        job?.cancel()
        job = null
    }

    /**
     * 跑一次检查（不启动循环）
     *
     * @param timerName agent timer 的名字（随机唤醒时为 null）
     * @param timerReason 它给自己留的由头
     * @param force true = agent timer 到点：跳过掷骰，但说不说仍由它决定
     * @param notify true = 说出口的话同时发系统通知（只给 agent timer 用）
     * @return 真正说出口的消息；null = 没说话
     */
    suspend fun tickOnce(
        timerName: String? = null,
        timerReason: String? = null,
        force: Boolean = false,
        notify: Boolean = false
    ): ChatMessageEntity? = tick(timerName, timerReason, force, notify)

    /**
     * 执行一次检查
     */
    suspend fun tick(
        timerName: String? = null,
        timerReason: String? = null,
        force: Boolean = false,
        notify: Boolean = false
    ): ChatMessageEntity? {
        val now = System.currentTimeMillis()

        // 状态衰减
        val state = fishStateEngine.tick()

        // 没有配置 API 就不做无谓的检查
        val config = aiConfigStore.config.value
        if (!config.isValid || !config.enabled) return null

        // 固定作息：01:00–07:00 不做随机主动开口。
        // agent timer 在 setAt 里已经顺延到 07:00；forced 轮不再二次拦截 ——
        // 否则 WorkManager 提前几秒拉起时，timer 会被静默吞掉。
        if (!force && SleepWindow.isSleeping(now)) {
            Log.d(TAG, "睡眠时间，不主动开口")
            return null
        }

        // 随机心跳的节奏闸门：每 3 小时只评估一次。
        // 进程内循环和 WorkManager 共用同一个 lastCheckAt，谁先到谁评估，不会双发。
        if (!force) {
            if (lastCheckAt <= 0L) {
                // 第一次启动：从此刻开始计时，避免刚装完就冒泡
                lastCheckAt = now
                prefs.edit().putLong(KEY_LAST_CHECK, lastCheckAt).apply()
                Log.d(TAG, "心跳计时开始，3 小时后再看")
                return null
            }
            val sinceCheck = now - lastCheckAt
            if (sinceCheck < HEARTBEAT_INTERVAL_MS) {
                Log.d(TAG, "距上次心跳仅 ${sinceCheck / 60000} 分钟，等下一次")
                return null
            }
        }

        val action: ProactiveAction
        var extraHint: String
        var motive: ProactiveMotive? = null
        val timerLabel = timerName?.takeIf { it.isNotBlank() }

        if (force) {
            // agent 自己定的 timer：到点必醒，但**说什么、说不说由它决定**
            action = ProactiveAction.CHECKIN
            val name = timerLabel ?: "看看情况"
            extraHint = joinHints(
                timeOfDayHint(now),
                "【这次醒来的由头】你给自己定的 timer「$name」到点了。" +
                    (timerReason?.takeIf { it.isNotBlank() }?.let { "你留的由头：$it。" } ?: "") +
                    "先围绕这件事看一眼真实的情况（专注、待办、刚才聊到哪），说一句和它有关的话；" +
                    "如果现在确实不该打扰，就调用 stay_silent 安静结束。" +
                    "不要换成饿、困、想你这类和这个 timer 无关的话题。"
            )
        } else {
            // 睡眠判定：长时间没互动且精力低 → 睡觉
            if (fishStateEngine.shouldSleep()) {
                fishStateEngine.sleep()
                // 「睡觉时总结上下文」——
                // 参照 DeepSeek Harness 的 dsh-memory：睡觉是这个整理的时刻。
                // 把今天这段对话压成一张交接笔记，下次（哪怕是新对话）她还记得。
                runCatching { conversationManager.summarize(conversationManager.ensureCurrent()) }
                    .onFailure { Log.w(TAG, "睡觉前整理上下文失败：${it.message}") }
                fishBrain.pushEvent("大肥鱼睡着了。", "SLEEP")
                return null
            }

            // 若之前在睡，现在醒了
            if (state.isSleeping && !fishStateEngine.shouldSleep()) {
                val slept = fishStateEngine.wake()
                val minutes = slept / 60000
                if (minutes >= 5) {
                    fishBrain.pushEvent("大肥鱼睡了 $minutes 分钟，刚醒。", "WAKE")
                }
            }

            // 清理过期动作记录
            recentActions.removeAll { now - it.second > 60 * 60 * 1000L }

            // 待确认的记忆：有一条就说明对方刚说过什么值得记住的事，
            // 大肥鱼可以顺口提一句「诶你上次说的那个…」
            val pendingMemory = memoryDao.countByStatus(FishMemoryEntity.STATUS_CANDIDATE) > 0

            val decision = engine.decide(
                now = now,
                lastCheckAt = lastCheckAt,
                lastProactiveAt = lastProactiveAt,
                missStreak = missStreak,
                recentActions = recentActions,
                intensity = 40,
                isFocusing = FocusSessionState.isActive,
                isSleeping = state.isSleeping,
                isHungry = FishStateEngine.isHungry(state, now),
                hasPendingMemory = pendingMemory,
                // 2026-11-18 用户要求：大肥鱼知道用户今天的计划，唤醒时督促完成
                hasUndoneTodo = todoRepository.getTodayUndone().isNotEmpty(),
                // 随机心跳的节奏由外部决定：每 3 小时一次、50%
                hitRateOverride = HEARTBEAT_HIT_RATE
            )

            lastCheckAt = now
            prefs.edit().putLong(KEY_LAST_CHECK, lastCheckAt).apply()

            if (!decision.triggered) {
                missStreak++
                Log.d(TAG, "不开口：${decision.reason}")
                return null
            }

            action = decision.action ?: return null
            missStreak = 0

            // 时间感知是唤醒 prompt 的第一层：早上、下午、深夜，说话方式不一样
            extraHint = timeOfDayHint(now)
            if (action == ProactiveAction.NUDGE) {
                // 催专注必须带数字。「该专注了」谁都能说，
                // 「今天才 12 分钟，再来一段」才是这条鱼在陪他。
                extraHint = joinHints(extraHint, nudgeHint())
            } else if (action == ProactiveAction.TODO_NAG) {
                // 催办必须带具体的事。「还有事没做完」谁都能说，
                // 「那个 XX 还没弄吧」才像她记得你的计划。
                extraHint = joinHints(extraHint, todoNagHint())
            }

            motive = decision.motive.takeIf { it.isNotBlank() }
                ?.let { name -> ProactiveMotive.entries.firstOrNull { it.name == name } }
        }

        val message = fishBrain.runProactive(action, extraHint, motive)
        if (message != null) {
            lastProactiveAt = now
            prefs.edit().putLong(KEY_LAST_SPEAK, lastProactiveAt).apply()
            recentActions.add(action to now)
            Log.i(TAG, "主动开口：${action.name}")

            if (force && notify) {
                // agent timer 到点说的话，同时进通知栏 —— 用户不在 App 也能被提醒。
                // 标题带上 timer 名字，用户一眼知道是它哪件事醒了。
                val title = if (timerLabel != null) "大肥鱼 · $timerLabel" else "大肥鱼"
                val sent = notifier.notifyProactive(title, message.content)
                Log.i(TAG, if (sent) "timer 通知已发" else "timer 通知没发出去（没有通知权限）")
            } else if (action == ProactiveAction.TODO_NAG) {
                // 消息分流（2026-11-22 用户要求）：
                // - 催待办（TODO_NAG）→ 通知栏，用户不在 App 也能被提醒
                // - 其它随机主动消息 → 不发通知，交给桌宠气泡
                //   （DesktopPetService 订阅最新 FISH 消息）；没开桌宠就只在 App 内可见
                val sent = notifier.notifyProactive("大肥鱼", message.content)
                if (sent) notifier.markTodoNagSentToday()
            }
        }
        return message
    }

    /**
     * 强制让她催一次待办 —— **内容由她自己生成**
     *
     * 用户要求（2026-11-19）：
     * > 「注意这个通知的内容是大肥鱼 agent 自己生成输出的内容，
     * >  而不是我们硬编码好的通知内容。」
     *
     * 原来这里是硬编码模板「你今天还有「X」没做完呢，别拖了～」——
     * 谁看了都知道不是她说的。现在改成走 [FishBrain.runProactive]：
     * - 她拿得到今天没做完的事（`todoNagHint`）
     * - 她按自己当前的人格卡和状态决定怎么说
     * - 生成失败（没配 API / 网络挂了）就**不发**，也不记账，
     *   等下一次唤醒重试 —— 绝不退回硬编码文案
     *
     * @return 真正发出去的那句话；null = 不需要催 / 生成失败 / 今天已催过
     */
    suspend fun forceTodoNag(): String? {
        if (notifier.wasTodoNagSentToday()) return null
        if (todoRepository.getTodayUndone().isEmpty()) return null

        val message = try {
            fishBrain.runProactive(
                action = ProactiveAction.TODO_NAG,
                extraHint = todoNagHint(),
                motive = null
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "催办内容生成失败: ${e.message}")
            null
        } ?: return null

        val content = message.content.trim()
        if (content.isEmpty()) return null

        val sent = notifier.notifyProactive(
            title = "大肥鱼",
            body = content,
            id = FishNotifier.NOTIFICATION_ID_TODO_NAG
        )
        if (sent) notifier.markTodoNagSentToday()
        return content.takeIf { sent }
    }

    /**
     * 催专注时的具体事实
     *
     * 拿不到数据就退回一句空话，不硬编数字。
     */
    private suspend fun nudgeHint(): String {
        val world = fishBrain.buildWorldContext()
        val alias = fishBrain.getPersona().userAlias
        return FocusNarrative.nudgeFacts(world, alias)
    }

    /**
     * 催办时的具体事实
     *
     * 把用户今天还没做完的事列出来 ——
     * 模型自己决定怎么提，但她得知道提的是哪几件。
     */
    private suspend fun todoNagHint(): String {
        val undone = todoRepository.getTodayUndone()
        if (undone.isEmpty()) return "用户今天没有待办了。"
        val list = undone.take(3).joinToString("、") { it.content }
        return "用户今天还没做完的事：$list。" +
            "挑一件提一下就行，别一口气全念出来。"
    }

    /**
     * 唤醒 prompt 的第一层：现在几点、什么时段
     *
     * 只是给模型一个「现在」的参照，不是任务清单：
     * 清晨可以随口打个招呼，也可以说点别的；深夜可以提醒休息，也可以不说；
     * 不想说就 stay_silent。说不说、说什么，交给它自己判断。
     */
    private fun timeOfDayHint(now: Long): String {
        val cal = Calendar.getInstance().apply { timeInMillis = now }
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val clock = java.text.SimpleDateFormat("M月d日 HH:mm", java.util.Locale.CHINA)
            .format(java.util.Date(now))
        val period = when (hour) {
            in 5..9 -> "现在是清晨，你刚醒不久。可以随口跟对方打个招呼，也可以说点你自己想说的；语气轻一点。"
            in 10..13 -> "现在是中午前后。对方可能在忙，想说就简短说一句，别拉着聊太久。"
            in 14..17 -> "现在是下午。可以问问对方进行得怎么样，也可以说说你自己；别像查岗。"
            in 18..21 -> "现在是晚上。可以聊聊今天过得怎么样；如果对方还在忙，就轻轻提一句别太累。"
            in 22..23 -> "现在是深夜。可以提醒对方早点休息，也可以只是说一句别的；语气放轻，别开新话题。"
            else -> "现在是凌晨。如果不是急事，最好别开口；真要说就一句，别让对方更清醒。"
        }
        return "现在是 $clock。$period"
    }

    private fun joinHints(a: String, b: String): String =
        listOf(a, b).filter { it.isNotBlank() }.joinToString("\n")
}
