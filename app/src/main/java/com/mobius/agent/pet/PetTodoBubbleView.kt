package com.mobius.agent.pet

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.view.View
import androidx.core.content.res.ResourcesCompat
import com.mobius.agent.R
import kotlin.math.roundToInt

/**
 * 桌宠的待办气泡
 *
 * 双击桌宠时冒出来，列出**今天还没完成的重要**待办：
 * 每行一个小圆点 + 待办内容（单行，超长省略号），超过 6 条补一行「还有 N 条」。
 *
 * 造型跟台词气泡（[PetBubbleView]）是一套：
 * 圆角 + 贝塞尔尾巴，配色走 [PetBubbleStyler]（跟系统深浅色自适应）。
 */
class PetTodoBubbleView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    companion object {
        /** 最多显示几条待办 */
        const val MAX_ITEMS = 6

        /** 气泡最小宽度（dp）—— 内容很短时别缩成一条缝 */
        const val MIN_WIDTH_DP = 132f

        /** 气泡最大宽度（dp） */
        const val MAX_WIDTH_DP = 280f

        /** 圆角半径（dp） */
        const val RADIUS_DP = 20f

        /** 尾巴宽（dp） */
        const val TAIL_WIDTH_DP = 22f

        /** 尾巴高（dp） */
        const val TAIL_HEIGHT_DP = 12f

        /** 左右内边距（dp） */
        const val PADDING_H_DP = 14f

        /** 上下内边距（dp） */
        const val PADDING_V_DP = 11f

        /** 小圆点直径（dp） */
        const val BULLET_DP = 7f

        /** 小圆点到文字的间距（dp） */
        const val BULLET_GAP_DP = 9f

        /** 行间距（dp） */
        const val ROW_GAP_DP = 5f

        /** 正文字号（sp） */
        const val TEXT_SIZE_SP = 13f

        /** 空态文案（今天还有事，但都不重要） */
        const val EMPTY_TEXT = "还没有重要待办哦"

        /** 空态文案（今天的待办全做完了） */
        const val EMPTY_DONE_TEXT = "今天都做完了"
    }

    /** 一行的种类 */
    private enum class RowKind {
        /** 待办条目（带小圆点） */
        ITEM,

        /** 「还有 N 条」（跟在条目后面，不带圆点） */
        MORE,

        /** 空态文案 */
        EMPTY
    }

    /** 一行 */
    private class Row(val kind: RowKind, val text: String)

    /** 当前要画的几行 */
    private var rows: List<Row> = emptyList()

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

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = PetBubbleStyler.sp(context, TEXT_SIZE_SP)
        typeface = ResourcesCompat.getFont(context, R.font.chill_round_m)
    }

    /** [TextUtils.ellipsize] 要 TextPaint（它是 Paint 的子类，度量完全一致） */
    private val ellipsizePaint = TextPaint().apply {
        textSize = textPaint.textSize
        typeface = textPaint.typeface
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = PetBubbleStyler.dp(context, 1f)
    }

    /** 小圆点（空心圆环，像一个还没打勾的待办框） */
    private val bulletPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = PetBubbleStyler.dp(context, 1.3f)
    }

    /** 圆点 + 间距：条目文字的左缩进 */
    private val bulletIndent: Float
        get() = PetBubbleStyler.dp(context, BULLET_DP + BULLET_GAP_DP)

    /**
     * 设置待办内容
     *
     * @param items 待办内容（调用方已按顺序、截断到 [MAX_ITEMS] 条）
     * @param moreCount 还有多少条没显示（>0 时底部补一行「还有 N 条」）
     * @param emptyText 没有未完成待办时的文案
     * @return 气泡实际高度（px），供外部算窗口高度用
     */
    fun setItems(
        items: List<String>,
        moreCount: Int,
        emptyText: String = EMPTY_TEXT
    ): Int {
        rows = buildRows(items, moreCount, emptyText)
        val height = desiredHeight().roundToInt()
        requestLayout()
        invalidate()
        return height
    }

    /** 把待办拆成要画的行 */
    private fun buildRows(items: List<String>, moreCount: Int, emptyText: String): List<Row> {
        val out = ArrayList<Row>(items.size + 1)
        for (item in items) {
            val text = item.trim()
            if (text.isEmpty()) continue
            out.add(Row(RowKind.ITEM, text))
        }
        // 一条都没有 → 空态（显示一句人话，而不是一个空框）
        if (out.isEmpty()) return listOf(Row(RowKind.EMPTY, emptyText))
        if (moreCount > 0) out.add(Row(RowKind.MORE, "还有 $moreCount 条"))
        return out
    }

    /** 每行文字的左缩进 */
    private fun indentOf(kind: RowKind): Float = when (kind) {
        RowKind.ITEM, RowKind.MORE -> bulletIndent
        RowKind.EMPTY -> 0f
    }

    /**
     * 期望宽度：**随内容自适应**，上限 [MAX_WIDTH_DP]
     *
     * 规则：min(最长一行文字宽 + 缩进 + 左右内边距, MAX_WIDTH_DP)，
     * 再用 [MIN_WIDTH_DP] 兜个底（内容很短时别缩成一条缝）。
     */
    private fun desiredWidth(): Float {
        val minWidth = PetBubbleStyler.dp(context, MIN_WIDTH_DP)
        if (rows.isEmpty()) return minWidth
        var maxText = 0f
        for (row in rows) {
            val w = indentOf(row.kind) + textPaint.measureText(row.text)
            if (w > maxText) maxText = w
        }
        val padding = PetBubbleStyler.dp(context, PADDING_H_DP) * 2
        val raw = maxText + padding
        return raw.coerceIn(minWidth, PetBubbleStyler.dp(context, MAX_WIDTH_DP))
    }

    /** 期望高度：按条目数算（一行一条） */
    private fun desiredHeight(): Float {
        if (rows.isEmpty()) return 0f
        val lineHeight = textPaint.fontSpacing
        val gap = PetBubbleStyler.dp(context, ROW_GAP_DP)
        val content = lineHeight * rows.size + gap * (rows.size - 1)
        return content +
            PetBubbleStyler.dp(context, PADDING_V_DP) * 2 +
            PetBubbleStyler.dp(context, TAIL_HEIGHT_DP)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(desiredWidth().roundToInt(), desiredHeight().roundToInt())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (rows.isEmpty()) return

        val palette = PetBubbleStyler.palette(context)
        fillPaint.color = palette.fill
        strokePaint.color = palette.stroke
        bulletPaint.color = palette.accent

        val bubbleWidth = width.toFloat()
        val bubbleHeight = height.toFloat()

        // 主体 + 尾巴一条路径画出来，描边自然绕着尾巴走
        val path = PetBubbleStyler.bubblePath(
            bubbleWidth,
            bubbleHeight,
            PetBubbleStyler.dp(context, RADIUS_DP),
            PetBubbleStyler.dp(context, TAIL_WIDTH_DP),
            PetBubbleStyler.dp(context, TAIL_HEIGHT_DP),
            tailCenterX(bubbleWidth)
        )
        canvas.drawPath(path, fillPaint)
        canvas.drawPath(path, strokePaint)

        val padH = PetBubbleStyler.dp(context, PADDING_H_DP)
        val padV = PetBubbleStyler.dp(context, PADDING_V_DP)
        val lineHeight = textPaint.fontSpacing
        val gap = PetBubbleStyler.dp(context, ROW_GAP_DP)
        val bulletRadius = PetBubbleStyler.dp(context, BULLET_DP) / 2f
        val fm = textPaint.fontMetrics
        // 文字视觉中心相对基线的偏移
        val centerOffset = (fm.ascent + fm.descent) / 2f

        var baseline = padV - fm.ascent
        for (row in rows) {
            val indent = indentOf(row.kind)
            val available = bubbleWidth - padH * 2 - indent
            val text = ellipsize(row.text, available)
            textPaint.color = if (row.kind == RowKind.ITEM) {
                palette.text
            } else {
                palette.secondaryText
            }
            canvas.drawText(text, padH + indent, baseline, textPaint)
            if (row.kind == RowKind.ITEM) {
                canvas.drawCircle(
                    padH + bulletRadius,
                    baseline + centerOffset,
                    bulletRadius,
                    bulletPaint
                )
            }
            baseline += lineHeight + gap
        }
    }

    /** 超长就省略号结尾（单行） */
    private fun ellipsize(text: String, available: Float): String {
        if (available <= 0f) return ""
        if (textPaint.measureText(text) <= available) return text
        return TextUtils.ellipsize(
            text,
            ellipsizePaint,
            available,
            TextUtils.TruncateAt.END
        ).toString()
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
