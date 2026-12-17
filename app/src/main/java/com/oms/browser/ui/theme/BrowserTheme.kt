package com.oms.browser.ui.theme

import android.content.Context
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

enum class BrowserAppearanceMode(val key: String, val label: String) {
    SYSTEM("system", "跟随系统"),
    LIGHT("light", "素昼浅色"),
    DARK("dark", "玄夜深色");

    companion object {
        fun fromKey(k: String?): BrowserAppearanceMode =
            entries.firstOrNull { it.key == k } ?: SYSTEM
    }
}

enum class BrowserThemeStyle(
    val key: String,
    val title: String,
    val subtitle: String,
    val swatchLight: Color,
    val swatchDark: Color,
    val swatchAccent: Color
) {
    QINGJIAN_INK(
        key = "qingjian_ink",
        title = "素笺 · 玄墨",
        subtitle = "东方温润宣纸暖白与纯净 OLED 曜黑，青瓷微光点缀",
        swatchLight = Color(0xFFFAF9F5),
        swatchDark = Color(0xFF0B0D10),
        swatchAccent = Color(0xFF0F766E)
    ),
    PURE_MONO(
        key = "pure_mono",
        title = "极简 · 纯粹",
        subtitle = "无色相高对比黑白灰阶，极致克制与专注",
        swatchLight = Color(0xFFFFFFFF),
        swatchDark = Color(0xFF000000),
        swatchAccent = Color(0xFF171717)
    ),
    GEMINI_AURORA(
        key = "gemini_aurora",
        title = "星云 · 流光",
        subtitle = "冰透晨雾白与深空星辰蓝紫微光",
        swatchLight = Color(0xFFF8FAFD),
        swatchDark = Color(0xFF0A0E17),
        swatchAccent = Color(0xFF4F46E5)
    ),
    BOTANICAL_SAGE(
        key = "botanical_sage",
        title = "松烟 · 苔痕",
        subtitle = "自然亚麻米白与暗夜松林，长文精读护眼首选",
        swatchLight = Color(0xFFF6F8F5),
        swatchDark = Color(0xFF0A100D),
        swatchAccent = Color(0xFF1F6F50)
    ),
    WARM_AMBER(
        key = "warm_amber",
        title = "琥珀 · 暖咖",
        subtitle = "羊皮纸暖米调与黑胡桃深褐，夜间零蓝光刺激",
        swatchLight = Color(0xFFFBF7F0),
        swatchDark = Color(0xFF110D0B),
        swatchAccent = Color(0xFFD97706)
    );

    companion object {
        fun fromKey(k: String?): BrowserThemeStyle =
            entries.firstOrNull { it.key == k } ?: QINGJIAN_INK
    }
}

@Immutable
data class BrowserColorPalette(
    val isDark: Boolean,
    val canvas: Color,
    val barSurface: Color,
    val sheetSurface: Color,
    val pillSurface: Color,
    val cardSurface: Color,
    val subtleSurface: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val hairline: Color,
    val strongBorder: Color,
    val accent: Color,
    val accentSoft: Color,
    val onAccent: Color,
    val primaryBtnBg: Color,
    val primaryBtnFg: Color,
    val success: Color,
    val successSoft: Color,
    val warning: Color,
    val warningSoft: Color,
    val danger: Color,
    val dangerSoft: Color
)

data class BrowserThemeSettings(
    val mode: BrowserAppearanceMode = BrowserAppearanceMode.SYSTEM,
    val style: BrowserThemeStyle = BrowserThemeStyle.QINGJIAN_INK
)

enum class BrowserToastKind {
    INFO,
    SUCCESS,
    WARNING
}

data class BrowserToastMessage(
    val id: Long,
    val text: String,
    val kind: BrowserToastKind = BrowserToastKind.INFO
)

object BrowserThemeController {
    private const val PREFS_NAME = "oms_browser_theme_v1"
    private const val KEY_MODE = "appearance_mode"
    private const val KEY_STYLE = "theme_style"

    private val _settingsFlow = MutableStateFlow(BrowserThemeSettings())
    val settingsFlow: StateFlow<BrowserThemeSettings> = _settingsFlow

    @Volatile
    private var initialized = false

    fun ensureLoaded(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            _settingsFlow.value = BrowserThemeSettings(
                mode = BrowserAppearanceMode.fromKey(prefs.getString(KEY_MODE, null)),
                style = BrowserThemeStyle.fromKey(prefs.getString(KEY_STYLE, null))
            )
            initialized = true
        }
    }

    fun setAppearanceMode(context: Context, mode: BrowserAppearanceMode) {
        ensureLoaded(context)
        _settingsFlow.value = _settingsFlow.value.copy(mode = mode)
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_MODE, mode.key).apply()
    }

    fun setThemeStyle(context: Context, style: BrowserThemeStyle) {
        ensureLoaded(context)
        _settingsFlow.value = _settingsFlow.value.copy(style = style)
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_STYLE, style.key).apply()
    }

    fun cycleAppearanceMode(context: Context) {
        ensureLoaded(context)
        val next = when (_settingsFlow.value.mode) {
            BrowserAppearanceMode.SYSTEM -> BrowserAppearanceMode.LIGHT
            BrowserAppearanceMode.LIGHT -> BrowserAppearanceMode.DARK
            BrowserAppearanceMode.DARK -> BrowserAppearanceMode.SYSTEM
        }
        setAppearanceMode(context, next)
    }
}

object BrowserFeedbackController {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _toastFlow = MutableStateFlow<BrowserToastMessage?>(null)
    val toastFlow: StateFlow<BrowserToastMessage?> = _toastFlow
    private var dismissJob: Job? = null

    fun show(text: String, kind: BrowserToastKind = BrowserToastKind.INFO, durationMs: Long = 2400L) {
        if (text.isBlank()) return
        val msg = BrowserToastMessage(System.nanoTime(), text, kind)
        _toastFlow.value = msg
        dismissJob?.cancel()
        dismissJob = scope.launch {
            delay(durationMs)
            if (_toastFlow.value?.id == msg.id) _toastFlow.value = null
        }
    }

    fun dismiss() {
        dismissJob?.cancel()
        _toastFlow.value = null
    }
}

fun buildBrowserPalette(style: BrowserThemeStyle, dark: Boolean): BrowserColorPalette {
    return when (style) {
        BrowserThemeStyle.QINGJIAN_INK -> if (!dark) {
            BrowserColorPalette(
                isDark = false,
                canvas = Color(0xFFFAF9F5),
                barSurface = Color(0xF5FAF9F5),
                sheetSurface = Color(0xFFF5F3EC),
                pillSurface = Color(0xFFFFFFFF),
                cardSurface = Color(0xFFFFFFFF),
                subtleSurface = Color(0xFFF0EDE5),
                textPrimary = Color(0xFF171715),
                textSecondary = Color(0xFF575651),
                textTertiary = Color(0xFF8B8981),
                hairline = Color(0x14000000),
                strongBorder = Color(0x26000000),
                accent = Color(0xFF0F766E),
                accentSoft = Color(0x1A0F766E),
                onAccent = Color(0xFFFFFFFF),
                primaryBtnBg = Color(0xFF171715),
                primaryBtnFg = Color(0xFFFAF9F5),
                success = Color(0xFF059669),
                successSoft = Color(0x18059669),
                warning = Color(0xFFD97706),
                warningSoft = Color(0x1AD97706),
                danger = Color(0xFFDC2626),
                dangerSoft = Color(0x18DC2626)
            )
        } else {
            BrowserColorPalette(
                isDark = true,
                canvas = Color(0xFF0A0C0F),
                barSurface = Color(0xF20D1014),
                sheetSurface = Color(0xFF12151B),
                pillSurface = Color(0xFF1A1E26),
                cardSurface = Color(0xFF14181F),
                subtleSurface = Color(0xFF181C24),
                textPrimary = Color(0xFFECEFF4),
                textSecondary = Color(0xFF9AA3B2),
                textTertiary = Color(0xFF667082),
                hairline = Color(0x17FFFFFF),
                strongBorder = Color(0x2BFFFFFF),
                accent = Color(0xFF2DD4BF),
                accentSoft = Color(0x222DD4BF),
                onAccent = Color(0xFF042F2E),
                primaryBtnBg = Color(0xFFF1F5F9),
                primaryBtnFg = Color(0xFF0A0C0F),
                success = Color(0xFF34D399),
                successSoft = Color(0x2210B981),
                warning = Color(0xFFFBBF24),
                warningSoft = Color(0x22F59E0B),
                danger = Color(0xFFF87171),
                dangerSoft = Color(0x24EF4444)
            )
        }

        BrowserThemeStyle.PURE_MONO -> if (!dark) {
            BrowserColorPalette(
                isDark = false,
                canvas = Color(0xFFFFFFFF),
                barSurface = Color(0xF7FFFFFF),
                sheetSurface = Color(0xFFF7F7F7),
                pillSurface = Color(0xFFF3F3F3),
                cardSurface = Color(0xFFFAFAFA),
                subtleSurface = Color(0xFFF1F1F1),
                textPrimary = Color(0xFF0D0D0D),
                textSecondary = Color(0xFF5C5C5C),
                textTertiary = Color(0xFF8E8E8E),
                hairline = Color(0x14000000),
                strongBorder = Color(0x24000000),
                accent = Color(0xFF171717),
                accentSoft = Color(0x12000000),
                onAccent = Color(0xFFFFFFFF),
                primaryBtnBg = Color(0xFF0D0D0D),
                primaryBtnFg = Color(0xFFFFFFFF),
                success = Color(0xFF10A37F),
                successSoft = Color(0x1810A37F),
                warning = Color(0xFFD97706),
                warningSoft = Color(0x1AD97706),
                danger = Color(0xFFDC2626),
                dangerSoft = Color(0x18DC2626)
            )
        } else {
            BrowserColorPalette(
                isDark = true,
                canvas = Color(0xFF000000),
                barSurface = Color(0xF2080808),
                sheetSurface = Color(0xFF111111),
                pillSurface = Color(0xFF1D1D1D),
                cardSurface = Color(0xFF141414),
                subtleSurface = Color(0xFF191919),
                textPrimary = Color(0xFFECECEC),
                textSecondary = Color(0xFF9B9B9B),
                textTertiary = Color(0xFF686868),
                hairline = Color(0x18FFFFFF),
                strongBorder = Color(0x2BFFFFFF),
                accent = Color(0xFFEAEAEA),
                accentSoft = Color(0x1FFFFFFF),
                onAccent = Color(0xFF0D0D0D),
                primaryBtnBg = Color(0xFFFFFFFF),
                primaryBtnFg = Color(0xFF000000),
                success = Color(0xFF34D399),
                successSoft = Color(0x2210B981),
                warning = Color(0xFFFBBF24),
                warningSoft = Color(0x22F59E0B),
                danger = Color(0xFFF87171),
                dangerSoft = Color(0x24EF4444)
            )
        }

        BrowserThemeStyle.GEMINI_AURORA -> if (!dark) {
            BrowserColorPalette(
                isDark = false,
                canvas = Color(0xFFF8FAFD),
                barSurface = Color(0xF5F8FAFD),
                sheetSurface = Color(0xFFEEF3FA),
                pillSurface = Color(0xFFFFFFFF),
                cardSurface = Color(0xFFFFFFFF),
                subtleSurface = Color(0xFFECF1F9),
                textPrimary = Color(0xFF131824),
                textSecondary = Color(0xFF525E75),
                textTertiary = Color(0xFF8390A7),
                hairline = Color(0x141E293B),
                strongBorder = Color(0x261E293B),
                accent = Color(0xFF4F46E5),
                accentSoft = Color(0x1A4F46E5),
                onAccent = Color(0xFFFFFFFF),
                primaryBtnBg = Color(0xFF3B5BDB),
                primaryBtnFg = Color(0xFFFFFFFF),
                success = Color(0xFF059669),
                successSoft = Color(0x18059669),
                warning = Color(0xFFD97706),
                warningSoft = Color(0x1AD97706),
                danger = Color(0xFFDC2626),
                dangerSoft = Color(0x18DC2626)
            )
        } else {
            BrowserColorPalette(
                isDark = true,
                canvas = Color(0xFF0A0E17),
                barSurface = Color(0xF20D121E),
                sheetSurface = Color(0xFF111726),
                pillSurface = Color(0xFF182032),
                cardSurface = Color(0xFF131928),
                subtleSurface = Color(0xFF161E30),
                textPrimary = Color(0xFFEDF2FA),
                textSecondary = Color(0xFF94A3B8),
                textTertiary = Color(0xFF5F6F87),
                hairline = Color(0x18FFFFFF),
                strongBorder = Color(0x2CFFFFFF),
                accent = Color(0xFF818CF8),
                accentSoft = Color(0x246366F1),
                onAccent = Color(0xFF0F172A),
                primaryBtnBg = Color(0xFF6366F1),
                primaryBtnFg = Color(0xFFFFFFFF),
                success = Color(0xFF34D399),
                successSoft = Color(0x2210B981),
                warning = Color(0xFFFBBF24),
                warningSoft = Color(0x22F59E0B),
                danger = Color(0xFFF87171),
                dangerSoft = Color(0x24EF4444)
            )
        }

        BrowserThemeStyle.BOTANICAL_SAGE -> if (!dark) {
            BrowserColorPalette(
                isDark = false,
                canvas = Color(0xFFF6F8F5),
                barSurface = Color(0xF5F6F8F5),
                sheetSurface = Color(0xFFECF1EA),
                pillSurface = Color(0xFFFFFFFF),
                cardSurface = Color(0xFFFFFFFF),
                subtleSurface = Color(0xFFE9EFE7),
                textPrimary = Color(0xFF151F18),
                textSecondary = Color(0xFF4E6054),
                textTertiary = Color(0xFF7D8E82),
                hairline = Color(0x140F291A),
                strongBorder = Color(0x260F291A),
                accent = Color(0xFF1F6F50),
                accentSoft = Color(0x1A1F6F50),
                onAccent = Color(0xFFFFFFFF),
                primaryBtnBg = Color(0xFF1B4D38),
                primaryBtnFg = Color(0xFFF6F8F5),
                success = Color(0xFF059669),
                successSoft = Color(0x18059669),
                warning = Color(0xFFD97706),
                warningSoft = Color(0x1AD97706),
                danger = Color(0xFFDC2626),
                dangerSoft = Color(0x18DC2626)
            )
        } else {
            BrowserColorPalette(
                isDark = true,
                canvas = Color(0xFF0A100D),
                barSurface = Color(0xF20D1410),
                sheetSurface = Color(0xFF111915),
                pillSurface = Color(0xFF18241E),
                cardSurface = Color(0xFF121C17),
                subtleSurface = Color(0xFF15201B),
                textPrimary = Color(0xFFE8F1EB),
                textSecondary = Color(0xFF92A89B),
                textTertiary = Color(0xFF5F7568),
                hairline = Color(0x16FFFFFF),
                strongBorder = Color(0x28FFFFFF),
                accent = Color(0xFF34D399),
                accentSoft = Color(0x2210B981),
                onAccent = Color(0xFF052E16),
                primaryBtnBg = Color(0xFF10B981),
                primaryBtnFg = Color(0xFF042214),
                success = Color(0xFF34D399),
                successSoft = Color(0x2210B981),
                warning = Color(0xFFFBBF24),
                warningSoft = Color(0x22F59E0B),
                danger = Color(0xFFF87171),
                dangerSoft = Color(0x24EF4444)
            )
        }

        BrowserThemeStyle.WARM_AMBER -> if (!dark) {
            BrowserColorPalette(
                isDark = false,
                canvas = Color(0xFFFBF7F0),
                barSurface = Color(0xF5FBF7F0),
                sheetSurface = Color(0xFFF3ECE1),
                pillSurface = Color(0xFFFFFDF9),
                cardSurface = Color(0xFFFFFDF9),
                subtleSurface = Color(0xFFF1E9DF),
                textPrimary = Color(0xFF231912),
                textSecondary = Color(0xFF6A5A4D),
                textTertiary = Color(0xFF9B8A7C),
                hairline = Color(0x142A1808),
                strongBorder = Color(0x262A1808),
                accent = Color(0xFFB45309),
                accentSoft = Color(0x1AB45309),
                onAccent = Color(0xFFFFFFFF),
                primaryBtnBg = Color(0xFF78350F),
                primaryBtnFg = Color(0xFFFFFDF9),
                success = Color(0xFF059669),
                successSoft = Color(0x18059669),
                warning = Color(0xFFD97706),
                warningSoft = Color(0x1AD97706),
                danger = Color(0xFFDC2626),
                dangerSoft = Color(0x18DC2626)
            )
        } else {
            BrowserColorPalette(
                isDark = true,
                canvas = Color(0xFF100D0B),
                barSurface = Color(0xF214100D),
                sheetSurface = Color(0xFF181410),
                pillSurface = Color(0xFF221C18),
                cardSurface = Color(0xFF181411),
                subtleSurface = Color(0xFF1C1714),
                textPrimary = Color(0xFFF2E9E1),
                textSecondary = Color(0xFFA8998C),
                textTertiary = Color(0xFF736559),
                hairline = Color(0x16FFFFFF),
                strongBorder = Color(0x28FFFFFF),
                accent = Color(0xFFF59E0B),
                accentSoft = Color(0x24F59E0B),
                onAccent = Color(0xFF241302),
                primaryBtnBg = Color(0xFFF59E0B),
                primaryBtnFg = Color(0xFF1C1004),
                success = Color(0xFF34D399),
                successSoft = Color(0x2210B981),
                warning = Color(0xFFFBBF24),
                warningSoft = Color(0x22F59E0B),
                danger = Color(0xFFF87171),
                dangerSoft = Color(0x24EF4444)
            )
        }
    }
}

@Composable
private fun animateBrowserPalette(target: BrowserColorPalette): BrowserColorPalette {
    val spec = tween<Color>(durationMillis = 220)
    return BrowserColorPalette(
        isDark = target.isDark,
        canvas = animateColorAsState(target.canvas, spec, label = "canvas").value,
        barSurface = animateColorAsState(target.barSurface, spec, label = "barSurface").value,
        sheetSurface = animateColorAsState(target.sheetSurface, spec, label = "sheetSurface").value,
        pillSurface = animateColorAsState(target.pillSurface, spec, label = "pillSurface").value,
        cardSurface = animateColorAsState(target.cardSurface, spec, label = "cardSurface").value,
        subtleSurface = animateColorAsState(target.subtleSurface, spec, label = "subtleSurface").value,
        textPrimary = animateColorAsState(target.textPrimary, spec, label = "textPrimary").value,
        textSecondary = animateColorAsState(target.textSecondary, spec, label = "textSecondary").value,
        textTertiary = animateColorAsState(target.textTertiary, spec, label = "textTertiary").value,
        hairline = animateColorAsState(target.hairline, spec, label = "hairline").value,
        strongBorder = animateColorAsState(target.strongBorder, spec, label = "strongBorder").value,
        accent = animateColorAsState(target.accent, spec, label = "accent").value,
        accentSoft = animateColorAsState(target.accentSoft, spec, label = "accentSoft").value,
        onAccent = animateColorAsState(target.onAccent, spec, label = "onAccent").value,
        primaryBtnBg = animateColorAsState(target.primaryBtnBg, spec, label = "primaryBtnBg").value,
        primaryBtnFg = animateColorAsState(target.primaryBtnFg, spec, label = "primaryBtnFg").value,
        success = animateColorAsState(target.success, spec, label = "success").value,
        successSoft = animateColorAsState(target.successSoft, spec, label = "successSoft").value,
        warning = animateColorAsState(target.warning, spec, label = "warning").value,
        warningSoft = animateColorAsState(target.warningSoft, spec, label = "warningSoft").value,
        danger = animateColorAsState(target.danger, spec, label = "danger").value,
        dangerSoft = animateColorAsState(target.dangerSoft, spec, label = "dangerSoft").value
    )
}

val LocalBrowserColors = staticCompositionLocalOf {
    buildBrowserPalette(BrowserThemeStyle.QINGJIAN_INK, dark = true)
}

object BrowserTheme {
    val colors: BrowserColorPalette
        @Composable get() = LocalBrowserColors.current
}

private val BrowserEditorialTypography = Typography(
    headlineSmall = TextStyle(
        fontSize = 22.sp,
        lineHeight = 29.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.3).sp
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.SemiBold
    ),
    bodyLarge = TextStyle(
        fontSize = 15.5.sp,
        lineHeight = 25.5.sp,
        fontWeight = FontWeight.Normal
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 21.sp,
        fontWeight = FontWeight.Normal
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium
    )
)

@Composable
fun BrowserThemeRoot(
    onDarkResolved: ((Boolean) -> Unit)? = null,
    onThemeResolved: ((Boolean, Int) -> Unit)? = null,
    content: @Composable () -> Unit
) {
    val settings by BrowserThemeController.settingsFlow.collectAsState()
    val systemDark = isSystemInDarkTheme()
    val effectiveDark = when (settings.mode) {
        BrowserAppearanceMode.SYSTEM -> systemDark
        BrowserAppearanceMode.LIGHT -> false
        BrowserAppearanceMode.DARK -> true
    }
    val targetPalette = buildBrowserPalette(settings.style, effectiveDark)
    val targetCanvasArgb = targetPalette.canvas.toArgb()
    if (onDarkResolved != null) {
        SideEffect { onDarkResolved(effectiveDark) }
    }
    if (onThemeResolved != null) {
        LaunchedEffect(effectiveDark, targetCanvasArgb) {
            onThemeResolved(effectiveDark, targetCanvasArgb)
        }
    }

    val palette = animateBrowserPalette(targetPalette)
    val materialScheme: ColorScheme = if (effectiveDark) {
        darkColorScheme(
            primary = palette.accent,
            onPrimary = palette.onAccent,
            background = palette.canvas,
            onBackground = palette.textPrimary,
            surface = palette.cardSurface,
            onSurface = palette.textPrimary,
            surfaceVariant = palette.subtleSurface,
            onSurfaceVariant = palette.textSecondary,
            outline = palette.hairline
        )
    } else {
        lightColorScheme(
            primary = palette.accent,
            onPrimary = palette.onAccent,
            background = palette.canvas,
            onBackground = palette.textPrimary,
            surface = palette.cardSurface,
            onSurface = palette.textPrimary,
            surfaceVariant = palette.subtleSurface,
            onSurfaceVariant = palette.textSecondary,
            outline = palette.hairline
        )
    }

    CompositionLocalProvider(LocalBrowserColors provides palette) {
        MaterialTheme(
            colorScheme = materialScheme,
            typography = BrowserEditorialTypography,
            content = content
        )
    }
}
