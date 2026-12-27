package com.pulsetv.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.pulsetv.core.data.ThemeMode

private val DarkPrimary = Color(0xFF80B4FF)
private val DarkOnPrimary = Color(0xFF002D5F)
private val DarkPrimaryContainer = Color(0xFF143C6E)
private val DarkOnPrimaryContainer = Color(0xFFD6E6FF)
private val DarkSecondary = Color(0xFF9AC7BC)
private val DarkBackground = Color(0xFF0D1118)
private val DarkSurface = Color(0xFF141A24)
private val DarkSurfaceVariant = Color(0xFF1F2735)
private val DarkOutline = Color(0xFF394559)
private val DarkOnSurface = Color(0xFFE6ECF5)
private val DarkOnSurfaceVariant = Color(0xFFA0AEC3)

private val LightPrimary = Color(0xFF1B5BBF)
private val LightOnPrimary = Color(0xFFFFFFFF)
private val LightPrimaryContainer = Color(0xFFD7E4FF)
private val LightOnPrimaryContainer = Color(0xFF001A43)
private val LightSecondary = Color(0xFF28695B)
private val LightBackground = Color(0xFFF3F6FB)
private val LightSurface = Color(0xFFFFFFFF)
private val LightSurfaceVariant = Color(0xFFE3EAF4)
private val LightOutline = Color(0xFFB5C2D6)
private val LightOnSurface = Color(0xFF101828)
private val LightOnSurfaceVariant = Color(0xFF475467)

private val PureBlack = Color(0xFF000000)
private val AmoledSurface = Color(0xFF0A0D12)
private val AmoledSurfaceHigh = Color(0xFF141922)
private val AmoledOutline = Color(0xFF2C3544)

private val PulseDarkColorScheme =
    darkColorScheme(
        primary = DarkPrimary,
        onPrimary = DarkOnPrimary,
        primaryContainer = DarkPrimaryContainer,
        onPrimaryContainer = DarkOnPrimaryContainer,
        secondary = DarkSecondary,
        background = DarkBackground,
        surface = DarkSurface,
        surfaceContainerLowest = Color(0xFF090C11),
        surfaceContainerLow = Color(0xFF11161F),
        surfaceContainer = DarkSurface,
        surfaceContainerHigh = Color(0xFF1B2230),
        surfaceContainerHighest = DarkSurfaceVariant,
        surfaceVariant = DarkSurfaceVariant,
        onBackground = DarkOnSurface,
        onSurface = DarkOnSurface,
        onSurfaceVariant = DarkOnSurfaceVariant,
        outline = DarkOutline,
        error = Color(0xFFFF6B78)
    )

private val PulseAmoledColorScheme =
    darkColorScheme(
        primary = Color(0xFF9AC5FF),
        onPrimary = Color(0xFF002652),
        primaryContainer = Color(0xFF0E2C52),
        onPrimaryContainer = Color(0xFFE3EEFF),
        secondary = Color(0xFF9DD9CA),
        background = PureBlack,
        surface = PureBlack,
        surfaceContainerLowest = PureBlack,
        surfaceContainerLow = AmoledSurface,
        surfaceContainer = AmoledSurface,
        surfaceContainerHigh = AmoledSurfaceHigh,
        surfaceContainerHighest = Color(0xFF1C2330),
        surfaceVariant = AmoledSurfaceHigh,
        onBackground = Color(0xFFF5F7FA),
        onSurface = Color(0xFFF5F7FA),
        onSurfaceVariant = Color(0xFFAEBACB),
        outline = AmoledOutline,
        error = Color(0xFFFF7582)
    )

private val PulseLightColorScheme =
    lightColorScheme(
        primary = LightPrimary,
        onPrimary = LightOnPrimary,
        primaryContainer = LightPrimaryContainer,
        onPrimaryContainer = LightOnPrimaryContainer,
        secondary = LightSecondary,
        background = LightBackground,
        surface = LightSurface,
        surfaceContainerLowest = Color(0xFFFFFFFF),
        surfaceContainerLow = Color(0xFFF7F9FC),
        surfaceContainer = LightSurface,
        surfaceContainerHigh = Color(0xFFEDF2F8),
        surfaceContainerHighest = LightSurfaceVariant,
        surfaceVariant = LightSurfaceVariant,
        onBackground = LightOnSurface,
        onSurface = LightOnSurface,
        onSurfaceVariant = LightOnSurfaceVariant,
        outline = LightOutline,
        error = Color(0xFFC62839)
    )

/** Semantic status and tactile keycap colors harmonized across Light, Dark, Dynamic, and AMOLED themes. */
@Immutable
data class PulseTvStatusColors(
    val connected: Color,
    val reconnecting: Color,
    val cellular: Color,
    val danger: Color,
    val keyCapPressed: Color
)

private val DarkStatusColors =
    PulseTvStatusColors(
        connected = Color(0xFF3DD68C),
        reconnecting = Color(0xFFF6B73C),
        cellular = Color(0xFFFF8A3D),
        danger = Color(0xFFFF5D6C),
        keyCapPressed = Color(0xFF283C5C)
    )

private val LightStatusColors =
    PulseTvStatusColors(
        connected = Color(0xFF12805C),
        reconnecting = Color(0xFFB37400),
        cellular = Color(0xFFC75000),
        danger = Color(0xFFC62839),
        keyCapPressed = Color(0xFFD0E0FA)
    )

private val LocalPulseTvStatusColors = staticCompositionLocalOf { DarkStatusColors }

private val PulseTvTypography =
    Typography(
        titleLarge = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.SemiBold, lineHeight = 28.sp),
        titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold, lineHeight = 22.sp),
        titleSmall = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold, lineHeight = 18.sp),
        bodyMedium = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Normal, lineHeight = 20.sp),
        bodySmall = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Normal, lineHeight = 16.sp),
        labelLarge = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium, lineHeight = 20.sp),
        labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium, lineHeight = 16.sp),
        labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, lineHeight = 14.sp)
    )

/** Returns `true` when [themeMode] resolves to dark system bar appearance. */
@Composable
fun isPulseTvDarkTheme(themeMode: ThemeMode): Boolean =
    when (themeMode) {
        ThemeMode.SYSTEM_DYNAMIC -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK, ThemeMode.AMOLED_BLACK -> true
    }

/** Material 3 theme wrapper supporting System Dynamic, Light, Dark, and pure AMOLED Black modes. */
@Composable
fun PulseTvTheme(
    themeMode: ThemeMode,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val useDark = isPulseTvDarkTheme(themeMode)
    val colorScheme: ColorScheme =
        when (themeMode) {
            ThemeMode.SYSTEM_DYNAMIC ->
                if (useDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            ThemeMode.LIGHT -> PulseLightColorScheme
            ThemeMode.DARK -> PulseDarkColorScheme
            ThemeMode.AMOLED_BLACK -> PulseAmoledColorScheme
        }
    val statusColors = if (useDark) DarkStatusColors else LightStatusColors

    CompositionLocalProvider(LocalPulseTvStatusColors provides statusColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = PulseTvTypography,
            content = content
        )
    }
}

/** Convenience accessor for custom semantic colors inside [PulseTvTheme]. */
object PulseTvColors {
    val status: PulseTvStatusColors
        @Composable
        @ReadOnlyComposable
        get() = LocalPulseTvStatusColors.current
}
