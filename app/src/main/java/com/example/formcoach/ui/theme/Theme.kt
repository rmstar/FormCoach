package com.example.formcoach.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowInsetsControllerCompat

val EditorialLightColors = lightColorScheme(
    primary = EditorialRoyal,
    onPrimary = Color.White,
    primaryContainer = EditorialSoftBlue,
    onPrimaryContainer = EditorialCobalt,
    secondary = EditorialCobalt,
    onSecondary = Color.White,
    secondaryContainer = EditorialSoftBlue,
    onSecondaryContainer = EditorialCobalt,
    tertiary = EditorialInfoTeal,
    onTertiary = Color.White,
    background = EditorialPaper,
    onBackground = EditorialInk,
    surface = EditorialSurface,
    onSurface = EditorialInk,
    surfaceVariant = EditorialSurfaceMuted,
    onSurfaceVariant = EditorialMutedInk,
    surfaceContainerLowest = EditorialSurface,
    surfaceContainerLow = EditorialPaper,
    surfaceContainer = EditorialSurface,
    surfaceContainerHigh = EditorialSurface,
    surfaceContainerHighest = EditorialSurfaceMuted,
    outline = EditorialLine,
    outlineVariant = EditorialLine,
    error = EditorialError,
    onError = Color.White,
    errorContainer = EditorialErrorContainer,
    onErrorContainer = EditorialError
)

val CaptureDarkColors = darkColorScheme(
    primary = CaptureGreen,
    onPrimary = CaptureOnGreen,
    primaryContainer = CaptureGreenContainer,
    onPrimaryContainer = CaptureMint,
    secondary = CaptureCyan,
    onSecondary = CaptureOnGreen,
    secondaryContainer = CaptureGreenContainer,
    onSecondaryContainer = CaptureMint,
    background = CaptureBg,
    onBackground = CaptureInk,
    surface = CaptureSurface,
    onSurface = CaptureInk,
    surfaceVariant = CaptureSurfaceVariant,
    onSurfaceVariant = CaptureMutedInk,
    surfaceContainer = CaptureSurface,
    surfaceContainerHigh = CaptureSurfaceVariant,
    outline = CaptureLine,
    outlineVariant = CaptureLine,
    error = CaptureRed,
    onError = CaptureOnGreen,
    errorContainer = CaptureRedContainer,
    onErrorContainer = CaptureRed
)

@Immutable
data class FormCoachSemanticColors(
    val isDark: Boolean,
    val canvas: Color,
    val card: Color,
    val cardSubtle: Color,
    val ink: Color,
    val mutedInk: Color,
    val hairline: Color,
    val accent: Color,
    val accentFill: Color,
    val accentSoft: Color,
    val success: Color,
    val successContainer: Color,
    val warning: Color,
    val warningContainer: Color,
    val danger: Color,
    val dangerContainer: Color,
    val info: Color,
    val chartMuted: Color,
    val segTrack: Color,
    val segActiveBg: Color,
    val segActiveInk: Color
)

val EditorialSemanticColors = FormCoachSemanticColors(
    isDark = false,
    canvas = EditorialPaper,
    card = EditorialSurface,
    cardSubtle = EditorialSurfaceMuted,
    ink = EditorialInk,
    mutedInk = EditorialMutedInk,
    hairline = EditorialLine,
    accent = EditorialCobalt,
    accentFill = EditorialRoyal,
    accentSoft = EditorialSoftBlue,
    success = EditorialSuccess,
    successContainer = EditorialSuccessContainer,
    warning = EditorialWarning,
    warningContainer = EditorialWarningContainer,
    danger = EditorialError,
    dangerContainer = EditorialErrorContainer,
    info = EditorialInfoTeal,
    chartMuted = EditorialChartMuted,
    segTrack = EditorialSurfaceMuted,
    segActiveBg = EditorialInk,
    segActiveInk = Color.White
)

val CaptureSemanticColors = FormCoachSemanticColors(
    isDark = true,
    canvas = CaptureBg,
    card = CaptureSurfaceVariant,
    cardSubtle = CaptureSurfaceInset,
    ink = CaptureInk,
    mutedInk = CaptureSubtleInk,
    hairline = CaptureLine,
    accent = CaptureGreen,
    accentFill = CaptureGreen,
    accentSoft = CaptureGreenContainer,
    success = CaptureMint,
    successContainer = CaptureGreenContainer,
    warning = CaptureAmber,
    warningContainer = CaptureAmberContainer,
    danger = CaptureRed,
    dangerContainer = CaptureRedContainer,
    info = CaptureCyan,
    chartMuted = CaptureSubtleInk,
    segTrack = CaptureSurfaceInset,
    segActiveBg = CaptureGreen,
    segActiveInk = CaptureOnGreen
)

val LocalFormCoachColors = staticCompositionLocalOf { EditorialSemanticColors }

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * FormCoach root theme (`M_UX1`, ADR 21). Dynamic color is intentionally disabled so contrast ratios
 * match verified Editorial Minimal tokens across Android 12+ devices (`NFR-9`).
 */
@Composable
fun FormCoachTheme(
    darkTheme: Boolean = false,
    syncSystemBars: Boolean = true,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) CaptureDarkColors else EditorialLightColors
    val semantic = if (darkTheme) CaptureSemanticColors else EditorialSemanticColors

    if (syncSystemBars) {
        val view = LocalView.current
        if (!view.isInEditMode) {
            SideEffect {
                val window = view.context.findActivity()?.window ?: return@SideEffect
                val insets = WindowInsetsControllerCompat(window, view)
                insets.isAppearanceLightStatusBars = !darkTheme
                insets.isAppearanceLightNavigationBars = !darkTheme
            }
        }
    }

    CompositionLocalProvider(LocalFormCoachColors provides semantic) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = EditorialTypography,
            content = content
        )
    }
}
