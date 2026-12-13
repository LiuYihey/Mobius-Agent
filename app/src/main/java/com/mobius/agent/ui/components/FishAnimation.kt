package com.mobius.agent.ui.components

import android.content.Context
import android.graphics.ImageDecoder
import android.graphics.drawable.Animatable
import android.graphics.drawable.Animatable2
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.widget.ImageView
import androidx.annotation.RequiresApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import com.mobius.agent.util.assetExists

/**
 * 播完回调的看门狗上限（ms）
 *
 * 首页动作素材统一 120 帧 / 12fps ≈ 10 秒，留 4 秒余量。
 *
 * 「播完换下一段」全靠 [android.graphics.drawable.AnimatedImageDrawable] 的
 * `onAnimationEnd` —— 这个回调只有在 drawable **真的被画出来、帧真的在走**时才会发。
 * 页面没画到、个别 ROM 不发回调，首页就会永远停在同一张 GIF 上。
 * 看门狗到点照样回调，轮播链不会断（与桌宠 [com.mobius.agent.pet.PetSpriteView] 同一套兜底）。
 */
private const val COMPLETION_WATCHDOG_MS = 14_000L

/** 解码失败 / 解出来不是动画时，停多久就当这一段播完了（ms） */
private const val STATIC_DWELL_MS = 3_000L

/** 主线程 Handler：看门狗排期与取消 */
private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

/**
 * 动画素材播放器（animated WebP / GIF）
 *
 * 为什么用这个而不是 [FishVideo]：
 * - 视频是 15 秒大文件，一个 App 装几十 MB；GIF/WebP 动画几百 KB
 * - dsh-pet 那套动作库有一百多个透明 GIF，转码成 animated WebP 后
 *   既有动作又有体积优势 —— 所以首页的登场、喂食、换装全部改用动画
 * - 唯一还需要视频的是**专注页书房**（9:16 全屏 + 环境音），那个继续用 ExoPlayer
 *
 * 兼容性：
 * - [ImageDecoder] 是 API 28+，minSdk 26 上更低版本退化为静态图
 * - 所有 API 28 的调用都关在 [AnimatedApi28] 里，调用点显式判版本
 * - 静态兜底图由调用方提供（`fallbackPath`），所以老设备也有画面
 *
 * @param assetPath assets 内路径，如 "whale/anim/eating.webp"
 * @param modifier 布局修饰符
 * @param loop 是否循环播放
 * @param contentScale 缩放方式（默认 Fit，保持比例不裁切）
 * @param fitWidth true = 宽度按素材比例自适应、高度由 modifier 锁死。
 *   近景素材的画布比例各不相同（横向伸展的动作更宽），
 *   用这个模式才能让各动作的**角色高度完全一致**，
 *   避免出现「有的 GIF 大、有的 GIF 小」。
 * @param fallbackPath 动画不可用时显示的静态图路径
 * @param decodeHeightPx 解码目标高度（物理像素）。传了就**按显示尺寸解码**：
 *   768px 的素材只显示 650px 高时，让解码器直接出 650px 的帧 ——
 *   贴上去是 1:1（不糊），上传给 GPU 的像素也少一大截（不卡）。
 *   不传 = 按素材原始像素解码。
 * @param onCompletion 播完一轮的回调（loop=false 时用）
 */
@Composable
fun FishAnimation(
    assetPath: String,
    modifier: Modifier = Modifier,
    loop: Boolean = true,
    contentScale: ContentScale = ContentScale.Fit,
    fitWidth: Boolean = false,
    fallbackPath: String? = null,
    decodeHeightPx: Int? = null,
    onCompletion: (() -> Unit)? = null
) {
    val context = LocalContext.current

    // 动画是否可用（API 28+ 且文件存在）
    val supported = remember(assetPath) {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && context.assetExists(assetPath)
    }

    // 静态兜底图
    val fallbackBitmap = remember(fallbackPath) {
        fallbackPath?.let { path ->
            if (context.assetExists(path)) {
                runCatching {
                    context.assets.open(path).use {
                        android.graphics.BitmapFactory.decodeStream(it)
                    }
                }.getOrNull()
            } else null
        }
    }

    if (!supported) {
        // 老设备或文件缺失：显示静态图
        Box(modifier = modifier) {
            fallbackBitmap?.let {
                Image(
                    bitmap = it.asImageBitmap(),
                    contentDescription = null,
                    contentScale = contentScale,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        return
    }

    // 解码动画。失败就退静态图。
    var animated by remember { mutableStateOf<Drawable?>(null) }
    var decodeFailed by remember(assetPath) { mutableStateOf(false) }
    // 已经播完的那一段 —— update 里不能再 start（会重播，并多触发一次播完回调）
    var finishedDrawable by remember { mutableStateOf<Drawable?>(null) }

    DisposableEffect(assetPath, decodeHeightPx, loop) {
        var disposed = false
        var finished = false
        // 一段动作只回调一次：播完回调、看门狗、解码失败兜底都走它
        val finish = {
            if (!disposed && !finished) {
                finished = true
                onCompletion?.invoke()
            }
        }
        val watchdog = Runnable {
            android.util.Log.w("FishAnimation", "看门狗触发：$assetPath 没报播完，强制换下一段")
            finish()
        }

        val drawable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            AnimatedApi28.decode(context, assetPath, decodeHeightPx)
        } else {
            null
        }

        if (drawable == null) {
            decodeFailed = true
            // 解不出来也不能把首页冻在这张静态图上：停一小会儿就当播完，换下一段
            if (!loop) mainHandler.postDelayed(watchdog, STATIC_DWELL_MS)
        } else {
            animated = drawable
            val isAnimated = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                AnimatedApi28.isAnimated(drawable)
            if (isAnimated) {
                AnimatedApi28.start(drawable, loop) {
                    finishedDrawable = drawable
                    mainHandler.removeCallbacks(watchdog)
                    finish()
                }
                if (!loop) mainHandler.postDelayed(watchdog, COMPLETION_WATCHDOG_MS)
            } else if (!loop) {
                // 解出来的不是动画（只有一帧）：没有播完回调可言，停一小会儿就换下一段
                mainHandler.postDelayed(watchdog, STATIC_DWELL_MS)
            }
        }
        onDispose {
            disposed = true
            mainHandler.removeCallbacks(watchdog)
            // 先摘回调再 stop —— stop 也可能触发 onAnimationEnd，
            // 旧那一段的回调晚到一步就会把刚换上的新一段顶掉（连着触发会来回闪）。
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                AnimatedApi28.stop(drawable)
            }
            if (animated === drawable) animated = null
        }
    }

    val drawable = animated
    if (drawable == null || decodeFailed) {
        Box(modifier = modifier) {
            fallbackBitmap?.let {
                Image(
                    bitmap = it.asImageBitmap(),
                    contentDescription = null,
                    contentScale = contentScale,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        return
    }

    AndroidView(
        factory = { ctx ->
            ImageView(ctx).apply {
                this.setImageDrawable(drawable)
                scaleType = when (contentScale) {
                    ContentScale.Crop -> ImageView.ScaleType.CENTER_CROP
                    ContentScale.FillBounds -> ImageView.ScaleType.FIT_XY
                    else -> ImageView.ScaleType.FIT_CENTER
                }
                // 素材是「短边统一、长边按比例」的画布（不是正方形），
                // 让 ImageView 按比例自适应宽度，高度由外层容器锁死。
                // 这样各动作的角色高度完全一致 —— 不会大一下小一下。
                adjustViewBounds = fitWidth
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
            }
        },
        update = { view ->
            view.setImageDrawable(drawable)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                // 播完一遍的不要再 start —— 会重播，还会多触发一次播完回调（白白跳掉一段）
                AnimatedApi28.restartIfIdle(drawable, finishedDrawable)
            }
        },
        modifier = if (fitWidth) {
            // 宽度按素材比例自适应（wrap content），
            // 高度沿用调用方给的高度 —— 角色高度因此完全一致。
            modifier.wrapContentWidth()
        } else {
            modifier
        }
    )
}

/**
 * API 28 才有的动画解码与控制
 *
 * minSdk 是 26：`ImageDecoder` / `AnimatedImageDrawable` / `Animatable2` 在 Android 8.x 上
 * **不存在**，连 `as?` 强转都会抛 NoClassDefFoundError —— 所以统一关在这个带
 * `@RequiresApi` 的对象里，调用点用 `Build.VERSION.SDK_INT >= P` 显式判断。
 */
@RequiresApi(Build.VERSION_CODES.P)
private object AnimatedApi28 {

    /**
     * 解码 animated WebP；失败返回 null（调用方退静态图）
     *
     * 必须显式指定解码目标尺寸：ImageDecoder 默认会按**屏幕密度**放大解码结果
     * （512px 的素材在 3x 屏上会被解成 1536px），再被 ImageView 缩回容器 ——
     * 一来一回细节全丢，看起来就是"糊"。解到「正好要显示的尺寸」最好。
     */
    fun decode(context: Context, assetPath: String, decodeHeightPx: Int?): Drawable? = try {
        val bytes = context.assets.open(assetPath).use { it.readBytes() }
        // createSource(byte[]) 是 API 31 才有的；用 ByteBuffer 版（API 28），
        // 否则 Android 9~11 上动画永远解不出来，只能退静态图。
        val source = ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes))
        ImageDecoder.decodeDrawable(source) { decoder, info, _ ->
            val w = info.size.width
            val h = info.size.height
            val targetH = decodeHeightPx?.takeIf { it in 1 until h } ?: h
            decoder.setTargetSampleSize(1)
            decoder.setTargetSize(
                (w.toLong() * targetH / h).toInt().coerceAtLeast(1),
                targetH
            )
        }
    } catch (e: Exception) {
        null
    } catch (e: OutOfMemoryError) {
        null
    }

    fun isAnimated(drawable: Drawable): Boolean = drawable is AnimatedImageDrawable

    /**
     * 起播
     *
     * repeatCount：-1 = 无限循环，0 = 播一遍就停。
     * 不循环时注册播完回调（AnimatedImageDrawable 实现了 Animatable2，
     * 它的 AnimationCallback 直接给 onAnimationEnd —— 比轮询帧号可靠）。
     */
    fun start(drawable: Drawable, loop: Boolean, onEnd: (() -> Unit)?) {
        val anim = drawable as? AnimatedImageDrawable ?: return
        anim.repeatCount = if (loop) -1 else 0
        if (!loop && onEnd != null) {
            anim.clearAnimationCallbacks()
            anim.registerAnimationCallback(object : Animatable2.AnimationCallback() {
                override fun onAnimationEnd(d: Drawable) {
                    onEnd()
                }
            })
        }
        anim.start()
    }

    /** 先摘回调再 stop（stop 也可能触发 onAnimationEnd） */
    fun stop(drawable: Drawable?) {
        (drawable as? Animatable2)?.clearAnimationCallbacks()
        (drawable as? Animatable)?.stop()
    }

    /** 没在跑、且不是「已经播完的那一段」才重启 */
    fun restartIfIdle(drawable: Drawable, finished: Drawable?) {
        val anim = drawable as? AnimatedImageDrawable ?: return
        if (!anim.isRunning && finished !== anim) anim.start()
    }
}
