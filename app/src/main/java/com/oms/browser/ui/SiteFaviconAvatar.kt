package com.oms.browser.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.oms.browser.system.FaviconStore
import com.oms.browser.ui.theme.BrowserTheme

@Composable
internal fun SiteFaviconAvatar(
    faviconStore: FaviconStore,
    url: String,
    fallbackText: String = "",
    fallbackIcon: ImageVector? = null,
    isIncognito: Boolean = false,
    size: Dp = 24.dp,
    iconSize: Dp = 15.dp,
    shape: Shape = CircleShape,
    containerColor: Color = BrowserTheme.colors.subtleSurface,
    contentColor: Color = BrowserTheme.colors.accent,
    fontSize: TextUnit = 11.sp
) {
    val bitmap = faviconStore.iconForUrl(url, isIncognito)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size)
            .clip(shape)
            .background(containerColor, shape)
    ) {
        if (bitmap != null && !bitmap.isRecycled) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .size((size - 4.dp).coerceAtLeast(14.dp))
                    .clip(RoundedCornerShape(4.dp))
            )
        } else if (fallbackIcon != null) {
            Icon(
                imageVector = fallbackIcon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(iconSize)
            )
        } else {
            Text(
                text = fallbackText.ifBlank { "网" },
                fontSize = fontSize,
                fontWeight = FontWeight.Bold,
                color = contentColor
            )
        }
    }
}
