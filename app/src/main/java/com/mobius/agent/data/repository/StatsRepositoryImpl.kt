package com.mobius.agent.data.repository

import com.mobius.agent.data.local.dao.FocusSessionDao
import com.mobius.agent.data.local.entity.FocusSessionEntity

/**
 * 统计仓库实现类
 * 封装 FocusSessionDao，提供专注会话相关的数据访问方法
 * @param focusSessionDao 专注会话 DAO
 */
class StatsRepositoryImpl(
    private val focusSessionDao: FocusSessionDao
) {

    /**
     * 记录一条专注会话
     * @param targetApp 目标应用包名
     * @param startTime 会话开始时间戳（毫秒）
     * @param endTime 会话结束时间戳（毫秒），可为空表示会话未结束
     * @param quizPassed 是否通过测验
     * @param durationSeconds 会话时长（秒）
     * @param plannedMinutes 目标时长（分钟），0 = 没定目标
     * @return 新插入会话的 ID
     */
    suspend fun recordFocusSession(
        targetApp: String,
        startTime: Long,
        endTime: Long?,
        quizPassed: Boolean,
        durationSeconds: Int,
        plannedMinutes: Int = 0
    ): Long {
        val entity = FocusSessionEntity(
            targetApp = targetApp,
            startTime = startTime,
            endTime = endTime,
            quizPassed = quizPassed,
            durationSeconds = durationSeconds,
            plannedMinutes = plannedMinutes
        )
        return focusSessionDao.insert(entity)
    }

    /**
     * 关闭**所有**「未结束」的会话行
     *
     * 场景：进程被系统杀掉时，正在进行的会话来不及回填 endTime，
     * 数据库里就留下一行 endTime=null 的孤儿。它会让「今日专注时长」一直算不准，
     * 也会让接管会话时找到错误的行。
     *
     * 下次开始新会话前先调用，把孤儿行按时长补齐。
     *
     * 时长按 plannedMinutes 封顶：进程不在的那段时间不算专注，
     * 计划时长为 0 / 缺失时按 0 记。
     */
    suspend fun closeOrphanSessions() {
        val now = System.currentTimeMillis()
        // DAO 只给「最新一条 open 行」，关掉一条再取下一条，直到没有为止
        val seen = mutableSetOf<Long>()
        while (true) {
            val open = focusSessionDao.getOpenSession() ?: return
            // 关不动（更新没生效）就停手，避免死循环
            if (!seen.add(open.id)) return
            focusSessionDao.updateEndTime(open.id, now, cappedDurationSeconds(open, now))
        }
    }

    /**
     * 补齐时长（秒）：进程不在的时间不算专注，按计划时长封顶
     *
     * plannedMinutes 为 0 / 缺失时按 0 记 —— 没有计划就没有可认的时长。
     */
    private fun cappedDurationSeconds(session: FocusSessionEntity, now: Long): Int {
        if (session.plannedMinutes <= 0) return 0
        val elapsed = (now - session.startTime).coerceAtLeast(0L)
        val cap = session.plannedMinutes * 60_000L
        return (minOf(elapsed, cap) / 1000).toInt()
    }

    /**
     * 更新指定专注会话的结束时间和时长
     * @param id 会话 ID
     * @param endTime 结束时间戳（毫秒）
     * @param duration 会话时长（秒）
     */
    suspend fun updateFocusSession(id: Long, endTime: Long, duration: Int) {
        focusSessionDao.updateEndTime(id, endTime, duration)
    }

    /**
     * 获取指定时间范围内的专注会话列表
     * 用于趋势图按日聚合统计
     * @param start 起始时间戳（毫秒）
     * @param end 结束时间戳（毫秒）
     * @return 符合条件的会话列表
     */
    suspend fun getSessionsByDateRange(start: Long, end: Long): List<FocusSessionEntity> {
        return focusSessionDao.getSessionsByDateRange(start, end)
    }

    /**
     * 查找尚未结束的会话（进程内会话被新实例接管时用）
     *
     * @return endTime 为 null 的那一行，没有则 null
     */
    suspend fun getOpenSession(): FocusSessionEntity? = focusSessionDao.getOpenSession()

    /**
     * 获取今日专注总时长（毫秒）
     *
     * 供大肥鱼「知道用户今天专注了多久」使用。
     * 统计口径：以今日 0 点为界，**按区间裁剪**累加 —— 23:50 开始、00:30 结束的那一段
     * 只算今天这 30 分钟，不是整段丢掉（那会让它说「今天没专注过」）。
     *
     * **包含正在进行中的那一段**：正在专注时那一行 endTime=null、durationSeconds=0，
     * 只累加 durationSeconds 会把这一段漏掉 —— 大肥鱼就会说「今天还没专注过」，
     * 而用户明明正在专注。这里用「现在 - startTime」补上正在跑的那段，
     * 并按 plannedMinutes 封顶：进程不在的那段时间不算专注。
     *
     * @return 今日专注毫秒数，无记录时返回 0
     */
    suspend fun getTodayFocusDurationMillis(): Long {
        val startOfDay = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 0)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis

        val now = System.currentTimeMillis()
        val sessions = focusSessionDao.getSessionsOverlapping(startOfDay, now)
        return sessions.sumOf { session ->
            // 实际专注区间：已结束的认 durationSeconds，正在跑的按计划时长封顶
            val realSeconds = if (session.endTime == null) {
                cappedDurationSeconds(session, now)
            } else {
                session.durationSeconds
            }
            val from = maxOf(session.startTime, startOfDay)
            val to = minOf(session.startTime + realSeconds * 1000L, now)
            (to - from).coerceAtLeast(0L)
        }
    }
}
