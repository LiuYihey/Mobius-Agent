package com.mobius.agent.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mobius.agent.ui.theme.AppRadius
import com.mobius.agent.ui.theme.CuteTextFont
import com.mobius.agent.ui.theme.ErrorText
import com.mobius.agent.ui.theme.LocalIsDarkTheme
import com.mobius.agent.ui.theme.Spacing

/**
 * Mobius 统一的永久操作确认弹窗。
 *
 * 取消始终是默认的次级按钮；确认使用柔和的危险色，而不是大面积鲜红。
 * 标题说明要做什么，[message] 必须说清楚会删掉什么、是否还能恢复。
 */
@Composable
fun MobiusConfirmDialog(
    title: String,
    message: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
    cancelLabel: String = "再想想",
    confirmLabel: String = "确认删除",
    icon: ImageVector? = Icons.Filled.DeleteOutline
) {
    val dangerColor = if (LocalIsDarkTheme.current) {
        Color(0xFFF2B9A5)
    } else {
        ErrorText
    }

    GlassDialog(
        onDismissRequest = onDismiss,
        title = title,
        modifier = modifier,
        actions = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ConfirmDialogButton(
                    text = cancelLabel,
                    onClick = onDismiss,
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                ConfirmDialogButton(
                    text = confirmLabel,
                    onClick = onConfirm,
                    containerColor = dangerColor.copy(alpha = 0.12f),
                    contentColor = dangerColor,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    ) {
        Row(verticalAlignment = Alignment.Top) {
            if (icon != null) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(AppRadius.Medium))
                        .background(dangerColor.copy(alpha = 0.10f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = dangerColor,
                        modifier = Modifier.size(21.dp)
                    )
                }
                Spacer(modifier = Modifier.width(Spacing.md))
            }
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun ConfirmDialogButton(
    text: String,
    onClick: () -> Unit,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .heightIn(min = 46.dp)
            .clip(RoundedCornerShape(AppRadius.Control))
            .background(containerColor)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge.copy(fontFamily = CuteTextFont),
            color = contentColor,
            textAlign = TextAlign.Center,
            maxLines = 1
        )
    }
}
