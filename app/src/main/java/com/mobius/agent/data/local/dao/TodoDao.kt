package com.mobius.agent.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.mobius.agent.data.local.entity.TodoEntity
import kotlinx.coroutines.flow.Flow

/**
 * 今日待办 DAO
 */
@Dao
interface TodoDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(todo: TodoEntity): Long

    @Query("DELETE FROM todos WHERE id = :id")
    suspend fun deleteById(id: Long)

    /** 某天的全部待办（未完成在前） */
    @Query("SELECT * FROM todos WHERE dayKey = :dayKey ORDER BY done ASC, createdAt ASC")
    fun observeByDay(dayKey: String): Flow<List<TodoEntity>>

    /** 全部待办 —— 跨零点自动换天的订阅用（dayKey 在取值时才算） */
    @Query("SELECT * FROM todos ORDER BY done ASC, createdAt ASC")
    fun observeAll(): Flow<List<TodoEntity>>

    /** 某天的全部待办（同步读，给 agent tool 用） */
    @Query("SELECT * FROM todos WHERE dayKey = :dayKey ORDER BY done ASC, createdAt ASC")
    suspend fun getByDay(dayKey: String): List<TodoEntity>

    /** 某天还没做完的 */
    @Query("SELECT * FROM todos WHERE dayKey = :dayKey AND done = 0 ORDER BY createdAt ASC")
    suspend fun getUndoneByDay(dayKey: String): List<TodoEntity>

    /** 标记完成/取消完成（取消时 doneAt 归零，不留下「已完成过」的时间） */
    @Query("UPDATE todos SET done = :done, doneAt = :doneAt WHERE id = :id")
    suspend fun setDone(id: Long, done: Boolean, doneAt: Long = if (done) System.currentTimeMillis() else 0L)

    /** 手动改分区（hot / chill；null = 恢复成按关键词推导） */
    @Query("UPDATE todos SET zone = :zone WHERE id = :id")
    suspend fun setZone(id: Long, zone: String?)

    /** 改待办内容 */
    @Query("UPDATE todos SET content = :content WHERE id = :id")
    suspend fun updateContent(id: Long, content: String)

    /** 清掉某天的（跨天时调用） */
    @Query("DELETE FROM todos WHERE dayKey != :dayKey")
    suspend fun deleteOtherDays(dayKey: String)
}
