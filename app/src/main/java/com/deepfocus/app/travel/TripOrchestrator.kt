package com.deepfocus.app.travel

import android.content.Context
import android.util.Log
import com.deepfocus.app.ai.AiConfigStore
import com.deepfocus.app.ai.FishBrain
import com.deepfocus.app.ai.ImageGenClient
import com.deepfocus.app.ai.ImageGenConfigStore
import com.deepfocus.app.ai.TravelDestination
import com.deepfocus.app.ai.TravelWorkflow
import com.deepfocus.app.data.FishOutfitStore
import com.deepfocus.app.data.local.dao.FocusTripDao
import com.deepfocus.app.data.local.dao.TravelJournalDao
import com.deepfocus.app.data.local.entity.FocusTripEntity
import com.deepfocus.app.data.local.entity.TravelJournalEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 一趟赛博旅游的编排器
 *
 * 只干一件事：把「状态机 + 临时目录 + 交付」管好。
 * 文案怎么写、图怎么画都交给 [TravelWorkflow] / [ImageGenClient]。
 *
 * ## 为什么产物先写临时目录
 *
 * 「中止即作废」不靠删 —— 靠**不落库**。
 * 筹备产物全在 `filesDir/trip_staging/{tripId}/`，
 * 到点才 commit 进数据库和正式图片目录；提前结束只要删一个目录。
 *
 * ## 状态怎么算
 *
 * 不存「起飞 / 筹备 / 交付」三个时间点，
 * 全部由 `startedAt + plannedMinutes` 现算 —— 少三个字段，
 * 也就没有「存的值和算的值对不上」这类 bug。
 */
@Singleton
class TripOrchestrator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val focusTripDao: FocusTripDao,
    private val travelJournalDao: TravelJournalDao,
    private val travelWorkflow: TravelWorkflow,
    private val outfitStore: FishOutfitStore,
    private val fishBrain: FishBrain,
    private val imageGenConfigStore: ImageGenConfigStore,
    private val imageGenClient: ImageGenClient,
    private val aiConfigStore: AiConfigStore
) {

    companion object {
        private const val TAG = "TripOrchestrator"

        /** 起飞门槛：满 15 分钟才显示「在去 X 的路上」 */
        const val TAKEOFF_MINUTES = 15

        /** 交付前多久开始筹备（对用户不可见） */
        const val PREPARE_LEAD_MINUTES = 5

        private const val STAGING_ROOT = "trip_staging"
        private const val FILE_PLOT = "plot.json"
        private const val FILE_REACTION = "reaction.json"
        private const val FILE_DIARY = "diary.json"
        private const val FILE_IMAGE = "image.jpg"
        private const val FILE_IMAGE_PROMPT = "image_prompt.txt"
        private const val FILE_PREPARE_FAILED = "prepare_failed"
    }

    /** 开始一趟：先落一行 NOT_STARTED */
    suspend fun begin(
        sessionId: Long,
        destination: String,
        source: String,
        plannedMinutes: Int,
        startedAt: Long
    ): FocusTripEntity {
        val trip = FocusTripEntity(
            sessionId = sessionId,
            destination = destination,
            destinationSource = source,
            plannedMinutes = plannedMinutes,
            startedAt = startedAt,
            state = FocusTripEntity.STATE_NOT_STARTED,
            createdAt = System.currentTimeMillis()
        )
        val id = focusTripDao.insert(trip)
        return trip.copy(id = id)
    }

    /** 按会话取这一趟 */
    suspend fun load(sessionId: Long): FocusTripEntity? = focusTripDao.getBySession(sessionId)

    // ── 时间推算 ──

    fun deliverAt(trip: FocusTripEntity): Long =
        trip.startedAt + trip.plannedMinutes * 60_000L

    fun prepareAt(trip: FocusTripEntity): Long =
        deliverAt(trip) - PREPARE_LEAD_MINUTES * 60_000L

    fun takeoffAt(trip: FocusTripEntity): Long =
        trip.startedAt + TAKEOFF_MINUTES * 60_000L

    fun remainingMillis(trip: FocusTripEntity, now: Long = System.currentTimeMillis()): Long =
        (deliverAt(trip) - now).coerceAtLeast(0L)

    /**
     * 当前阶段
     *
     * 注意：筹备期对用户**不可见** —— 返回 PREPARING 只是给编排用，
     * UI 那边在途和筹备都显示「在去 X 的路上」。
     */
    fun phaseAt(trip: FocusTripEntity, now: Long = System.currentTimeMillis()): String = when {
        now >= deliverAt(trip) -> FocusTripEntity.STATE_DELIVERED
        now >= prepareAt(trip) -> FocusTripEntity.STATE_PREPARING
        now >= takeoffAt(trip) -> FocusTripEntity.STATE_IN_FLIGHT
        else -> FocusTripEntity.STATE_NOT_STARTED
    }

    /** 在途进度：15 分钟 → 交付前 5 分钟，映射成 0 → 1 */
    fun inFlightProgress(trip: FocusTripEntity, now: Long = System.currentTimeMillis()): Float {
        val from = takeoffAt(trip)
        val to = prepareAt(trip)
        if (to <= from) return 1f
        return ((now - from).toFloat() / (to - from).toFloat()).coerceIn(0f, 1f)
    }

    // ── 筹备 ──

    /**
     * 到点筹备一次
     *
     * 产物写 `trip_staging/{tripId}/`。已经筹备过（日记文件在）就直接返回。
     * 失败会写一个 `prepare_failed` 标记 —— 交付时走规则文案，不反复重试烧 token。
     *
     * @return 本次是否真的跑了模型
     */
    suspend fun prepareIfNeeded(trip: FocusTripEntity): Boolean = withContext(Dispatchers.IO) {
        if (trip.state == FocusTripEntity.STATE_DELIVERED) return@withContext false
        // 没配聊天 AI：本趟不旅行（交付时也不会硬编故事）
        if (!aiConfigStore.config.value.isValid) return@withContext false

        val dir = stagingDir(trip.id)
        if (File(dir, FILE_DIARY).exists()) return@withContext false
        if (File(dir, FILE_PREPARE_FAILED).exists()) return@withContext false

        val outfit = outfitStore.current()
        val persona = fishBrain.getPersona().let { "${it.name}，${it.traits.take(80)}" }

        val prepared = try {
            travelWorkflow.prepare(
                destination = TravelDestination(name = trip.destination, reason = ""),
                outfit = outfit,
                persona = persona
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "筹备失败，交付时走规则文案：${e.message}")
            runCatching {
                dir.mkdirs()
                File(dir, FILE_PREPARE_FAILED).writeText(e.message.orEmpty())
            }
            return@withContext false
        }

        dir.mkdirs()

        val plotJson = JSONObject()
            .put("event", prepared.plot.event)
            .put("people", prepared.plot.people)
            .put("moodHint", prepared.plot.moodHint)
            .put("photoIdea", prepared.plot.photoIdea)
        File(dir, FILE_PLOT).writeText(plotJson.toString())

        File(dir, FILE_REACTION).writeText(
            JSONObject().put("reaction", prepared.reaction).toString()
        )
        File(dir, FILE_DIARY).writeText(
            JSONObject()
                .put("title", prepared.diary.title)
                .put("content", prepared.diary.content)
                .put("mood", prepared.diary.mood)
                .toString()
        )

        focusTripDao.updateState(trip.id, FocusTripEntity.STATE_PREPARING)

        // 有生图 key 才画 —— 没 key 时连 prompt 都不生成，省 token 也不留无用产物
        paintIfPossible(dir, trip.destination, prepared.plot.photoIdea, outfit.displayName, outfit.referenceAssetPath)

        true
    }

    private suspend fun paintIfPossible(
        dir: File,
        destination: String,
        photoIdea: String,
        outfitName: String,
        referenceAssetPath: String
    ) {
        val config = imageGenConfigStore.config.value
        if (!config.isValid || !config.enabled) return

        try {
            val prompt = buildPhotoPrompt(destination, photoIdea, outfitName)
            val reference = imageGenClient.readAssetBytes(referenceAssetPath)
            val mime = if (referenceAssetPath.endsWith(".png")) "image/png" else "image/jpeg"
            val bytes = imageGenClient.generate(
                config = config,
                prompt = prompt,
                referenceImage = reference,
                referenceMime = mime,
                aspectRatio = "3:4",
                area = "1K"
            )
            File(dir, FILE_IMAGE).writeBytes(bytes)
            File(dir, FILE_IMAGE_PROMPT).writeText(prompt)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // 图失败只影响图 —— 文字照常交付，不补、不留按钮
            Log.w(TAG, "生图失败，这趟只交付文字：${e.message}")
        }
    }

    /**
     * 交付（幂等）
     *
     * 到点后调用：把 staging 产物 commit 进游历本，reaction 推给聊天上下文。
     * 已经交付过就返回 null，不会重复写。
     */
    suspend fun commitIfDue(trip: FocusTripEntity): TravelJournalEntity? = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        if (now < deliverAt(trip)) return@withContext null

        val fresh = focusTripDao.getById(trip.id) ?: return@withContext null
        // 已经交付过：把那张日记找回来（进程重启后重新展示），不重复生成
        if (fresh.state == FocusTripEntity.STATE_DELIVERED) {
            return@withContext travelJournalDao.findDeliveredAfter(
                destination = fresh.destination,
                since = fresh.startedAt
            )
        }

        val dir = stagingDir(fresh.id)
        // 筹备被进程中断 / 刚才失败：这里补一次（失败会落标记，走规则文案）
        if (!File(dir, FILE_DIARY).exists()) {
            prepareIfNeeded(fresh)
        }

        val diary = readJson(dir, FILE_DIARY)
        val plot = readJson(dir, FILE_PLOT)
        val reaction = readJson(dir, FILE_REACTION)?.optString("reaction").orEmpty()

        val content = diary?.optString("content").orEmpty()
            .ifBlank { "去了${fresh.destination}，那边天气不错，走了一圈就回来了。" }
        val title = diary?.optString("title").orEmpty().ifBlank { fresh.destination }
        val mood = diary?.optString("mood").orEmpty().ifBlank { "还不错" }
        val photoIdea = plot?.optString("photoIdea").orEmpty().ifBlank { null }

        val outfit = outfitStore.current()
        val journal = TravelJournalEntity(
            title = title,
            destination = fresh.destination,
            content = content,
            mood = mood,
            outfitId = outfit.id,
            photoIdea = photoIdea
        )
        val journalId = travelJournalDao.insert(journal)

        // 图片从 staging 搬到正式目录
        var imagePath: String? = null
        val stagedImage = File(dir, FILE_IMAGE)
        if (stagedImage.exists()) {
            runCatching {
                val imageDir = File(context.filesDir, "travel_images")
                if (!imageDir.exists()) imageDir.mkdirs()
                val target = File(imageDir, "travel_${journalId}_${System.currentTimeMillis()}.jpg")
                stagedImage.copyTo(target, overwrite = true)
                imagePath = target.absolutePath
                val prompt = File(dir, FILE_IMAGE_PROMPT)
                    .takeIf { it.exists() }?.readText().orEmpty()
                travelJournalDao.updateImage(journalId, target.absolutePath, prompt)
            }.onFailure { Log.w(TAG, "图片落库失败：${it.message}") }
        }

        focusTripDao.markDelivered(
            id = fresh.id,
            plotJson = plot?.toString(),
            reactionJson = readJson(dir, FILE_REACTION)?.toString(),
            storyJson = diary?.toString() ?: JSONObject().put("content", content).toString(),
            imagePath = imagePath
        )

        // 交付后把完整的 reaction 推进上下文 —— 追问「那边冷不冷」时她带着这份反应继续聊。
        // 日记正文不进上下文：它短，界面上已经看过了，再塞一遍是浪费。
        if (reaction.isNotBlank()) {
            fishBrain.pushEvent(
                "你刚出门旅行回来——你去了${fresh.destination}。你当时的反应：$reaction",
                "TRAVEL"
            )
        }

        deleteRecursively(dir)

        journal.copy(id = journalId, imagePath = imagePath)
    }

    /** 中止：删临时目录 + 删行，不留痕 */
    suspend fun abort(trip: FocusTripEntity) = withContext(Dispatchers.IO) {
        deleteRecursively(stagingDir(trip.id))
        focusTripDao.deleteById(trip.id)
    }

    /**
     * 清理孤儿临时目录
     *
     * 进程被杀时 staging 可能留下，但如果对应的行程行还在，
     * 那是**可恢复的筹备**，不能删 —— 只删「连行都没有了」的目录。
     */
    suspend fun cleanupOrphanStaging() = withContext(Dispatchers.IO) {
        val root = File(context.filesDir, STAGING_ROOT)
        val dirs = root.listFiles() ?: return@withContext
        dirs.forEach { dir ->
            val tripId = dir.name.toLongOrNull()
            val alive = tripId != null && focusTripDao.getById(tripId) != null
            if (!alive) deleteRecursively(dir)
        }
    }

    /** 临时目录（测试 / 排查用） */
    fun stagingDir(tripId: Long): File =
        File(File(context.filesDir, STAGING_ROOT), tripId.toString())

    private fun readJson(dir: File, name: String): JSONObject? {
        val file = File(dir, name)
        if (!file.exists()) return null
        return runCatching { JSONObject(file.readText()) }.getOrNull()
    }

    private fun deleteRecursively(dir: File) {
        runCatching { if (dir.exists()) dir.deleteRecursively() }
    }

    /**
     * 生图提示词
     *
     * 和游历本里「画一张」用的是同一套要求：画风跟参考图一致、
     * 场景有当地特色、形式（自拍 / 他拍 / 漫画）由她自己挑。
     */
    private fun buildPhotoPrompt(
        destination: String,
        photoIdea: String,
        outfitName: String
    ): String {
        val ideaLine = if (photoIdea.isNotBlank()) {
            "它自己在旅行时想好的这一秒是：「$photoIdea」——照它想的那样画。"
        } else {
            "这一秒具体拍什么由你决定。"
        }
        return """
【人物】
人物完全以参考图为准：参考图里是什么画风，画面里就是什么画风；
长相、发型、服饰、配色也都照着参考图来，不要重新设计角色，不要改动任何设定。
它穿着$outfitName。

【不要混搭】
整张图要是同一种画风。不能人物是参考图那种画风、背景却换成另一种
（比如人物是插画、背景却是写实照片质感，或者反过来）——
这种半拼半凑最容易出恐怖谷，看着就是不对劲。
背景、光线、景深都跟着人物的画风走。

【场景】
它正在${destination}旅行，画面里要有当地特色。$ideaLine
场景怎么搭、镜头怎么取、光线怎么打，你自己发挥，只要跟人物的画风搭得上就行。

【形式】
画面形式由它自己挑一种最合适的：自拍、别人帮它拍、或者画成漫画分镜。
哪种最贴切就选哪种，不用有偏好。
""".trimIndent()
    }
}
