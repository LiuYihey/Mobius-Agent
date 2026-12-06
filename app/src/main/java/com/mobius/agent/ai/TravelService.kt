package com.mobius.agent.ai

import com.mobius.agent.data.FishOutfitStore
import com.mobius.agent.data.local.dao.TravelJournalDao
import com.mobius.agent.data.local.entity.TravelJournalEntity
import com.mobius.agent.data.repository.UserProfileRepository
import com.mobius.agent.travel.GeoTable
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 赛博旅游的执行器
 *
 * 把「跑一趟旅行 + 写进游历本 + 让她记住」这套流程收在一处，
 * 两个入口共用：
 * - 行程最后 10 分钟自动筹备（[com.mobius.agent.ui.focus.FocusViewModel]）
 * - 调试时手动触发（游历本里的「现在就去」）
 *
 * 分开写两份的话，迟早会出现「自动触发会记事件、手动触发不记」这种偏差。
 */
@Singleton
class TravelService @Inject constructor(
    private val travelWorkflow: TravelWorkflow,
    private val travelJournalDao: TravelJournalDao,
    private val outfitStore: FishOutfitStore,
    private val fishBrain: FishBrain,
    private val userProfileRepository: UserProfileRepository
) {

    /**
     * 出发前「让它自己决定」：纯本地加权随机，不请求模型。
     * 去过的目的地仍会参与抽取，只是权重更低。
     */
    suspend fun suggestDestination(city: String? = null): TravelDestination {
        val currentCity = city ?: userProfileRepository.get()?.city
        val visited = runCatching { travelJournalDao.getVisitedDestinations() }
            .getOrDefault(emptyList())
        val point = GeoTable.randomDestination(currentCity, visited)
        val from = GeoTable.find(currentCity)
        val minutes = if (from == null) {
            GeoTable.FALLBACK_MINUTES
        } else {
            GeoTable.suggestMinutes(GeoTable.distanceKm(from, point))
        }
        return TravelDestination(
            name = point.name,
            reason = "",
            suggestedMinutes = minutes
        )
    }

    /** 手动输入地点的时长建议；模型失败时由调用方走本地距离。 */
    suspend fun suggestDuration(destination: String, city: String?) =
        travelWorkflow.suggestDuration(destination, city)

    /**
     * 现在出发，回来交一篇日记
     *
     * @return 写入游历本后的日记（带 id）
     */
    suspend fun travelNow(): TravelJournalEntity {
        val outfit = outfitStore.current()
        val visited = travelJournalDao.getVisitedDestinations()
        val persona = fishBrain.getPersona().let { "${it.name}，${it.traits.take(80)}" }

        val city = userProfileRepository.get()?.city
        val story = travelWorkflow.runTrip(
            outfit = outfit,
            visited = visited,
            persona = persona,
            city = city
        )

        val journal = TravelJournalEntity(
            title = story.title.ifBlank { story.destination },
            destination = story.destination,
            content = story.content,
            mood = story.mood.ifBlank { "还不错" },
            outfitId = outfit.id,
            // 她自己设计的「这一秒拍什么」也要落库 —— 生图时照它来
            photoIdea = story.photoIdea.ifBlank { null }
        )
        val id = travelJournalDao.insert(journal)
        // 手动旅行同样不写固定聊天事件；日记只进游历本。
        return journal.copy(id = id)
    }
}
