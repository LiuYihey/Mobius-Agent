package com.mobius.agent.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mobius.agent.ui.theme.AppRadius
import com.mobius.agent.ui.theme.MobiusMotion

/**
 * 主行动按钮（高定版）
 *
 * ── 设计要点 ────────────────────────────────────────────────
 * 1. **禁用态不是灰**：原生 Button 禁用时变成灰色块，
 *    视觉上像"坏了"。这里改为**低饱和度的暖色半透明**，
 *    保持品牌感的同时明确表达"暂不可用"。
 * 2. **按压反馈**：按下时轻微缩放（0.97）+ 阴影收紧，
 *    给到"按下去有实体"的触感，而不是纯色切换。
 * 3. **渐变**：主色到浅主色的斜向渐变，
 *    比纯色更有光照感（与液态玻璃的高光语言一致）。
 * 4. 圆角 14dp（[AppRadius.Control]）：控件档圆角，
 *    与输入框、图标底座同一档 —— 不再是「高度除以二」的大药丸。
 *
 * @param text 按钮文案
 * @param onClick 点击回调
 * @param modifier 布局修饰符
 * @param enabled 是否可用
 * @param loading 是否显示加载态
 * @param height 按钮高度
 * @param containerColor 容器色（默认主色）
 * @param contentColor 文字色
 * @param textStyle 文字样式（默认 labelLarge；需要更大字号时显式传入）
 * @param leadingIcon 前置图标（可选）；禁用时自动一起变淡
 */
@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    height: Dp = 56.dp,
    containerColor: Color = MaterialTheme.colorScheme.primary,
    contentColor: Color = MaterialTheme.colorScheme.onPrimary,
    textStyle: TextStyle = MaterialTheme.typography.labelLarge,
    leadingIcon: (@Composable () -> Unit)? = null,
    pill: Boolean = false
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()

    // 按下时轻微缩小，制造"实体下沉"感
    // 零回弹（规范 9）：按下与回弹都干脆停到位，不来回晃
    val pressScale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.975f else 1f,
        animationSpec = MobiusMotion.ZeroRebound,
        label = "primary_btn_scale"
    )

    // 禁用态：低饱和暖色半透明，而非灰色
    val actualContainer = if (enabled) containerColor else containerColor.copy(alpha = 0.22f)
    val actualContent = if (enabled) contentColor else contentColor.copy(alpha = 0.45f)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .scale(pressScale)
            .clip(if (pill) RoundedCornerShape(height / 2) else RoundedCornerShape(AppRadius.Control))
            .background(
                if (enabled) {
                    // 斜向渐变：模拟光源从左上打来
                    Brush.linearGradient(
                        listOf(
                            containerColor.lighten(0.06f),
                            containerColor,
                            containerColor.darken(0.04f)
                        )
                    )
                } else {
                    Brush.linearGradient(listOf(actualContainer, actualContainer))
                }
            )
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        if (loading) {
            CircularProgressIndicator(
                color = actualContent,
                modifier = Modifier.size(24.dp),
                strokeWidth = 2.5.dp
            )
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (leadingIcon != null) {
                    Box(
                        modifier = Modifier.alpha(if (enabled) 1f else 0.45f),
                        contentAlignment = Alignment.Center
                    ) {
                        leadingIcon()
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                }
                Text(
                    text = text,
                    style = textStyle,
                    color = actualContent
                )
            }
        }
    }
}

/**
 * 浅色提升（在保持色相的前提下向白色靠）
 */
private fun Color.lighten(factor: Float): Color = Color(
    red = red + (1f - red) * factor,
    green = green + (1f - green) * factor,
    blue = blue + (1f - blue) * factor,
    alpha = alpha
)

/**
 * 浅色压暗（用于渐变末端，增加体积感）
 */
private fun Color.darken(factor: Float): Color = Color(
    red = red * (1f - factor),
    green = green * (1f - factor),
    blue = blue * (1f - factor),
    alpha = alpha
)
