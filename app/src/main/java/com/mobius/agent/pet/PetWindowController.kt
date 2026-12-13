package com.mobius.agent.pet

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import com.mobius.agent.R
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 桌宠悬浮窗控制器
 *
 * 负责：
 * - 创建/销毁 WindowManager 悬浮窗
 * - 渲染桌宠本体 + 台词气泡
 * - 处理手势：点击 / 双击 / 长按 / 拖拽
 * - 维护位置（1:1 跟手，松手即停）
 * - 状态机：待机 / 睡觉 / 拖拽
 *
 * 关键系统约束（踩过的坑）：
 * 1. 必须 `FLAG_NOT_FOCUSABLE`，否则会抢走输入法的键盘焦点
 * 2. Android 8.0+ 后台不能直接显示悬浮窗，必须挂在前台服务上
 * 3. Android 12+ 后台启动前台服务会抛 `ForegroundServiceStartNotAllowedException`，
 *    所以服务必须在用户可见时启动（见 DesktopPetService）
 */
class PetWindowController(
    private val context: Context,
    private val listener: Listener
) {

    interface Listener {
        /** 用户单击了桌宠（随机换一段动作） */
        fun onPetClicked()

        /** 用户双击了桌宠（换一段动作，同时展开 / 收起重要待办） */
        fun onPetDoubleClicked()

        /** 用户拖动结束 */
        fun onPetDragged(x: Int, y: Int)

        /** 桌宠状态变化 */
        fun onPetStateChanged(state: PetState)
    }

    /** 桌宠状态 */
    enum class PetState {
        /** 待机 */
        IDLE,

        /** 睡觉 */
        SLEEPING,

        /** 被拖拽 */
        DRAGGING
    }

    /**
     * 气泡种类
     *
     * 台词气泡和待办气泡**互斥**：同一时刻只显示一个 ——
     * 两个气泡都挂在窗口顶部同一个位置，会直接叠在一起。
     */
    private enum class BubbleKind {
        /** AI 台词 */
        SPEECH,

        /** 今日待办 */
        TODO
    }

    companion object {
        private const val TAG = "PetWindowController"

        /** 默认桌宠宽度（dp） */
        const val DEFAULT_SIZE_DP = 160

        /** 可选尺寸档位（dp） */
        val SIZE_TIERS_DP = intArrayOf(96, 128, 160, 200)

        /** 最小桌宠尺寸（dp） */
        const val MIN_SIZE_DP = 96

        /** 最大桌宠尺寸（dp） */
        const val MAX_SIZE_DP = 200

        /** 取最接近的尺寸档位（兼容旧版本保存的连续值） */
        fun nearestTier(sizeDp: Int): Int =
            SIZE_TIERS_DP.minByOrNull { kotlin.math.abs(it - sizeDp) } ?: DEFAULT_SIZE_DP

        /** 右上角默认位置：距顶 */
        const val DEFAULT_TOP_OFFSET_DP = 120

        /** 右上角默认位置：距右 */
        const val DEFAULT_RIGHT_OFFSET_DP = 12

        /** 台词气泡显示时长（ms） */
        const val BUBBLE_DURATION_MS = 10_000L

        /** 待办气泡显示时长（ms）—— 比台词短：待办是「看一眼」的东西 */
        const val TODO_BUBBLE_DURATION_MS = 8_000L

        /** 双击判定间隔（ms） */
        const val DOUBLE_CLICK_MS = 280L

    }

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    /**
     * 主线程 Handler
     *
     * View 的属性改动和动画都要求 Looper 线程。
     * 桌宠的调用方很杂（Service 后台协程、用户点击、状态轮询），
     * 在这一层兜底最省事 —— 不用每个调用点都自己判断线程。
     */
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /**
     * 控制器是否已释放
     *
     * 服务销毁时置位。主线程队列里可能还排着 `addView` 的 Runnable ——
     * 不拦住的话窗口会在服务没了之后才挂上去，留下一块永远收不掉的残影。
     */
    @Volatile
    private var released = false

    /**
     * 悬浮窗根视图（null = 窗口没挂在 WindowManager 上）
     *
     * 标 @Volatile：服务层的后台线程要靠它判断「窗口在不在桌面」。
     */
    @Volatile
    private var rootView: FrameLayout? = null

    /**
     * 桌宠本体视图
     *
     * 标 @Volatile：服务层的后台线程要读它判断「窗口在不在桌面」，不能读到过期的 null。
     */
    @Volatile
    private var petView: PetSpriteView? = null
    private var bubbleView: PetBubbleView? = null
    private var todoBubbleView: PetTodoBubbleView? = null

    /**
     * 当前显示的是哪种气泡（null = 都没显示）
     *
     * 读的地方线程不定（Service 后台协程判断要不要收起），
     * 所以标 @Volatile。
     */
    @Volatile
    private var activeBubble: BubbleKind? = null

    /** 台词气泡高度（px） */
    private var speechBubbleHeight = 0

    /** 待办气泡高度（px） */
    private var todoBubbleHeight = 0

    /** 物理引擎 */
    private val physics = PetPhysics()

    /** 当前状态 */
    var state: PetState = PetState.IDLE
        private set

    /** 桌宠尺寸（px） */
    private var petSizePx = 0

    /** 手势检测 */
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var lastTouchX = 0f
    private var isDragging = false

    /** 拖拽前的姿态 —— 松手后要还原，不能一律打回待机 */
    private var poseBeforeDrag: PetSpriteLibrary.Pose? = null

    /** 气泡隐藏计时 */
    private var bubbleHideAt = 0L

    /**
     * 气泡代数：每次显隐都 +1
     *
     * 淡出动画的收尾动作是延后跑的 —— 期间又冒了新气泡的话，
     * 旧动画的 `withEndAction` 会把新气泡按掉。对不上代数就作废。
     */
    private var bubbleGeneration = 0

    /**
     * 气泡占用的额外高度（px）—— 窗口变高、本体靠底，需要把窗口上移同样距离
     *
     * 两种气泡互斥，所以只看当前显示的那一个。
     */
    private val bubbleExtraTop: Int
        get() {
            val height = when (activeBubble) {
                BubbleKind.SPEECH -> speechBubbleHeight
                BubbleKind.TODO -> todoBubbleHeight
                null -> 0
            }
            if (height <= 0) return 0
            // 气泡和本体之间留一点缝，别贴死
            return height + (petSizePx * 0.04f).toInt()
        }

    /**
     * 显示桌宠
     */
    @SuppressLint("ClickableViewAccessibility")
    fun show(sizeDp: Int = DEFAULT_SIZE_DP, savedX: Int? = null, savedY: Int? = null) {
        if (rootView != null) return

        val metrics = context.resources.displayMetrics
        val sizePx = (sizeDp * metrics.density).roundToInt().coerceAtLeast(1)
        petSizePx = sizePx

        val layout = LayoutInflater.from(context).inflate(R.layout.pet_overlay, null, false)
        rootView = layout as FrameLayout
        petView = layout.findViewById(R.id.petSprite)
        bubbleView = layout.findViewById(R.id.petBubble)
        todoBubbleView = layout.findViewById(R.id.petTodoBubble)
        activeBubble = null
        speechBubbleHeight = 0
        todoBubbleHeight = 0
        bubbleHideAt = 0L

        // XML 里固定写了 160dp，这里按用户选的档位覆盖
        petView?.let { pet ->
            val lp = pet.layoutParams
            if (lp != null) {
                lp.width = sizePx
                lp.height = sizePx
                pet.layoutParams = lp
            }
        }

        physics.screenWidth = metrics.widthPixels
        physics.screenHeight = metrics.heightPixels
        physics.petWidth = sizePx
        physics.petHeight = sizePx

        // 位置：优先用保存的，否则默认右上角
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        )
        params.gravity = Gravity.TOP or Gravity.START
        params.x = savedX ?: (metrics.widthPixels - sizePx - (DEFAULT_RIGHT_OFFSET_DP * metrics.density).roundToInt())
        params.y = savedY ?: (DEFAULT_TOP_OFFSET_DP * metrics.density).roundToInt()

        physics.x = params.x.toFloat()
        physics.y = params.y.toFloat()
        // 旋转 / 分屏之后保存的坐标可能已经落在屏幕外，先夹回来再挂窗口
        physics.clampToScreen()
        params.x = physics.x.roundToInt()
        params.y = physics.y.roundToInt()

        setupTouch(layout)

        try {
            windowManager.addView(layout, params)
        } catch (e: Exception) {
            rootView = null
            petView = null
            bubbleView = null
            todoBubbleView = null
            throw e
        }

        state = PetState.IDLE
        listener.onPetStateChanged(state)
    }

    /**
     * 隐藏桌宠
     */
    fun hide() {
        val view = rootView ?: return
        try {
            windowManager.removeView(view)
        } catch (e: Exception) {
            // 已经不在窗口里了，忽略
        }
        rootView = null
        petView = null
        bubbleView = null
        todoBubbleView = null
        activeBubble = null
        speechBubbleHeight = 0
        todoBubbleHeight = 0
        bubbleHideAt = 0L
        state = PetState.IDLE
    }

    /**
     * 释放控制器（服务销毁时调）
     *
     * 置位之后所有 `onMain` 块直接返回，并把主线程队列里还没跑的 Runnable 清空 ——
     * 否则服务已经没了，排队的 `addView` 才执行，桌面上就留下一块永远收不掉的残影。
     */
    fun release() {
        released = true
        mainHandler.removeCallbacksAndMessages(null)
        hide()
    }

    /**
     * 悬浮窗类型
     *
     * Android 8.0+ 必须用 TYPE_APPLICATION_OVERLAY，
     * 旧的 TYPE_PHONE 已被废弃且在新版本上无法显示。
     */
    private fun overlayType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
    }

    /**
     * 设置手势
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun setupTouch(view: View) {
        view.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    lastTouchX = event.rawX
                    isDragging = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (!isDragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        isDragging = true
                        physics.beginDrag(event.rawX, event.rawY)
                        setState(PetState.DRAGGING)
                        // 被拎起来时换姿态：被悬在半空的紧张感。
                        // 拖拽前的姿态要记下来 —— 松手后还原它，
                        // 一律打回待机会让服务层的 currentPose 对不上，姿态再也下发不了。
                        poseBeforeDrag = petView?.pose
                        petView?.pose = PetSpriteLibrary.Pose.DRAG
                    }
                    if (isDragging) {
                        physics.updateDrag(event.rawX, event.rawY)
                        // 朝向：跟着手指方向
                        val delta = event.rawX - lastTouchX
                        if (abs(delta) > 2f) {
                            physics.facing = if (delta > 0) 1 else -1
                            petView?.facing = physics.facing
                        }
                        lastTouchX = event.rawX
                        updatePosition()
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (isDragging) {
                        physics.endDrag()
                        setState(PetState.IDLE)
                        listener.onPetDragged(physics.x.roundToInt(), physics.y.roundToInt())
                    } else {
                        // 点击 / 双击
                        val now = System.currentTimeMillis()
                        val isDouble = lastClickTime > 0 && now - lastClickTime < DOUBLE_CLICK_MS
                        android.util.Log.d(TAG, "手势：${if (isDouble) "双击" else "单击"}（距上次 ${now - lastClickTime}ms）")
                        if (isDouble) {
                            lastClickTime = 0
                            listener.onPetDoubleClicked()
                        } else {
                            lastClickTime = now
                            // 延迟一点再响应单击，避免与双击冲突
                            v.postDelayed({
                                if (lastClickTime == now) {
                                    petView?.playSquash()
                                    listener.onPetClicked()
                                }
                            }, DOUBLE_CLICK_MS)
                        }
                    }
                    true
                }
                else -> false
            }
        }
    }

    /** 上次点击时间，用于双击判定 */
    private var lastClickTime = 0L

    /**
     * 切换状态
     */
    private fun setState(newState: PetState) {
        if (state == newState) return
        state = newState
        when (newState) {
            PetState.IDLE -> {
                petView?.sleeping = false
                // 从拖拽回到常态：把 DRAG 姿态换回拖拽前的那一个，
                // 否则桌宠会一直保持被拎起来的姿势（服务层也不会再补发一次）
                if (petView?.pose == PetSpriteLibrary.Pose.DRAG) {
                    petView?.pose = poseBeforeDrag ?: PetSpriteLibrary.Pose.IDLE
                }
                poseBeforeDrag = null
            }
            PetState.SLEEPING -> {
                petView?.sleeping = true
            }
            PetState.DRAGGING -> {
            }
        }
        listener.onPetStateChanged(state)
    }

    /**
     * 每帧推进（由 Service 的渲染循环调用）
     *
     * **必须在主线程调用** —— 里面会改 View 属性、
     * 调 `WindowManager.updateViewLayout()`。
     */
    fun tick() {
        if (android.os.Looper.myLooper() != mainHandler.looper) {
            // 不在主线程就切过去 —— 后台线程调 View / WindowManager 会崩 App
            mainHandler.post { tick() }
            return
        }
        val now = System.currentTimeMillis()

        physics.step()

        // 气泡自动隐藏
        if (bubbleHideAt > 0 && now > bubbleHideAt) {
            hideBubble()
        }

        updatePosition()
    }

    /**
     * 更新悬浮窗位置
     */
    private fun updatePosition() {
        moveWindowTo(physics.x.roundToInt(), physics.y.roundToInt())
    }

    /**
     * 把悬浮窗挪到 (x, y)
     *
     * **必须在主线程调用** —— `WindowManager.updateViewLayout()`
     * 内部会 `checkThread()`，后台线程调会抛
     * `CalledFromWrongThreadException`（会直接崩 App）。
     *
     * 窗口已经被移除时（服务销毁的竞态）忽略就行。
     */
    private fun moveWindowTo(x: Int, y: Int) {
        val rv = rootView ?: return
        val lp = rv.layoutParams as? WindowManager.LayoutParams ?: return
        // 气泡显示时窗口比本体高，lp.y 要扣掉多出来的那截，本体才停在原处
        val targetY = y - bubbleExtraTop
        // 位置没变就别再 updateViewLayout —— 渲染循环每 33ms 调一次，
        // 重复 relayout 会让悬浮窗在合成器里闪。
        if (lp.x == x && lp.y == targetY) return
        lp.x = x
        lp.y = targetY
        try {
            windowManager.updateViewLayout(rv, lp)
        } catch (e: Exception) {
            // 窗口已被移除
        }
    }

    /**
     * 播一个一次性动作（互动玩法用）
     *
     * 播完自动回到当前姿态。
     *
     * **必须在主线程调用** —— 动画只能在 Looper 线程跑。
     * 这里统一兜底：不在主线程就 post 过去。
     * （调用方来自 Service 的后台协程 / 用户点击回调，线程不统一。）
     *
     * @param action 要播的动作
     * @param onEnd 播完回调；`played = false` 表示素材没解出来、这一段没播成
     */
    fun playAction(action: PetAction, onEnd: ((played: Boolean) -> Unit)? = null) {
        onMain {
            if (released) return@onMain
            petView?.playAction(action, onEnd)
        }
    }

    /**
     * 显示一条台词
     */
    fun showBubble(text: String) {
        onMain {
            if (released) return@onMain
            val bubble = bubbleView ?: return@onMain
            val root = rootView ?: return@onMain
            // 先把自己上一次的淡出收掉 —— 两个台词气泡在 220ms 内相继出现时，
            // 旧动画的 withEndAction 会把新气泡按掉。
            hideSpeechBubbleNow()
            // 台词和待办气泡互斥 —— 台词冒出来时把待办气泡收掉
            hideTodoBubbleNow()
            // setText 会算好气泡高度。窗口按「本体 + 气泡」变高，
            // 本体钉在窗口底部，再从 lp.y 里扣掉多出来的高度 ——
            // 这样气泡在头顶长出来，本体在屏幕上不动。
            val bubbleHeight = bubble.setText(text)
            speechBubbleHeight = bubbleHeight
            activeBubble = BubbleKind.SPEECH
            updateTailAnchor()
            bubble.visibility = View.VISIBLE
            bubble.alpha = 0f
            bubble.animate().alpha(1f).setDuration(180).start()
            root.minimumHeight = petSizePx + bubbleExtraTop
            root.requestLayout()
            bubbleHideAt = System.currentTimeMillis() + BUBBLE_DURATION_MS
            keepBubbleOnScreen()
            updatePosition()
        }
    }

    /**
     * 显示待办气泡
     *
     * 双击桌宠时调用。列出今天还没完成的**重要**待办。
     *
     * @param items 待办内容（调用方已按顺序、截断到 [PetTodoBubbleView.MAX_ITEMS] 条）
     * @param moreCount 还有多少条没显示（>0 时底部补一行「还有 N 条」）
     * @param emptyText 今天没有重要待办时的文案
     */
    fun showTodoBubble(
        items: List<String>,
        moreCount: Int,
        emptyText: String = PetTodoBubbleView.EMPTY_TEXT
    ) {
        onMain {
            if (released) return@onMain
            val bubble = todoBubbleView ?: return@onMain
            val root = rootView ?: return@onMain
            // 先把自己上一次的淡出收掉（理由同 [showBubble]）
            hideTodoBubbleNow()
            // 和台词气泡互斥
            hideSpeechBubbleNow()
            val bubbleHeight = bubble.setItems(items, moreCount, emptyText)
            todoBubbleHeight = bubbleHeight
            activeBubble = BubbleKind.TODO
            updateTailAnchor()
            bubble.visibility = View.VISIBLE
            bubble.alpha = 0f
            bubble.animate().alpha(1f).setDuration(180).start()
            root.minimumHeight = petSizePx + bubbleExtraTop
            root.requestLayout()
            bubbleHideAt = System.currentTimeMillis() + TODO_BUBBLE_DURATION_MS
            keepBubbleOnScreen()
            updatePosition()
        }
    }

    /**
     * 收起待办气泡
     *
     * 再双击一次桌宠时调。
     */
    fun hideTodoBubble() {
        onMain {
            if (released) return@onMain
            if (activeBubble != BubbleKind.TODO) return@onMain
            hideActiveBubble()
        }
    }

    /**
     * 气泡出现时窗口要上移 [bubbleExtraTop]
     *
     * 本体贴着屏幕顶时，整块气泡会被推到屏幕外 —— 这时改成把本体往下让。
     */
    private fun keepBubbleOnScreen() {
        if (physics.y - bubbleExtraTop < 0) {
            physics.y = bubbleExtraTop.toFloat()
        }
    }

    /**
     * 待办气泡当前是否显示着
     *
     * 调用方线程不定（Service 后台协程），读的是 @Volatile 字段。
     */
    fun isTodoBubbleShowing(): Boolean = activeBubble == BubbleKind.TODO

    /**
     * 让气泡的尾巴指着桌宠中心
     *
     * 气泡和桌宠都是左对齐挂在窗口上的，
     * 所以从气泡左边算起，桌宠中心 = 桌宠宽度的一半。
     */
    private fun updateTailAnchor() {
        val anchor = petSizePx / 2f
        bubbleView?.tailAnchorX = anchor
        todoBubbleView?.tailAnchorX = anchor
    }

    /**
     * 立刻收起待办气泡（不带动画）
     *
     * 用来和台词气泡互斥 —— 切换气泡种类时不能让两个同时占着窗口顶部。
     */
    private fun hideTodoBubbleNow() {
        val bubble = todoBubbleView ?: return
        // 代数先 +1：正在跑的淡出动画收尾时对不上，直接作废
        bubbleGeneration++
        bubble.animate().cancel()
        bubble.alpha = 0f
        bubble.visibility = View.GONE
        todoBubbleHeight = 0
    }

    /**
     * 立刻收起台词气泡（不带动画）
     */
    private fun hideSpeechBubbleNow() {
        val bubble = bubbleView ?: return
        bubbleGeneration++
        bubble.animate().cancel()
        bubble.alpha = 0f
        bubble.visibility = View.GONE
        speechBubbleHeight = 0
    }

    /**
     * 收起当前显示的气泡（带淡出动画）
     *
     * 台词和待办共用这一套 —— 窗口高度要跟着一起缩回去。
     * **必须在主线程调用**（动画只能在 Looper 线程跑）。
     */
    private fun hideActiveBubble() {
        val kind = activeBubble
        bubbleHideAt = 0L
        // 这一段淡出自己的代数；期间又冒了新气泡 / 又收了一次，对不上就作废
        val generation = ++bubbleGeneration
        when (kind) {
            BubbleKind.SPEECH -> {
                val bubble = bubbleView ?: return
                bubble.animate().cancel()
                bubble.animate().alpha(0f).setDuration(220).withEndAction {
                    if (generation != bubbleGeneration) return@withEndAction
                    bubble.visibility = View.GONE
                    if (activeBubble == BubbleKind.SPEECH) {
                        activeBubble = null
                        speechBubbleHeight = 0
                    }
                    rootView?.minimumHeight = petSizePx + bubbleExtraTop
                    rootView?.requestLayout()
                    updatePosition()
                }.start()
            }

            BubbleKind.TODO -> {
                val bubble = todoBubbleView ?: return
                bubble.animate().cancel()
                bubble.animate().alpha(0f).setDuration(220).withEndAction {
                    if (generation != bubbleGeneration) return@withEndAction
                    bubble.visibility = View.GONE
                    if (activeBubble == BubbleKind.TODO) {
                        activeBubble = null
                        todoBubbleHeight = 0
                    }
                    rootView?.minimumHeight = petSizePx + bubbleExtraTop
                    rootView?.requestLayout()
                    updatePosition()
                }.start()
            }

            null -> Unit
        }
    }

    /**
     * 把一段 View 操作放到主线程执行
     *
     * View 的属性改动和动画都要求 Looper 线程。
     * 桌宠的调用方很杂（Service 后台协程、用户点击、状态轮询），
     * 在这一层兜底最省事 —— 不用每个调用点都自己判断线程。
     */
    private inline fun onMain(crossinline block: () -> Unit) {
        val handler = mainHandler
        if (handler.looper == android.os.Looper.myLooper()) {
            block()
        } else {
            handler.post { block() }
        }
    }

    /**
     * 隐藏气泡
     *
     * 收起**当前显示的**那个气泡（台词或待办）——
     * 自动收起的定时器走的就是这里。
     */
    fun hideBubble() {
        onMain {
            hideActiveBubble()
        }
    }

    /**
     * 切换姿态
     */
    fun setPose(pose: PetSpriteLibrary.Pose) {
        onMain {
            if (released) return@onMain
            petView?.pose = pose
        }
    }

    /**
     * 睡觉 / 醒来
     */
    fun setSleeping(sleeping: Boolean) {
        onMain {
            if (released) return@onMain
            setState(if (sleeping) PetState.SLEEPING else PetState.IDLE)
            petView?.pose =
                if (sleeping) PetSpriteLibrary.Pose.SLEEPING else PetSpriteLibrary.Pose.IDLE
        }
    }
    /**
     * 当前窗口是否已经挂在 WindowManager 上
     */
    fun isShowing(): Boolean = rootView != null

    /**
     * 从任意线程安全地显示窗口
     *
     * `show()` / `hide()` 内部会动 `WindowManager`，
     * **只能在主线程调**（否则抛 `CalledFromWrongThreadException`，
     * 而这个异常如果被 try/catch 吞掉，表现就是「窗口没加上 / 没拿掉」）。
     * 桌宠的状态轮询跑在 `Dispatchers.Default` 上，所以统一走这两个壳。
     *
     * @param onResult 挂窗口的结果：`false` = 悬浮窗权限被撤 / `addView` 抛了，
     *   调用方要据此收摊（否则服务会空转，常驻通知永远挂着）
     */
    fun showSafely(sizeDp: Int, x: Int?, y: Int?, onResult: (Boolean) -> Unit) {
        onMain {
            if (released) {
                onResult(false)
                return@onMain
            }
            if (rootView != null) {
                onResult(true)
                return@onMain
            }
            try {
                show(sizeDp, x, y)
                onResult(true)
            } catch (e: Exception) {
                android.util.Log.w(TAG, "显示悬浮窗失败", e)
                onResult(false)
            }
        }
    }

    /** 从任意线程安全地移除窗口 */
    fun hideSafely() {
        onMain {
            if (released) return@onMain
            hide()
        }
    }

    /**
     * 修改桌宠尺寸（设置页用）
     *
     * 只改 View 尺寸和窗口位置，不重建窗口 ——
     * 重建会闪一下，也会把正在播的动画打断。
     */
    fun resize(sizeDp: Int) {
        onMain {
            if (released) return@onMain
            val px = (sizeDp * context.resources.displayMetrics.density)
                .roundToInt()
                .coerceAtLeast(1)
            petSizePx = px
            physics.petWidth = px
            physics.petHeight = px
            updateTailAnchor()
            rootView?.minimumHeight = px + bubbleExtraTop
            rootView?.requestLayout()
            petView?.let { v ->
                val lp = v.layoutParams
                if (lp != null) {
                    lp.width = px
                    lp.height = px
                    v.layoutParams = lp
                } else {
                    v.layoutParams = FrameLayout.LayoutParams(px, px)
                }
            }
            // 变大后可能顶出屏幕，夹回来
            physics.x = physics.x.coerceIn(
                0f,
                (physics.screenWidth - px).coerceAtLeast(0).toFloat()
            )
            physics.y = physics.y.coerceIn(
                0f,
                (physics.screenHeight - px).coerceAtLeast(0).toFloat()
            )
            updatePosition()
        }
    }

    /**
     * 当前坐标
     */
    fun currentPosition(): Pair<Int, Int> = physics.x.roundToInt() to physics.y.roundToInt()
}
