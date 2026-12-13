package com.mobius.agent.util

import android.content.Context
import android.graphics.drawable.Drawable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap

/**
 * 将 Drawable 转换为 ImageBitmap（用于 Compose Image 显示）
 */
fun Drawable.toImageBitmap(): ImageBitmap {
    return toBitmap().asImageBitmap()
}

/**
 * 将 PNG 字节数组转换为 ImageBitmap（用于从数据库恢复应用图标）
 * @return ImageBitmap，若解码失败则返回 null
 */
fun ByteArray?.toImageBitmap(): ImageBitmap? {
    if (this == null || isEmpty()) return null
    return try {
        android.graphics.BitmapFactory.decodeByteArray(this, 0, size)?.asImageBitmap()
    } catch (e: Exception) {
        null
    }
}

/**
 * 检测 assets 中文件是否存在
 *
 * 先用 openFd（快，不解压）；它对**压缩存储**的资源会抛异常，
 * 这时退回 open() 再判一次 —— 否则哪天打包参数变了，首页和桌宠的所有动画
 * 都会因为「文件不存在」静默降级成静态图。
 */
fun Context.assetExists(path: String): Boolean {
    return try {
        assets.openFd(path).close()
        true
    } catch (e: Exception) {
        try {
            assets.open(path).close()
            true
        } catch (e2: Exception) {
            false
        }
    }
}
