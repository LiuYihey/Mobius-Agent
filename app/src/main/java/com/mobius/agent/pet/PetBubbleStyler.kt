package com.mobius.agent.pet

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Path
import android.graphics.RectF
import android.util.TypedValue

/**
 * 桌宠气泡的共享绘制工具
 *
 * 台词气泡（[PetBubbleView]）和待办气泡（[PetTodoBubbleView]）共用同一套：
 * - 配色：跟系统深浅色走，不写死
 * - 轮廓：圆角矩形 + 贝塞尔尾巴（跟首页 FishScreen 的 `SpeechBubbleShape` 同一套几何）
 *
 * 配色全部对齐 `ui/theme/Color.kt` 的语义色：
 * 浅色 Surface #FBFCFD / TextPrimary #1C2A38 / TextSecondary #6B7A8B / Primary #2F5D8C，
 * 深色 DarkSurface #17212D / DarkTextPrimary #E8EFF5 / DarkTextSecondary #A3B2C0 / PrimaryLight #5B87B5。
 *
 * **全程没有纯黑**（纯黑在深色模式下会显脏，且和深海蓝主题不搭）。
 */
object PetBubbleStyler {

    /**
     * 气泡配色
     *
     * @param fill 填充色（半透明）
     * @param stroke 描边色
     * @param text 正文色
     * @param secondaryText 次要文字色（提示行 / 空态）
     * @param accent 强调色（小圆点）
     */
    data class Palette(
        val fill: Int,
        val stroke: Int,
        val text: Int,
        val secondaryText: Int,
        val accent: Int
    )

    /** 浅色配色：近白半透明面 + 冷灰描边 + 深蓝灰字 */
    private val LIGHT = Palette(
        fill = Color.argb(242, 0xFB, 0xFC, 0xFD),
        stroke = Color.argb(64, 0x6B, 0x7A, 0x8B),
        text = 0xFF1C2A38.toInt(),
        secondaryText = 0xFF6B7A8B.toInt(),
        accent = 0xFF2F5D8C.toInt()
    )

    /** 深色配色：深蓝面 + 冷蓝描边 + 冷米白字 */
    private val DARK = Palette(
        fill = 0xFF17212D.toInt(),
        stroke = Color.argb(92, 0x5B, 0x87, 0xB5),
        text = 0xFFE8EFF5.toInt(),
        secondaryText = 0xFFA3B2C0.toInt(),
        accent = 0xFF5B87B5.toInt()
    )

    /**
     * 按系统深浅色取配色
     *
     * 桌宠是悬浮窗，拿不到 Compose 的 `MaterialTheme`，
     * 只能自己读 `resources.configuration.uiMode`。
     */
    fun palette(context: Context): Palette {
        val night = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        return if (night) DARK else LIGHT
    }

    /**
     * 画一条「圆角矩形 + 贝塞尔尾巴」的完整轮廓
     *
     * 尾巴并进**同一条路径** —— 描边会自然绕着尾巴走，
     * 不会出现「气泡底下贴了个小纸片」的割裂感。
     *
     * @param width 整个气泡的宽（含尾巴）
     * @param height 整个气泡的高（含尾巴）
     * @param cornerRadius 圆角半径
     * @param tailWidth 尾巴根部宽度
     * @param tailHeight 尾巴高度
     * @param tailCenterX 尾巴尖的横坐标（px）。默认在气泡正中；
     *        想让尾巴指着桌宠就传桌宠中心的 x。
     */
    @JvmOverloads
    fun bubblePath(
        width: Float,
        height: Float,
        cornerRadius: Float,
        tailWidth: Float,
        tailHeight: Float,
        tailCenterX: Float = width / 2f
    ): Path {
        val path = Path()
        // 主体高度 = 总高 - 尾巴
        val bodyHeight = (height - tailHeight).coerceAtLeast(0f)
        // 圆角不能超过主体高度的一半，否则下边两段的弧会翻出去
        val radius = cornerRadius
            .coerceAtMost(bodyHeight / 2f)
            .coerceAtMost(width / 2f)
        val doubleRadius = radius * 2f
        // 尾巴不能跑出气泡
        val tailCenter = tailCenterX.coerceIn(tailWidth / 2f, (width - tailWidth / 2f).coerceAtLeast(tailWidth / 2f))
        val oval = RectF()

        path.moveTo(radius, 0f)
        path.lineTo(width - radius, 0f)
        // 右上角
        oval.set(width - doubleRadius, 0f, width, doubleRadius)
        path.arcTo(oval, -90f, 90f, false)
        path.lineTo(width, bodyHeight - radius)
        // 右下角
        oval.set(width - doubleRadius, bodyHeight - doubleRadius, width, bodyHeight)
        path.arcTo(oval, 0f, 90f, false)
        // 底边走到尾巴右根 → 贝塞尔收进尾尖 → 从左根回来
        path.lineTo(tailCenter + tailWidth / 2f, bodyHeight)
        path.cubicTo(
            tailCenter + tailWidth * 0.30f, bodyHeight + tailHeight * 0.45f,
            tailCenter + tailWidth * 0.22f, bodyHeight + tailHeight,
            tailCenter, bodyHeight + tailHeight
        )
        path.cubicTo(
            tailCenter - tailWidth * 0.22f, bodyHeight + tailHeight,
            tailCenter - tailWidth * 0.30f, bodyHeight + tailHeight * 0.45f,
            tailCenter - tailWidth / 2f, bodyHeight
        )
        path.lineTo(radius, bodyHeight)
        // 左下角
        oval.set(0f, bodyHeight - doubleRadius, doubleRadius, bodyHeight)
        path.arcTo(oval, 90f, 90f, false)
        path.lineTo(0f, radius)
        // 左上角
        oval.set(0f, 0f, doubleRadius, doubleRadius)
        path.arcTo(oval, 180f, 90f, false)
        path.close()
        return path
    }

    /** dp → px */
    fun dp(context: Context, value: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value, context.resources.displayMetrics
    )

    /** sp → px */
    fun sp(context: Context, value: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP, value, context.resources.displayMetrics
    )
}
