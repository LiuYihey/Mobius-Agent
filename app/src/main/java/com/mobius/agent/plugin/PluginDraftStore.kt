package com.mobius.agent.plugin

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 插件草稿区
 *
 * agent 写插件不再「一次性生成整页再安装」，而是：
 * 落盘（写/追加）→ 查看 → 局部改 → 测试 → 推送。
 * 草稿就是磁盘上的一对文件（manifest.json + ui/index.html），
 * 每一轮都能读回来、改一处、再测一次 —— 写错了不会把工作区搞坏。
 *
 * 目录：`filesDir/plugins/_drafts/{id}/`，和已装插件的 `plugins/{id}/` 分开。
 */
@Singleton
class PluginDraftStore @Inject constructor(
    private val locations: PluginLocations
) {

    companion object {
        val ID_PATTERN = Regex("^[a-z0-9]+(\\.[a-z0-9_-]+)+$")

        const val PART_MANIFEST = "manifest"
        const val PART_HTML = "html"

        /**
         * 推送闸门：测试没跑、测过之后又改过、上次没过 —— 都拒绝。
         *
         * @return null = 可以推送；否则是一句给 agent 的拒绝原因
         */
        fun publishBlocker(test: TestRecord?, currentFingerprint: String): String? = when {
            test == null -> "还没测过，先 plugin.draft.test。"
            test.fingerprint != currentFingerprint -> "测过之后草稿又改过，重新 plugin.draft.test 再推送。"
            !test.passed -> "上次测试没过，改完再测。"
            else -> null
        }
    }

    data class Snapshot(val id: String, val manifestJson: String, val html: String)

    data class TestRecord(
        val fingerprint: String,
        val passed: Boolean,
        val report: String,
        val at: Long
    )

    fun draftsDir(): File = File(locations.pluginsDir(), "_drafts")

    fun dirOf(id: String): File = File(draftsDir(), id)

    private fun manifestFile(id: String): File = File(dirOf(id), "manifest.json")

    private fun htmlFile(id: String): File = File(dirOf(id), "ui/index.html")

    private fun testFile(id: String): File = File(dirOf(id), "test.json")

    fun isValidId(id: String): Boolean = ID_PATTERN.matches(id)

    private fun fileOf(id: String, part: String): File? = when (part) {
        PART_MANIFEST -> manifestFile(id)
        PART_HTML -> htmlFile(id)
        else -> null
    }

    /**
     * 打开更新会话：把已装插件的**完整代码**整份读进草稿。
     *
     * 这是唯一一条能把已装插件源码读进草稿的路。
     */
    suspend fun loadInstalled(id: String): String = withContext(Dispatchers.IO) {
        if (!isValidId(id)) return@withContext "插件 id 要是反向域名，例如 com.mobius.sleep"
        val installed = locations.dirOf(id)
        val manifest = File(installed, "manifest.json")
        val html = File(installed, "ui/index.html")
        if (!manifest.exists() || !html.exists()) {
            return@withContext "工作区里没有这个插件的完整代码。"
        }

        dirOf(id).mkdirs()
        File(dirOf(id), "ui").mkdirs()
        manifestFile(id).writeText(manifest.readText())
        htmlFile(id).writeText(html.readText())

        val page = htmlFile(id).readText()
        val parsed = PluginManifests.parse(manifestFile(id).readText())
        buildString {
            appendLine("更新会话已打开：$id 的完整代码已经读进草稿。")
            parsed?.let {
                appendLine(
                    "manifest：${it.name} v${it.version}｜槽位 ${it.slots.joinToString(",") { slot -> slot.slot }}" +
                        "｜能力 ${it.capabilities.joinToString(",")}" +
                        "｜queries ${it.queries.joinToString(",")}" +
                        "｜工具 ${it.tools.joinToString(",") { tool -> tool.name }}"
                )
            }
            appendLine("页面：${page.length} 字符、${page.count { it == '\n' } + 1} 行。")
            append("先用 plugin.draft.read 把 manifest 和页面读完，看清楚结构再改。")
        }
    }

    /** 草稿区里这个 id 是不是还有东西 */
    suspend fun exists(id: String): Boolean = withContext(Dispatchers.IO) {
        dirOf(id).exists()
    }

    /** 把草稿扔掉（改到一半不想改了） */
    suspend fun discard(id: String): String = withContext(Dispatchers.IO) {
        if (!isValidId(id)) return@withContext "插件 id 要是反向域名，例如 com.mobius.sleep"
        if (!dirOf(id).exists()) return@withContext "没有这个草稿：$id"
        dirOf(id).deleteRecursively()
        "草稿 $id 已经扔掉了。"
    }

    /** 落盘：整份覆盖或追加一段。 */
    suspend fun write(id: String, part: String, content: String, append: Boolean): String =
        withContext(Dispatchers.IO) {
            if (!isValidId(id)) return@withContext "插件 id 要是反向域名，例如 com.mobius.sleep"
            val file = fileOf(id, part) ?: return@withContext "part 只能是 manifest 或 html"
            if (content.isEmpty() && !append) return@withContext "content 是空的"
            file.parentFile?.mkdirs()
            if (append && file.exists()) {
                file.appendText(content)
            } else {
                file.writeText(content)
            }
            val text = file.readText()
            buildString {
                append(if (append) "已追加到" else "已写入")
                append(" $part：现在共 ${text.length} 字符、${text.count { it == '\n' } + 1} 行。")
                if (part == PART_MANIFEST) {
                    val manifest = PluginManifests.parse(text)
                    append(
                        when {
                            manifest == null -> "\n⚠ 这不是合法 JSON，先改对再往下写。"
                            PluginManifests.validate(manifest) != null ->
                                "\n⚠ ${PluginManifests.validate(manifest)}"
                            else -> "\nmanifest 校验通过：${manifest.id} v${manifest.version}"
                        }
                    )
                }
            }
        }

    /** 查看已落盘的内容；offset / length 用来分段看，不给就整份。 */
    suspend fun read(id: String, part: String, offset: Int, length: Int): String =
        withContext(Dispatchers.IO) {
            if (!isValidId(id)) return@withContext "插件 id 要是反向域名，例如 com.mobius.sleep"
            val file = fileOf(id, part) ?: return@withContext "part 只能是 manifest 或 html"
            if (!file.exists()) return@withContext "草稿里还没有 $part，先 plugin.draft.write 写它。"
            val text = file.readText()
            if (offset <= 0 && length <= 0) return@withContext text
            val start = offset.coerceIn(0, text.length)
            val end = if (length <= 0) text.length else (start + length).coerceAtMost(text.length)
            "（$part 第 $start–$end 字符，共 ${text.length}）\n" + text.substring(start, end)
        }

    /** 局部改：把 find 换成 replace。find 必须命中，命中多处时要更长的上下文或 all=true。 */
    suspend fun edit(id: String, part: String, find: String, replace: String, all: Boolean): String =
        withContext(Dispatchers.IO) {
            if (!isValidId(id)) return@withContext "插件 id 要是反向域名，例如 com.mobius.sleep"
            val file = fileOf(id, part) ?: return@withContext "part 只能是 manifest 或 html"
            if (!file.exists()) return@withContext "草稿里还没有 $part，先 plugin.draft.write 写它。"
            if (find.isEmpty()) return@withContext "find 是空的"

            val text = file.readText()
            var hits = 0
            var index = text.indexOf(find)
            while (index >= 0) {
                hits++
                index = text.indexOf(find, index + find.length)
            }
            if (hits == 0) return@withContext "没找到这段文字，先 plugin.draft.read 看一眼现在写的是什么。"
            if (hits > 1 && !all) {
                return@withContext "这段文字出现了 $hits 次，给一段更长的上下文，或者传 all=true 全部替换。"
            }
            val updated = if (all) text.replace(find, replace) else text.replaceFirst(find, replace)
            file.writeText(updated)
            "改好了：$part 换了 $hits 处，现在共 ${updated.length} 字符。"
        }

    /** 有哪些草稿、各写了多少、测过没有。 */
    suspend fun list(): String = withContext(Dispatchers.IO) {
        val root = draftsDir()
        val dirs = root.listFiles()?.filter { it.isDirectory }.orEmpty()
        if (dirs.isEmpty()) return@withContext "草稿区是空的。"
        dirs.joinToString("\n") { dir ->
            val id = dir.name
            val manifest = manifestFile(id)
            val html = htmlFile(id)
            val test = readTest(id)
            val status = when {
                test == null -> "还没测"
                !test.passed -> "上次测试没过"
                test.fingerprint != fingerprintOf(id) -> "测过之后又改过，要重测"
                else -> "测试通过，可以推送"
            }
            "$id｜manifest ${manifest.length()} 字节｜html ${html.length()} 字节｜$status"
        }
    }

    /** 草稿当前内容（两个 part 都在才返回）。 */
    suspend fun snapshot(id: String): Snapshot? = withContext(Dispatchers.IO) {
        if (!isValidId(id)) return@withContext null
        val manifest = manifestFile(id)
        val html = htmlFile(id)
        if (!manifest.exists() || !html.exists()) return@withContext null
        Snapshot(id, manifest.readText(), html.readText())
    }

    /** 内容指纹：测试记录和推送对得上才算「测过的是现在这一版」。 */
    suspend fun fingerprint(id: String): String = withContext(Dispatchers.IO) {
        fingerprintOf(id)
    }

    private fun fingerprintOf(id: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        manifestFile(id).takeIf { it.exists() }?.let { digest.update(it.readBytes()) }
        htmlFile(id).takeIf { it.exists() }?.let { digest.update(it.readBytes()) }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    suspend fun saveTest(id: String, fingerprint: String, passed: Boolean, report: String) =
        withContext(Dispatchers.IO) {
            val file = testFile(id)
            file.parentFile?.mkdirs()
            file.writeText(
                JSONObject()
                    .put("fingerprint", fingerprint)
                    .put("passed", passed)
                    .put("report", report)
                    .put("at", System.currentTimeMillis())
                    .toString()
            )
        }

    suspend fun lastTest(id: String): TestRecord? = withContext(Dispatchers.IO) {
        readTest(id)
    }

    private fun readTest(id: String): TestRecord? {
        val file = testFile(id)
        if (!file.exists()) return null
        return runCatching {
            val json = JSONObject(file.readText())
            TestRecord(
                fingerprint = json.optString("fingerprint"),
                passed = json.optBoolean("passed"),
                report = json.optString("report"),
                at = json.optLong("at")
            )
        }.getOrNull()
    }

    /** 推送成功后清掉草稿 —— 工作区里已经是这一版了。 */
    suspend fun clear(id: String) = withContext(Dispatchers.IO) {
        dirOf(id).deleteRecursively()
        Unit
    }
}
