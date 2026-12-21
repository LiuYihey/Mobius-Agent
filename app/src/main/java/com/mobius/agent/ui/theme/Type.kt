package com.mobius.agent.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.sp
import com.mobius.agent.R

/**
 * 应用文字样式定义
 *
 * ── 排版理念 ────────────────────────────────────────────────
 * 1. **全局统一寒蝉半圆体**：界面、计时器、桌宠气泡与插件 WebView
 *    全部使用 ChillRoundM（SIL OFL 1.1），不再混用系统字体或旧字体。
 * 2. **数字用等宽数字（tabular）**：计时器、统计数值用
 *    `FontFeatureSettings("tnum")`，保证数字等宽，
 *    秒数跳动时不会左右抖动 —— 这是"设计感"的真正来源，
 *    而不是换一个花体。
 * 3. **正文开启 text-wrap: pretty**（Compose 1.7 的 LineBreak.Paragraph）：
 *    自动优化断行，避免末行只剩一两个字的"孤字行"，行末更自然。
 * 4. **暗色字重全降 40**：深色主题下字重整体下调一档
 *    （SemiBold→Medium、Bold→SemiBold），因为深底本身已提供视觉重量，
 *    字重过高会显得刺眼发闷。
 * 5. **层级靠字重梯度而非字号堆叠**：SemiBold → Medium → Normal，
 *    避免 Bold 造成的生硬观感。
 * 6. **行高按寒蝉半圆体重新校准**：它的字形更饱满，正文行高收到 1.7~1.8 倍、
 *    标签 1.45~1.55 倍，两行排布才不显拥挤。
 */

/** 应用统一字体族：寒蝉半圆体（ChillRoundM） */
val AppFont = FontFamily(
    Font(R.font.chill_round_m, weight = FontWeight.Normal)
)

/** 计时器数字字体：与全局统一为寒蝉半圆体，配合 tnum 保证跳秒稳定 */
val TimerNumberFont = AppFont

/** 浅色主题排版（15 个槽位全部显式声明，防止漏掉某个字号时回退系统字体） */
val Typography = Typography(
    displayLarge = TextStyle(
        fontFamily = AppFont,
        fontWeight = FontWeight.SemiBold,
        fontSize = 42.sp,
        lineHeight = 56.sp,
        letterSpacing = (-0.5).sp,
        lineBreak = LineBreak.Paragraph
    ),
    displayMedium = TextStyle(
        fontFamily = AppFont,
        fontWeight = FontWeight.SemiBold,
        fontSize = 38.sp,
        lineHeight = 50.sp,
        letterSpacing = (-0.5).sp,
        lineBreak = LineBreak.Paragraph
    ),
    displaySmall = TextStyle(
        fontFamily = AppFont,
        fontWeight = FontWeight.SemiBold,
        fontSize = 34.sp,
        lineHeight = 46.sp,
        letterSpacing = (-0.4).sp,
        lineBreak = LineBreak.Paragraph
    ),
    // 正文大号：开启 LineBreak.Paragraph 等价 text-wrap: pretty
    bodyLarge = TextStyle(
        fontFamily = AppFont,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 29.sp,
        letterSpacing = 0.3.sp,
        lineBreak = LineBreak.Paragraph
    ),
    // 页面主标题
    headlineLarge = TextStyle(
        fontFamily = AppFont,
        fontWeight = FontWeight.SemiBold,
        fontSize = 30.sp,
        lineHeight = 42.sp,
        letterSpacing = (-0.4).sp,
        lineBreak = LineBreak.Paragraph
    ),
    // 次级页面标题
    headlineMedium = TextStyle(
        fontFamily = AppFont,
        fontWeight = FontWeight.SemiBold,
        fontSize = 26.sp,
        lineHeight = 39.sp,
        letterSpacing = (-0.3).sp,
        lineBreak = LineBreak.Paragraph
    ),
    // 页面/首页标题（设置、工作区、游历本、首页名字等）
    headlineSmall = TextStyle(
        fontFamily = AppFont,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 36.sp,
        letterSpacing = (-0.2).sp,
        lineBreak = LineBreak.Paragraph
    ),
    // 区块标题
    titleLarge = TextStyle(
        fontFamily = AppFont,
        fontWeight = FontWeight.SemiBold,
        fontSize = 21.sp,
        lineHeight = 32.sp,
        letterSpacing = (-0.2).sp,
        lineBreak = LineBreak.Paragraph
    ),
    // 按钮文字
    labelLarge = TextStyle(
        fontFamily = AppFont,
        fontWeight = FontWeight.Medium,
        fontSize = 15.sp,
        lineHeight = 23.sp,
        letterSpacing = 0.2.sp
    ),
    // 详情卡片、次要按钮
    labelMedium = TextStyle(
        fontFamily = AppFont,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        lineHeight = 21.sp,
        letterSpacing = 0.2.sp
    ),
    // 辅助标注、底部导航
    labelSmall = TextStyle(
        fontFamily = AppFont,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 17.sp,
        letterSpacing = 0.3.sp
    ),
    // 正文中号
    bodyMedium = TextStyle(
        fontFamily = AppFont,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 25.sp,
        letterSpacing = 0.2.sp,
        lineBreak = LineBreak.Paragraph
    ),
    // 卡片标题
    titleMedium = TextStyle(
        fontFamily = AppFont,
        fontWeight = FontWeight.Medium,
        fontSize = 16.sp,
        lineHeight = 26.sp,
        letterSpacing = 0.1.sp,
        lineBreak = LineBreak.Paragraph
    ),
    // 辅助文本
    bodySmall = TextStyle(
        fontFamily = AppFont,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 21.sp,
        letterSpacing = 0.3.sp,
        lineBreak = LineBreak.Paragraph
    ),
    // 卡片副标题
    titleSmall = TextStyle(
        fontFamily = AppFont,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        lineHeight = 22.sp,
        letterSpacing = 0.2.sp,
        lineBreak = LineBreak.Paragraph
    )
)

/**
 * 深色主题排版 —— 字重全降 40
 *
 * 浅色 → 深色对应关系：
 *   Normal → Normal（不变）
 *   Medium → Normal（降 40）
 *   SemiBold → Medium（降 40）
 *   Bold → SemiBold（降 40）
 *
 * 深底已经自带视觉重量，字重再高会让文字"发闷"且边界生硬。
 */
val DarkTypography = Typography.copy(
    bodyLarge = Typography.bodyLarge.copy(fontWeight = FontWeight.Normal),
    headlineLarge = Typography.headlineLarge.copy(fontWeight = FontWeight.Bold.demoted()),
    headlineMedium = Typography.headlineMedium.copy(fontWeight = FontWeight.Bold.demoted()),
    titleLarge = Typography.titleLarge.copy(fontWeight = FontWeight.Bold.demoted()),
    labelLarge = Typography.labelLarge.copy(fontWeight = FontWeight.Normal),
    labelMedium = Typography.labelMedium.copy(fontWeight = FontWeight.Normal),
    labelSmall = Typography.labelSmall.copy(fontWeight = FontWeight.Normal),
    bodyMedium = Typography.bodyMedium.copy(fontWeight = FontWeight.Normal),
    titleMedium = Typography.titleMedium.copy(fontWeight = FontWeight.Normal),
    bodySmall = Typography.bodySmall.copy(fontWeight = FontWeight.Normal),
    titleSmall = Typography.titleSmall.copy(fontWeight = FontWeight.Normal),
    headlineSmall = Typography.headlineSmall.copy(fontWeight = FontWeight.Bold.demoted()),
    displayLarge = Typography.displayLarge.copy(fontWeight = FontWeight.Bold.demoted()),
    displayMedium = Typography.displayMedium.copy(fontWeight = FontWeight.Bold.demoted()),
    displaySmall = Typography.displaySmall.copy(fontWeight = FontWeight.Bold.demoted())
)

/**
 * 等宽数字（tabular figures）样式扩展（高定规范 6）
 *
 * 会跳变的数值（好感度、库存数量、统计卡数字）必须锁等宽，
 * 否则数字宽度一变，整行文字就会左右抖一下 —— 这是"廉价感"的最大来源。
 *
 * 用法：`MaterialTheme.typography.titleSmall.tabularNumbers()`
 *
 * `tnum` 只影响数字字形，对中文没有任何影响，可以安全使用。
 */
fun TextStyle.tabularNumbers(): TextStyle = copy(fontFeatureSettings = "tnum")

/**
 * 计时器基础样式（不含字重）
 *
 * 字重由 [timerTextStyle] 按主题决定，所以这里不写死 Bold。
 */
private val TimerTextStyleBase = TextStyle(
    fontFamily = TimerNumberFont,
    fontSize = 76.sp,
    lineHeight = 84.sp,
    letterSpacing = 1.sp,
    fontFeatureSettings = "tnum"
)

/**
 * 计时器专用样式（按主题降档字重）
 *
 * 使用寒蝉半圆体，配合 tnum 等宽特性，
 * 跳秒时数字宽度不变 → 视觉稳定不抖动。
 *
 * 字重走 [themedWeight]：全 App 最醒目的计时数字在暗色下必须一起降档，
 * 否则深色背景上 700 的粗体会"发闷"。
 */
@Composable
fun timerTextStyle(): TextStyle = TimerTextStyleBase.copy(
    fontWeight = themedWeight(FontWeight.Bold)
)

/** 可爱文案字族：与全局统一为寒蝉半圆体，保留旧名避免调用点大面积改动 */
val CuteTextFont = AppFont

/** 中文文案字族：与全局统一为寒蝉半圆体 */
val CuteChineseFont = AppFont

/**
 * 大白饭计数文案样式（专注页计时器下方）
 *
 * 奶白偏暖，与背景天空形成冷暖对比。
 */
val CuteRewardTextStyle = TextStyle(
    fontFamily = CuteTextFont,
    fontWeight = FontWeight.Normal,
    fontSize = 18.sp,
    lineHeight = 28.sp,
    letterSpacing = 0.5.sp
)
