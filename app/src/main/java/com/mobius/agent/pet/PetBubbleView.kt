package com.mobius.agent.pet

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import androidx.core.content.res.ResourcesCompat
import com.mobius.agent.R

/**
 * 桌宠的台词气泡
 *
 * 设计要点（来自 dsh-pet 与桌宠用户研究的教训）：
 * - 毛玻璃感（半透明面 + 细描边），不要纯白也不要纯黑
 * - 圆角 + 贝塞尔曲线尾巴指向大肥鱼（跟首页大肥鱼气泡同一套几何）
 * - 文字自动换行，最大宽度受限，宽度随内容自适应
 * - 10 秒自动收起（工作状态气泡按 dsh 规则）
 *
 * 配色走 [PetBubbleStyler]：跟系统深浅色走，不写死。
 */
class PetBubbleView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    companion object {
        /** 气泡最大宽度（dp） */
        const val MAX_WIDTH_DP = 220f

        /** 气泡最小宽度（dp）—— 内容很短时别缩成一条缝 */
        const val MIN_WIDTH_DP = 120f

        /** 内边距（dp） */
        const val PADDING_DP = 12f

        /** 圆角半径（dp） */
        const val RADIUS_DP = 20f

        /** 尾巴宽（dp） */
        const val TAIL_WIDTH_DP = 22f

        /** 尾巴高度（dp） */
        const val TAIL_HEIGHT_DP = 12f

        /** 正文字号（sp） */
        const val TEXT_SIZE_SP = 13f

        /** 多行台词行距倍率：寒蝉半圆体字形饱满，行间多留一点呼吸感 */
        const val LINE_SPACING_MULTIPLIER = 1.12f
    }

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = PetBubbleStyler.dp(context, 1f)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = PetBubbleStyler.sp(context, TEXT_SIZE_SP)
        typeface = ResourcesCompat.getFont(context, R.font.chill_round_m)
    }

    private var text: String = ""

    /**
     * 尾巴尖的横坐标（px）—— 指着桌宠的中心
     *
     * NaN = 不指定，用气泡正中。
     * 气泡和桌宠都是左对齐挂在窗口上的，
     * 所以桌宠中心 = 桌宠宽度的一半（从气泡左边算起）。
     */
    var tailAnchorX: Float = Float.NaN
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    /** 实际行高（px）：字体的 fontSpacing 乘以行距倍率 */
    private val lineHeight: Float
        get() = textPaint.fontSpacing * LINE_SPACING_MULTIPLIER

    /** 文字最大宽度 */
    private val maxTextWidth: Float
        get() = PetBubbleStyler.dp(context, MAX_WIDTH_DP) -
            PetBubbleStyler.dp(context, PADDING_DP) * 2

    /**
     * 设置气泡文字
     *
     * @return 气泡实际高度（px），供外部布局用
     */
    fun setText(value: String): Int {
        text = value
        val height = desiredHeight().toInt()
        requestLayout()
        invalidate()
        return height
    }

    /**
     * 简单换行（按字符宽度，中文友好）
     *
     * 每行宽度都不会超过 [maxTextWidth] —— 超出的那个字会被挪到下一行。
     */
    private fun wrapText(value: String, maxWidth: Float): List<String> {
        if (value.isEmpty()) return emptyList()
        val lines = mutableListOf<String>()
        var current = StringBuilder()
        for (ch in value) {
            if (ch == '\n') {
                lines.add(current.toString())
                current = StringBuilder()
                continue
            }
            current.append(ch)
            if (textPaint.measureText(current.toString()) > maxWidth) {
                // 去掉最后一个字符，另起一行
                val last = current.toString()
                current = StringBuilder()
                current.append(last.last())
                lines.add(last.dropLast(1))
            }
        }
        if (current.isNotEmpty()) lines.add(current.toString())
        return lines
    }

    /**
     * 期望宽度：随内容自适应
     *
     * 规则：min(最长一行文字宽 + 左右内边距, MAX_WIDTH_DP)，
     * 下限 [MIN_WIDTH_DP]。
     */
    private fun desiredWidth(): Float {
        val lines = wrapText(text, maxTextWidth)
        if (lines.isEmpty()) return PetBubbleStyler.dp(context, MIN_WIDTH_DP)
        var maxLine = 0f
        for (line in lines) {
            val w = textPaint.measureText(line)
            if (w > maxLine) maxLine = w
        }
        val raw = maxLine + PetBubbleStyler.dp(context, PADDING_DP) * 2
        return raw.coerceIn(
            PetBubbleStyler.dp(context, MIN_WIDTH_DP),
            PetBubbleStyler.dp(context, MAX_WIDTH_DP)
        )
    }

    /** 期望高度：文字行数决定 */
    private fun desiredHeight(): Float {
        val lines = wrapText(text, maxTextWidth)
        val textHeight = lineHeight * lines.size
        return textHeight +
            PetBubbleStyler.dp(context, PADDING_DP) * 2 +
            PetBubbleStyler.dp(context, TAIL_HEIGHT_DP)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(desiredWidth().toInt(), desiredHeight().toInt())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (text.isEmpty()) return

        val palette = PetBubbleStyler.palette(context)
        bgPaint.color = palette.fill
        borderPaint.color = palette.stroke
        textPaint.color = palette.text

        val lines = wrapText(text, maxTextWidth)
        val pad = PetBubbleStyler.dp(context, PADDING_DP)
        val fm = textPaint.fontMetrics

        // 气泡主体 + 尾巴一条路径画出来（描边自然绕着尾巴走）
        val path = PetBubbleStyler.bubblePath(
            width.toFloat(),
            height.toFloat(),
            PetBubbleStyler.dp(context, RADIUS_DP),
            PetBubbleStyler.dp(context, TAIL_WIDTH_DP),
            PetBubbleStyler.dp(context, TAIL_HEIGHT_DP),
            tailCenterX(width.toFloat())
        )
        canvas.drawPath(path, bgPaint)
        canvas.drawPath(path, borderPaint)

        // 文字
        var baseline = pad - fm.ascent
        for (line in lines) {
            canvas.drawText(line, pad, baseline, textPaint)
            baseline += lineHeight
        }
    }

    /** 系统深浅色变了要重画（配色是画的时候现取的） */
    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        requestLayout()
        invalidate()
    }

    /** 尾巴尖的横坐标：没指定就在气泡正中，指定了就指着桌宠 */
    private fun tailCenterX(bubbleWidth: Float): Float {
        if (tailAnchorX.isNaN()) return bubbleWidth / 2f
        return tailAnchorX.coerceAtMost(bubbleWidth / 2f)
    }
}
