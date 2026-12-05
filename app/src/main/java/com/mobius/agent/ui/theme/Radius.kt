package com.mobius.agent.ui.theme

import androidx.compose.ui.unit.dp

/**
 * 圆角尺度（Radius scale）
 *
 * ── 为什么不直接写 dp ────────────────────────────────────────
 * 之前同一类容器在不同页面用了 10 / 12 / 14 / 16 / 18 / 20 / 24 / 28dp，
 * 看上去「都是圆角」，但并排放会明显不是一套东西。
 * 现在收敛成 5 档，同类组件必须同圆角：
 *
 * | 档位 | 用途 |
 * |------|------|
 * | [Small] 8dp | 紧凑容器、列表项、图标底座、**气泡尾巴收口** |
 * | [Medium] 12dp | 常规卡片、小按钮、标签 |
 * | [Control] 14dp | 控件（输入框、主按钮、图标底座） |
 * | [Large] 16dp | 主要内容卡片（首页主卡、成就卡） |
 * | [Bubble] 18dp | 消息气泡 |
 * | [XLarge] 20dp | 浮层容器（毛玻璃卡、台词气泡） |
 * | [Overlay] 28dp | 弹窗等最高层级容器 |
 *
 * 胶囊形（底部导航、图标按钮）用 [CapsulePercent]，不在这套刻度里。
 *
 * @see Spacing 间距
 * @see MobiusElevation 阴影
 */
object AppRadius {
    /** 8dp —— 紧凑容器 */
    val Small = 8.dp

    /** 12dp —— 常规卡片、小按钮 */
    val Medium = 12.dp

    /** 14dp —— 控件（输入框、主按钮、图标底座） */
    val Control = 14.dp

    /** 16dp —— 主要内容卡片 */
    val Large = 16.dp

    /** 18dp —— 消息气泡 */
    val Bubble = 18.dp

    /** 20dp —— 浮层容器（毛玻璃卡、台词气泡） */
    val XLarge = 20.dp

    /** 28dp —— 弹窗 */
    val Overlay = 28.dp

    /** 100 —— 胶囊（底部导航、图标按钮） */
    const val CapsulePercent = 100
}
