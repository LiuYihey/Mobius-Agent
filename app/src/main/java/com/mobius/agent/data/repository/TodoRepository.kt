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
    ) { all, _ -> visibleToday(all, todayKey()) }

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

    /**
     * 今天该看到的待办（含顺延，不删历史）
     *
     * - 今天创建的：全部保留（未完成 + 已完成，完成的状态要看得见）
     * - 以前创建的：没做完的自动顺延到今天；今天刚做完的也留在今天列表里（带完成状态）
     * - 以前做完的留在它原来的那一天，供历史回看
     * 只有显式删除（[delete]）才会真正丢掉一条待办。
     */
    private fun visibleToday(all: List<TodoEntity>, today: String): List<TodoEntity> =
        all.filter { todo ->
            when {
                todo.dayKey == today -> true
                todo.dayKey < today -> !todo.done || dayKeyOf(todo.doneAt) == today
                else -> false
            }
        }.sortedWith(compareBy<TodoEntity> { it.done }.thenBy { it.createdAt })

    private fun dayKeyOf(millis: Long): String {
        val c = Calendar.getInstance().apply { timeInMillis = millis }
        return String.format(
            java.util.Locale.US,
            "%04d%02d%02d",
            c.get(Calendar.YEAR),
            c.get(Calendar.MONTH) + 1,
            c.get(Calendar.DAY_OF_MONTH)
        )
    }

    /** 今天的待办（含从之前顺延来的未完成项，以及今天完成的顺延项） */
    suspend fun getToday(): List<TodoEntity> = visibleToday(todoDao.getAll(), todayKey())

    /** 今天还没做完的（含顺延） */
    suspend fun getTodayUndone(): List<TodoEntity> = getToday().filter { !it.done }

    /** 某一天原本的清单（历史回看：完成状态保留，只有删除才消失） */
    suspend fun getByDay(dayKey: String): List<TodoEntity> = todoDao.getByDay(dayKey)

    /** 按 id 取一条（删除确认等场景需要跨天查） */
    suspend fun getById(id: Long): TodoEntity? = todoDao.getById(id)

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
