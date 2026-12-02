package com.deepfocus.app.ui.components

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
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.deepfocus.app.ui.theme.DeepFocusMotion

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
 * 液态玻璃底栏
 *
 * 参考 Apple / 大厂常见的 floating glass tab bar：
 * - 胶囊不贴边，左右留 16dp、底部留 8dp，像浮在页面之上；
 * - 半透明白色竖向渐变 + 1dp 高光描边 + 柔和阴影；
 * - 胶囊外再铺一层模糊柔光，模拟玻璃边缘把周围光吸过来的感觉；
 * - 选中态不画实心胶囊，只用主色图标/文字 + 一层很淡的主色光晕，
 *   让品牌图标（鲸鱼位图）保持原色。
 *
 * 不使用多层 Canvas 伪造折射 —— 在纯色背景上容易产生脏边，
 * 这一版用「透 + 高光 + 柔光」做干净的毛玻璃质感。
 */
@Composable
fun SimpleNavigationBar(
    items: List<SimpleNavEntry>,
    selectedRoute: String?,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val hapticFeedback = LocalHapticFeedback.current
    val scheme = MaterialTheme.colorScheme
    val bottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val capsuleShape = RoundedCornerShape(percent = 50)
    val supportsBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(top = 4.dp, bottom = bottomInset + 6.dp)
    ) {
        // 玻璃外光：比胶囊略大一圈的冷白柔光，模糊后像一层薄薄的光晕
        Box(
            modifier = Modifier
                .matchParentSize()
                .scale(1.02f)
                .then(if (supportsBlur) Modifier.blur(20.dp) else Modifier)
                .background(Color(0xFFE6EEFF).copy(alpha = 0.30f), capsuleShape)
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .shadow(
                    elevation = 18.dp,
                    shape = capsuleShape,
                    ambientColor = Color.Black.copy(alpha = 0.05f),
                    spotColor = Color.Black.copy(alpha = 0.12f)
                )
                .clip(capsuleShape)
                .background(
                    Brush.verticalGradient(
                        0f to Color.White.copy(alpha = 0.95f),
                        0.55f to Color(0xFFF7F9FD).copy(alpha = 0.86f),
                        1f to Color(0xFFE9EFF8).copy(alpha = 0.78f)
                    )
                )
                .border(
                    width = 1.dp,
                    brush = Brush.linearGradient(
                        0f to Color.White.copy(alpha = 0.98f),
                        0.5f to Color(0xFFB8C4D6).copy(alpha = 0.28f),
                        1f to Color.White.copy(alpha = 0.88f)
                    ),
                    shape = capsuleShape
                )
                .padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            items.forEach { entry ->
                val selected = entry.route == selectedRoute
                val iconScale by animateFloatAsState(
                    targetValue = if (selected) 1.04f else 1f,
                    animationSpec = DeepFocusMotion.ZeroRebound,
                    label = "nav_icon_scale"
                )

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(18.dp))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {
                            hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelect(entry.route)
                        }
                        .padding(vertical = 5.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    // 选中态不再画光晕/阴影圈：只靠主色文字 + 图标轻微放大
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
