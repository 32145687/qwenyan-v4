package com.qianyan.app.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.qianyan.app.desktop.ui.theme.QianyanDimens
import com.qianyan.app.desktop.ui.theme.QianyanElevation
import com.qianyan.app.desktop.ui.theme.QianyanShapes
import com.qianyan.app.desktop.ui.theme.QianyanTheme

/*
 * Qianyan 浮层菜单（设计系统内的 DropdownMenu 替代件）。
 *
 * Material 默认 DropdownMenu 的行高 / 底色 / 圆角与本项目 Token 不一致（行高 48dp、默认 surface、
 * 无发丝线），且起点对齐会让靠近右侧的入口把菜单铺到检查器上。这里改为：
 *  - 容器：palette.raised + 1px palette.line + 圆角 r2 + Overlay 阴影（与 Command Palette 同族）；
 *  - 对齐：贴锚点右上角向**左**展开，避免压住右侧面板；
 *  - 行：高 34dp、hover 底色 palette.hover（140ms），长文案省略；
 *  - 说明行：限宽多行，不撑宽菜单。
 */
@Composable
fun QianyanMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (!expanded) return
    val palette = QianyanTheme.palette
    val shape = RoundedCornerShape(QianyanShapes.r2)
    val gap = with(LocalDensity.current) { 6.dp.roundToPx() }
    Popup(
        alignment = Alignment.TopEnd,
        offset = IntOffset(0, gap),
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true),
    ) {
        Column(
            modifier
                .widthIn(min = 180.dp, max = 264.dp)
                .heightIn(max = 420.dp)
                .shadow(QianyanElevation.Overlay, shape, clip = false)
                .clip(shape)
                .background(palette.raised)
                .border(1.dp, palette.line, shape)
                .padding(vertical = 6.dp)
                .verticalScroll(rememberScrollState()),
            content = content,
        )
    }
}

/** 菜单项：单行、左对齐、可选勾选（当前值）；长文案省略不换行。 */
@Composable
fun QianyanMenuItem(
    label: String,
    checked: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val palette = QianyanTheme.palette
    val shape = RoundedCornerShape(QianyanShapes.r)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 1.dp)
            .clip(shape)
            .hoverBackground(shape, enabled = enabled)
            .clickable(enabled = enabled, onClick = onClick)
            .height(34.dp)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = if (enabled) palette.text else palette.text3,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (checked) {
            Text("✓", style = MaterialTheme.typography.bodyMedium, color = palette.accent)
        }
    }
}

/** 菜单分隔线：与浮层同宽留白，不贴边。 */
@Composable
fun QianyanMenuSeparator() {
    HLine(Modifier.padding(horizontal = 10.dp, vertical = 6.dp))
}

/** 菜单底部的说明（不可点击）：标题一行 + 说明多行限宽，不撑宽菜单。 */
@Composable
fun QianyanMenuNote(title: String, detail: String) {
    val palette = QianyanTheme.palette
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(title, style = MaterialTheme.typography.labelSmall, color = palette.text2)
        Spacer(Modifier.height(3.dp))
        Text(
            detail,
            style = MaterialTheme.typography.bodySmall,
            color = palette.text3,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
