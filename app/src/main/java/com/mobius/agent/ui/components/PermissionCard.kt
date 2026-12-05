package com.mobius.agent.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mobius.agent.ui.theme.AppRadius
import com.mobius.agent.ui.theme.MobiusElevation
import com.mobius.agent.ui.theme.Success
import com.mobius.agent.ui.components.PrimaryButton
import com.mobius.agent.ui.theme.Warning
import com.mobius.agent.ui.theme.themedWeight

/**
 * 权限提示卡片 - Neo-minimalism 风格
 *
 * 观感设计（v4 - 独立卡片）：
 * - 未授权：用暖灰金（Warning）替代琥珀色，更柔和、邮政风
 * - 已授权：用雾松绿（Success），低饱和度
 * - 每张卡片独立铺陈，卡片之间保留 12dp 呼吸间距，避免紧贴
 * - 卡片背景统一为 surfaceVariant（暖白），无额外阴影，更干净
 * - 按钮统一 primary 色（邮政深蓝）
 *
 * @param title 权限标题
 * @param description 权限描述
 * @param isGranted 是否已授权
 * @param onRequestPermission 点击授权按钮的回调
 * @param modifier 修饰符
 */
@Composable
fun PermissionCard(
    title: String,
    description: String,
    isGranted: Boolean,
    onRequestPermission: () -> Unit,
    modifier: Modifier = Modifier
) {
    // 暖灰金（Warning）：未授权时信息性提示，邮政风不刺眼
    val statusColor = if (isGranted) Success else Warning
    val statusIcon = if (isGranted) Icons.Filled.CheckCircle else Icons.Filled.Info
    val statusText = if (isGranted) "已授权" else "待授权"
    val hapticFeedback = LocalHapticFeedback.current

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(AppRadius.Large),
        color = MaterialTheme.colorScheme.surfaceVariant,
        shadowElevation = MobiusElevation.None
    ) {
        Column(
            modifier = Modifier.padding(18.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = statusIcon,
                    contentDescription = null,
                    tint = statusColor,
                    // 图标下移 0.125em 与标题基线对齐（规范 5）
                    modifier = Modifier
                        .size(20.dp)
                        .offset(y = iconBaselineOffset(MaterialTheme.typography.bodyLarge))
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = themedWeight(FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                // 状态文字用 labelLarge，Apple 风格徽标文字
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelLarge,
                    color = statusColor
                )
            }
            Spacer(modifier = Modifier.size(8.dp))
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (!isGranted) {
                Spacer(modifier = Modifier.size(14.dp))
                PrimaryButton(
                    text = "去授权",
                    onClick = {
                        hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onRequestPermission()
                    },
                    enabled = true,
                    containerColor = MaterialTheme.colorScheme.primary,
                    height = 48.dp
                )
            }
        }
    }
}
