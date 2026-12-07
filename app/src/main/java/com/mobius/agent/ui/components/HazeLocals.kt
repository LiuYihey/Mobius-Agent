package com.mobius.agent.ui.components

import androidx.compose.runtime.staticCompositionLocalOf
import dev.chrisbanes.haze.HazeState

/** 把首页壁纸的模糊源传给档案卡与底部导航。 */
val LocalHomeHazeState = staticCompositionLocalOf<HazeState?> { null }
