package com.mobius.agent.ai

import com.mobius.agent.data.local.dao.TravelJournalDao
import com.mobius.agent.data.repository.UserProfileRepository
import com.mobius.agent.travel.GeoTable
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 赛博旅游的决策入口
 *
 * 只负责「去哪儿 / 多久」这两个本地决策；真正的筹备与交付在
 * [com.mobius.agent.travel.TripOrchestrator]（行程最后 10 分钟自动筹备）。
 */
@Singleton
class TravelService @Inject constructor(
    private val travelWorkflow: TravelWorkflow,
    private val travelJournalDao: TravelJournalDao,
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

}
