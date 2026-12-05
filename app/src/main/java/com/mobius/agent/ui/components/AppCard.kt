package com.mobius.agent.ui.components

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.mobius.agent.ui.theme.AppRadius
import com.mobius.agent.ui.theme.MobiusElevation

/**
 * Neo-minimalism 卡片设计 token
 *
 * 分层元素（Layered Elements）通过圆角 + 明度差实现层级感：
 * - RadiusLarge：主要内容卡片（首页主卡、专注入口）— 16dp，全 App 卡片统一口径
 * - RadiusMedium：常规卡片（统计、权限项）— 12dp
 * - RadiusSmall：紧凑卡片（开关、列表项）— 8dp
 * - ElevationSoft：第一层（轻浮起的小控件）
 * - ElevationFloat：第二层（浮层容器）
 *
 * 圆角与阴影都只是 [AppRadius] / [MobiusElevation] 的别名，
 * 真正定义在 theme 层，组件层不再自己另立一套刻度。
 */
object AppCardTokens {
    val RadiusLarge = AppRadius.Large
    val RadiusMedium = AppRadius.Medium
    val RadiusSmall = AppRadius.Small
    val RadiusControl = AppRadius.Control
    val ElevationSoft = MobiusElevation.Subtle
    val ElevationFloat = MobiusElevation.Raised

    /**
     * 发丝描边的透明度
     *
     * 描边不负责分层（分层靠明度差），
     * 只负责把卡片的边界交代清楚 —— 所以必须极淡。
     */
    const val BorderAlpha = 0.45f
}

/**
 * 按压缩放修饰符 — 统一全 App 可点卡片的按压反馈
 *
 * 与 FoodItem 的 0.96 缩放一致，轻微下陷、克制但明确，避免"泡沫感"。
 * 需与 clickable 共享同一 interactionSource 才能驱动按压状态。
 *
 * 用法：
 * ```
 * val interactionSource = remember { MutableInteractionSource() }
 * Card(
 *     modifier = Modifier
 *         .pressScale(interactionSource)
 *         .clickable(interactionSource = interactionSource, indication = LocalIndication.current) { ... }
 * )
 * ```
 */
@Composable
fun Modifier.pressScale(
    interactionSource: MutableInteractionSource,
    pressedScale: Float = 0.96f
): Modifier {
    val isPressed by interactionSource.collectIsPressedAsState()
    return this.scale(if (isPressed) pressedScale else 1f)
}

/**
 * 统一卡片样式 - Neo-minimalism Layered Card
 *
 * 设计要点：
 * 1. 奶白表面浮于纯白画布，形成"第一层"（靠 1-3% 明度差，不靠阴影）
 * 2. **默认不加阴影**：卡片层级由背景明度差表达，
 *    阴影只留给真正浮在内容之上的浮层（底部导航、弹窗）
 * 3. 圆角 16dp（[AppCardTokens.RadiusLarge]），平衡"亲和"与"精致"
 * 4. 发丝描边：1% 明度差在浅色下几乎看不见，一根极淡的描边把卡的边界交代清楚 ——
 *    比阴影轻，也不会出现「卡片糊在背景里」的廉价感
 *
 * @param modifier 修饰符
 * @param containerColor 卡片背景色，默认为 surface（L1，比画布低 1.2% 明度）
 * @param elevation 阴影海拔，默认 [MobiusElevation.None]（0dp）
 * @param radius 圆角，默认 [AppCardTokens.RadiusLarge]（16dp）
 * @param border 是否画发丝描边，默认 true
 * @param content 卡片内容
 */
@Composable
fun AppCard(
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surface,
    elevation: androidx.compose.ui.unit.Dp = MobiusElevation.None,
    radius: androidx.compose.ui.unit.Dp = AppCardTokens.RadiusLarge,
    border: Boolean = true,
    content: @Composable () -> Unit
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(radius),
        colors = CardDefaults.cardColors(containerColor = containerColor),
        elevation = CardDefaults.cardElevation(defaultElevation = elevation),
        border = if (border) {
            androidx.compose.foundation.BorderStroke(
                1.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = AppCardTokens.BorderAlpha)
            )
        } else {
            null
        }
    ) {
        content()
    }
}
