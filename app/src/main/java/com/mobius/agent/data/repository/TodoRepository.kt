package com.mobius.agent.data.repository

import com.mobius.agent.data.TodoZones
import com.mobius.agent.data.local.dao.TodoDao
import com.mobius.agent.data.local.entity.TodoEntity
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import java.util.Calendar
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 今日待办仓库
 *
 * 待办是**按天**的 —— 每条记着 dayKey，
 * 「今天的计划」和「昨天的遗留」是两件事。
 */
@Singleton
class TodoRepository @Inject constructor(
    private val todoDao: TodoDao
) {

    /** 今天的日期 key（yyyyMMdd，本地时区） */
    fun todayKey(): String {
        val c = Calendar.getInstance()
        // 必须钉死 Locale.US：dayKey 是数据键，跟着系统语言走的话
        // （非 ASCII 数字的 locale）切换语言当天就查不到今天的待办了
        return String.format(
            java.util.Locale.US,
            "%04d%02d%02d",
            c.get(Calendar.YEAR),
            c.get(Calendar.MONTH) + 1,
            c.get(Calendar.DAY_OF_MONTH)
        )
    }

    /**
     * 观察今天的待办
     *
     * 桌宠常驻订阅它，所以 dayKey 必须在**每次取值时**重算：
     * 把 key 固定在订阅那一刻的话，过了零点气泡还挂着昨天那几条。
     * 零点本身不会有数据库变化，所以再叠一个到零点就跳一次的 ticker。
     */
    fun observeToday(): Flow<List<TodoEntity>> = combine(
        todoDao.observeAll(),
        midnightTicker()
    ) { all, _ -> all.filter { it.dayKey == todayKey() } }

    /** 每天零点跳一次（跨天时让订阅方重算 dayKey） */
    private fun midnightTicker(): Flow<Unit> = flow {
        while (true) {
            emit(Unit)
            val now = Calendar.getInstance()
            val nextMidnight = (now.clone() as Calendar).apply {
                add(Calendar.DAY_OF_YEAR, 1)
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            delay((nextMidnight.timeInMillis - now.timeInMillis).coerceAtLeast(1_000L) + 1_000L)
        }
    }

    /** 今天的待办（同步读）；顺手清掉前几天的 —— 待办按天过，不留无限 backlog */
    suspend fun getToday(): List<TodoEntity> {
        val key = todayKey()
        todoDao.deleteOtherDays(key)
        return todoDao.getByDay(key)
    }

    /** 今天还没做完的 */
    suspend fun getTodayUndone(): List<TodoEntity> {
        val key = todayKey()
        todoDao.deleteOtherDays(key)
        return todoDao.getUndoneByDay(key)
    }

    /**
     * 加一条待办
     *
     * @param zone 手动指定的分区（`hot` / `chill`），null = 之后按关键词推导
     */
    suspend fun add(content: String, zone: String? = null): Long {
        val text = content.trim()
        if (text.isEmpty()) return 0L
        return todoDao.insert(
            TodoEntity(
                content = text,
                dayKey = todayKey(),
                zone = zone?.takeIf { it == TodoZones.HOT || it == TodoZones.CHILL }
            )
        )
    }

    /** 勾选/取消 */
    suspend fun setDone(id: Long, done: Boolean) = todoDao.setDone(id, done)

    /** 手动改分区（hot / chill；null = 恢复成按关键词推导） */
    suspend fun setZone(id: Long, zone: String?) = todoDao.setZone(id, zone)

    /** 改待办内容 */
    suspend fun updateContent(id: Long, content: String) {
        val text = content.trim()
        if (text.isNotEmpty()) todoDao.updateContent(id, text)
    }

    /** 删除一条 */
    suspend fun delete(id: Long) = todoDao.deleteById(id)
}
