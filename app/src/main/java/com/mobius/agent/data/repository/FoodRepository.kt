package com.mobius.agent.data.repository

import com.mobius.agent.data.local.dao.FoodCatalogDao
import com.mobius.agent.data.local.dao.FoodInventoryDao
import com.mobius.agent.data.local.entity.FoodCatalogEntity
import com.mobius.agent.data.local.entity.FoodInventoryEntity
import kotlinx.coroutines.flow.Flow

/**
 * 食物仓库
 * 封装食物目录、库存的数据访问和大白饭发放逻辑
 */
class FoodRepository(
    private val foodFishCatalogDao: FoodCatalogDao,
    private val foodInventoryDao: FoodInventoryDao
) {

    /** 观察食物库存（Flow） */
    fun observeInventory(): Flow<List<FoodInventoryEntity>> = foodInventoryDao.observeAllInventory()

    /** 增加食物数量 */
    suspend fun addFood(foodId: String, amount: Int = 1) {
        foodInventoryDao.addFood(foodId, amount, System.currentTimeMillis())
    }

    /**
     * 发放一份大白饭
     *
     * 食物只有大白饭一种，没有随机成分 ——
     * 专注满 30 分钟兑换 1 份，直接进背包库存。
     *
     * 库存上限 [MAX_INVENTORY] 份，满了就**不发**（专注时长照常换好感度）。
     *
     * @return 真正发到手的大白饭；库存已满或目录为空（异常）时返回 **null** ——
     *         调用方据此判断「这一档没发成」，不能播「赢得大白饭」也不能计数，
     *         否则界面和库存对不上。
     */
    suspend fun grantBigRice(): FoodCatalogEntity? {
        val rice = foodFishCatalogDao.getById(FOOD_BIG_RICE)
            ?: foodFishCatalogDao.getAllFoods().firstOrNull()
            ?: return null
        val current = foodInventoryDao.getByFoodId(rice.foodId)?.count ?: 0
        if (current >= MAX_INVENTORY) return null
        addFood(rice.foodId, 1)
        return rice
    }

    companion object {
        /** 大白饭的食物 ID */
        const val FOOD_BIG_RICE = "大白饭"

        /** 背包库存上限 */
        const val MAX_INVENTORY = 5
    }
}
