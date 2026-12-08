package com.mobius.agent.ui.components

import android.os.Build
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mobius.agent.ui.theme.AppRadius
import com.mobius.agent.ui.theme.LocalGlassColors
import com.mobius.agent.ui.theme.MobiusElevation
import com.mobius.agent.ui.theme.MobiusMotion
import com.mobius.agent.ui.theme.Spacing
import dev.chrisbanes.haze.hazeChild

/**
 * 底部导航项
 *
 * @param icon 图标。用 [Painter] 而不是 [ImageVector] ——
 *   有些图标是**位图**（DeepSeek 鲸鱼标志是带渐变的位图，
 *   矢量化会把渐变抹平）。矢量图标用 `rememberVectorPainter()` 转。
 * @param tintSelected 选中时的着色。
 * @param tintUnselected 未选中时的着色。
 *   两者都给 [Color.Unspecified] → **保留原色**，
 *   不挂 ColorFilter（品牌图标要保住自己的渐变）。
 */
data class SimpleNavEntry(
    val route: String,
    val label: String,
    val icon: Painter,
    val tintSelected: Color = Color.Unspecified,
    val tintUnselected: Color = Color.Unspecified,
    /** 图标边长。品牌图标比方形图标窄，按比例放大一点视觉重量才配得上。 */
    val iconSize: Dp = 22.dp
)

/**
 * 悬浮胶囊底栏
 *
 * 参考 Apple / 大厂常见的 floating glass tab bar：
 * - 胶囊不贴边，左右留 24dp（[Spacing.xl]）、底部留系统栏 + 8dp，
 *   像浮在页面之上，而不是"贴在屏幕上的一条横条"；
 * - 半透明白色竖向渐变 + 1dp 高光描边 + **上边缘一条更亮的高光线**
 *   （模拟顶光打在玻璃上缘），比整圈描边更精致；
 * - 投影只给 2dp（[MobiusElevation.Raised]）—— 浮起感靠
 *   「胶囊外的一圈柔光 + 上缘高光」，不靠重阴影；
 * - 选中态不画实心块，只在图标背后给一枚很淡的主色药丸，
 *   让品牌图标（鲸鱼位图）保持原色。
 *
 * 不使用多层 Canvas 伪造折射 —— 在纯色背景上容易产生脏边，
 * 这一版用「透 + 高光 + 柔光」做干净的毛玻璃质感。
 */
@OptIn(dev.chrisbanes.haze.ExperimentalHazeApi::class)
@Composable
fun SimpleNavigationBar(
    items: List<SimpleNavEntry>,
    selectedRoute: String?,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    hazeState: dev.chrisbanes.haze.HazeState? = null
) {
    val hapticFeedback = LocalHapticFeedback.current
    val scheme = MaterialTheme.colorScheme
    val glass = LocalGlassColors.current
    val bottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val capsuleShape = RoundedCornerShape(percent = 50)
    val supportsBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.xl)
            .padding(top = Spacing.xs, bottom = bottomInset + Spacing.sm)
    ) {
        // 玻璃外光：比胶囊略大一圈的冷白柔光，模糊后像一层薄薄的光晕
        Box(
            modifier = Modifier
                .matchParentSize()
                .scale(1.02f)
                .then(if (supportsBlur) Modifier.blur(20.dp) else Modifier)
                .background(glass.outerGlow, capsuleShape)
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                // 字体放大时图标和文字需要更多空间；固定高度会裁掉底部标签。
                .heightIn(min = 56.dp)
                // 落影走 token（冷调，禁纯黑）；浮层才用阴影，
                // 且只给 2dp —— 胶囊靠高光与柔光浮起，不靠重投影
                .shadow(
                    elevation = MobiusElevation.Raised,
                    shape = capsuleShape,
                    ambientColor = glass.shadowAmbient,
                    spotColor = glass.shadowSpot
                )
                .clip(capsuleShape)
                .then(
                    if (hazeState != null) {
                        Modifier.hazeChild(state = hazeState) {
                            blurRadius = 22.dp
                            inputScale = dev.chrisbanes.haze.HazeInputScale.Auto
                            noiseFactor = 0.02f
                            backgroundColor = Color.White
                            tints = listOf(dev.chrisbanes.haze.HazeTint(Color.White.copy(alpha = 0.30f)))
                        }
                    } else {
                        Modifier
                    }
                )
                // 半透明奶白叠在真实模糊之上，保证图标与文字对比度。
                .background(
                    Brush.verticalGradient(
                        if (hazeState != null) {
                            listOf(Color(0x99FFFFFF), Color(0x80F7F9FD))
                        } else {
                            glass.surfaceGradient
                        }
                    )
                )
                .border(
                    width = 1.dp,
                    brush = Brush.verticalGradient(glass.borderGradient),
                    shape = capsuleShape
                )
                // 上边缘高光：中间最亮、两端化开，比整圈描边精致
                .drawBehind {
                    val y = 0.75.dp.toPx()
                    drawLine(
                        brush = Brush.horizontalGradient(
                            colors = listOf(
                                Color.Transparent,
                                glass.highlightTop,
                                Color.Transparent
                            ),
                            startX = 28f,
                            endX = size.width - 28f
                        ),
                        start = Offset(0f, y),
                        end = Offset(size.width, y),
                        strokeWidth = 1.5.dp.toPx()
                    )
                }
                .padding(horizontal = Spacing.sm),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            items.forEach { entry ->
                val selected = entry.route == selectedRoute
                val iconScale by animateFloatAsState(
                    targetValue = if (selected) 1.04f else 1f,
                    animationSpec = MobiusMotion.ZeroRebound,
                    label = "nav_icon_scale"
                )

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(AppRadius.Large))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {
                            hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelect(entry.route)
                        }
                        .padding(vertical = Spacing.xs),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    // 选中态：图标背后一枚很淡的主色药丸，不画实心块，
                    // 品牌位图（鲸鱼）的渐变得以保留
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(percent = 50))
                            .background(
                                if (selected) scheme.primary.copy(alpha = 0.10f)
                                else Color.Transparent
                            )
                            .padding(horizontal = 10.dp, vertical = 3.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = entry.icon,
                            contentDescription = entry.label,
                            // Color.Unspecified = 不加任何 ColorFilter →
                            // 保留品牌图标自己的渐变（DeepSeek 鲸鱼）
                            tint = if (selected) entry.tintSelected else entry.tintUnselected,
                            modifier = Modifier
                                .size(entry.iconSize)
                                .scale(iconScale)
                        )
                    }
                    Spacer(modifier = Modifier.height(1.dp))
                    Text(
                        text = entry.label,
                        style = MaterialTheme.typography.labelSmall,
                        fontSize = 11.sp,
                        color = if (selected) {
                            scheme.primary
                        } else {
                            scheme.onSurfaceVariant.copy(alpha = 0.72f)
                        },
                        textAlign = TextAlign.Center,
                        maxLines = 1
                    )
                }
            }
        }
    }
}
