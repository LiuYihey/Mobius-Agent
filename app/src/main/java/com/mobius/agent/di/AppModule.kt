package com.mobius.agent.di

import android.content.Context
import com.mobius.agent.ai.AiConfigStore
import com.mobius.agent.ai.FishAgent
import com.mobius.agent.ai.MoodStore
import com.mobius.agent.ai.PluginAgentTools
import com.mobius.agent.ai.WorldContextProvider
import com.mobius.agent.data.local.AppDatabase
import com.mobius.agent.data.local.dao.AffinityAchievementDao
import com.mobius.agent.data.local.dao.AgentToolDao
import com.mobius.agent.data.local.dao.AgentWorkLogDao
import com.mobius.agent.data.local.dao.ChatConversationDao
import com.mobius.agent.data.local.dao.ChatDao
import com.mobius.agent.data.local.dao.FishCatalogDao
import com.mobius.agent.data.local.dao.FishMemoryDao
import com.mobius.agent.data.local.dao.FishStateDao
import com.mobius.agent.data.local.dao.FoodCatalogDao
import com.mobius.agent.data.local.dao.FoodInventoryDao
import com.mobius.agent.data.local.dao.FocusSessionDao
import com.mobius.agent.data.local.dao.PersonaCardDao
import com.mobius.agent.data.local.dao.PersonaStateDao
import com.mobius.agent.data.local.dao.TodoDao
import com.mobius.agent.data.local.dao.TravelJournalDao
import com.mobius.agent.data.local.dao.UserFishDao
import com.mobius.agent.data.repository.FishRepository
import com.mobius.agent.data.repository.FoodRepository
import com.mobius.agent.data.repository.StatsRepositoryImpl
import com.mobius.agent.data.repository.TodoRepository
import com.mobius.agent.events.EventScheduler
import com.mobius.agent.data.local.dao.CycleDao
import com.mobius.agent.data.local.dao.EventDao
import com.mobius.agent.data.local.dao.FocusTripDao
import com.mobius.agent.data.local.dao.ImportantDayDao
import com.mobius.agent.data.local.dao.LedgerDao
import com.mobius.agent.data.local.dao.PluginDao
import com.mobius.agent.data.local.dao.PluginPrefDao
import com.mobius.agent.data.local.dao.PluginStorageDao
import com.mobius.agent.data.local.dao.UserProfileDao
import com.mobius.agent.data.local.dao.WeightDao
import com.mobius.agent.data.repository.UserProfileRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Hilt 依赖注入模块
 * 提供数据库实例、各表 DAO 和各 Repository 的依赖
 */
@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    /**
     * 提供 AppDatabase 单例
     */
    @Provides
    @Singleton
    fun provideAppDatabase(@ApplicationContext context: Context): AppDatabase =
        AppDatabase.getInstance(context)

    // ===== 原有 DAO =====

    @Provides
    fun provideFocusSessionDao(db: AppDatabase): FocusSessionDao = db.focusSessionDao()

    // ===== Mobius 新增 DAO =====

    @Provides
    fun provideFishCatalogDao(db: AppDatabase): FishCatalogDao = db.fishCatalogDao()

    @Provides
    fun provideUserFishDao(db: AppDatabase): UserFishDao = db.userFishDao()

    @Provides
    fun provideFoodCatalogDao(db: AppDatabase): FoodCatalogDao = db.foodCatalogDao()

    @Provides
    fun provideFoodInventoryDao(db: AppDatabase): FoodInventoryDao = db.foodInventoryDao()

    @Provides
    fun provideAffinityAchievementDao(db: AppDatabase): AffinityAchievementDao =
        db.affinityAchievementDao()

    // ===== AI 对话相关 DAO =====

    @Provides
    fun providePersonaStateDao(db: AppDatabase): PersonaStateDao = db.personaStateDao()

    @Provides
    fun providePersonaCardDao(db: AppDatabase): PersonaCardDao = db.personaCardDao()

    @Provides
    fun provideChatDao(db: AppDatabase): ChatDao = db.chatDao()

    /** 会话 DAO（开启新对话 = 归档旧会话） */
    @Provides
    fun provideChatConversationDao(db: AppDatabase): ChatConversationDao = db.chatConversationDao()

    @Provides
    fun provideFishStateDao(db: AppDatabase): FishStateDao = db.fishStateDao()

    @Provides
    fun provideFishMemoryDao(db: AppDatabase): FishMemoryDao = db.fishMemoryDao()

    /** 旅行日记 DAO */
    @Provides
    fun provideTravelJournalDao(db: AppDatabase): TravelJournalDao = db.travelJournalDao()

    // ===== AI 引擎组件 =====

    /**
     * AI 配置存储：用户自填的 API 地址 / 密钥 / 模型，长期保存在本机
     */
    @Provides
    @Singleton
    fun provideAiConfigStore(@ApplicationContext context: Context): AiConfigStore =
        AiConfigStore(context)

    /**
     * 世界感知提供器：把应用使用时长、专注时长、状态汇总给大肥鱼
     */
    @Provides
    @Singleton
    fun provideWorldContextProvider(@ApplicationContext context: Context): WorldContextProvider =
        WorldContextProvider(context)

    // ===== 原有 Repository =====

    @Provides
    @Singleton
    fun provideStatsRepository(dao: FocusSessionDao): StatsRepositoryImpl = StatsRepositoryImpl(dao)

    // ===== Mobius 新增 Repository =====

    /**
     * 提供 FishRepository，注入喂食频率限制用的 SharedPreferences（独立文件名，避免与设置项混淆）
     */
    @Provides
    @Singleton
    fun provideFishRepository(
        @ApplicationContext context: Context,
        db: AppDatabase,
        fishCatalogDao: FishCatalogDao,
        userFishDao: UserFishDao,
        achievementDao: AffinityAchievementDao,
        foodInventoryDao: FoodInventoryDao,
        fishStateDao: FishStateDao
    ): FishRepository = FishRepository(
        db = db,
        fishCatalogDao = fishCatalogDao,
        userFishDao = userFishDao,
        achievementDao = achievementDao,
        foodInventoryDao = foodInventoryDao,
        fishStateDao = fishStateDao,
        feedLimitPrefs = context.getSharedPreferences("mobius_feed_limit", Context.MODE_PRIVATE)
    )

    @Provides
    @Singleton
    fun provideFoodRepository(
        foodCatalogDao: FoodCatalogDao,
        foodInventoryDao: FoodInventoryDao
    ): FoodRepository = FoodRepository(foodCatalogDao, foodInventoryDao)

    /** 今日待办 DAO */
    @Provides
    fun provideTodoDao(db: AppDatabase): TodoDao = db.todoDao()

    /** 今日待办仓库 */
    @Provides
    @Singleton
    fun provideTodoRepository(todoDao: TodoDao): TodoRepository = TodoRepository(todoDao)

    // ===== v19 新增 DAO =====

    @Provides
    fun provideFocusTripDao(db: AppDatabase): FocusTripDao = db.focusTripDao()

    @Provides
    fun providePluginDao(db: AppDatabase): PluginDao = db.pluginDao()

    @Provides
    fun providePluginPrefDao(db: AppDatabase): PluginPrefDao = db.pluginPrefDao()

    @Provides
    fun providePluginStorageDao(db: AppDatabase): PluginStorageDao = db.pluginStorageDao()

    @Provides
    fun provideLedgerDao(db: AppDatabase): LedgerDao = db.ledgerDao()

    @Provides
    fun provideWeightDao(db: AppDatabase): WeightDao = db.weightDao()

    @Provides
    fun provideImportantDayDao(db: AppDatabase): ImportantDayDao = db.importantDayDao()

    @Provides
    fun provideCycleDao(db: AppDatabase): CycleDao = db.cycleDao()

    @Provides
    fun provideEventDao(db: AppDatabase): EventDao = db.eventDao()

    @Provides
    fun provideUserProfileDao(db: AppDatabase): UserProfileDao = db.userProfileDao()

    /** 工作记录 DAO：会话过程与聊天对话分开存放 */
    @Provides
    fun provideAgentWorkLogDao(db: AppDatabase): AgentWorkLogDao = db.agentWorkLogDao()

    /** agent 信箱 DAO */
    @Provides
    fun provideMailDao(db: AppDatabase): com.mobius.agent.data.local.dao.MailDao = db.mailDao()

    /** agent timer DAO（可同时挂多个） */
    @Provides
    fun provideAgentTimerDao(db: AppDatabase): com.mobius.agent.data.local.dao.AgentTimerDao =
        db.agentTimerDao()

    /** agent 自造工具配方 DAO */
    @Provides
    fun provideAgentToolDao(db: AppDatabase): AgentToolDao = db.agentToolDao()

    /** 用户画像仓库：引导 / 设置 / agent 工具三处共用 */
    @Provides
    @Singleton
    fun provideUserProfileRepository(dao: UserProfileDao): UserProfileRepository =
        UserProfileRepository(dao)

    /**
     * 大肥鱼的 agent 运行时
     *
     * 它靠这个跑「模型 → 调工具 → 回喂结果 → 最终答复」的循环。
     */
    @Provides
    @Singleton
    fun provideFishAgent(
        @ApplicationContext context: Context,
        aiConfigStore: AiConfigStore,
        fishRepository: FishRepository,
        statsRepository: StatsRepositoryImpl,
        worldContextProvider: WorldContextProvider,
        moodStore: MoodStore,
        todoRepository: TodoRepository,
        userProfileRepository: UserProfileRepository,
        pluginAgentTools: PluginAgentTools,
        eventDao: EventDao,
        eventScheduler: EventScheduler,
        timerScheduler: com.mobius.agent.ai.TimerScheduler,
        cycleDao: com.mobius.agent.data.local.dao.CycleDao,
        cyclePredictor: com.mobius.agent.events.CyclePredictor,
        chatDao: ChatDao,
        conversationManager: com.mobius.agent.ai.ConversationManager,
        workLogDao: com.mobius.agent.data.local.dao.AgentWorkLogDao,
        imageGenClient: com.mobius.agent.ai.ImageGenClient,
        imageGenConfigStore: com.mobius.agent.ai.ImageGenConfigStore,
        outfitStore: com.mobius.agent.data.FishOutfitStore,
        memoryEngine: com.mobius.agent.ai.MemoryEngine,
        innerThoughtStore: com.mobius.agent.ai.InnerThoughtStore
    ): FishAgent = FishAgent(
        context = context,
        aiConfigStore = aiConfigStore,
        fishRepository = fishRepository,
        statsRepository = statsRepository,
        worldContextProvider = worldContextProvider,
        moodStore = moodStore,
        todoRepository = todoRepository,
        userProfileRepository = userProfileRepository,
        pluginAgentTools = pluginAgentTools,
        eventDao = eventDao,
        eventScheduler = eventScheduler,
        timerScheduler = timerScheduler,
        cycleDao = cycleDao,
        cyclePredictor = cyclePredictor,
        chatDao = chatDao,
        conversationManager = conversationManager,
        workLogDao = workLogDao,
        imageGenClient = imageGenClient,
        imageGenConfigStore = imageGenConfigStore,
        outfitStore = outfitStore,
        memoryEngine = memoryEngine,
        innerThoughtStore = innerThoughtStore
    )
}
