package com.mobius.agent.ai

import com.mobius.agent.data.local.entity.FishStateEntity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FishStateEngineTest {
    @Test
    fun `never fed is a normal new companion not starving`() {
        assertFalse(FishStateEngine.isHungry(FishStateEntity(lastFedAt = 0L), 10_000L))
    }

    @Test
    fun `hunger starts after first feeding and 24 hours`() {
        val fedAt = 1_000L
        assertFalse(
            FishStateEngine.isHungry(
                FishStateEntity(lastFedAt = fedAt),
                fedAt + FishStateEngine.HUNGRY_AFTER_MILLIS
            )
        )
        assertTrue(
            FishStateEngine.isHungry(
                FishStateEntity(lastFedAt = fedAt),
                fedAt + FishStateEngine.HUNGRY_AFTER_MILLIS + 1
            )
        )
    }
}
