package com.mobius.agent.ui.components

import androidx.compose.runtime.staticCompositionLocalOf
import dev.chrisbanes.haze.HazeState

/** 把窗口壁纸的模糊源传给首页档案卡、聊天顶栏和输入区。 */
val LocalHomeHazeState = staticCompositionLocalOf<HazeState?> { null }
val LocalChatHazeState = staticCompositionLocalOf<HazeState?> { null }
