package com.mobius.agent.travel

import android.content.Context
import android.util.Log
import androidx.room.withTransaction
import com.mobius.agent.ai.AiConfigStore
import com.mobius.agent.ai.FishBrain
import com.mobius.agent.ai.ImageGenClient
import com.mobius.agent.ai.ImageGenConfigStore
import com.mobius.agent.ai.TravelDestination
import com.mobius.agent.ai.TravelWorkflow
import com.mobius.agent.data.FishOutfitStore
import com.mobius.agent.data.local.AppDatabase
import com.mobius.agent.data.local.dao.FocusTripDao
import com.mobius.agent.data.local.dao.TravelJournalDao
import com.mobius.agent.data.local.entity.FocusTripEntity
import com.mobius.agent.data.local.entity.TravelJournalEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    private val db: AppDatabase,
    private val focusTripDao: FocusTripDao,
    private val travelJournalDao: TravelJournalDao,
    private val travelWorkflow: TravelWorkflow,
    private val outfitStore: FishOutfitStore,
    private val fishBrain: FishBrain,
    private val imageGenConfigStore: ImageGenConfigStore,
    private val imageGenClient: ImageGenClient,
    private val aiConfigStore: AiConfigStore
) {
    /** 同一进程内只允许一趟筹备（到点交付会等待正在进行的筹备）。 */
    private val prepareMutex = Mutex()

    companion object {
        private const val TAG = "TripOrchestrator"

        /** 所有档位都立即进入旅途；不再有 15 分钟起飞门槛。 */
        const val TAKEOFF_MINUTES = 0

        /** 交付前 10 分钟开始筹备故事、日记与生图。 */
        const val PREPARE_LEAD_MINUTES = 10

        private const val STAGING_ROOT = "trip_staging"
        private const val FILE_PLOT = "plot.json"
        private const val FILE_REACTION = "reaction.json"
        private const val FILE_DIARY = "diary.json"
        private const val FILE_IMAGE = "image.jpg"
        private const val FILE_IMAGE_PROMPT = "image_prompt.txt"
        private const val FILE_PREPARE_FAILED = "prepare_failed"

        /** 「正文为空」失败时留下的重试标记：存在 = 还允许再筹备一次 */
        private const val FILE_PREPARE_RETRY = "prepare_retry"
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

    /** 在途进度：出发 → 交付前 10 分钟，映射成 0 → 1 */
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
     * 产物写 `trip_staging/{tripId}/`。已经有**正文非空**的日记就直接返回。
     * 失败会写一个 `prepare_failed` 标记 —— 交付时走规则文案，不反复重试烧 token。
     *
     * 「日记正文为空」是唯一例外：**不写** `diary.json`（写了就会被当成「筹备过」，
     * 交付页永远转圈），改写 `prepare_failed` 并留一次重试机会。
     *
     * @return 本次是否真的跑了模型
     */
    suspend fun prepareIfNeeded(trip: FocusTripEntity): Boolean = prepareMutex.withLock {
        withContext(Dispatchers.IO) {
        if (trip.state == FocusTripEntity.STATE_DELIVERED) return@withContext false
        // 没配聊天 AI：本趟不旅行（交付时也不会硬编故事）
        if (!aiConfigStore.config.value.isValid) return@withContext false

        val dir = stagingDir(trip.id)
        // 空日记不算筹备过：必须正文非空才算
        if (readJson(dir, FILE_DIARY)?.optString("content").orEmpty().trim().isNotBlank()) {
            return@withContext false
        }
        val failureMarker = File(dir, FILE_PREPARE_FAILED)
        val retryMarker = File(dir, FILE_PREPARE_RETRY)
        val firstAttempt = !failureMarker.exists()
        // 失败过且重试机会已经用掉 → 不再重试
        if (!firstAttempt && !retryMarker.exists()) return@withContext false

        val outfit = outfitStore.current()
        val persona = fishBrain.getPersona()

        val prepared = try {
            travelWorkflow.prepare(
                destination = TravelDestination(name = trip.destination, reason = ""),
                persona = persona
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "筹备失败，交付时走规则文案：${e.message}")
            runCatching {
                dir.mkdirs()
                failureMarker.writeText(e.message.orEmpty())
                // 异常不重试：把可能挂着的重试机会用掉
                retryMarker.delete()
            }
            return@withContext false
        }

        // 正文为空：不落 diary.json，按失败处理；只有第一次失败才留一次重试机会
        if (prepared.diary.content.isBlank()) {
            Log.w(TAG, "日记正文为空，不落 staging，留一次重试机会")
            runCatching {
                dir.mkdirs()
                failureMarker.writeText("empty_diary")
                if (firstAttempt) retryMarker.writeText("1") else retryMarker.delete()
            }
            return@withContext false
        }

        dir.mkdirs()

        val plotJson = JSONObject()
            .put("event", prepared.plot.event)
            .put("people", prepared.plot.people)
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

        val imageFile = File(dir, FILE_IMAGE)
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
            check(bytes.isNotEmpty()) { "生图接口返回了空图片" }
            imageFile.writeBytes(bytes)
            File(dir, FILE_IMAGE_PROMPT).writeText(prompt)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // Key 失效、额度不足、网络失败或空图片都只影响图。
            // 清掉不完整产物，已有文字日记照常交付。
            imageFile.delete()
            File(dir, FILE_IMAGE_PROMPT).delete()
            Log.w(TAG, "生图不可用，这趟只交付文字：${e.javaClass.simpleName}")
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
        // 始终经过同一把筹备锁：若最后 10 分钟的生成（尤其生图）还没结束，
        // 交付会等它写完，而不是在读取到一半时把 staging 目录删掉。
        // 已有日记时该调用会立即返回，不会重复生成。
        prepareIfNeeded(fresh)

        val diary = readJson(dir, FILE_DIARY)
        val plot = readJson(dir, FILE_PLOT)

        val content = diary?.optString("content").orEmpty().trim()
        if (content.isBlank()) {
            // 没有真实生成的正文就不伪造一篇游记，也不标记为已交付。
            Log.w(TAG, "日记正文为空，暂不交付本次行程")
            return@withContext null
        }
        val title = diary?.optString("title").orEmpty().trim().ifBlank { fresh.destination }
        val mood = diary?.optString("mood").orEmpty().trim()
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

        // 插日记 + 标记已交付放进同一个事务：中途被杀不会留下
        // 「游历本多一篇、行程却没标记已交付」的状态，重进时会重复写日记
        var imagePath: String? = null
        val journalId = db.withTransaction {
            val id = travelJournalDao.insert(journal)

            // 图片从 staging 搬到正式目录
            val stagedImage = File(dir, FILE_IMAGE)
            if (stagedImage.exists()) {
                runCatching {
                    val imageDir = File(context.filesDir, "travel_images")
                    if (!imageDir.exists()) imageDir.mkdirs()
                    val target = File(imageDir, "travel_${id}_${System.currentTimeMillis()}.jpg")
                    stagedImage.copyTo(target, overwrite = true)
                    imagePath = target.absolutePath
                    val prompt = File(dir, FILE_IMAGE_PROMPT)
                        .takeIf { it.exists() }?.readText().orEmpty()
                    travelJournalDao.updateImage(id, target.absolutePath, prompt)
                }.onFailure { Log.w(TAG, "图片落库失败：${it.message}") }
            }

            focusTripDao.markDelivered(
                id = fresh.id,
                plotJson = plot?.toString(),
                reactionJson = readJson(dir, FILE_REACTION)?.toString(),
                storyJson = diary?.toString() ?: JSONObject().put("content", content).toString(),
                imagePath = imagePath
            )
            id
        }

        // 旅行 reaction / 日记只保留在行程与游历本中，不再作为固定 SYSTEM 消息
        // 注入聊天上下文；用户要看的是交付页，追问时可通过历史与记忆按需检索。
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
     * 场景有当地特色、形式（自拍 / 他拍 / 漫画）由它自己挑。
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
