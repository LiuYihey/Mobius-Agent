package com.mobius.agent.plugin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PluginDraftGateTest {

    private fun record(fingerprint: String, passed: Boolean) =
        PluginDraftStore.TestRecord(
            fingerprint = fingerprint,
            passed = passed,
            report = "报告",
            at = 0L
        )

    @Test
    fun `publish is blocked before any test`() {
        assertNotNull(PluginDraftStore.publishBlocker(null, "abc"))
    }

    @Test
    fun `publish is blocked when the draft changed after the test`() {
        val blocker = PluginDraftStore.publishBlocker(record("abc", true), "def")
        assertNotNull(blocker)
    }

    @Test
    fun `publish is blocked when the last test failed`() {
        val blocker = PluginDraftStore.publishBlocker(record("abc", false), "abc")
        assertNotNull(blocker)
    }

    @Test
    fun `publish is allowed when the passing test matches the current draft`() {
        assertNull(PluginDraftStore.publishBlocker(record("abc", true), "abc"))
    }

    @Test
    fun `version bumps patch when updating an installed plugin`() {
        val bumped = PluginManifests.bumpVersion(
            """{"id":"com.mobius.reading","name":"读书","version":"1.0.0"}"""
        )
        assertEquals("1.0.1", PluginManifests.parse(bumped)?.version)
    }

    @Test
    fun `version bump keeps major and minor`() {
        val bumped = PluginManifests.bumpVersion(
            """{"id":"com.mobius.reading","name":"读书","version":"2.5.9"}"""
        )
        assertEquals("2.5.10", PluginManifests.parse(bumped)?.version)
    }

    @Test
    fun `broken manifest is returned untouched`() {
        val raw = "not json"
        assertEquals(raw, PluginManifests.bumpVersion(raw))
    }
}
