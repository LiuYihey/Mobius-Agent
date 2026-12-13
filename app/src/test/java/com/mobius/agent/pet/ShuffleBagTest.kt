package com.mobius.agent.pet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class ShuffleBagTest {

    private val candidates = List(6) { "a$it" }

    @Test
    fun `one round plays every candidate exactly once`() {
        val bag = ShuffleBag(Random(7))
        val drawn = candidates.map { bag.next(candidates) }
        assertEquals(candidates.size, drawn.distinct().size)
        assertEquals(candidates.toSet(), drawn.toSet())
    }

    @Test
    fun `new round does not replay the one that just finished`() {
        val bag = ShuffleBag(Random(11))
        var previous = bag.next(candidates)!!
        repeat(candidates.size * 5) {
            val next = bag.next(candidates)!!
            assertNotEquals("上一轮刚播完的那段不该立刻重播", previous, next)
            previous = next
        }
    }

    @Test
    fun `ids missing from the candidates are skipped`() {
        val bag = ShuffleBag(Random(3))
        repeat(candidates.size) { bag.next(candidates) }
        val shrunk = candidates.take(2)
        repeat(shrunk.size * 3) {
            val id = bag.next(shrunk)
            assertTrue("抽到了候选之外的 id：$id", id in shrunk)
        }
    }

    @Test
    fun `empty candidates return null`() {
        assertNull(ShuffleBag(Random(1)).next(emptyList()))
    }
}
