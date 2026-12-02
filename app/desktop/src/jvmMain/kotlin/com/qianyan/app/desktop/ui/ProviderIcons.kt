package com.qianyan.app.desktop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qianyan.app.desktop.ui.theme.QianyanTheme
import com.qianyan.provider.ProviderType

private val providerIconCache = mutableMapOf<ProviderType, ImageBitmap?>()

/** 厂商官方图标（resources/provider-icons）；未打包的厂商返回 null。 */
private fun providerIcon(type: ProviderType): ImageBitmap? = providerIconCache.getOrPut(type) {
    val file = when (type) {
        ProviderType.DEEPSEEK -> "deepseek.png"
        ProviderType.MIMO -> "mimo.png"
        ProviderType.MOCK, ProviderType.CUSTOM -> return@getOrPut null
    }
    runCatching {
        object {}.javaClass.getResourceAsStream("/provider-icons/$file")
            ?.use { org.jetbrains.skia.Image.makeFromEncoded(it.readBytes()).toComposeImageBitmap() }
    }.getOrNull()
}

/**
 * 厂商徽标：DeepSeek 白鲸放官方蓝底，MiMo 用原标；没有官方资源时退回字母占位。
 *
 * @param size 外框边长（默认 20dp，菜单与设置页共用）
 */
@Composable
fun ProviderGlyph(type: ProviderType, size: Dp = 20.dp) {
    val palette = QianyanTheme.palette
    val shape = RoundedCornerShape(size * 0.3f)
    val bitmap = remember(type) { providerIcon(type) }
    when {
        type == ProviderType.DEEPSEEK && bitmap != null -> Box(
            Modifier.size(size).clip(shape).background(Color(0xFF4D6BFE)),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                bitmap = bitmap,
                contentDescription = providerLabel(type),
                colorFilter = ColorFilter.tint(Color.White),
                modifier = Modifier.size(size * 0.8f),
            )
        }

        bitmap != null -> Image(
            bitmap = bitmap,
            contentDescription = providerLabel(type),
            modifier = Modifier.size(size).clip(shape),
        )

        else -> Box(
            Modifier.size(size).clip(shape).background(palette.soft)
                .border(1.dp, palette.line, shape),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                when (type) {
                    ProviderType.DEEPSEEK -> "D"
                    ProviderType.MIMO -> "mi"
                    ProviderType.MOCK -> "—"
                    ProviderType.CUSTOM -> "自"
                },
                color = if (type == ProviderType.MOCK) palette.text3 else Color.White,
                fontSize = (size.value * 0.55f).sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

/** 自定义供应商的字母徽标（没有官方图标资源时使用；颜色由名称稳定派生）。 */
@Composable
fun ProviderInitialBadge(name: String, size: Dp = 20.dp) {
    val paletteColors = listOf(
        Color(0xFF0A84FF),
        Color(0xFF34C759),
        Color(0xFFFF9F0A),
        Color(0xFFAF52DE),
        Color(0xFFFF375F),
        Color(0xFF5E5CE6),
    )
    val index = ((name.hashCode() % paletteColors.size) + paletteColors.size) % paletteColors.size
    val tint = paletteColors[index]
    val shape = RoundedCornerShape(size * 0.3f)
    Box(
        Modifier.size(size).clip(shape).background(tint.copy(alpha = 0.18f)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            name.trim().take(1).ifBlank { "自" },
            color = tint,
            fontSize = (size.value * 0.5f).sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

private val brandIconCache = mutableMapOf<String, ImageBitmap?>()

/** 预设厂商的官方图标（resources/provider-icons/<file>）；缺失时返回 null。 */
private fun brandIcon(file: String): ImageBitmap? = brandIconCache.getOrPut(file) {
    runCatching {
        object {}.javaClass.getResourceAsStream("/provider-icons/$file")
            ?.use { org.jetbrains.skia.Image.makeFromEncoded(it.readBytes()).toComposeImageBitmap() }
    }.getOrNull()
}

/** 预设厂商图标：有官方资源就用原图，缺失时退回字母徽标（不伪造）。 */
@Composable
fun ProviderBrandIcon(file: String, fallbackName: String, size: Dp = 20.dp) {
    val bitmap = remember(file) { if (file.isBlank()) null else brandIcon(file) }
    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = fallbackName,
            modifier = Modifier.size(size).clip(RoundedCornerShape(size * 0.3f)),
        )
    } else {
        ProviderInitialBadge(fallbackName, size)
    }
}
