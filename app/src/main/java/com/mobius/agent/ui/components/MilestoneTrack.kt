package com.mobius.agent.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 里程碑刻度条 —— 细而精确的进度表达
 *
 * ── 为什么不是一根粗进度条 ──────────────────────────────────
 * 一根 6dp 粗的进度条表达的是「大概到一半了」，
 * 而陪伴档案要回答的是「离下一档还差多少」——
 * 前者要的是比例，后者要的是**刻度感**：
 * 一格一格地爬，看得见自己走了多远，也看得见还剩几格。
 *
 * 画法：
 * - 底轨：2dp 圆头细线（比容器低一档的冷灰）
 * - 已完成部分：同一条线，主色实心
 * - 刻度：等分的短竖线，每格一格，越过的是实色
 * - 游标：一个小圆点，压在当前进度上
 *
 * 全部靠明度与描边表达，不加阴影 —— 卡片层级仍然是明度差。
 *
 * @param progress 进度 0..1
 * @param modifier 布局修饰符
 * @param segments 刻度格数
 * @param trackHeight 轨道粗细
 * @param tickHeight 刻度线高度
 * @param accent 已完成部分的颜色
 * @param trackColor 未完成部分的颜色
 * @param knobInnerColor 游标内圈颜色（用卡片色，避免深色模式下出现白点）
 */
@Composable
fun MilestoneTrack(
    progress: Float,
    modifier: Modifier = Modifier,
    segments: Int = 10,
    trackHeight: Dp = 2.dp,
    tickHeight: Dp = 8.dp,
    accent: Color = MaterialTheme.colorScheme.primary,
    trackColor: Color = MaterialTheme.colorScheme.outlineVariant,
    knobInnerColor: Color = MaterialTheme.colorScheme.surface
) {
    val safeSegments = if (segments < 1) 1 else segments
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(tickHeight + 6.dp)
    ) {
        val p = progress.coerceIn(0f, 1f)
        val lineWidth = trackHeight.toPx()
        val tick = tickHeight.toPx()
        val centerY = size.height / 2f

        // 底轨
        drawLine(
            color = trackColor,
            start = Offset(0f, centerY),
            end = Offset(size.width, centerY),
            strokeWidth = lineWidth,
            cap = StrokeCap.Round
        )

        // 已完成
        if (p > 0f) {
            drawLine(
                color = accent,
                start = Offset(0f, centerY),
                end = Offset(size.width * p, centerY),
                strokeWidth = lineWidth,
                cap = StrokeCap.Round
            )
        }

        // 刻度：格与格之间的分隔，越过的实色
        for (i in 1 until safeSegments) {
            val fraction = i / safeSegments.toFloat()
            val x = size.width * fraction
            val passed = p >= fraction
            drawLine(
                color = if (passed) accent.copy(alpha = 0.45f) else trackColor,
                start = Offset(x, centerY - tick / 2f),
                end = Offset(x, centerY + tick / 2f),
                strokeWidth = 1.dp.toPx()
            )
        }

        // 游标
        if (p > 0f) {
            val x = size.width * p
            drawCircle(
                color = accent,
                radius = lineWidth * 1.9f,
                center = Offset(x, centerY)
            )
            drawCircle(
                color = knobInnerColor,
                radius = lineWidth * 0.85f,
                center = Offset(x, centerY)
            )
        }
    }
}
