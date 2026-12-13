package com.mobius.agent.pet

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import com.mobius.agent.MobiusApp
import com.mobius.agent.MainActivity
import com.mobius.agent.R
import com.mobius.agent.ai.FishMoodResolver
import com.mobius.agent.ai.FishStateEngine
import com.mobius.agent.data.local.entity.FishStateEntity
import com.mobius.agent.data.local.entity.TodoEntity
import com.mobius.agent.data.repository.TodoRepository
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 桌宠前台服务
 *
 * 为什么必须用前台服务：
 * Android 8.0+ 后台应用不能显示悬浮窗（`TYPE_APPLICATION_OVERLAY` 会抛
 * `WindowManager$BadTokenException`）。只有前台服务才有悬浮窗资格。
 *
 * 为什么用 `SPECIAL_USE` 类型：
 * Android 14+（API 34）起前台服务必须声明具体类型。
 * 桌宠既不是数据同步也不是位置服务，`SPECIAL_USE` 是正确的归类。
 *
 * Android 15 的额外限制：
 * 起前台服务前必须已经有一个可见的叠加层或 App 可见。
 * 所以本服务**只能从 Activity（用户可见）里启动**，
 * 不能靠 BootReceiver 后台拉起 —— 那会抛 `ForegroundServiceStartNotAllowedException`。
 * 开机自启改由 BootReceiver 拉起一个透明 Activity 来中转。
 */
class DesktopPetService : Service() {

    companion object {
        private const val TAG = "DesktopPetService"

        /** 前台通知 ID */
        const val NOTIFICATION_ID = 1002

        /** SharedPreferences 名 */
        private const val PREFS = "mobius_pet"

        /** 是否启用桌宠 */
        private const val KEY_ENABLED = "enabled"

        /** 桌宠尺寸（dp） */
        private const val KEY_SIZE_DP = "size_dp"

        /** 桌宠 X 坐标 */
        private const val KEY_POS_X = "pos_x"

        /** 桌宠 Y 坐标 */
        private const val KEY_POS_Y = "pos_y"

        /** 渲染帧间隔（ms）—— 约 30fps，桌宠不需要 60fps */
        private const val FRAME_INTERVAL_MS = 33L

        /** 状态轮询间隔（ms）—— 每 3 秒看一眼大肥鱼的状态 */
        private const val STATE_POLL_INTERVAL_MS = 3_000L

        /**
         * 桌面闸门轮询间隔（ms）
         *
         * 「只在桌面出现」这条规矩不能有 3 秒的窗口：进了别的应用，
         * 桌宠多飘一秒都是干扰。所以闸门单独一条 1 秒的循环，
         * 不跟读数据库的状态轮询绑在一起。
         */
        private const val GATE_POLL_INTERVAL_MS = 1_000L

        /**
         * 一段动作最长等多久（ms）
         *
         * 素材统一 120 帧 / 12fps ≈ 10 秒；视图层的看门狗 14 秒强制收尾，
         * 这里再兜一层 16 秒 —— 窗口不在、回调永远不来时也不会把轮播卡死。
         */
        private const val ACTION_MAX_DWELL_MS = 16_000L

        /** 窗口不在桌面时，轮播多久再看一眼（ms） */
        private const val AMBIENT_RETRY_MS = 1_000L

        /** 连着几段动作都解不出动画就停手（老系统没有 ImageDecoder），别空转 */
        private const val MAX_DECODE_FAILURES = 3

        /** AI 台词最短长度：太短不像人话 */
        private const val MIN_SPEECH_LEN = 2

        /** AI 台词最长长度：气泡装不下更长的话 */
        private const val MAX_SPEECH_LEN = 120

        /** 窗口不在时说的话保留多久（ms）—— 回到桌面还补一句 */
        private const val PENDING_SPEECH_TTL_MS = 2 * 60 * 1000L

        /** Intent Action：修改桌宠尺寸（设置页用，不重建窗口） */
        const val ACTION_SET_SIZE = "com.mobius.agent.action.SET_PET_SIZE"

        /** 尺寸档位（dp） */
        const val EXTRA_SIZE_DP = "size_dp"

        /**
         * 启动桌宠服务
         *
         * 注意：必须在用户可见的上下文中调用（Activity），
         * 否则 Android 12+ 会拒绝启动前台服务。
         */
        fun start(context: Context) {
            try {
                val intent = Intent(context, DesktopPetService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                Log.w(TAG, "启动桌宠服务失败", e)
            }
        }

        /** 停止桌宠服务 */
        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, DesktopPetService::class.java))
            } catch (e: Exception) {
                // 忽略
            }
        }

        /**
         * 实时修改桌宠尺寸
         *
         * 服务没在跑时什么都不做 —— 用户下次开桌宠会从 prefs 读新尺寸。
         */
        fun setSize(context: Context, sizeDp: Int) {
            try {
                val intent = Intent(context, DesktopPetService::class.java)
                    .setAction(ACTION_SET_SIZE)
                    .putExtra(EXTRA_SIZE_DP, sizeDp)
                context.startService(intent)
            } catch (e: Exception) {
                Log.w(TAG, "修改桌宠尺寸失败", e)
            }
        }
    }

    /**
     * 服务自己的协程作用域
     *
     * 用 [Dispatchers.Default]（后台线程）：轮询状态、解码动画这些活儿
     * 不该占着主线程。
     *
     * **碰 View / 动画的调用不用自己切线程** ——
     * `PetWindowController` 内部统一兜底切回主线程
     * （`View.animate()` 只能在 Looper 线程跑，
     * 后台线程调它会抛 `Animators may only be run on Looper threads`）。
     */
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * 渲染循环专用作用域 —— **必须跑在主线程**
     *
     * 桌宠的每一帧都要动 View 和悬浮窗：
     * - `WindowManager.updateViewLayout()` 只能在主线程调，
     *   后台线程调会抛 `CalledFromWrongThreadException`
     * - `View` 的属性改动、`Drawable.setCallback()`、`Animator` 的启停
     *   也都要求 Looper 线程
     *
     * 之前这个循环挂在 [serviceScope]（`Dispatchers.Default`）上，
     * 后果有两个：
     * 1. 贴边静置 12 秒后进入隐藏态，那里的 `updateViewLayout` 没有兜底
     *    → **直接崩 App**
     * 2. 每帧的 `updatePosition()` 里同样的调用被 `catch` 吞掉
     *    → **桌宠在屏幕上不动**（物理在跑，窗口不跟）
     *
     * 状态轮询、解码那些活儿仍然留在后台的 [serviceScope]。
     */
    private val renderScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var controller: PetWindowController? = null
    private var renderJob: Job? = null
    private var stateJob: Job? = null

    /** 桌面闸门轮询（1 秒一条，只管「该不该有窗口」） */
    private var gateJob: Job? = null

    /** 订阅全局事件（专注开始/结束、AI 台词） */
    private var eventJob: Job? = null

    /** 订阅最新一条大肥鱼台词，把 AI 说的话顶到气泡上 */
    private var aiSpeechJob: Job? = null

    /** 订阅今天的待办（气泡开着的时候跟着刷新） */
    private var todoJob: Job? = null

    /** 点一下桌宠时的那次待办查询 */
    private var todoQueryJob: Job? = null

    /** 上一轮判定「当前在系统桌面」的结果 */
    private var homeScreenAllowed = true

    /** 窗口上一轮的目标状态（只用来打日志，不参与判断） */
    private var windowShown = false

    /**
     * 最近一次已知的窗口位置
     *
     * 窗口被整块移除后 `physics` 还在，但重建时用这个更稳
     * （也避免依赖 controller 内部状态）。
     */
    private var lastKnownPosition: Pair<Int, Int>? = null

    /** 上次显示的姿态，避免每 3 秒重复切贴图 */
    private var currentPose: PetSpriteLibrary.Pose? = null

    /** 已经播报过的 AI 消息 id，避免同一条反复弹气泡 */
    private var lastSpokenMessageId: Long = -1L

    /** 窗口不在（进了 App / 别的应用）时说的话，回到桌面补一句 */
    private var pendingSpeech: Pair<String, Long>? = null

    /** 上一次渲染到气泡里的待办内容，用来判断「清单变了没有」 */
    private var lastTodoSignature: String = ""

    /**
     * 互动引擎
     *
     * 把 109 个动作按「玩法」组织起来：
     * 喂食、摸头、逗猫棒、甩飞、送礼、思考、陪伴、节日、恶作剧。
     *
     * 取的是**全局共享单例** —— 首页大肥鱼和桌宠共用一份「最近播过」记忆。
     */
    private val playEngine: PetPlayEngine by lazy {
        EntryPointAccessors.fromApplication(
            applicationContext,
            PetPlayEngineEntryPoint::class.java
        ).petPlayEngine()
    }

    /**
     * 今日待办仓库
     *
     * Service 拿不到构造注入，走 EntryPoint 取全局单例。
     */
    private val todoRepository: TodoRepository by lazy {
        EntryPointAccessors.fromApplication(
            applicationContext,
            PetTodoEntryPoint::class.java
        ).todoRepository()
    }

    /** 大肥鱼此刻是不是在睡觉（只影响两段动作之间露出来的姿态） */
    private var sleeping = false

    /** 桌宠尺寸（dp）—— 窗口被移除后重建要用 */
    private var petSizeDp = PetWindowController.DEFAULT_SIZE_DP

    /** 是否由用户主动开启（决定要不要显示通知） */
    private var userEnabled = true

    override fun onCreate() {
        super.onCreate()
        startForegroundWithNotification()

        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        userEnabled = prefs.getBoolean(KEY_ENABLED, false)
        if (!userEnabled) {
            // 用户没开桌宠（设置里关掉了 / 开机自启不该跑）——
            // 一步都不许挂窗口，直接收摊。
            stopSelf()
            return
        }
        val sizeDp = prefs.getInt(KEY_SIZE_DP, PetWindowController.DEFAULT_SIZE_DP)
        petSizeDp = sizeDp
        val savedX = prefs.getInt(KEY_POS_X, -1).takeIf { it >= 0 }
        val savedY = prefs.getInt(KEY_POS_Y, -1).takeIf { it >= 0 }

        val ctl = PetWindowController(this, object : PetWindowController.Listener {
            override fun onPetClicked() {
                // 单击：随机换一段 GIF（用户 2026-12-13：「点击可以随机切换显示的 GIF」）。
                // 以前固定播「开心地蹦起来」，点几次都是同一张。
                Log.d(TAG, "单击桌宠")
                playEngine.nextRandom()?.let { playAction(it) }
            }

            override fun onPetDoubleClicked() {
                // 双击：也随机换一段，同时把「重要待办」气泡弹出来；再双击一次收起。
                Log.d(TAG, "双击桌宠")
                playEngine.nextRandom()?.let { playAction(it) }
                toggleTodoBubble()
            }

            override fun onPetDragged(x: Int, y: Int) {
                savePosition(x, y)
            }

            override fun onPetStateChanged(state: PetWindowController.PetState) {
                Log.d(TAG, "状态切换：$state")
            }
        })

        controller = ctl
        // 只在系统桌面、而且我们自己的 App 不在前台时才把窗口挂上去。
        // 用户通常是在设置页里打开桌宠的 —— 那时前台是我们自己的 App，
        // 直接挂窗口会「刚开就盖在自己脸上」。
        // 判断不了（没有使用情况访问权限）就**不显示**：桌宠的规矩是只待在桌面，
        // 宁可暂时不出现，也不能盖在 App 或别的应用上。
        homeScreenAllowed = HomeScreenGate.isOnHomeScreen(this) == true &&
            !AppVisibility.inForeground
        if (homeScreenAllowed) {
            try {
                ctl.show(sizeDp, savedX, savedY)
            } catch (e: Exception) {
                Log.e(TAG, "显示悬浮窗失败", e)
                stopSelf()
                return
            }
            lastKnownPosition = ctl.currentPosition()
        }

        startRenderLoop()
        startGateWatch()
        startStateWatch()
        startAmbientLoop()
        startEventWatch()
        startAiSpeechWatch()
        startTodoWatch()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_SET_SIZE -> {
                val dp = intent.getIntExtra(EXTRA_SIZE_DP, petSizeDp)
                    .coerceIn(PetWindowController.MIN_SIZE_DP, PetWindowController.MAX_SIZE_DP)
                petSizeDp = dp
                controller?.resize(dp)
                return START_STICKY
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        renderJob?.cancel()
        stateJob?.cancel()
        gateJob?.cancel()
        eventJob?.cancel()
        aiSpeechJob?.cancel()
        todoJob?.cancel()
        todoQueryJob?.cancel()
        ambientJob?.cancel()
        resumeJob?.cancel()
        serviceScope.cancel()
        renderScope.cancel()
        // 必须走 release() 而不是 hide()：主线程队列里可能还排着 addView，
        // 只 hide() 的话窗口会在服务没了之后才挂上去，留下一块收不掉的残影。
        controller?.release()
        controller = null
        PetSpriteLibrary.clear()
        super.onDestroy()
    }

    /**
     * 渲染循环
     */
    private fun startRenderLoop() {
        renderJob?.cancel()
        renderJob = renderScope.launch {
            while (isActive) {
                controller?.let { ctl ->
                    // 窗口没挂着（在别的应用里 / 用户隐藏了）就别算了，
                    // 省点电。重新显示时位置从 lastKnownPosition 复位。
                    if (!ctl.isShowing()) return@let
                    ctl.tick()
                }
                delay(FRAME_INTERVAL_MS)
            }
        }
    }

    /**
     * 桌面闸门轮询：只在系统桌面时保留窗口，进 App / 别的应用立刻收起来
     *
     * 单独一条 1 秒的循环 —— 状态轮询要读数据库，3 秒一次就够了；
     * 但「桌宠不许盖在别的应用上」不能有 3 秒的窗口。
     */
    private fun startGateWatch() {
        gateJob?.cancel()
        gateJob = serviceScope.launch {
            while (isActive) {
                try {
                    evaluateHomeScreenGate()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // 忽略单次失败
                }
                delay(GATE_POLL_INTERVAL_MS)
            }
        }
    }

    /**
     * 状态监听：让桌宠跟着大肥鱼的状态变化
     */
    private fun startStateWatch() {
        stateJob?.cancel()
        stateJob = serviceScope.launch {
            while (isActive) {
                try {
                    val state = loadFishState()
                    stateJobAffinity = currentAffinity()
                    applyState(state)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // 忽略单次失败
                }
                delay(STATE_POLL_INTERVAL_MS)
            }
        }
    }

    /**
     * 判断当前要不要让桌宠露脸，并真的把窗口加进来 / 拿下去
     *
     * 规则（用户 2026-11-19 明确要求）：
     * 1. 用户手动隐藏（菜单里的「隐藏」）→ 不显示
     * 2. 当前前台不是系统桌面（进了我们的 App、微信、设置……）→ 不显示
     * 3. 只在系统桌面 → 显示
     *
     * 窗口是**整块移除**而不是 `View.GONE` —— 只有这样才真的
     * 「不干扰其它应用」。位置和尺寸都记着，回到桌面时原地出现。
     */
    private fun evaluateHomeScreenGate() {
        // 悬浮窗权限被撤掉之后，窗口永远挂不上 —— 每秒重试只是空转，
        // 常驻通知收不掉、用户也无路可走。直接收摊。
        if (!Settings.canDrawOverlays(this)) {
            Log.w(TAG, "没有悬浮窗权限，停止桌宠服务")
            stopSelf()
            return
        }
        val onHome = HomeScreenGate.isOnHomeScreen(this)
        // 判断不了（没有使用情况访问权限）就**不显示**。
        // 之前这里是 `?: true` —— 没有权限时默认显示，
        // 于是「在设置页里打开桌宠，它直接盖在 App 界面上」。
        // 桌宠只待在桌面，这条不能有例外。
        homeScreenAllowed = onHome == true && !AppVisibility.inForeground
        applyPetWindowVisibility()
    }

    /**
     * 把「想不想显示」落到窗口上
     *
     * 幂等：已经在这个状态就什么都不做
     * （`show()` 在 rootView 非空时直接 return，`hide()` 在空时直接 return）。
     */
    private fun applyPetWindowVisibility() {
        val ctl = controller ?: return
        val shouldShow = homeScreenAllowed && userEnabled
        if (shouldShow != windowShown) {
            windowShown = shouldShow
            Log.d(
                TAG,
                "桌宠窗口：${if (shouldShow) "显示" else "收起"}" +
                    "（在桌面=$homeScreenAllowed App在前台=${AppVisibility.inForeground}）"
            )
        }
        if (!shouldShow) {
            // 收起来前记下当前位置 —— 桌宠散步是直接改坐标的，
            // 不记的话下次现身会跳回上一次拖拽的位置。
            if (ctl.isShowing()) lastKnownPosition = ctl.currentPosition()
            ctl.hideSafely()
            return
        }
        if (ctl.isShowing()) return

        val saved = lastKnownPosition
        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val sx = saved?.first
            ?: prefs.getInt(KEY_POS_X, -1).takeIf { it >= 0 }
        val sy = saved?.second
            ?: prefs.getInt(KEY_POS_Y, -1).takeIf { it >= 0 }
        // 这里跑在 Dispatchers.Default 上，不能直接动 WindowManager
        ctl.showSafely(petSizeDp, sx, sy) { shown ->
            if (!shown) {
                // 悬浮窗权限被撤 / addView 抛了：窗口永远挂不上，
                // 再怎么每秒重试都是空转，常驻通知也收不掉 —— 直接收摊。
                Log.w(TAG, "悬浮窗挂不上，停止桌宠服务")
                stopSelf()
                return@showSafely
            }
            // 窗口重建后是一个全新的 PetSpriteView，之前的动作和轮播链都随旧视图一起没了 ——
            // 重新起一条链，否则回到桌面时桌宠是空的。
            restartAmbientLoop()
            // 窗口被整块移除后重建的是一个全新的 PetSpriteView（默认空白）。
            // 服务层的 currentPose 没变，setPose 的「同姿态跳过」会挡住下发，
            // 结果就是回到桌面时窗口在、但里面什么都没有 —— 这里强制补一次姿态。
            currentPose?.let { ctl.setPose(it) }
            // 窗口不在的时候说的话（主动消息、AI 台词）留着，回到桌面补一句。
            // 太久的就不补了 —— 回到桌面看到十分钟前的话没意义。
            pendingSpeech?.let { (text, at) ->
                pendingSpeech = null
                if (System.currentTimeMillis() - at <= PENDING_SPEECH_TTL_MS) {
                    ctl.showBubble(text)
                }
            }
        }
    }

    /**
     * 订阅全局事件
     *
     * 桌宠不主动 polling 谁在做什么，而是被事件驱动：
     * - 专注开始 → 挺身而出，摆出认真工作的姿态
     * - 专注结束 → 总结一句，达成里程碑就庆祝
     */
    private fun startEventWatch() {
        eventJob?.cancel()
        eventJob = serviceScope.launch {
            PetEventBus.events.collectLatest { event ->
                try {
                    when (event) {
                        is PetEventBus.FocusStarted -> onFocusStarted(event)
                        is PetEventBus.FocusEnded -> onFocusEnded(event)
                        is PetEventBus.FocusMilestone -> onFocusMilestone(event)
                        // 我们自己的 App 一进前台就立刻收起，不等 3 秒轮询
                        is PetEventBus.AppVisibilityChanged -> evaluateHomeScreenGate()
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "处理桌宠事件失败", e)
                }
            }
        }
    }

    /**
     * 订阅最新一条大肥鱼台词
     *
     * 用户在 App 内跟大肥鱼聊天、或它主动说话时，
     * 桌宠气泡会同步显示 —— 不用打开 App 也能看到它说了什么。
     *
     * 只冒 [PENDING_SPEECH_TTL_MS] 以内的新消息：`observeLatestFishMessage`
     * 每次服务启动都会把「历史最后一条」重新推一遍，不设时间窗的话
     * 每次开机 / 每次回桌面都把几天前那句话再冒一次。
     */
    private fun startAiSpeechWatch() {
        aiSpeechJob?.cancel()
        aiSpeechJob = serviceScope.launch {
            try {
                com.mobius.agent.data.local.AppDatabase.getInstance(this@DesktopPetService)
                    .chatDao()
                    .observeLatestFishMessage()
                    .collectLatest { msg ->
                        if (msg == null) return@collectLatest
                        if (msg.id == lastSpokenMessageId) return@collectLatest
                        lastSpokenMessageId = msg.id
                        if (System.currentTimeMillis() - msg.createdAt > PENDING_SPEECH_TTL_MS) {
                            return@collectLatest
                        }
                        val text = msg.content
                            .replace(
                                Regex("⟦plugin-proposal:\\{.*?\\}⟧", RegexOption.DOT_MATCHES_ALL),
                                ""
                            )
                            .trim()
                        if (text.length < MIN_SPEECH_LEN) return@collectLatest
                        showAiSpeech(text)
                        // 桌宠配合演一个动作 —— 说的话和样子是一回事
                        playActionForSpeech(text)
                    }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "订阅 AI 台词失败", e)
            }
        }
    }

    /** 显示 AI 的台词（超长截断） */
    private fun showAiSpeech(text: String) {
        val ctl = controller ?: return
        val trimmed = if (text.length > MAX_SPEECH_LEN) {
            text.take(MAX_SPEECH_LEN - 1) + "…"
        } else {
            text
        }
        if (!ctl.isShowing()) {
            // 窗口不在桌面：先记着，回到桌面再补
            pendingSpeech = trimmed to System.currentTimeMillis()
            Log.d(TAG, "台词暂存（窗口不在桌面）：$trimmed")
            return
        }
        Log.d(TAG, "台词上气泡：$trimmed")
        // controller 内部会把 View 操作切回主线程
        ctl.showBubble(trimmed)
    }

    /**
     * 订阅今天的待办
     *
     * 气泡开着的时候，用户在 App 里勾掉一条 —— 气泡要跟着变，
     * 不能让桌宠上还挂着一条已经做完的事。
     */
    private fun startTodoWatch() {
        todoJob?.cancel()
        todoJob = serviceScope.launch {
            try {
                todoRepository.observeToday().collectLatest { list ->
                    onTodosChanged(list)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "订阅待办失败", e)
            }
        }
    }

    /**
     * 把今天的待办整理成气泡要显示的内容
     *
     * 「双击打开」和「数据变了自动刷新」必须走同一个口径 ——
     * 未完成 + 重要区 + 截断。分区用**落库的**手动分区优先（`todos.zone`），
     * 没手动分过才按关键词推导 —— 和待办插件页面看到的是同一套。
     *
     * @return 气泡要画的条目、被截掉的条数、空态文案
     */
    private fun buildTodoBubble(list: List<TodoEntity>): Triple<List<String>, Int, String> {
        val undone = list.filter { !it.done }
        val contents = undone
            .filter { com.mobius.agent.data.TodoZones.zoneOf(it.content, it.zone) == com.mobius.agent.data.TodoZones.HOT }
            .map { it.content.trim() }
            .filter { it.isNotEmpty() }
        val items = contents.take(PetTodoBubbleView.MAX_ITEMS)
        val more = contents.size - items.size
        // 空态分两种：今天的事都做完了 / 还有事但都不重要
        val emptyText = if (undone.isEmpty()) {
            PetTodoBubbleView.EMPTY_DONE_TEXT
        } else {
            PetTodoBubbleView.EMPTY_TEXT
        }
        return Triple(items, more, emptyText)
    }

    /** 气泡内容的指纹 —— 变了才重画，免得 Room 每次重发都刷一遍 */
    private fun todoSignature(items: List<String>, more: Int, emptyText: String): String =
        items.joinToString("\n") + "|$more|$emptyText"

    /** 待办清单变了：气泡开着就刷新 */
    private fun onTodosChanged(list: List<TodoEntity>) {
        val (items, more, emptyText) = buildTodoBubble(list)
        val signature = todoSignature(items, more, emptyText)
        if (signature == lastTodoSignature) return
        lastTodoSignature = signature

        val ctl = controller ?: return
        if (!ctl.isTodoBubbleShowing()) return
        // controller 内部会把 View 操作切回主线程
        ctl.showTodoBubble(items, more, emptyText)
    }

    /**
     * 双击桌宠 → 弹出待办气泡（再双击一次收起）
     *
     * 查库走 IO 线程，View 更新交给 controller 切回主线程 ——
     * 主线程绝对不碰数据库。
     */
    private fun toggleTodoBubble() {
        val ctl = controller ?: return
        Log.d(TAG, "切换待办气泡：当前${if (ctl.isTodoBubbleShowing()) "显示着" else "收起"}")
        if (ctl.isTodoBubbleShowing()) {
            ctl.hideTodoBubble()
            return
        }
        todoQueryJob?.cancel()
        todoQueryJob = serviceScope.launch {
            val (items, more, emptyText) = buildTodoBubble(loadTodayTodos())
            lastTodoSignature = todoSignature(items, more, emptyText)
            Log.d(TAG, "待办气泡：${items.size} 条，还有 $more 条")
            // controller 内部会把 View 操作切回主线程
            ctl.showTodoBubble(items, more, emptyText)
        }
    }

    /**
     * 读今天的待办（IO 线程）
     *
     * Room 的 suspend 查询自己会切到查询线程，
     * 这里再显式包一层 Dispatchers.IO —— 主线程不碰数据库。
     */
    private suspend fun loadTodayTodos(): List<TodoEntity> = try {
        withContext(Dispatchers.IO) { todoRepository.getToday() }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "读取今日待办失败", e)
        emptyList()
    }

    /**
     * AI 说话时，桌宠配合演一个动作
     *
     * 让「说的话」和「桌宠的样子」是一回事：
     * AI 撒了个娇 → 桌宠也害羞；
     * AI 在认真思考 → 桌宠跟着托腮冒泡。
     *
     * @param text AI 说的话（用来判断情绪）
     */
    private fun playActionForSpeech(text: String) {
        val action = pickActionByMood(text) ?: return
        // controller 内部会把 View 操作切回主线程
        playAction(action)
    }

    /**
     * 根据话里的情绪词挑一个动作
     *
     * 词表刻意短 —— 命中不了就交给随机，不硬凑。
     */
    private fun pickActionByMood(text: String): PetAction? {
        val rules: List<Pair<String, Set<String>>> = listOf(
            "害羞" to setOf(PetActionTag.MOOD),
            "开心" to setOf(PetActionTag.MOOD),
            "生气" to setOf(PetActionTag.MOOD),
            "困" to setOf(PetActionTag.SLEEP)
        )
        for ((keyword, tags) in rules) {
            if (text.contains(keyword)) {
                return playEngine.pick(tags)
            }
        }
        // 提到「思考」「想一想」这类 → 思考动作
        if (text.contains("想") || text.contains("思考")) {
            return playEngine.pick(setOf(PetActionTag.THINK))
        }
        return null
    }

    /** 专注开始：摆出认真干活的姿态 */
    private fun onFocusStarted(event: PetEventBus.FocusStarted) {
        val ctl = controller ?: return
        sleeping = false
        ctl.setSleeping(false)
        setPose(PetSpriteLibrary.Pose.WORKING)
        // 换上工作的动作（写代码 / 归档 / 忙个不停）
        playEngine.onWorking()?.let { playAction(it) }
        val line = if (event.plannedMinutes > 0) {
            "好，${event.plannedMinutes} 分钟，我们开始。"
        } else {
            "好，开始吧，我陪着你。"
        }
        ctl.showBubble(line)
    }

    /** 专注结束：报一下这次的时长 */
    private fun onFocusEnded(event: PetEventBus.FocusEnded) {
        val ctl = controller ?: return
        val mins = event.durationMillis / 60_000
        val line = if (mins >= 1) {
            "这趟专注了 $mins 分钟，辛苦啦。"
        } else {
            "回来啦，坐下歇会儿。"
        }
        ctl.showBubble(line)
        setPose(PetSpriteLibrary.Pose.IDLE)
        // 伸个懒腰 —— 专注结束的动作反馈
        playEngine.onPet()?.let { playAction(it) }
    }

    /** 专注里程碑：庆祝一下 */
    private fun onFocusMilestone(event: PetEventBus.FocusMilestone) {
        val ctl = controller ?: return
        setPose(PetSpriteLibrary.Pose.CELEBRATE)
        // 放烟花 / 雀跃 —— 动作库里现成的庆祝动作
        playEngine.pick(setOf(PetActionTag.MOOD, PetActionTag.TRICK))
            ?.let { playAction(it) }
        ctl.showBubble("今天已经专注 $event.totalMinutesToday 分钟啦，厉害！")
        // 庆祝完回到正常姿态
        serviceScope.launch {
            delay(6_000)
            if (currentPose == PetSpriteLibrary.Pose.CELEBRATE) {
                setPose(PetSpriteLibrary.Pose.IDLE)
            }
        }
    }

    /** 统一切姿态（避免与状态轮询打架） */
    private fun setPose(pose: PetSpriteLibrary.Pose) {
        if (pose == currentPose) return
        currentPose = pose
        controller?.setPose(pose)
    }

    /**
     * 播一个一次性动作（点击 / 专注 / AI 说话……）
     *
     * 动作播完自动回到当前姿态 —— 互动不应该改变桌宠的常态。
     * 互动动作会打断日常轮播，播完自动把轮播接回去。
     */
    private fun playAction(action: PetAction) {
        // 互动要抢到画面：先把轮播停掉，播完再接回去
        ambientJob?.cancel()
        ambientJob = null
        resumeJob?.cancel()
        Log.d(TAG, "播动作：${action.id}")
        val ctl = controller ?: return
        resumeJob = serviceScope.launch {
            awaitAction(ctl, action)
            startAmbientLoop()
        }
    }

    /** 日常轮播：窗口在桌面时一段接一段随机换 GIF */
    private var ambientJob: Job? = null

    /** 互动动作播完 → 把日常轮播接回去 */
    private var resumeJob: Job? = null

    /**
     * 桌宠日常轮播：窗口在桌面时，一段接一段地播全部动作
     *
     * 候选是**全部进 APK 的动作**，用发牌堆保证一轮之内每个只出现一次。
     *
     * ## 2026-12-13 真机根因
     *
     * 轮播以前挂在状态轮询里，靠四道闸门放行：「不是深夜」「没在睡觉」
     * 「没在专注」「距上次互动超过 10 秒」。任何一道不成立就直接 return，
     * 桌宠退回姿态动画**无限循环** —— 真机 23:40 正好落在深夜窗口
     * （23:00~06:00）里，于是「一直一个 GIF 在循环」，而点击走的是
     * 另一条路、绕过了全部闸门，所以点击又能正常换 GIF。
     * 模拟器时区是 GMT，同一时刻是 15:40，所以之前没复现。
     *
     * 现在轮播**自己驱动自己**：只要窗口在桌面就播，任何状态都不再拦它；
     * 换下一段也不只靠动画的播完回调，另有超时兜底（见 [awaitAction]）。
     */
    private fun startAmbientLoop() {
        if (ambientJob?.isActive == true) return
        ambientJob = serviceScope.launch {
            var failures = 0
            while (isActive) {
                try {
                    val ctl = controller
                    if (ctl == null || !ctl.isShowing()) {
                        // 窗口不在（进了 App / 别的应用）：不播，别把发牌堆里的牌白烧掉
                        delay(AMBIENT_RETRY_MS)
                        continue
                    }
                    val action = playEngine.nextAmbient()
                    if (action == null) {
                        delay(AMBIENT_RETRY_MS)
                        continue
                    }
                    Log.d(TAG, "日常轮播：${action.id}")
                    if (awaitAction(ctl, action)) {
                        failures = 0
                    } else if (++failures >= MAX_DECODE_FAILURES) {
                        // 连着几段都解不出动画（老系统没有 ImageDecoder）：
                        // 停掉，别把 72 个动作挨个空转一遍。
                        Log.w(TAG, "连续 $failures 段动作解不出来，轮播停手")
                        return@launch
                    } else {
                        delay(AMBIENT_RETRY_MS)
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // 一次异常不能把整条链带死 —— 不兜住的话桌宠会永远停在同一张 GIF 上
                    Log.w(TAG, "日常轮播出错，稍后重试", e)
                    delay(AMBIENT_RETRY_MS)
                }
            }
        }
    }

    /** 窗口重建后重新起链（旧视图上的动作和回调都已经随视图一起没了） */
    private fun restartAmbientLoop() {
        ambientJob?.cancel()
        ambientJob = null
        resumeJob?.cancel()
        resumeJob = null
        startAmbientLoop()
    }

    /**
     * 播一段动作并等它播完
     *
     * 正常靠视图的「播完」回调；回调不来时（窗口被收起来、个别设备不发
     * `onAnimationEnd`）最多等 [ACTION_MAX_DWELL_MS] 就当它播完了 ——
     * 轮播链绝不能卡在一张 GIF 上。
     *
     * @return 这一段是不是真的播成了（素材解不出来 = false）
     */
    private suspend fun awaitAction(ctl: PetWindowController, action: PetAction): Boolean {
        val ended = CompletableDeferred<Boolean>()
        ctl.playAction(action) { played -> ended.complete(played) }
        return withTimeoutOrNull(ACTION_MAX_DWELL_MS) { ended.await() } ?: true
    }

    /**
     * 读取大肥鱼状态
     */
    private suspend fun loadFishState(): FishStateEntity? {
        return try {
            com.mobius.agent.data.local.AppDatabase.getInstance(this)
                .fishStateDao().get()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 根据状态切换桌宠姿态
     *
     * 这是 Mobius 相对 dsh-pet 的独有价值：
     * 桌宠读的是同一份 FishStateEntity，
     * 所以大肥鱼在 App 里挨饿，桌宠也会露出饿相。
     *
     * 姿态只在两段动作之间露出来 —— 轮播一直跑，状态拦不住它换 GIF。
     */
    private fun applyState(state: FishStateEntity?) {
        val ctl = controller ?: return
        if (state == null) return

        // 睡眠状态优先
        val isSleeping = state.isSleeping
        if (isSleeping != sleeping) {
            sleeping = isSleeping
            ctl.setSleeping(isSleeping)
            currentPose = if (isSleeping) PetSpriteLibrary.Pose.SLEEPING else PetSpriteLibrary.Pose.IDLE
            return
        }
        if (isSleeping) return

        val affinity = stateJobAffinity
        // 饿的判定只看距上次喂食超过 24 小时，与饱腹度数值无关
        val hungry = FishStateEngine.isHungry(state, System.currentTimeMillis())
        val mood = FishMoodResolver.resolve(
            affinity = affinity,
            satiety = state.satiety,
            isHungry = hungry,
            isSleeping = false
        )

        val pose = when {
            hungry -> PetSpriteLibrary.Pose.HUNGRY
            mood.tier == com.mobius.agent.ai.FishMood.Tier.WANT_FOCUS -> PetSpriteLibrary.Pose.SLACKING
            affinity >= FishMoodResolver.AFFINITY_CLOSE -> PetSpriteLibrary.Pose.PROUD
            else -> PetSpriteLibrary.Pose.IDLE
        }

        if (pose != currentPose) {
            setPose(pose)
        }
    }

    /** 缓存的好感度（在状态轮询里刷新，避免在非协程里调 suspend 函数） */
    private var stateJobAffinity = 0

    /**
     * 读取当前好感度
     */
    private suspend fun currentAffinity(): Int {
        return try {
            val db = com.mobius.agent.data.local.AppDatabase.getInstance(this)
            db.userFishDao().getUserFish()?.affinityLevel ?: 0
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            0
        }
    }

    /**
     * 保存位置
     */
    private fun savePosition(x: Int, y: Int) {
        lastKnownPosition = x to y
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(KEY_POS_X, x)
            .putInt(KEY_POS_Y, y)
            .apply()
    }

    /**
     * 前台通知
     */
    private fun startForegroundWithNotification() {
        val notification = buildNotification()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            Log.e(TAG, "启动前台服务失败", e)
        }
    }

    private fun buildNotification(): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, MobiusApp.NOTIFICATION_CHANNEL_ID)
            .setContentTitle("大肥鱼在桌面上")
            .setContentText("有消息时，它会冒个泡泡告诉你")
            .setSmallIcon(R.drawable.ic_shield)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()
    }
}
