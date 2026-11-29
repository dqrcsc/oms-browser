package com.oms.browser.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Hand-crafted 24x24 rounded linear vector iconography (`1.85dp` stroke, round caps & joins),
 * unifying visual weight with OneMoreStep (`青简`).
 */
object BrowserIcons {

    private fun strokeIcon(
        name: String,
        strokeWidth: Float = 1.85f,
        block: ImageVector.Builder.() -> Unit
    ): ImageVector {
        return ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply(block).build()
    }

    private fun ImageVector.Builder.linePath(
        strokeWidth: Float = 1.85f,
        fillAlpha: Float = 0f,
        builder: PathBuilder.() -> Unit
    ) {
        path(
            fill = if (fillAlpha > 0f) SolidColor(Color.Black.copy(alpha = fillAlpha)) else null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = strokeWidth,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = builder
        )
    }

    private fun ImageVector.Builder.solidPath(builder: PathBuilder.() -> Unit) {
        path(
            fill = SolidColor(Color.Black),
            stroke = null,
            pathBuilder = builder
        )
    }

    val ArrowLeft: ImageVector by lazy {
        strokeIcon("ArrowLeft") {
            linePath {
                moveTo(19f, 12f); horizontalLineTo(5f)
                moveTo(11.5f, 5.5f); lineTo(5f, 12f); lineTo(11.5f, 18.5f)
            }
        }
    }

    val ArrowRight: ImageVector by lazy {
        strokeIcon("ArrowRight") {
            linePath {
                moveTo(5f, 12f); horizontalLineTo(19f)
                moveTo(12.5f, 5.5f); lineTo(19f, 12f); lineTo(12.5f, 18.5f)
            }
        }
    }

    val ArrowUp: ImageVector by lazy {
        strokeIcon("ArrowUp", strokeWidth = 2.0f) {
            linePath(strokeWidth = 2.0f) {
                moveTo(12f, 19f); verticalLineTo(5f)
                moveTo(6f, 11f); lineTo(12f, 5f); lineTo(18f, 11f)
            }
        }
    }

    val ArrowDown: ImageVector by lazy {
        strokeIcon("ArrowDown", strokeWidth = 2.0f) {
            linePath(strokeWidth = 2.0f) {
                moveTo(12f, 5f); verticalLineTo(19f)
                moveTo(6f, 13f); lineTo(12f, 19f); lineTo(18f, 13f)
            }
        }
    }

    val Refresh: ImageVector by lazy {
        strokeIcon("Refresh") {
            linePath {
                moveTo(20f, 11f)
                curveTo(19.5f, 6.8f, 16.1f, 3.8f, 12f, 3.8f)
                curveTo(7.5f, 3.8f, 3.8f, 7.5f, 3.8f, 12f)
                curveTo(3.8f, 16.5f, 7.5f, 20.2f, 12f, 20.2f)
                curveTo(15.6f, 20.2f, 18.6f, 17.9f, 19.7f, 14.7f)
                moveTo(20.2f, 6.2f); verticalLineTo(11.2f); horizontalLineTo(15.2f)
            }
        }
    }

    val Close: ImageVector by lazy {
        strokeIcon("Close") {
            linePath {
                moveTo(6.5f, 6.5f); lineTo(17.5f, 17.5f)
                moveTo(17.5f, 6.5f); lineTo(6.5f, 17.5f)
            }
        }
    }

    val Plus: ImageVector by lazy {
        strokeIcon("Plus", strokeWidth = 2.0f) {
            linePath(strokeWidth = 2.0f) {
                moveTo(12f, 5f); verticalLineTo(19f)
                moveTo(5f, 12f); horizontalLineTo(19f)
            }
        }
    }

    val Check: ImageVector by lazy {
        strokeIcon("Check", strokeWidth = 2.1f) {
            linePath(strokeWidth = 2.1f) {
                moveTo(4.5f, 12.5f); lineTo(9.5f, 17.5f); lineTo(19.5f, 7f)
            }
        }
    }

    val Search: ImageVector by lazy {
        strokeIcon("Search") {
            linePath {
                moveTo(17.8f, 10.9f)
                curveTo(17.8f, 14.71f, 14.71f, 17.8f, 10.9f, 17.8f)
                curveTo(7.09f, 17.8f, 4f, 14.71f, 4f, 10.9f)
                curveTo(4f, 7.09f, 7.09f, 4f, 10.9f, 4f)
                curveTo(14.71f, 4f, 17.8f, 7.09f, 17.8f, 10.9f)
                close()
                moveTo(19.8f, 19.8f); lineTo(16.1f, 16.1f)
            }
        }
    }

    val Globe: ImageVector by lazy {
        strokeIcon("Globe") {
            linePath {
                moveTo(21f, 12f)
                curveTo(21f, 16.97f, 16.97f, 21f, 12f, 21f)
                curveTo(7.03f, 21f, 3f, 16.97f, 3f, 12f)
                curveTo(3f, 7.03f, 7.03f, 3f, 12f, 3f)
                curveTo(16.97f, 3f, 21f, 7.03f, 21f, 12f)
                close()
                moveTo(3.5f, 12f); horizontalLineTo(20.5f)
                moveTo(12f, 3f)
                curveTo(14.6f, 5.5f, 15.8f, 8.7f, 15.8f, 12f)
                curveTo(15.8f, 15.3f, 14.6f, 18.5f, 12f, 21f)
                curveTo(9.4f, 18.5f, 8.2f, 15.3f, 8.2f, 12f)
                curveTo(8.2f, 8.7f, 9.4f, 5.5f, 12f, 3f)
            }
        }
    }

    val Compass: ImageVector by lazy {
        strokeIcon("Compass") {
            linePath {
                moveTo(21f, 12f)
                curveTo(21f, 16.97f, 16.97f, 21f, 12f, 21f)
                curveTo(7.03f, 21f, 3f, 16.97f, 3f, 12f)
                curveTo(3f, 7.03f, 7.03f, 3f, 12f, 3f)
                curveTo(16.97f, 3f, 21f, 7.03f, 21f, 12f)
                close()
            }
            linePath(fillAlpha = 0.16f) {
                moveTo(16.2f, 7.8f)
                lineTo(14.1f, 14.1f)
                lineTo(7.8f, 16.2f)
                lineTo(9.9f, 9.9f)
                close()
            }
        }
    }

    val ShieldCheck: ImageVector by lazy {
        strokeIcon("ShieldCheck") {
            linePath(fillAlpha = 0.14f) {
                moveTo(12f, 2.8f)
                lineTo(19.2f, 5.8f)
                verticalLineTo(11.6f)
                curveTo(19.2f, 16.3f, 16.1f, 19.8f, 12f, 21.3f)
                curveTo(7.9f, 19.8f, 4.8f, 16.3f, 4.8f, 11.6f)
                verticalLineTo(5.8f)
                close()
            }
            linePath {
                moveTo(9.1f, 12.1f); lineTo(11.2f, 14.2f); lineTo(15.2f, 9.8f)
            }
        }
    }

    val ShieldAlert: ImageVector by lazy {
        strokeIcon("ShieldAlert") {
            linePath(fillAlpha = 0.14f) {
                moveTo(12f, 2.8f)
                lineTo(19.2f, 5.8f)
                verticalLineTo(11.6f)
                curveTo(19.2f, 16.3f, 16.1f, 19.8f, 12f, 21.3f)
                curveTo(7.9f, 19.8f, 4.8f, 16.3f, 4.8f, 11.6f)
                verticalLineTo(5.8f)
                close()
            }
            linePath(strokeWidth = 2.0f) {
                moveTo(12f, 8.2f); verticalLineTo(12.6f)
                moveTo(12f, 15.8f); verticalLineTo(15.9f)
            }
        }
    }

    val Lock: ImageVector by lazy {
        strokeIcon("Lock") {
            linePath {
                moveTo(7f, 10.5f)
                horizontalLineTo(17f)
                curveTo(18.1f, 10.5f, 19f, 11.4f, 19f, 12.5f)
                verticalLineTo(18.5f)
                curveTo(19f, 19.6f, 18.1f, 20.5f, 17f, 20.5f)
                horizontalLineTo(7f)
                curveTo(5.9f, 20.5f, 5f, 19.6f, 5f, 18.5f)
                verticalLineTo(12.5f)
                curveTo(5f, 11.4f, 5.9f, 10.5f, 7f, 10.5f)
                close()
                moveTo(8.2f, 10.5f)
                verticalLineTo(7.5f)
                curveTo(8.2f, 5.4f, 9.9f, 3.7f, 12f, 3.7f)
                curveTo(14.1f, 3.7f, 15.8f, 5.4f, 15.8f, 7.5f)
                verticalLineTo(10.5f)
            }
        }
    }

    val Sparkles: ImageVector by lazy {
        strokeIcon("Sparkles") {
            linePath(fillAlpha = 0.16f) {
                moveTo(11.5f, 3f)
                curveTo(12.1f, 7.2f, 14.8f, 9.9f, 19f, 10.5f)
                curveTo(14.8f, 11.1f, 12.1f, 13.8f, 11.5f, 18f)
                curveTo(10.9f, 13.8f, 8.2f, 11.1f, 4f, 10.5f)
                curveTo(8.2f, 9.9f, 10.9f, 7.2f, 11.5f, 3f)
                close()
            }
            linePath {
                moveTo(18.5f, 15.8f); verticalLineTo(19.8f)
                moveTo(16.5f, 17.8f); horizontalLineTo(20.5f)
            }
        }
    }

    val MoreHorizontal: ImageVector by lazy {
        strokeIcon("MoreHorizontal") {
            solidPath {
                moveTo(6.5f, 12f)
                arcTo(1.5f, 1.5f, 0f, true, true, 3.5f, 12f)
                arcTo(1.5f, 1.5f, 0f, true, true, 6.5f, 12f)
                close()
                moveTo(13.5f, 12f)
                arcTo(1.5f, 1.5f, 0f, true, true, 10.5f, 12f)
                arcTo(1.5f, 1.5f, 0f, true, true, 13.5f, 12f)
                close()
                moveTo(20.5f, 12f)
                arcTo(1.5f, 1.5f, 0f, true, true, 17.5f, 12f)
                arcTo(1.5f, 1.5f, 0f, true, true, 20.5f, 12f)
                close()
            }
        }
    }

    val BookOpen: ImageVector by lazy {
        strokeIcon("BookOpen") {
            linePath {
                moveTo(12f, 6.2f)
                curveTo(10.2f, 4.9f, 7.3f, 4.5f, 3.8f, 5f)
                verticalLineTo(18.5f)
                curveTo(7.3f, 18f, 10.2f, 18.4f, 12f, 19.7f)
                curveTo(13.8f, 18.4f, 16.7f, 18f, 20.2f, 18.5f)
                verticalLineTo(5f)
                curveTo(16.7f, 4.5f, 13.8f, 4.9f, 12f, 6.2f)
                close()
                moveTo(12f, 6.2f); verticalLineTo(19.7f)
            }
        }
    }

    val Bookmark: ImageVector by lazy {
        strokeIcon("Bookmark") {
            linePath {
                moveTo(6f, 4f)
                horizontalLineTo(18f)
                curveTo(18.6f, 4f, 19f, 4.4f, 19f, 5f)
                verticalLineTo(20.2f)
                lineTo(12f, 16f)
                lineTo(5f, 20.2f)
                verticalLineTo(5f)
                curveTo(5f, 4.4f, 5.4f, 4f, 6f, 4f)
                close()
            }
        }
    }

    val BookmarkFilled: ImageVector by lazy {
        strokeIcon("BookmarkFilled") {
            linePath(fillAlpha = 0.28f) {
                moveTo(6f, 4f)
                horizontalLineTo(18f)
                curveTo(18.6f, 4f, 19f, 4.4f, 19f, 5f)
                verticalLineTo(20.2f)
                lineTo(12f, 16f)
                lineTo(5f, 20.2f)
                verticalLineTo(5f)
                curveTo(5f, 4.4f, 5.4f, 4f, 6f, 4f)
                close()
            }
        }
    }

    val History: ImageVector by lazy {
        strokeIcon("History") {
            linePath {
                moveTo(3.8f, 12f)
                curveTo(3.8f, 16.53f, 7.47f, 20.2f, 12f, 20.2f)
                curveTo(16.53f, 20.2f, 20.2f, 16.53f, 20.2f, 12f)
                curveTo(20.2f, 7.47f, 16.53f, 3.8f, 12f, 3.8f)
                curveTo(9.1f, 3.8f, 6.5f, 5.3f, 5.1f, 7.6f)
                moveTo(4.2f, 4.2f); verticalLineTo(8f); horizontalLineTo(8f)
                moveTo(12f, 7.8f); verticalLineTo(12.2f); lineTo(15.2f, 14.2f)
            }
        }
    }

    val Zap: ImageVector by lazy {
        strokeIcon("Zap") {
            linePath(fillAlpha = 0.16f) {
                moveTo(13f, 2.8f)
                lineTo(4.5f, 13.5f)
                horizontalLineTo(11.5f)
                lineTo(10.8f, 21.2f)
                lineTo(19.5f, 10.5f)
                horizontalLineTo(12.5f)
                close()
            }
        }
    }

    val Desktop: ImageVector by lazy {
        strokeIcon("Desktop") {
            linePath {
                moveTo(4f, 5f)
                horizontalLineTo(20f)
                curveTo(20.6f, 5f, 21f, 5.4f, 21f, 6f)
                verticalLineTo(15f)
                curveTo(21f, 15.6f, 20.6f, 16f, 20f, 16f)
                horizontalLineTo(4f)
                curveTo(3.4f, 16f, 3f, 15.6f, 3f, 15f)
                verticalLineTo(6f)
                curveTo(3f, 5.4f, 3.4f, 5f, 4f, 5f)
                close()
                moveTo(8.5f, 20f); horizontalLineTo(15.5f)
                moveTo(12f, 16f); verticalLineTo(20f)
            }
        }
    }

    val Share: ImageVector by lazy {
        strokeIcon("Share") {
            linePath {
                moveTo(12f, 3.5f); verticalLineTo(15f)
                moveTo(7.5f, 8f); lineTo(12f, 3.5f); lineTo(16.5f, 8f)
                moveTo(5f, 13f)
                verticalLineTo(18.5f)
                curveTo(5f, 19.6f, 5.9f, 20.5f, 7f, 20.5f)
                horizontalLineTo(17f)
                curveTo(18.1f, 20.5f, 19f, 19.6f, 19f, 18.5f)
                verticalLineTo(13f)
            }
        }
    }

    val Copy: ImageVector by lazy {
        strokeIcon("Copy") {
            linePath {
                moveTo(9.5f, 9.5f)
                horizontalLineTo(18.5f)
                curveTo(19.3f, 9.5f, 20f, 10.2f, 20f, 11f)
                verticalLineTo(18.5f)
                curveTo(20f, 19.3f, 19.3f, 20f, 18.5f, 20f)
                horizontalLineTo(9.5f)
                curveTo(8.7f, 20f, 8f, 19.3f, 8f, 18.5f)
                verticalLineTo(11f)
                curveTo(8f, 10.2f, 8.7f, 9.5f, 9.5f, 9.5f)
                close()
                moveTo(16f, 9.5f)
                verticalLineTo(5.5f)
                curveTo(16f, 4.7f, 15.3f, 4f, 14.5f, 4f)
                horizontalLineTo(5.5f)
                curveTo(4.7f, 4f, 4f, 4.7f, 4f, 5.5f)
                verticalLineTo(14.5f)
                curveTo(4f, 15.3f, 4.7f, 16f, 5.5f, 16f)
                horizontalLineTo(8f)
            }
        }
    }

    val ExternalLink: ImageVector by lazy {
        strokeIcon("ExternalLink") {
            linePath {
                moveTo(14f, 4f); horizontalLineTo(20f); verticalLineTo(10f)
                moveTo(20f, 4f); lineTo(10.5f, 13.5f)
                moveTo(18f, 13.5f)
                verticalLineTo(18.5f)
                curveTo(18f, 19.3f, 17.3f, 20f, 16.5f, 20f)
                horizontalLineTo(5.5f)
                curveTo(4.7f, 20f, 4f, 19.3f, 4f, 18.5f)
                verticalLineTo(7.5f)
                curveTo(4f, 6.7f, 4.7f, 6f, 5.5f, 6f)
                horizontalLineTo(10.5f)
            }
        }
    }

    val Layers: ImageVector by lazy {
        strokeIcon("Layers") {
            linePath {
                moveTo(12f, 3.5f); lineTo(21f, 8.2f); lineTo(12f, 12.9f); lineTo(3f, 8.2f); close()
                moveTo(3f, 12.5f); lineTo(12f, 17.2f); lineTo(21f, 12.5f)
                moveTo(3f, 16.5f); lineTo(12f, 21f); lineTo(21f, 16.5f)
            }
        }
    }

    val Palette: ImageVector by lazy {
        strokeIcon("Palette") {
            linePath {
                moveTo(12f, 3f)
                curveTo(7.03f, 3f, 3f, 6.8f, 3f, 11.5f)
                curveTo(3f, 16.2f, 7.03f, 20f, 12f, 20f)
                curveTo(13.4f, 20f, 14.5f, 18.9f, 14.5f, 17.5f)
                curveTo(14.5f, 16.8f, 14.2f, 16.2f, 13.8f, 15.8f)
                curveTo(13.4f, 15.4f, 13.2f, 14.9f, 13.2f, 14.3f)
                curveTo(13.2f, 13.1f, 14.2f, 12.2f, 15.4f, 12.2f)
                horizontalLineTo(17.8f)
                curveTo(19.6f, 12.2f, 21f, 10.7f, 21f, 8.9f)
                curveTo(21f, 5.6f, 17f, 3f, 12f, 3f)
                close()
            }
            solidPath {
                moveTo(8.5f, 9f); arcTo(1.2f, 1.2f, 0f, true, true, 6.1f, 9f); arcTo(1.2f, 1.2f, 0f, true, true, 8.5f, 9f); close()
                moveTo(13f, 7.5f); arcTo(1.2f, 1.2f, 0f, true, true, 10.6f, 7.5f); arcTo(1.2f, 1.2f, 0f, true, true, 13f, 7.5f); close()
                moveTo(17.2f, 9f); arcTo(1.2f, 1.2f, 0f, true, true, 14.8f, 9f); arcTo(1.2f, 1.2f, 0f, true, true, 17.2f, 9f); close()
            }
        }
    }

    val Sliders: ImageVector by lazy {
        strokeIcon("Sliders") {
            linePath {
                moveTo(4f, 6.5f); horizontalLineTo(10f)
                moveTo(14f, 6.5f); horizontalLineTo(20f)
                moveTo(12f, 4.2f); verticalLineTo(8.8f)
                moveTo(4f, 12f); horizontalLineTo(14f)
                moveTo(18f, 12f); horizontalLineTo(20f)
                moveTo(16f, 9.7f); verticalLineTo(14.3f)
                moveTo(4f, 17.5f); horizontalLineTo(7f)
                moveTo(11f, 17.5f); horizontalLineTo(20f)
                moveTo(9f, 15.2f); verticalLineTo(19.8f)
            }
        }
    }

    val Trash: ImageVector by lazy {
        strokeIcon("Trash") {
            linePath {
                moveTo(4.5f, 6.5f); horizontalLineTo(19.5f)
                moveTo(9.5f, 6.5f); verticalLineTo(4.5f); horizontalLineTo(14.5f); verticalLineTo(6.5f)
                moveTo(6.5f, 6.5f)
                lineTo(7.3f, 19.2f)
                curveTo(7.4f, 20f, 8f, 20.5f, 8.8f, 20.5f)
                horizontalLineTo(15.2f)
                curveTo(16f, 20.5f, 16.6f, 20f, 16.7f, 19.2f)
                lineTo(17.5f, 6.5f)
            }
        }
    }

    val Download: ImageVector by lazy {
        strokeIcon("Download") {
            linePath {
                moveTo(12f, 4f); verticalLineTo(15.2f)
                moveTo(7.5f, 11f); lineTo(12f, 15.5f); lineTo(16.5f, 11f)
                moveTo(4.5f, 19.5f); horizontalLineTo(19.5f)
            }
        }
    }

    val Terminal: ImageVector by lazy {
        strokeIcon("Terminal") {
            linePath {
                moveTo(4f, 5f)
                horizontalLineTo(20f)
                curveTo(20.6f, 5f, 21f, 5.4f, 21f, 6f)
                verticalLineTo(18f)
                curveTo(21f, 18.6f, 20.6f, 19f, 20f, 19f)
                horizontalLineTo(4f)
                curveTo(3.4f, 19f, 3f, 18.6f, 3f, 18f)
                verticalLineTo(6f)
                curveTo(3f, 5.4f, 3.4f, 5f, 4f, 5f)
                close()
                moveTo(7f, 9.5f); lineTo(10f, 12f); lineTo(7f, 14.5f)
                moveTo(12f, 14.8f); horizontalLineTo(16.5f)
            }
        }
    }

    val Mic: ImageVector by lazy {
        strokeIcon("Mic") {
            linePath(fillAlpha = 0.14f) {
                moveTo(12f, 3.5f)
                curveTo(13.66f, 3.5f, 15f, 4.84f, 15f, 6.5f)
                verticalLineTo(11.5f)
                curveTo(15f, 13.16f, 13.66f, 14.5f, 12f, 14.5f)
                curveTo(10.34f, 14.5f, 9f, 13.16f, 9f, 11.5f)
                verticalLineTo(6.5f)
                curveTo(9f, 4.84f, 10.34f, 3.5f, 12f, 3.5f)
                close()
            }
            linePath {
                moveTo(6f, 11f)
                curveTo(6f, 14.31f, 8.69f, 17f, 12f, 17f)
                curveTo(15.31f, 17f, 18f, 14.31f, 18f, 11f)
                moveTo(12f, 17f); verticalLineTo(20.5f)
                moveTo(8.8f, 20.5f); horizontalLineTo(15.2f)
            }
        }
    }

    val ArrowUpCircle: ImageVector by lazy {
        strokeIcon("ArrowUpCircle") {
            linePath(fillAlpha = 0.14f) {
                moveTo(21f, 12f)
                curveTo(21f, 16.97f, 16.97f, 21f, 12f, 21f)
                curveTo(7.03f, 21f, 3f, 16.97f, 3f, 12f)
                curveTo(3f, 7.03f, 7.03f, 3f, 12f, 3f)
                curveTo(16.97f, 3f, 21f, 7.03f, 21f, 12f)
                close()
            }
            linePath {
                moveTo(12f, 16.2f); verticalLineTo(7.8f)
                moveTo(8.5f, 11.3f); lineTo(12f, 7.8f); lineTo(15.5f, 11.3f)
            }
        }
    }

    val Settings: ImageVector by lazy {
        strokeIcon("Settings") {
            linePath {
                moveTo(12f, 15.2f)
                curveTo(13.77f, 15.2f, 15.2f, 13.77f, 15.2f, 12f)
                curveTo(15.2f, 10.23f, 13.77f, 8.8f, 12f, 8.8f)
                curveTo(10.23f, 8.8f, 8.8f, 10.23f, 8.8f, 12f)
                curveTo(8.8f, 13.77f, 10.23f, 15.2f, 12f, 15.2f)
                close()
                moveTo(12f, 3.2f); verticalLineTo(5.4f)
                moveTo(12f, 18.6f); verticalLineTo(20.8f)
                moveTo(3.2f, 12f); horizontalLineTo(5.4f)
                moveTo(18.6f, 12f); horizontalLineTo(20.8f)
                moveTo(5.8f, 5.8f); lineTo(7.4f, 7.4f)
                moveTo(16.6f, 16.6f); lineTo(18.2f, 18.2f)
                moveTo(18.2f, 5.8f); lineTo(16.6f, 7.4f)
                moveTo(7.4f, 16.6f); lineTo(5.8f, 18.2f)
            }
        }
    }

    val Eye: ImageVector by lazy {
        strokeIcon("Eye") {
            linePath {
                moveTo(2.5f, 12f)
                curveTo(4.4f, 7.8f, 7.9f, 5.5f, 12f, 5.5f)
                curveTo(16.1f, 5.5f, 19.6f, 7.8f, 21.5f, 12f)
                curveTo(19.6f, 16.2f, 16.1f, 18.5f, 12f, 18.5f)
                curveTo(7.9f, 18.5f, 4.4f, 16.2f, 2.5f, 12f)
                close()
                moveTo(14.5f, 12f)
                curveTo(14.5f, 13.38f, 13.38f, 14.5f, 12f, 14.5f)
                curveTo(10.62f, 14.5f, 9.5f, 13.38f, 9.5f, 12f)
                curveTo(9.5f, 10.62f, 10.62f, 9.5f, 12f, 9.5f)
                curveTo(13.38f, 9.5f, 14.5f, 10.62f, 14.5f, 12f)
                close()
            }
        }
    }

    val Video: ImageVector by lazy {
        strokeIcon("Video") {
            linePath(fillAlpha = 0.12f) {
                moveTo(4f, 6f)
                horizontalLineTo(16f)
                curveTo(16.8f, 6f, 17.5f, 6.7f, 17.5f, 7.5f)
                verticalLineTo(16.5f)
                curveTo(17.5f, 17.3f, 16.8f, 18f, 16f, 18f)
                horizontalLineTo(4f)
                curveTo(3.2f, 18f, 2.5f, 17.3f, 2.5f, 16.5f)
                verticalLineTo(7.5f)
                curveTo(2.5f, 6.7f, 3.2f, 6f, 4f, 6f)
                close()
            }
            linePath {
                moveTo(17.5f, 10.2f); lineTo(21.5f, 7.6f); verticalLineTo(16.4f); lineTo(17.5f, 13.8f)
            }
        }
    }

    val Translate: ImageVector by lazy {
        strokeIcon("Translate") {
            linePath {
                // Left Chinese-style character stroke (`文`)
                moveTo(3.5f, 6.2f); horizontalLineTo(12.5f)
                moveTo(8f, 3.8f); verticalLineTo(6.2f)
                moveTo(10.8f, 6.2f); curveTo(9.8f, 10.2f, 7.4f, 13.2f, 4.2f, 15.2f)
                moveTo(5.8f, 8.8f); curveTo(7.2f, 11.2f, 9.2f, 13.2f, 11.6f, 14.8f)
                // Right Latin `A`
                moveTo(13.2f, 19.8f); lineTo(16.8f, 10.5f); lineTo(20.4f, 19.8f)
                moveTo(14.5f, 16.8f); horizontalLineTo(19.1f)
            }
        }
    }
}
