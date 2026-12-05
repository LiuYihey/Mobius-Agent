package com.mobius.agent.ui.theme

import androidx.compose.ui.unit.dp

/**
 * 间距尺度（Spacing scale）
 *
 * ── 为什么不直接写 dp ────────────────────────────────────────
 * 之前全 App 的间距是散落的 6 / 8 / 10 / 12 / 14 / 16 / 18 / 20 / 24 / 28 / 32dp，
 * 同一类区块之间会出现「20 与 24」这种 4dp 的抖动，
 * 看上去「差一点对齐」，整页的节奏就不干净。
 *
 * 这里收敛成 6 档 4 的倍数：
 * - 同一类区块用同一档（区块间距统一走 xl）
 * - 组件内边距走 lg / md
 * - 元素之间的小缝隙走 sm / xs
 *
 * @see AppRadius 圆角
 * @see MobiusElevation 阴影
 */
object Spacing {
    /** 4dp —— 极小缝隙（图标与文字之间） */
    val xs = 4.dp

    /** 8dp —— 小缝隙（元素之间、同行控件之间） */
    val sm = 8.dp

    /** 12dp —— 组件内的小间距（标题与内容、卡片内分节） */
    val md = 12.dp

    /** 16dp —— 组件内边距（卡片内边距、输入框内边距） */
    val lg = 16.dp

    /** 24dp —— 区块之间的标准间距 */
    val xl = 24.dp

    /** 32dp —— 大区块之间的间距（页面首尾、章节之间） */
    val xxl = 32.dp
}
