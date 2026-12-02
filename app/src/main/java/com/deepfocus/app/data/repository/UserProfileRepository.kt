package com.deepfocus.app.data.repository

import com.deepfocus.app.data.local.dao.UserProfileDao
import com.deepfocus.app.data.local.entity.UserProfileEntity
import kotlinx.coroutines.flow.Flow

/**
 * 用户画像读写
 *
 * 三处共用：引导（首次填城市）、设置页「关于我」、agent 工具。
 * 只有一条路径落库 —— 都从这里走，`updatedAt` 才不会各写各的。
 *
 * 城市是唯一必填项：没有它就算不出赛博穿越要多久。
 */
class UserProfileRepository(
    private val dao: UserProfileDao
) {

    /** 观察画像（设置页 / 引导后回读） */
    fun observe(): Flow<UserProfileEntity?> = dao.observe()

    /** 同步读（agent 工具 / 算距离前） */
    suspend fun get(): UserProfileEntity? = dao.get()

    /**
     * 设置所在城市
     *
     * 城市一变，旧坐标就作废 —— 先清成 0，等 M2 的 GeoTable 重新解析。
     * 宁可暂时算不出距离（按 60 分钟兜底），也不要拿旧城市的坐标算错距离。
     */
    suspend fun setCity(city: String) {
        val trimmed = city.trim()
        if (trimmed.isEmpty()) return
        val current = dao.get() ?: UserProfileEntity(city = trimmed)
        if (current.city == trimmed && current.lat != 0.0) return
        dao.upsert(
            current.copy(
                city = trimmed,
                lat = 0.0,
                lon = 0.0,
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    /** 城市坐标解析成功后回填（M2 的 GeoTable 调） */
    suspend fun setCityCoordinates(city: String, lat: Double, lon: Double) {
        val current = dao.get() ?: return
        if (current.city != city) return
        dao.upsert(current.copy(lat = lat, lon = lon, updatedAt = System.currentTimeMillis()))
    }

    /**
     * 设置生日（月、日）
     *
     * 传 null 表示清掉。非法值直接忽略 —— 这是系统边界（用户手输 / 模型填参）。
     */
    suspend fun setBirthday(month: Int?, day: Int?) {
        if (month != null && (month !in 1..12)) return
        if (day != null && (day !in 1..31)) return
        if ((month == null) != (day == null)) return
        val current = dao.get() ?: return
        dao.upsert(
            current.copy(
                birthdayMonth = month,
                birthdayDay = day,
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    /** 只改称呼（agent 工具用） */
    suspend fun setNickname(value: String?) {
        val current = dao.get() ?: return
        dao.upsert(
            current.copy(
                nickname = value?.trim()?.takeIf { it.isNotEmpty() },
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    /** 只改自我介绍（agent 工具用） */
    suspend fun setAboutMe(value: String?) {
        val current = dao.get() ?: return
        dao.upsert(
            current.copy(
                aboutMe = value?.trim()?.takeIf { it.isNotEmpty() },
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    /** 整行保存（设置页批量改） */
    suspend fun save(profile: UserProfileEntity) {
        dao.upsert(profile.copy(id = 1, updatedAt = System.currentTimeMillis()))
    }

    /**
     * 「关于我」整页保存
     *
     * 城市变了就把旧坐标清掉，等 GeoTable 重新解析；
     * 称呼 / 自我介绍是纯文本，空串视为清空。
     */
    suspend fun saveAboutMe(
        city: String,
        nickname: String?,
        aboutMe: String?,
        birthdayMonth: Int?,
        birthdayDay: Int?
    ) {
        val trimmedCity = city.trim()
        if (trimmedCity.isEmpty()) return
        val current = dao.get() ?: UserProfileEntity(city = trimmedCity)
        val cityChanged = current.city != trimmedCity
        dao.upsert(
            current.copy(
                city = trimmedCity,
                lat = if (cityChanged) 0.0 else current.lat,
                lon = if (cityChanged) 0.0 else current.lon,
                birthdayMonth = birthdayMonth,
                birthdayDay = birthdayDay,
                nickname = nickname?.trim()?.takeIf { it.isNotEmpty() },
                aboutMe = aboutMe?.trim()?.takeIf { it.isNotEmpty() },
                updatedAt = System.currentTimeMillis()
            )
        )
    }
}
