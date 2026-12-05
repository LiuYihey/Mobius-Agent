package com.mobius.agent.ui.theme

import androidx.compose.ui.unit.dp

/**
 * 阴影四档（Elevation）
 *
 * ── 设计原则（严格执行）─────────────────────────────────────
 * 1. **卡片不用阴影**：页面上的卡片靠「1–3% 明度分层」建立层级
 *    （canvas → surface → surfaceVariant → surfaceContainerHighest），
 *    阴影只留给真正浮在内容之上的浮层（底部导航、弹窗）。
 * 2. **只有 4 档**：之前散落着 1 / 8 / 12 / 18 / 28dp 五种海拔，
 *    同一个 App 里「弹窗比底栏更飘」这种比较毫无意义，
 *    现在统一成 0 / 1 / 2 / 3dp —— 层级靠明度，阴影只做最后 1% 的提示。
 *
 * @see Spacing 间距
 * @see AppRadius 圆角
 */
object MobiusElevation {
    /** 0dp —— 无阴影。卡片、页面区块的默认状态（层级靠背景明度差） */
    val None = 0.dp

    /** 1dp —— 轻浮起。贴纸、小控件、输入框聚焦时的一点点存在感 */
    val Subtle = 1.dp

    /** 2dp —— 浮起。强调卡、悬浮按钮 */
    val Raised = 2.dp

    /** 3dp —— 悬浮。浮层容器（底部导航、弹窗） */
    val Floating = 3.dp
}
