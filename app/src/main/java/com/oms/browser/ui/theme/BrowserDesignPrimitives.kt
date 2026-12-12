package com.oms.browser.ui.theme

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

fun Modifier.browserBounceClick(
    enabled: Boolean = true,
    scaleDown: Float = 0.92f,
    shape: Shape = RoundedCornerShape(14.dp),
    haptic: Boolean = true,
    onClick: () -> Unit
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val hapticFeedback = LocalHapticFeedback.current
    val scale by animateFloatAsState(
        targetValue = if (isPressed && enabled) scaleDown else 1f,
        animationSpec = spring(dampingRatio = 0.62f, stiffness = 680f),
        label = "browserPressScale"
    )
    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
            alpha = if (enabled) 1f else 0.36f
        }
        .clip(shape)
        .clickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled
        ) {
            if (haptic) {
                runCatching { hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
            }
            onClick()
        }
}

@OptIn(ExperimentalFoundationApi::class)
fun Modifier.browserCombinedBounce(
    enabled: Boolean = true,
    scaleDown: Float = 0.96f,
    shape: Shape = RoundedCornerShape(16.dp),
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val hapticFeedback = LocalHapticFeedback.current
    val scale by animateFloatAsState(
        targetValue = if (isPressed && enabled) scaleDown else 1f,
        animationSpec = spring(dampingRatio = 0.7f, stiffness = 620f),
        label = "browserCombinedScale"
    )
    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .clip(shape)
        .combinedClickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            onLongClick = if (onLongClick != null) {
                {
                    runCatching { hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress) }
                    onLongClick()
                }
            } else null,
            onClick = onClick
        )
}

@Composable
fun BrowserCircleIconButton(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 38.dp,
    iconSize: Dp = 19.dp,
    containerColor: Color = Color.Transparent,
    contentColor: Color = BrowserTheme.colors.textPrimary,
    borderColor: Color = Color.Transparent,
    badgeColor: Color? = null,
    enabled: Boolean = true
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .browserBounceClick(enabled = enabled, scaleDown = 0.88f, shape = CircleShape, onClick = onClick)
            .semantics { if (contentDescription != null) this.contentDescription = contentDescription }
            .background(containerColor, CircleShape)
            .then(
                if (borderColor != Color.Transparent) Modifier.border(0.6.dp, borderColor, CircleShape)
                else Modifier
            )
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(iconSize)
        )
        if (badgeColor != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 5.dp, end = 5.dp)
                    .size(6.5.dp)
                    .background(badgeColor, CircleShape)
            )
        }
    }
}

/**
 * Safari/Chrome-grade rounded-square browser tab stack counter with live count & optional AI collaboration dot.
 */
@Composable
fun BrowserTabCounterButton(
    count: Int,
    hasAgentAttention: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null
) {
    val palette = BrowserTheme.colors
    val boxShape = RoundedCornerShape(7.dp)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(40.dp)
            .browserCombinedBounce(
                scaleDown = 0.88f,
                shape = CircleShape,
                onLongClick = onLongClick,
                onClick = onClick
            )
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(21.dp)
                .border(
                    width = 1.75.dp,
                    color = if (hasAgentAttention) palette.warning else palette.textPrimary,
                    shape = boxShape
                )
        ) {
            Text(
                text = if (count > 99) "99" else count.coerceAtLeast(1).toString(),
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = if (hasAgentAttention) palette.warning else palette.textPrimary,
                maxLines = 1
            )
        }
        if (hasAgentAttention) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 4.dp, end = 4.dp)
                    .size(7.dp)
                    .background(palette.warning, CircleShape)
            )
        }
    }
}

data class BrowserSegmentItem<T>(
    val value: T,
    val label: String,
    val dotColor: Color? = null
)

@Composable
fun <T> BrowserSlidingSegmentedBar(
    items: List<BrowserSegmentItem<T>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 36.dp
) {
    val palette = BrowserTheme.colors
    val selectedIndex = items.indexOfFirst { it.value == selected }.coerceAtLeast(0)
    val outerShape = RoundedCornerShape(height / 2)
    val pillShape = RoundedCornerShape((height - 6.dp) / 2)

    BoxWithConstraints(
        modifier = modifier
            .height(height)
            .clip(outerShape)
            .background(palette.subtleSurface)
            .border(0.5.dp, palette.hairline, outerShape)
            .padding(3.dp)
    ) {
        val count = items.size.coerceAtLeast(1)
        val itemWidth = maxWidth / count
        val animatedOffset by animateDpAsState(
            targetValue = itemWidth * selectedIndex,
            animationSpec = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow),
            label = "browserSegOffset"
        )

        Box(
            modifier = Modifier
                .offset(x = animatedOffset)
                .width(itemWidth)
                .fillMaxHeight()
                .shadow(elevation = if (palette.isDark) 0.dp else 1.5.dp, shape = pillShape, clip = false)
                .clip(pillShape)
                .background(palette.pillSurface)
                .border(0.5.dp, palette.hairline, pillShape)
        )

        Row(modifier = Modifier.fillMaxWidth().fillMaxHeight()) {
            items.forEach { seg ->
                val isSelected = seg.value == selected
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .width(itemWidth)
                        .fillMaxHeight()
                        .browserBounceClick(scaleDown = 0.95f, shape = pillShape) { onSelect(seg.value) }
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = seg.label,
                            color = if (isSelected) palette.textPrimary else palette.textTertiary,
                            fontSize = 12.5.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (seg.dotColor != null) {
                            Box(modifier = Modifier.size(5.5.dp).background(seg.dotColor, CircleShape))
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun BrowserSurfaceCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 18.dp,
    containerColor: Color = BrowserTheme.colors.cardSurface,
    borderColor: Color = BrowserTheme.colors.hairline,
    contentPadding: PaddingValues = PaddingValues(14.dp),
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(cornerRadius)
    val clickMod = if (onClick != null) {
        Modifier.browserBounceClick(scaleDown = 0.982f, shape = shape, onClick = onClick)
    } else Modifier

    Column(
        modifier = modifier
            .then(clickMod)
            .clip(shape)
            .background(containerColor, shape)
            .border(0.6.dp, borderColor, shape)
            .padding(contentPadding),
        content = content
    )
}

@Composable
fun BrowserPrimaryButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    containerColor: Color = BrowserTheme.colors.primaryBtnBg,
    contentColor: Color = BrowserTheme.colors.primaryBtnFg,
    height: Dp = 40.dp
) {
    val shape = RoundedCornerShape(height / 2)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = modifier
            .height(height)
            .browserBounceClick(enabled = enabled, scaleDown = 0.95f, shape = shape, onClick = onClick)
            .background(containerColor, shape)
            .padding(horizontal = 16.dp)
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = contentColor, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
        }
        Text(text = label, color = contentColor, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
fun BrowserSecondaryButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    contentColor: Color = BrowserTheme.colors.textPrimary,
    height: Dp = 38.dp
) {
    val palette = BrowserTheme.colors
    val shape = RoundedCornerShape(height / 2)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = modifier
            .height(height)
            .browserBounceClick(enabled = enabled, scaleDown = 0.95f, shape = shape, onClick = onClick)
            .background(palette.subtleSurface, shape)
            .border(0.6.dp, palette.hairline, shape)
            .padding(horizontal = 14.dp)
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = contentColor, modifier = Modifier.size(15.dp))
            Spacer(modifier = Modifier.width(6.dp))
        }
        Text(text = label, color = contentColor, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
fun BrowserFloatingToastHost(modifier: Modifier = Modifier) {
    val toast by BrowserFeedbackController.toastFlow.collectAsState()
    val palette = BrowserTheme.colors

    Box(
        contentAlignment = Alignment.TopCenter,
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(top = 14.dp, start = 20.dp, end = 20.dp)
    ) {
        AnimatedVisibility(
            visible = toast != null,
            enter = slideInVertically(
                initialOffsetY = { -it - 24 },
                animationSpec = spring(dampingRatio = 0.72f, stiffness = 500f)
            ) + fadeIn(tween(150)),
            exit = slideOutVertically(
                targetOffsetY = { -it - 24 },
                animationSpec = tween(160)
            ) + fadeOut(tween(140))
        ) {
            val current = toast
            if (current != null) {
                val (icon, iconTint) = when (current.kind) {
                    BrowserToastKind.SUCCESS -> BrowserIcons.Check to palette.success
                    BrowserToastKind.WARNING -> BrowserIcons.ShieldAlert to palette.warning
                    BrowserToastKind.INFO -> BrowserIcons.Sparkles to palette.accent
                }
                val shape = RoundedCornerShape(22.dp)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .shadow(elevation = 8.dp, shape = shape, clip = false)
                        .clip(shape)
                        .background(palette.pillSurface)
                        .border(0.7.dp, palette.strongBorder, shape)
                        .clickable { BrowserFeedbackController.dismiss() }
                        .padding(horizontal = 15.dp, vertical = 9.dp)
                ) {
                    Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(15.dp))
                    Text(
                        text = current.text,
                        color = palette.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
