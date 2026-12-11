package com.mobius.agent.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mobius.agent.plugin.PluginDraftStore
import com.mobius.agent.plugin.PluginInstaller
import com.mobius.agent.plugin.PluginRegistry
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import javax.inject.Inject

/**
 * 在设备上真跑「改已装插件」的闭环：说明书 → 更新会话 → 落盘 → 测试 → 推送 → 才允许汇报。
 *
 * 不经过模型：直接调 agent 用的那套工具，所以每一条闸门都是真的在设备上生效。
 */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class PluginUpdateFlowTest {

    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Inject lateinit var tools: PluginAgentTools

    @Inject lateinit var installer: PluginInstaller

    @Inject lateinit var registry: PluginRegistry

    @Inject lateinit var drafts: PluginDraftStore

    private val id = "com.mobius.flowtest"

    private val manifest = """
        {"id":"com.mobius.flowtest","name":"闭环测试","version":"1.0.0","description":"仪器测试用","theme":"sky",
         "slots":[{"slot":"workspace.entry","label":"闭环测试","order":90,
                   "summaryFrom":{"collection":"records","field":"value","sortBy":"at"},
                   "summaryTemplate":"{{latest}}（共 {{count}} 条）"},
                  {"slot":"workspace.page","entry":"ui/index.html","title":"闭环测试"}],
         "capabilities":["storage"],
         "queries":["storage.list","storage.put"],
         "tools":[]}
    """.trimIndent()

    private val page = """
        <!doctype html><html lang="zh"><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width,initial-scale=1">
        <style>
        body{margin:0;padding:16px;background:var(--df-bg,#fff);color:var(--df-text,#222);font-family:-apple-system,'PingFang SC',sans-serif}
        .card{background:var(--df-surface,#fbfcfd);border:1px solid color-mix(in srgb,var(--df-text,#222) 9%,transparent);border-radius:20px;padding:16px}
        .row{display:flex;gap:8px;margin-top:12px}
        input{flex:1;min-height:44px;box-sizing:border-box;border:1px solid color-mix(in srgb,var(--df-text,#222) 9%,transparent);border-radius:12px;padding:0 12px;font:inherit}
        button{min-height:44px;border:0;border-radius:12px;background:var(--df-primary,#356D9C);color:var(--df-on-primary,#fff);padding:0 18px;font:inherit}
        #list{line-height:1.9;color:var(--df-text-secondary,#6B7A8B)}
        </style></head><body>
        <div class="card">
          <div id="list">第一段</div>
          <div class="row"><input id="value" inputmode="decimal" placeholder="记一笔"><button onclick="save()">保存</button></div>
        </div>
        <script>
        var C = 'records';
        function parse(text){ try { return JSON.parse(text) } catch(e){ return {} } }
        function items(){ return (parse(Mobius.query('storage.list', {collection:C})).items || []).filter(function(d){ return !d.deleted }); }
        function load(){ var all = items(); document.getElementById('list').textContent = all.length ? all.map(function(d){ return d.value }).join(' · ') : '还没有记录'; }
        function save(){
          var input = document.getElementById('value');
          var value = Number(input.value);
          if(!value) return;
          Mobius.mutate('storage.put', {collection:C, doc:{value:value, at:Date.now()}});
          input.value = '';
          load();
          Mobius.setSummary(value + '（共 ' + items().length + ' 条）');
          Mobius.emit('flowtest.added', {value:value});
        }
        window.__dfOnChange = function(){ load(); };
        load();
        </script></body></html>
    """.trimIndent()

    @Before
    fun setUp() {
        hiltRule.inject()
        runBlocking {
            drafts.discard(id)
            installer.delete(id)
            val result = installer.install(manifest, page)
            assertTrue("预置测试插件要装得上：$result", result is PluginInstaller.Result.Ok)
        }
    }

    @After
    fun tearDown() {
        // 注入没成功时不要在这里再炸一次，把 @Before 的真实异常露出来
        if (!::drafts.isInitialized || !::installer.isInitialized) return
        runBlocking {
            drafts.discard(id)
            installer.delete(id)
        }
    }

    private suspend fun call(
        session: PluginBuildSession,
        name: String,
        args: JSONObject = JSONObject()
    ): String {
        val tool = tools.tools(session).first { it.name == name }
        return tool.executor(args)
    }

    private fun args(vararg pairs: Pair<String, Any>): JSONObject {
        val json = JSONObject()
        pairs.forEach { (key, value) -> json.put(key, value) }
        return json
    }

    @Test
    fun update_session_needs_the_manual_first() = runBlocking {
        val session = PluginBuildSession()
        val refused = call(session, PluginAgentTools.TOOL_PLUGIN_UPDATE, args("id" to id))
        assertTrue("没读说明书不该给代码：$refused", refused.contains("说明书"))
    }

    @Test
    fun installed_plugin_draft_needs_an_update_session() = runBlocking {
        val session = PluginBuildSession()
        val blocked = call(
            session,
            PluginAgentTools.TOOL_DRAFT_WRITE,
            args("id" to id, "part" to "html", "content" to "x")
        )
        assertTrue("没开更新会话不该能动已装插件：$blocked", blocked.contains("更新会话"))
    }

    @Test
    fun update_session_loads_the_full_code() = runBlocking {
        val session = PluginBuildSession()
        call(session, PluginAgentTools.TOOL_UPDATE_SKILL)
        val opened = call(session, PluginAgentTools.TOOL_PLUGIN_UPDATE, args("id" to id))
        assertTrue(opened.contains("更新会话已打开"))

        val html = call(session, PluginAgentTools.TOOL_DRAFT_READ, args("id" to id, "part" to "html"))
        assertEquals("草稿里要是完整代码", page, html)
        val manifestText = call(session, PluginAgentTools.TOOL_DRAFT_READ, args("id" to id, "part" to "manifest"))
        assertEquals(manifest, manifestText)
    }

    @Test
    fun writing_needs_the_visualization_skill() = runBlocking {
        val session = PluginBuildSession()
        call(session, PluginAgentTools.TOOL_UPDATE_SKILL)
        call(session, PluginAgentTools.TOOL_PLUGIN_UPDATE, args("id" to id))

        val blocked = call(
            session,
            PluginAgentTools.TOOL_DRAFT_EDIT,
            args("id" to id, "part" to "html", "find" to "第一段", "replace" to "改过的一段")
        )
        assertTrue("没读 plugin.skill 不该动手写：$blocked", blocked.contains("plugin.skill"))

        call(session, PluginAgentTools.TOOL_PLUGIN_SKILL)
        val ok = call(
            session,
            PluginAgentTools.TOOL_DRAFT_EDIT,
            args("id" to id, "part" to "html", "find" to "第一段", "replace" to "改过的一段")
        )
        assertTrue(ok.contains("改好了"))
    }

    @Test
    fun report_is_blocked_until_the_draft_is_tested_and_published() = runBlocking {
        val session = PluginBuildSession()
        call(session, PluginAgentTools.TOOL_UPDATE_SKILL)
        call(session, PluginAgentTools.TOOL_PLUGIN_SKILL)
        call(session, PluginAgentTools.TOOL_PLUGIN_UPDATE, args("id" to id))
        call(
            session,
            PluginAgentTools.TOOL_DRAFT_EDIT,
            args("id" to id, "part" to "html", "find" to "第一段", "replace" to "改过的一段")
        )

        assertNotNull("没测过不该能汇报", tools.reportBlocker(session))

        val report = call(session, PluginAgentTools.TOOL_DRAFT_TEST, args("id" to id))
        assertTrue("测试要通过：$report", report.contains("测试通过"))

        assertNotNull("测过没推送不该能汇报", tools.reportBlocker(session))

        val published = call(session, PluginAgentTools.TOOL_DRAFT_PUBLISH, args("id" to id))
        assertTrue("推送要成功：$published", published.contains("装好了"))

        assertNull("推送完才能汇报", tools.reportBlocker(session))
        assertEquals("改已装插件版本号要自动进位", "1.0.1", registry.manifestOf(id)?.version)
    }

    @Test
    fun discarding_the_draft_releases_the_report_gate() = runBlocking {
        val session = PluginBuildSession()
        call(session, PluginAgentTools.TOOL_UPDATE_SKILL)
        call(session, PluginAgentTools.TOOL_PLUGIN_UPDATE, args("id" to id))
        assertNotNull(tools.reportBlocker(session))

        call(session, PluginAgentTools.TOOL_DRAFT_DISCARD, args("id" to id))
        assertNull("草稿扔掉后不该再拦汇报", tools.reportBlocker(session))
    }
}
