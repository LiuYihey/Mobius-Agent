package com.mobius.agent.ui.focus

import android.app.Application
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mobius.agent.data.local.entity.FishCatalogEntity
import com.mobius.agent.data.local.entity.FocusTripEntity
import com.mobius.agent.data.local.entity.FoodCatalogEntity
import com.mobius.agent.data.local.entity.TravelJournalEntity
import com.mobius.agent.data.local.entity.UserFishEntity
import com.mobius.agent.ai.AiConfigStore
import com.mobius.agent.ai.LocalLineLibrary
import com.mobius.agent.ai.TravelService
import com.mobius.agent.data.AchievementUnlockBus
import com.mobius.agent.data.repository.FishRepository
import com.mobius.agent.data.repository.FoodRepository
import com.mobius.agent.data.repository.StatsRepositoryImpl
import com.mobius.agent.data.repository.UserProfileRepository
import com.mobius.agent.detection.AppDetectionManager
import com.mobius.agent.pet.PetEventBus
import com.mobius.agent.travel.GeoTable
import com.mobius.agent.travel.TripOrchestrator
import com.mobius.agent.util.FocusSessionState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

/**
 * 专注页当前在哪个阶段
 *
 * SETUP（出发前）→ FOCUSING（计时中）→ DELIVERED（到点交付）
 */
enum class FocusScreenPhase {
    SETUP,
    FOCUSING,
    DELIVERED
}

/**
 * 专注会话 UI 状态
 */
data class FocusUiState(
    /** 当前阶段 */
    val phase: FocusScreenPhase = FocusScreenPhase.SETUP,
    /** 计时是否正在运行 */
    val isRunning: Boolean = false,
    /** 已专注时长（毫秒） */
    val elapsedMillis: Long = 0L,
    /** 距离下次大白饭奖励的剩余毫秒（0 表示已达成待领取） */
    val millisToNextReward: Long = REWARD_INTERVAL_MS,
    /** 本次专注会话已获得的大白饭数量 */
    val rewardsEarned: Int = 0,
    /** 最近一次获得的大白饭（用于奖励动画），null 表示无新奖励 */
    val lastReward: FoodCatalogEntity? = null,
    /** 是否显示退出确认对话框 */
    val showExitConfirm: Boolean = false,
    /** 是否显示奖励动画 */
    val showRewardAnimation: Boolean = false,
    /** 用户大肥鱼（用于陪伴展示） */
    val userFish: UserFishEntity? = null,
    /** 大肥鱼形态信息 */
    val breed: FishCatalogEntity? = null,

    // ── 出发前 ──
    /** 聊天 AI 是否已配置；未配置时仍可用本地距离和中档时长出发。 */
    val aiReady: Boolean = true,
    /** 所在城市（引导里填过；用来算距离） */
    val cityName: String? = null,
    /** 用户输入 / 它挑的目的地 */
    val destinationInput: String = "",
    /** 到目的地的距离（公里），认不出坐标时为 null */
    val distanceKm: Double? = null,
    /** agent 对未知地点给出的时长理由 */
    val durationReason: String? = null,
    /** 确认卡是否展开 */
    val showDurationCard: Boolean = false,
    /** 正在解析时长 */
    val isPreparingTrip: Boolean = false,
    /** 正在让它挑目的地 */
    val isPickingDestination: Boolean = false,
    /** 确认卡推荐的五档时长 */
    val selectedMinutes: Int = GeoTable.FALLBACK_MINUTES,

    // ── 行程 ──
    /** 这趟的目的地（null = 本趟不旅行） */
    val destination: String? = null,
    /** 这趟的目标时长 T */
    val plannedMinutes: Int = 0,
    /** 在途进度（出发 → 最后 10 分钟筹备点映射为 0 → 1） */
    val inFlightProgress: Float = 0f,
    /** 进度接近满格（文案换成「快到了」） */
    val nearArrival: Boolean = false,
    /** 交付的日记（非空时进入交付态） */
    val deliveredJournal: TravelJournalEntity? = null,

    /** 大肥鱼在专注开始/结束时冒泡的一句话（本地台词，零 token 成本） */
    val companionLine: String? = null,
    /** 锁机是否真的生效（守护开关开 + 无障碍已连接）；false 时给一句轻提示，不拦开始 */
    val lockActive: Boolean = true,
    /** 错误提示 */
    val errorMessage: String? = null
) {
    companion object {
        /** 每专注 30 分钟获得一份大白饭 */
        const val REWARD_INTERVAL_MS = 30 * 60 * 1000L
    }
}

/**
 * 专注模式 ViewModel
 *
 * 核心职责：
 * 1. 出发前：目的地、距离、档位（本机算，不烧 token）
 * 2. 计时 + 每 30 分钟发一份大白饭
 * 3. 行程状态机交给 [TripOrchestrator]：出发即旅途 → 最后 10 分钟筹备 → T 交付
 * 4. 数据库 FocusSession 的开启与回填，以及会话接管（Activity 重建 / 进程被杀）
 */
@HiltViewModel
class FocusViewModel @Inject constructor(
    private val foodRepository: FoodRepository,
    private val fishRepository: FishRepository,
    private val statsRepository: StatsRepositoryImpl,
    private val travelService: TravelService,
    private val tripOrchestrator: TripOrchestrator,
    private val userProfileRepository: UserProfileRepository,
    private val aiConfigStore: AiConfigStore,
    application: Application
) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(FocusUiState())
    val uiState: StateFlow<FocusUiState> = _uiState.asStateFlow()

    /** 计时循环 Job */
    private var timerJob: Job? = null
    /** 奖励动画关闭协程引用，新奖励触发前取消旧的，避免旧协程提前关闭新动画 */
    private var rewardAnimationJob: Job? = null
    /** recordFocusSession 协程引用，stopFocus 时 join 等待 sessionId 写入，避免孤儿记录 */
    private var recordSessionJob: Job? = null
    /** 筹备协程（写 staging，不阻塞计时） */
    private var prepareJob: Job? = null
    /** 时长建议请求 */
    private var durationJob: Job? = null

    /** 当前专注会话的数据库 ID（持久化用） */
    private var sessionId: Long = -1L

    /** 本次会话开始时间戳 */
    private var sessionStartTime: Long = 0L

    /** 这一趟的行程（null = 本趟不旅行） */
    private var currentTrip: FocusTripEntity? = null

    /** 交付动作是否已发起（防重入） */
    private var deliverStarted = false

    /**
     * 已经处理过的 30 分钟奖励档数
     *
     * 与 `rewardsEarned` 分开记：背包满了拿不到大白饭时这一档也算「处理过」，
     * 否则计时循环会每秒重试一次；而界面计数只加真正发到手的。
     */
    private var rewardSlotsHandled: Int = 0

    /**
     * 本段会话的收尾（桌宠事件 / 好感度 / 回填）是否已经做过
     *
     * 到点交付与用户确认退出可能先后各触发一次，必须保证每段会话只跑一次，
     * 否则好感度会发两次。
     */
    private var sessionFinished = false

    /** 开始 / 接管会话的进程内重入保护（双击「确认出发」不能开两段会话） */
    private val startingGuard = AtomicBoolean(false)

    /** 目的地是不是「让它自己决定」挑的（写进 focus_trips.destinationSource） */
    private var destinationByFish = false

    /**
     * 不随 ViewModel 销毁而取消的作用域
     *
     * 用户确认退出后页面立刻 pop，`viewModelScope` 会被取消 ——
     * 中止行程（删行 + 删 staging）、回填会话结束时间、交付提交
     * 都必须跑完，否则会留下「行还在、页面没了」的半截状态。
     */
    private val detachedScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * 本实例持有的会话代号
     *
     * 用途：Activity 被重建后新旧两个 ViewModel 可能短暂共存，
     * 旧实例销毁时不能把新实例的会话停掉 —— 只有代号仍是自己那个才有权结束会话。
     */
    private var sessionGeneration: Long = 0L

    init {
        // 加载用户大肥鱼用于陪伴展示
        viewModelScope.launch {
            fishRepository.observeUserFish().collect { fish ->
                val breed = fish?.let { fishRepository.getBreedById(it.breedId) }
                _uiState.update { it.copy(userFish = fish, breed = breed) }
            }
        }

        // 读城市：已知地点用本地距离，未知地点交给 agent 估档。
        viewModelScope.launch {
            val city = userProfileRepository.get()?.city
            _uiState.update { it.copy(cityName = city) }
        }

        viewModelScope.launch {
            aiConfigStore.config.collect { config ->
                _uiState.update { it.copy(aiReady = config.isValid) }
            }
        }

        // 锁机是否真的生效：守护开关开 + 无障碍已连接。两个都要观察，
        // 任一掉了就在计时页给一句轻提示（不拦开始）。
        viewModelScope.launch {
            combine(
                AppDetectionManager.protectionEnabled,
                AppDetectionManager.isAccessibilityConnected
            ) { enabled, connected -> enabled && connected }
                .collect { active ->
                    _uiState.update { it.copy(lockActive = active) }
                }
        }

        // 进程被杀留下的孤儿 staging：对应行程行还在的保留（可恢复），其余删掉
        viewModelScope.launch {
            runCatching { tripOrchestrator.cleanupOrphanStaging() }
        }
    }

    // ── 出发前 ──

    /** 用户改目的地：只更新文本，距离在展开确认卡时统一计算。 */
    fun updateDestinationInput(value: String) {
        if (_uiState.value.isPickingDestination) return
        val trimmed = if (value.length > 24) value.take(24) else value
        destinationByFish = false
        durationJob?.cancel()
        _uiState.update {
            it.copy(
                destinationInput = trimmed,
                showDurationCard = false,
                isPreparingTrip = false,
                distanceKm = null,
                durationReason = null,
                selectedMinutes = GeoTable.FALLBACK_MINUTES,
                errorMessage = null
            )
        }
    }

    /**
     * 让它自己决定目的地
     *
     * 纯本地加权随机，不生成故事、不调用模型；失败也不拦着用户自己填。
     */
    fun letFishDecide() {
        if (_uiState.value.isPickingDestination) return
        _uiState.update {
            it.copy(
                isPickingDestination = true,
                showDurationCard = false,
                errorMessage = null,
                distanceKm = null,
                durationReason = null
            )
        }
        viewModelScope.launch {
            val rolling = launch {
                val names = GeoTable.destinationNames()
                var index = kotlin.random.Random.nextInt(names.size)
                while (true) {
                    _uiState.update { it.copy(destinationInput = names[index]) }
                    index = (index + 1 + kotlin.random.Random.nextInt(3)) % names.size
                    delay(72)
                }
            }
            try {
                val destination = travelService.suggestDestination(_uiState.value.cityName)
                // 本地抽取通常瞬间完成；保留一小段滚动，让用户看清“正在挑”。
                delay(650)
                rolling.cancel()
                destinationByFish = true
                val from = GeoTable.find(_uiState.value.cityName)
                val to = GeoTable.find(destination.name)
                val localMinutes = if (from != null && to != null) {
                    GeoTable.suggestMinutes(GeoTable.distanceKm(from, to))
                } else {
                    null
                }
                _uiState.update {
                    it.copy(
                        destinationInput = destination.name,
                        isPickingDestination = false,
                        selectedMinutes = localMinutes
                            ?: destination.suggestedMinutes
                            ?: GeoTable.FALLBACK_MINUTES,
                        durationReason = destination.reason
                    )
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                rolling.cancel()
                throw e
            } catch (e: Exception) {
                rolling.cancel()
                // 本地随机只依赖地名池和距离；即使数据库暂时不可读，
                // 也给一个明确的本地兜底，不让“让它决定”无响应。
                val fallback = GeoTable.randomDestination(null, emptyList())
                destinationByFish = true
                _uiState.update {
                    it.copy(
                        destinationInput = fallback.name,
                        isPickingDestination = false,
                        selectedMinutes = GeoTable.FALLBACK_MINUTES,
                        durationReason = null
                    )
                }
            }
        }
    }

    /** 「就去这里」：先展开原位卡片，并解析推荐时长，不启动计时。 */
    fun prepareTrip() {
        val destination = _uiState.value.destinationInput.trim()
        if (destination.isEmpty() || _uiState.value.isPreparingTrip) return
        durationJob?.cancel()
        _uiState.update {
            it.copy(
                showDurationCard = true,
                isPreparingTrip = true,
                selectedMinutes = GeoTable.FALLBACK_MINUTES,
                durationReason = null
            )
        }

        val from = GeoTable.find(_uiState.value.cityName)
        val to = GeoTable.find(destination)
        val km = if (from != null && to != null) GeoTable.distanceKm(from, to) else null
        if (km != null) {
            _uiState.update {
                it.copy(distanceKm = km, selectedMinutes = GeoTable.suggestMinutes(km))
            }
        }

        durationJob = viewModelScope.launch {
            // 已知坐标不依赖网络；未知地点才请求 agent 估档。
            if (km == null && _uiState.value.aiReady) {
                runCatching { travelService.suggestDuration(destination, _uiState.value.cityName) }
                    .onSuccess { suggestion ->
                        if (_uiState.value.destinationInput.trim() == destination &&
                            _uiState.value.showDurationCard
                        ) {
                            suggestion.minutes?.let { minutes ->
                                _uiState.update {
                                    it.copy(selectedMinutes = minutes, durationReason = suggestion.reason)
                                }
                            }
                        }
                    }
            }
            if (_uiState.value.destinationInput.trim() == destination &&
                _uiState.value.showDurationCard
            ) {
                _uiState.update { it.copy(isPreparingTrip = false) }
            }
        }
    }

    /** 收回时长卡，返回目的地编辑。 */
    fun collapseDurationCard() {
        durationJob?.cancel()
        _uiState.update { it.copy(showDurationCard = false, isPreparingTrip = false) }
    }

    // ── 开始 / 接管 ──

    /**
     * 开始专注
     *
     * 三条路，优先级从高到低：
     * 1. 进程内已有活跃会话 → 接管（Activity 重建）
     * 2. 数据库里有未结束的会话且还新鲜 → 接管（进程被杀后重进）
     * 3. 全新开始
     */
    fun startFocus() {
        if (_uiState.value.isRunning || !_uiState.value.showDurationCard) return
        // 守卫必须在协程外：协程里的 tryResumeSession 是 suspend，
        // 双击「确认出发」会让两个协程各开一段会话（两条会话行 + 两条行程行）
        if (!startingGuard.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                if (tryResumeSession(closeStale = true)) return@launch
                startFreshSession()
            } finally {
                startingGuard.set(false)
            }
        }
    }

    /**
     * 进页面时尝试接回还在跑的会话
     *
     * 只接管、不新建 —— 用户在出发前表单上还没按开始，
     * 不能因为「上次有个没关的会话」就替他把计时开起来。
     */
    fun resumeIfActive() {
        if (_uiState.value.isRunning) return
        if (!startingGuard.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                tryResumeSession(closeStale = false)
            } finally {
                startingGuard.set(false)
            }
        }
    }

    /**
     * 接管已有会话
     *
     * 两条来源：进程内全局状态（Activity 重建）、数据库未结束的行（进程被杀）。
     *
     * @param closeStale 太旧的行要不要顺手关掉（开始新会话时 true；只是回到页面时 false）
     * @return 是否接管成功
     */
    private suspend fun tryResumeSession(closeStale: Boolean): Boolean {
        if (FocusSessionState.isActive && FocusSessionState.startedAtMillis > 0L) {
            adoptRunningSession()
            return true
        }

        val open = runCatching { statsRepository.getOpenSession() }.getOrNull() ?: return false
        val now = System.currentTimeMillis()
        val planned = if (open.plannedMinutes > 0) open.plannedMinutes else 120
        val freshLimit = planned * 60_000L + 2 * 60 * 60 * 1000L
        if (now - open.startTime in 0..freshLimit) {
            adoptFromDatabase(open.id, open.startTime, open.plannedMinutes)
            return true
        }

        if (closeStale) {
            runCatching {
                statsRepository.updateFocusSession(
                    id = open.id,
                    endTime = now,
                    duration = ((now - open.startTime) / 1000).toInt().coerceAtLeast(0)
                )
            }
        }
        return false
    }

    private fun startFreshSession() {
        val state = _uiState.value
        val destination = state.destinationInput.trim()
        val plannedMinutes = GeoTable.normalizeTier(state.selectedMinutes)
            ?: GeoTable.FALLBACK_MINUTES
        // 没配 AI 就开不了行程：这趟只专注，出发时给一句提示
        val canTravel = destination.isNotBlank() && state.aiReady

        sessionGeneration = FocusSessionState.start()
        // 与全局状态里的 startedAt 取同一个值：接管时按 startTime 找行才不会对不上
        sessionStartTime = FocusSessionState.startedAtMillis
        sessionId = -1L
        currentTrip = null
        deliverStarted = false
        sessionFinished = false
        rewardSlotsHandled = 0

        PetEventBus.emit(PetEventBus.FocusStarted())
        _uiState.update {
            it.copy(
                phase = FocusScreenPhase.FOCUSING,
                isRunning = true,
                elapsedMillis = 0L,
                rewardsEarned = 0,
                destination = if (canTravel) destination else null,
                plannedMinutes = plannedMinutes,
                inFlightProgress = 0f,
                nearArrival = false,
                deliveredJournal = null,
                showExitConfirm = false,
                showDurationCard = false,
                errorMessage = if (destination.isNotBlank() && !state.aiReady) {
                    "还没配置 AI，这趟只专注、不去旅行"
                } else {
                    null
                },
                companionLine = LocalLineLibrary.line(LocalLineLibrary.Scene.FOCUS_START)
            )
        }

        // 放 detachedScope：页面 pop 后插入仍要跑完，否则会话行会变成孤儿
        val generation = sessionGeneration
        recordSessionJob = detachedScope.launch {
            try {
                // 先把上次进程被杀留下的孤儿行补齐（endTime=null 会让时长统计失准）
                statsRepository.closeOrphanSessions()
                val id = statsRepository.recordFocusSession(
                    targetApp = "focus_mode",
                    startTime = sessionStartTime,
                    endTime = null,
                    quizPassed = false,
                    durationSeconds = 0,
                    plannedMinutes = plannedMinutes
                )
                // 会话已被别的实例接管 / 新会话已开：别把旧行 id 写进全局状态
                if (FocusSessionState.currentGeneration != generation) return@launch
                sessionId = id
                FocusSessionState.setSessionRowId(id)

                // 有目的地且配了 AI 才开一趟行程；否则这趟只专注、不旅行
                if (canTravel && id > 0) {
                    currentTrip = tripOrchestrator.begin(
                        sessionId = id,
                        destination = destination,
                        source = if (destinationByFish) {
                            FocusTripEntity.SOURCE_FISH
                        } else {
                            FocusTripEntity.SOURCE_USER
                        },
                        plannedMinutes = plannedMinutes,
                        startedAt = sessionStartTime
                    )
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // 持久化失败不影响计时
            }
        }

        startTimerLoop()
    }

    /**
     * 接管进程内已有会话（Activity 重建）
     */
    private suspend fun adoptRunningSession() {
        sessionStartTime = FocusSessionState.startedAtMillis
        sessionGeneration = FocusSessionState.claim()
        sessionId = FocusSessionState.sessionRowIdValue
        deliverStarted = false
        sessionFinished = false

        val elapsed = elapsedMillisNow()
        rewardSlotsHandled = (elapsed / FocusUiState.REWARD_INTERVAL_MS).toInt()
        _uiState.update {
            it.copy(
                phase = FocusScreenPhase.FOCUSING,
                isRunning = true,
                elapsedMillis = elapsed,
                rewardsEarned = rewardSlotsHandled,
                millisToNextReward = FocusUiState.REWARD_INTERVAL_MS -
                    (elapsed % FocusUiState.REWARD_INTERVAL_MS),
                errorMessage = null
            )
        }

        if (sessionId > 0) {
            currentTrip = tripOrchestrator.load(sessionId)
            _uiState.update {
                it.copy(
                    destination = currentTrip?.destination,
                    plannedMinutes = currentTrip?.plannedMinutes ?: it.plannedMinutes
                )
            }
        } else {
            // 全局状态里的行 id 可能还没写进去（插入协程尚未完成），补查一次
            runCatching {
                val open = statsRepository.getOpenSession()
                if (open != null && open.startTime == sessionStartTime) {
                    sessionId = open.id
                    FocusSessionState.setSessionRowId(open.id)
                    currentTrip = tripOrchestrator.load(open.id)
                }
            }
        }

        startTimerLoop()
        onTripTick(System.currentTimeMillis())
    }

    /**
     * 从数据库接管（进程被杀后重进）
     */
    private suspend fun adoptFromDatabase(id: Long, startTime: Long, plannedMinutes: Int) {
        sessionStartTime = startTime
        sessionId = id
        sessionGeneration = FocusSessionState.adopt(startTime, id)
        deliverStarted = false
        sessionFinished = false
        currentTrip = tripOrchestrator.load(id)

        // 跨进程恢复拿不到单调时钟基准，elapsedMillisNow 退回墙钟并钳制 ≥ 0
        val elapsed = elapsedMillisNow()
        rewardSlotsHandled = (elapsed / FocusUiState.REWARD_INTERVAL_MS).toInt()
        _uiState.update {
            it.copy(
                phase = FocusScreenPhase.FOCUSING,
                isRunning = true,
                elapsedMillis = elapsed,
                rewardsEarned = rewardSlotsHandled,
                millisToNextReward = FocusUiState.REWARD_INTERVAL_MS -
                    (elapsed % FocusUiState.REWARD_INTERVAL_MS),
                destination = currentTrip?.destination,
                plannedMinutes = currentTrip?.plannedMinutes ?: plannedMinutes,
                errorMessage = null
            )
        }

        startTimerLoop()
        onTripTick(System.currentTimeMillis())
    }

    // ── 计时 ──

    /**
     * 本次会话已经专注了多久（毫秒）
     *
     * 优先用进程内单调时钟基准 —— 改系统时间既不会让计时跳变，
     * 也就没有「秒发奖励 / 落库负时长」。跨进程恢复没有基准时退回墙钟，
     * 并且一律钳制 ≥ 0。
     */
    private fun elapsedMillisNow(): Long {
        val monotonicBase = FocusSessionState.startedAtElapsedRealtimeMillis
        return if (monotonicBase > 0L) {
            (SystemClock.elapsedRealtime() - monotonicBase).coerceAtLeast(0L)
        } else {
            (System.currentTimeMillis() - sessionStartTime).coerceAtLeast(0L)
        }
    }

    private fun startTimerLoop() {
        timerJob?.cancel()
        timerJob = viewModelScope.launch {
            while (_uiState.value.isRunning) {
                // 会话已被别的实例接管 → 本循环立刻退出
                if (FocusSessionState.currentGeneration != sessionGeneration) break

                val now = System.currentTimeMillis()
                val elapsed = elapsedMillisNow()

                _uiState.update {
                    it.copy(
                        elapsedMillis = elapsed,
                        millisToNextReward = FocusUiState.REWARD_INTERVAL_MS -
                            (elapsed % FocusUiState.REWARD_INTERVAL_MS)
                    )
                }
                FocusSessionState.updateAccumulated(elapsed)

                val totalRewardsShouldHave = (elapsed / FocusUiState.REWARD_INTERVAL_MS).toInt()
                if (totalRewardsShouldHave > rewardSlotsHandled) {
                    grantReward()
                }

                onTripTick(now)

                delay(1000L)
            }
        }
    }

    /**
     * 每秒按时间重算行程阶段
     *
     * 不靠 delay 到点唤醒 —— 重建 / 切回前台时直接按 now 补算，
     * 少一份「定时器被系统挂起」的隐患。
     */
    private fun onTripTick(now: Long) {
        val trip = currentTrip ?: return
        if (deliverStarted) return

        val phase = tripOrchestrator.phaseAt(trip, now)
        val progress = tripOrchestrator.inFlightProgress(trip, now)

        _uiState.update {
            it.copy(
                inFlightProgress = progress,
                nearArrival = progress >= 0.85f
            )
        }

        if (phase == FocusTripEntity.STATE_PREPARING) {
            if (prepareJob?.isActive != true) {
                prepareJob = viewModelScope.launch {
                    runCatching { tripOrchestrator.prepareIfNeeded(trip) }
                }
            }
        }

        if (phase == FocusTripEntity.STATE_DELIVERED) {
            deliverDue(trip)
        }
    }

    // ── 交付 ──

    /**
     * 到点交付
     *
     * 状态先切到 DELIVERED 再提交，防止下一秒的 tick 重复进来。
     */
    private fun deliverDue(trip: FocusTripEntity) {
        if (deliverStarted) return
        deliverStarted = true

        val now = System.currentTimeMillis()
        // 先按单调时钟把时长算出来，再停全局会话（停掉之后基准就没了）
        val durationSeconds = (elapsedMillisNow() / 1000).toInt().coerceAtLeast(0)
        timerJob?.cancel()
        timerJob = null
        FocusSessionState.stopIfCurrent(sessionGeneration)

        _uiState.update {
            it.copy(
                phase = FocusScreenPhase.DELIVERED,
                isRunning = false,
                deliveredJournal = null,
                // 退出确认弹窗开着时到点：必须关掉，否则用户点「确定结束」会再发一次好感度
                showExitConfirm = false
            )
        }

        // 交付必须跑完（用户可能马上点收下离开），放 detachedScope
        detachedScope.launch {
            val journal = runCatching { tripOrchestrator.commitIfDue(trip) }.getOrNull()
            if (journal == null && System.currentTimeMillis() >= tripOrchestrator.deliverAt(trip)) {
                // 这趟确实到点了却没交付成（没配 AI / 日记正文为空 / 写库失败）：
                // 把行程行和 staging 目录清掉，否则它们会永久留在库里和磁盘上
                runCatching { tripOrchestrator.abort(trip) }
            }

            finishSessionOnce(now, durationSeconds)

            // 交付要跑一会儿：用户可能已经收下卡片离开，甚至开了新的一趟。
            // 迟到的收尾不能把交付卡再塞回界面上（更不能塞进新会话里）。
            if (currentTrip !== trip) return@launch

            _uiState.update {
                it.copy(
                    deliveredJournal = journal,
                    companionLine = LocalLineLibrary.line(LocalLineLibrary.Scene.FOCUS_END)
                )
            }
        }
    }

    /** 交付卡片收下：清掉交付态，回出发前 */
    fun dismissDelivery() {
        currentTrip = null
        deliverStarted = false
        _uiState.update {
            it.copy(
                phase = FocusScreenPhase.SETUP,
                deliveredJournal = null,
                destinationInput = "",
                distanceKm = null,
                durationReason = null,
                showDurationCard = false,
                isPreparingTrip = false,
                inFlightProgress = 0f,
                nearArrival = false
            )
        }
    }

    // ── 退出 ──

    /**
     * 用户点击退出 → 显示退出确认对话框
     */
    fun requestExit() {
        if (_uiState.value.phase == FocusScreenPhase.SETUP) return
        _uiState.update { it.copy(showExitConfirm = true) }
    }

    /** 取消退出，继续专注 */
    fun cancelExit() {
        _uiState.update { it.copy(showExitConfirm = false) }
    }

    /** 确认退出：结束会话；没到点就中止这趟 */
    fun confirmExit() {
        stopFocus()
        _uiState.update { it.copy(showExitConfirm = false) }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    /**
     * 停止专注（用户主动退出，未交付的行程作废）
     */
    private fun stopFocus() {
        timerJob?.cancel()
        timerJob = null
        prepareJob?.cancel()
        prepareJob = null

        val now = System.currentTimeMillis()
        // 先按单调时钟把时长算出来，再停全局会话（停掉之后基准就没了）
        val durationSeconds = (elapsedMillisNow() / 1000).toInt().coerceAtLeast(0)
        FocusSessionState.stopIfCurrent(sessionGeneration)

        // 行程：没交付就作废（删 staging + 删行），不留痕
        val trip = currentTrip
        currentTrip = null
        if (trip != null && !deliverStarted) {
            detachedScope.launch {
                runCatching { tripOrchestrator.abort(trip) }
            }
        }
        deliverStarted = false

        finishSessionOnce(now, durationSeconds)

        _uiState.update {
            it.copy(
                phase = FocusScreenPhase.SETUP,
                isRunning = false,
                elapsedMillis = 0L,
                millisToNextReward = FocusUiState.REWARD_INTERVAL_MS,
                rewardsEarned = 0,
                destination = null,
                plannedMinutes = 0,
                inFlightProgress = 0f,
                nearArrival = false,
                deliveredJournal = null,
                showDurationCard = false,
                errorMessage = null,
                companionLine = LocalLineLibrary.line(LocalLineLibrary.Scene.FOCUS_END)
            )
        }
    }

    /**
     * 本段会话的收尾：桌宠结束事件 + 好感度 / 成就 + 回填会话行
     *
     * 每段会话只跑一次 —— 到点交付与用户确认退出可能先后各触发一次，
     * 不去重的话好感度会发两次。
     */
    private fun finishSessionOnce(endTime: Long, durationSeconds: Int) {
        if (sessionFinished) return
        sessionFinished = true
        PetEventBus.emit(PetEventBus.FocusEnded(durationSeconds * 1000L))
        endFocusFeedback(durationSeconds)
        closeSession(endTime, durationSeconds)
    }

    /** 回填 FocusSession 的结束时间和时长 */
    private fun closeSession(endTime: Long, durationSeconds: Int) {
        // 系统时间被回拨时 now 可能早于开始时刻 —— 用「开始 + 时长」兜底，
        // 否则库里会出现 endTime < startTime 的行
        val safeEndTime = if (endTime < sessionStartTime) {
            sessionStartTime + durationSeconds * 1000L
        } else {
            endTime
        }
        val pendingJob = recordSessionJob
        recordSessionJob = null
        // 页面 pop 时 viewModelScope 会取消，回填必须放 detachedScope
        detachedScope.launch {
            // 先等插入完成再读行 id：提前读可能还是 -1，这段专注就永远回填不上
            pendingJob?.join()
            val idToClose = sessionId
            sessionId = -1L
            if (idToClose > 0) {
                runCatching {
                    statsRepository.updateFocusSession(
                        id = idToClose,
                        endTime = safeEndTime,
                        duration = durationSeconds
                    )
                }
            }
        }
    }

    /** 专注结束的正反馈：好感度 + 成就解锁（同一事务） */
    private fun endFocusFeedback(durationSeconds: Int) {
        detachedScope.launch {
            runCatching {
                val unlocked = fishRepository.addAffinityByFocusAndUnlock(durationSeconds)
                // 首页订阅这个队列弹成就庆祝；空列表会被忽略
                AchievementUnlockBus.emit(unlocked)
            }
        }
    }

    // ── 大白饭 ──

    /**
     * 发放一份大白饭并触发奖励动画
     *
     * 背包已满时仓库返回 null：这一档算处理过（不再每秒重试），
     * 但界面不播「赢得大白饭」、不加计数 —— 界面与库存必须一致。
     */
    private suspend fun grantReward() {
        try {
            val food = foodRepository.grantBigRice()
            if (food == null) {
                rewardSlotsHandled += 1
                return
            }
            rewardSlotsHandled += 1
            _uiState.update {
                it.copy(
                    rewardsEarned = it.rewardsEarned + 1,
                    lastReward = food,
                    showRewardAnimation = true
                )
            }
            reportMilestoneToPet()
            rewardAnimationJob?.cancel()
            rewardAnimationJob = viewModelScope.launch {
                delay(3000L)
                _uiState.update { it.copy(showRewardAnimation = false) }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // 不把异常原文摆到界面上；这一档不标记为已处理，下一秒会再试
            _uiState.update { it.copy(errorMessage = "大白饭这次没发到手，稍后自动再试一次") }
        }
    }

    private suspend fun reportMilestoneToPet() {
        try {
            val todayMillis = statsRepository.getTodayFocusDurationMillis()
            val minutes = (todayMillis / 60_000L).toInt()
            if (minutes > 0) {
                PetEventBus.emit(PetEventBus.FocusMilestone(minutes))
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // 庆祝失败不影响专注
        }
    }

    /**
     * ViewModel 销毁时确保停止计时和清除全局标志
     *
     * 注意：**不中止行程**。Activity 重建时新实例会接管；
     * 进程被杀时行程行和 staging 留在磁盘上，下次进来按时间补算。
     */
    override fun onCleared() {
        super.onCleared()
        timerJob?.cancel()
        rewardAnimationJob?.cancel()
        prepareJob?.cancel()
        durationJob?.cancel()
        FocusSessionState.stopIfCurrent(sessionGeneration)
    }
}
