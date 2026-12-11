package com.mobius.agent.plugin

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class PluginDraftStoreTest {

    private val manifest = """
        {"id":"com.mobius.reading","name":"读书","version":"1.0.0","description":"记书",
         "theme":"sky",
         "slots":[{"slot":"workspace.entry","label":"读书","order":10},
                  {"slot":"workspace.page","entry":"ui/index.html","title":"读书"}],
         "capabilities":["storage"],"queries":["storage.list"],"tools":[]}
    """.trimIndent()

    private val page = "<!doctype html><html><head></head><body>第一段\n第二段\n第三段</body></html>"

    private class FakeLocations(private val root: File) : PluginLocations {
        override fun pluginsDir(): File = root
        override fun dirOf(pluginId: String): File = File(root, pluginId)
    }

    private lateinit var locations: FakeLocations

    private fun store(): PluginDraftStore {
        locations = FakeLocations(Files.createTempDirectory("plugins-test").toFile())
        return PluginDraftStore(locations)
    }

    /** 往「已装插件」目录里放一份完整代码 */
    private fun install(id: String, html: String = page) {
        val dir = locations.dirOf(id)
        dir.mkdirs()
        File(dir, "ui").mkdirs()
        File(dir, "manifest.json").writeText(manifest)
        File(dir, "ui/index.html").writeText(html)
    }

    @Test
    fun `update session loads the full installed code into the draft`() = runBlocking {
        val store = store()
        install("com.mobius.reading")

        val opened = store.loadInstalled("com.mobius.reading")
        assertTrue(opened.contains("更新会话已打开"))
        assertEquals(manifest, store.read("com.mobius.reading", PluginDraftStore.PART_MANIFEST, 0, 0))
        assertEquals(page, store.read("com.mobius.reading", PluginDraftStore.PART_HTML, 0, 0))
        assertTrue(store.exists("com.mobius.reading"))
    }

    @Test
    fun `update session refuses a plugin that is not installed`() = runBlocking {
        val store = store()
        val result = store.loadInstalled("com.mobius.reading")
        assertTrue(result.contains("没有这个插件"))
        assertFalse(store.exists("com.mobius.reading"))
    }

    @Test
    fun `read can page through the draft`() = runBlocking {
        val store = store()
        install("com.mobius.reading")
        store.loadInstalled("com.mobius.reading")

        val head = store.read("com.mobius.reading", PluginDraftStore.PART_HTML, 0, 10)
        assertTrue(head.contains("第 0–10 字符"))
        assertTrue(head.endsWith(page.substring(0, 10)))
    }

    @Test
    fun `write overwrites and appends`() = runBlocking {
        val store = store()
        store.write("com.mobius.new", PluginDraftStore.PART_HTML, "头", append = false)
        store.write("com.mobius.new", PluginDraftStore.PART_HTML, "尾", append = true)
        assertEquals("头尾", store.read("com.mobius.new", PluginDraftStore.PART_HTML, 0, 0))
    }

    @Test
    fun `writing a manifest reports validation`() = runBlocking {
        val store = store()
        val ok = store.write("com.mobius.reading", PluginDraftStore.PART_MANIFEST, manifest, append = false)
        assertTrue(ok.contains("manifest 校验通过"))

        val broken = store.write("com.mobius.reading", PluginDraftStore.PART_MANIFEST, "不是 JSON", append = false)
        assertTrue(broken.contains("不是合法 JSON"))
    }

    @Test
    fun `edit replaces one hit and refuses ambiguous text`() = runBlocking {
        val store = store()
        store.write("com.mobius.new", PluginDraftStore.PART_HTML, "aa", append = false)

        val ambiguous = store.edit("com.mobius.new", PluginDraftStore.PART_HTML, "a", "b", all = false)
        assertTrue(ambiguous.contains("出现了 2 次"))

        val all = store.edit("com.mobius.new", PluginDraftStore.PART_HTML, "a", "b", all = true)
        assertTrue(all.contains("换了 2 处"))
        assertEquals("bb", store.read("com.mobius.new", PluginDraftStore.PART_HTML, 0, 0))

        val missing = store.edit("com.mobius.new", PluginDraftStore.PART_HTML, "找不到", "x", all = false)
        assertTrue(missing.contains("没找到"))
    }

    @Test
    fun `publish is blocked until the current draft has passed a test`() = runBlocking {
        val store = store()
        install("com.mobius.reading")
        store.loadInstalled("com.mobius.reading")

        assertNotNull(
            PluginDraftStore.publishBlocker(
                store.lastTest("com.mobius.reading"),
                store.fingerprint("com.mobius.reading")
            )
        )

        val fingerprint = store.fingerprint("com.mobius.reading")
        store.saveTest("com.mobius.reading", fingerprint, passed = true, report = "通过")
        assertNull(
            PluginDraftStore.publishBlocker(
                store.lastTest("com.mobius.reading"),
                store.fingerprint("com.mobius.reading")
            )
        )

        // 测过之后又改了一处 → 指纹变了，闸门重新关上
        store.edit("com.mobius.reading", PluginDraftStore.PART_HTML, "第一段", "改过的一段", all = false)
        assertNotNull(
            PluginDraftStore.publishBlocker(
                store.lastTest("com.mobius.reading"),
                store.fingerprint("com.mobius.reading")
            )
        )
    }

    @Test
    fun `discard throws the draft away`() = runBlocking {
        val store = store()
        store.write("com.mobius.new", PluginDraftStore.PART_HTML, "内容", append = false)
        assertTrue(store.exists("com.mobius.new"))

        store.discard("com.mobius.new")
        assertFalse(store.exists("com.mobius.new"))
    }

    @Test
    fun `list reports every draft and its test state`() = runBlocking {
        val store = store()
        store.write("com.mobius.new", PluginDraftStore.PART_HTML, "内容", append = false)
        val listed = store.list()
        assertTrue(listed.contains("com.mobius.new"))
        assertTrue(listed.contains("还没测"))
    }
}
