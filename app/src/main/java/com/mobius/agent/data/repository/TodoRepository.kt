package com.mobius.agent.data.repository

import com.mobius.agent.data.TodoZones
import com.mobius.agent.data.local.dao.TodoDao
import com.mobius.agent.data.local.entity.TodoEntity
import kotlinx.coroutines.flow.Flow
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
        return String.format(
            "%04d%02d%02d",
            c.get(Calendar.YEAR),
            c.get(Calendar.MONTH) + 1,
            c.get(Calendar.DAY_OF_MONTH)
        )
    }

    /** 观察今天的待办 */
    fun observeToday(): Flow<List<TodoEntity>> = todoDao.observeByDay(todayKey())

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

    /** 删除一条 */
    suspend fun delete(id: Long) = todoDao.deleteById(id)
}
