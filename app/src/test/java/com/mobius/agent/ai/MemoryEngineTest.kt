package com.mobius.agent.ai

import com.mobius.agent.data.local.dao.FishMemoryDao
import com.mobius.agent.data.local.entity.FishMemoryEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryEngineTest {

    @Test
    fun `extract stores normalized facts and skips event and question clauses`() {
        val engine = MemoryEngine(FakeMemoryDao())
        val input = "我是博士研究生了，我喜欢熬夜，我在读研。" +
            "我是给他发了我自认为很好的工作。我喜欢熬夜吗？"

        val memories = engine.extractMemories(input)

        // 最多两条；事件和问句不能占用名额，重复偏好也不重复抽取。
        assertEquals(2, memories.size)
        assertEquals("对方是博士研究生", memories[0].content)
        assertEquals("对方喜欢熬夜", memories[1].content)
        assertTrue(memories.all { it.status == FishMemoryEntity.STATUS_CONFIRMED })
        assertTrue(memories.all { it.kind == FishMemoryEntity.KIND_RELATION })
    }

    @Test
    fun `extract retains ongoing study example on its own`() {
        val engine = MemoryEngine(FakeMemoryDao())
        val memories = engine.extractMemories("我在读研")
        assertEquals(listOf("对方在读研"), memories.map { it.content })
    }

    @Test
    fun `remember normalizes direct entities and rejects one time event`() = runBlocking {
        val dao = FakeMemoryDao()
        val engine = MemoryEngine(dao)

        assertTrue(engine.remember(FishMemoryEntity(content = "我喜欢熬夜")))
        assertFalse(engine.remember(FishMemoryEntity(content = "我喜欢熬夜")))
        assertFalse(
            engine.remember(
                FishMemoryEntity(content = "我是给他发了我自认为很好的工作")
            )
        )

        assertEquals(1, dao.rows.size)
        assertEquals("对方喜欢熬夜", dao.rows.single().content)
    }

    @Test
    fun `observeAll changes only display content and preserves identity metadata`() = runBlocking {
        val raw = FishMemoryEntity(
            id = 42,
            kind = FishMemoryEntity.KIND_RELATION,
            content = "我是博士研究生了",
            status = FishMemoryEntity.STATUS_CONFIRMED,
            isPinned = true,
            createdAt = 1234L,
            lastRecalledAt = 5678L,
            recallCount = 7,
            conversationId = 99L
        )
        val dao = FakeMemoryDao(listOf(raw))
        val engine = MemoryEngine(dao)

        val displayed = engine.observeAll().first().single()

        assertEquals("对方是博士研究生", displayed.content)
        assertEquals(raw.id, displayed.id)
        assertEquals(raw.kind, displayed.kind)
        assertEquals(raw.status, displayed.status)
        assertEquals(raw.isPinned, displayed.isPinned)
        assertEquals(raw.createdAt, displayed.createdAt)
        assertEquals(raw.lastRecalledAt, displayed.lastRecalledAt)
        assertEquals(raw.recallCount, displayed.recallCount)
        assertEquals(raw.conversationId, displayed.conversationId)

        // 展示转换不能顺手迁移/覆盖数据库原文。
        assertEquals(raw.content, dao.rows.single().content)
    }

    @Test
    fun `renderForPrompt renders a shared notebook and normalizes legacy entities`() {
        val engine = MemoryEngine(FakeMemoryDao())
        val raw = FishMemoryEntity(
            id = 7,
            content = "你喜欢熬夜",
            createdAt = System.currentTimeMillis(),
            lastRecalledAt = System.currentTimeMillis()
        )

        val prompt = engine.renderForPrompt(listOf(raw))

        assertTrue(prompt.contains("【记忆记事本】"))
        assertTrue(prompt.contains("对方=用户"))
        assertTrue(prompt.contains("你=大肥鱼"))
        assertTrue(prompt.contains("内容不限"))
        assertTrue(prompt.contains("- 对方喜欢熬夜"))
        assertFalse(prompt.contains("- 你喜欢熬夜"))
    }

    @Test
    fun `writeNote stores free form notes from human and fish without normalization`() = runBlocking {
        val dao = FakeMemoryDao()
        val engine = MemoryEngine(dao)

        assertTrue(engine.writeNote("  下周三要交论文初稿，记得提前两天问我进度  ", MemoryNoteAuthor.HUMAN))
        assertTrue(engine.writeNote("周六去海边看日出\n带上相机", MemoryNoteAuthor.FISH))
        // 重复的不重复写
        assertFalse(engine.writeNote("下周三要交论文初稿，记得提前两天问我进度", MemoryNoteAuthor.FISH))

        assertEquals(2, dao.rows.size)
        val human = dao.rows.first { it.kind == FishMemoryEntity.KIND_NOTE_HUMAN }
        val fish = dao.rows.first { it.kind == FishMemoryEntity.KIND_NOTE_FISH }
        assertEquals("下周三要交论文初稿，记得提前两天问我进度", human.content)
        assertEquals("周六去海边看日出\n带上相机", fish.content)
        assertNull(human.conversationId)
    }

    @Test
    fun `recordExplicitRequest writes 请牢记 and 写入记忆 content but rejects questions`() = runBlocking {
        val dao = FakeMemoryDao()
        val engine = MemoryEngine(dao)

        assertTrue(engine.recordExplicitRequest("请牢记：我不吃香菜"))
        assertTrue(engine.recordExplicitRequest("帮我记住 周五晚上八点和小林吃饭"))
        assertTrue(engine.recordExplicitRequest("写入记忆：我的猫叫团子"))
        assertFalse(engine.recordExplicitRequest("你记住了吗"))
        assertFalse(engine.recordExplicitRequest("今天天气不错"))

        assertEquals(
            listOf("我不吃香菜", "周五晚上八点和小林吃饭", "我的猫叫团子"),
            dao.rows.map { it.content }
        )
        assertTrue(dao.rows.all { it.kind == FishMemoryEntity.KIND_NOTE_FISH })
    }

    @Test
    fun `notebookPrompt injects every notebook note verbatim`() = runBlocking {
        val dao = FakeMemoryDao()
        val engine = MemoryEngine(dao)
        engine.writeNote("对方在准备考研，每天七点起", MemoryNoteAuthor.HUMAN)
        engine.writeNote("约定下次一起做旅行计划", MemoryNoteAuthor.FISH)

        val prompt = engine.notebookPrompt()

        assertTrue(prompt.contains("- 对方在准备考研，每天七点起"))
        assertTrue(prompt.contains("- 约定下次一起做旅行计划"))
    }

    @Test
    fun `unparseable legacy entity remains unchanged in prompt`() {
        val engine = MemoryEngine(FakeMemoryDao())
        val legacy = "我是给他发了我自认为很好的工作"
        val prompt = engine.renderForPrompt(
            listOf(FishMemoryEntity(content = legacy))
        )
        assertTrue(prompt.contains("- $legacy"))
    }

    @Test
    fun `toggle pin uses stored row rather than display copy`() = runBlocking {
        val raw = FishMemoryEntity(
            id = 5,
            content = "我喜欢熬夜",
            isPinned = false
        )
        val dao = FakeMemoryDao(listOf(raw))
        val engine = MemoryEngine(dao)
        val displayed = engine.observeAll().first().single()

        engine.togglePinned(displayed)

        assertEquals(true, dao.rows.single().isPinned)
        assertEquals(raw.content, dao.rows.single().content)
    }

    @Test
    fun `selectForInjection returns normalized copy and keeps database content`() = runBlocking {
        val raw = FishMemoryEntity(
            id = 11,
            content = "我喜欢熬夜",
            createdAt = System.currentTimeMillis(),
            lastRecalledAt = System.currentTimeMillis()
        )
        val dao = FakeMemoryDao(listOf(raw))
        val engine = MemoryEngine(dao)

        val selected = engine.selectForInjection("熬夜")

        assertNotNull(selected.singleOrNull())
        assertEquals("对方喜欢熬夜", selected.single().content)
        assertEquals(raw.id, selected.single().id)
        assertEquals(raw.content, dao.rows.single().content)
        assertNull(dao.rows.single().content.takeIf { it.startsWith("对方") })
    }

    private class FakeMemoryDao(initial: List<FishMemoryEntity> = emptyList()) : FishMemoryDao {
        val rows = initial.toMutableList()
        private val flow = MutableStateFlow(rows.toList())
        private var nextId = (rows.maxOfOrNull { it.id } ?: 0L) + 1L

        override fun observeAll(): Flow<List<FishMemoryEntity>> = flow

        override suspend fun insert(memory: FishMemoryEntity): Long {
            val stored = if (memory.id == 0L) memory.copy(id = nextId++) else memory
            val index = rows.indexOfFirst { it.id == stored.id }
            if (index >= 0) rows[index] = stored else rows += stored
            publish()
            return stored.id
        }

        override suspend fun update(memory: FishMemoryEntity) {
            val index = rows.indexOfFirst { it.id == memory.id }
            if (index >= 0) rows[index] = memory
            publish()
        }

        override suspend fun delete(memory: FishMemoryEntity) {
            rows.removeAll { it.id == memory.id }
            publish()
        }

        override suspend fun deleteById(id: Long) {
            rows.removeAll { it.id == id }
            publish()
        }

        override suspend fun getAll(): List<FishMemoryEntity> = rows.toList()

        override suspend fun getByStatus(status: String): List<FishMemoryEntity> =
            rows.filter { it.status == status }

        override suspend fun promoteLegacyCandidates(): Int = 0

        override suspend fun setStatus(id: Long, status: String) {
            val index = rows.indexOfFirst { it.id == id }
            if (index >= 0) rows[index] = rows[index].copy(status = status)
            publish()
        }

        override suspend fun countByStatus(status: String): Int =
            rows.count { it.status == status }

        override suspend fun clearAll() {
            rows.clear()
            publish()
        }

        override suspend fun deleteByConversation(conversationId: Long) {
            rows.removeAll { it.conversationId == conversationId }
            publish()
        }

        override suspend fun deleteOrphaned() {
            rows.removeAll { it.conversationId == null }
            publish()
        }

        override suspend fun markRecalled(ids: List<Long>, now: Long) {
            val idSet = ids.toSet()
            rows.replaceAll { row ->
                if (row.id in idSet) {
                    row.copy(lastRecalledAt = now, recallCount = row.recallCount + 1)
                } else {
                    row
                }
            }
            publish()
        }

        private fun publish() {
            flow.value = rows.toList()
        }
    }
}
