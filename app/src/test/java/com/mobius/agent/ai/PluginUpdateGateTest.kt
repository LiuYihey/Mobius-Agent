package com.mobius.agent.ai

import com.mobius.agent.plugin.PluginDraftStore
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PluginUpdateGateTest {

    private fun record(fingerprint: String, passed: Boolean) =
        PluginDraftStore.TestRecord(
            fingerprint = fingerprint,
            passed = passed,
            report = "报告",
            at = 0L
        )

    @Test
    fun `update session needs the manual to be read first`() {
        assertNotNull(PluginUpdateGate.updateBlocker(skillRead = false, installed = true))
    }

    @Test
    fun `writing needs the visualization skill to be read first`() {
        assertNotNull(PluginUpdateGate.skillBlocker(vizSkillRead = false))
        assertNull(PluginUpdateGate.skillBlocker(vizSkillRead = true))
    }

    @Test
    fun `update session needs an installed plugin`() {
        assertNotNull(PluginUpdateGate.updateBlocker(skillRead = true, installed = false))
    }

    @Test
    fun `update session opens after the manual is read`() {
        assertNull(PluginUpdateGate.updateBlocker(skillRead = true, installed = true))
    }

    @Test
    fun `installed plugin draft needs an open update session`() {
        assertNotNull(PluginUpdateGate.sessionBlocker(installed = true, updateOpen = false))
        assertNull(PluginUpdateGate.sessionBlocker(installed = true, updateOpen = true))
    }

    @Test
    fun `new plugin draft needs no update session`() {
        assertNull(PluginUpdateGate.sessionBlocker(installed = false, updateOpen = false))
    }

    @Test
    fun `report is blocked while the draft has never been tested`() {
        val blocker = PluginUpdateGate.reportBlocker(
            listOf(PluginUpdateGate.PendingDraft("com.mobius.reading", null, "abc"))
        )
        assertNotNull(blocker)
    }

    @Test
    fun `report is blocked when the draft changed after the test`() {
        val blocker = PluginUpdateGate.reportBlocker(
            listOf(PluginUpdateGate.PendingDraft("com.mobius.reading", record("abc", true), "def"))
        )
        assertNotNull(blocker)
    }

    @Test
    fun `report is blocked when the tested draft is not published yet`() {
        val blocker = PluginUpdateGate.reportBlocker(
            listOf(PluginUpdateGate.PendingDraft("com.mobius.reading", record("abc", true), "abc"))
        )
        assertNotNull(blocker)
    }

    @Test
    fun `report is allowed when nothing is pending`() {
        assertNull(PluginUpdateGate.reportBlocker(emptyList()))
    }
}
