package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

@Immutable
data class StatusColors(
    val completedBg: Color,
    val completedFg: Color,
    val warningBg: Color,
    val warningFg: Color,
    val runningBg: Color,
    val runningFg: Color,
    val errorBg: Color,
    val errorFg: Color,
    val thinkingBg: Color,
    val thinkingFg: Color,
)

private val LightStatusColors = StatusColors(
    completedBg = StatusCompletedBgLight,
    completedFg = StatusCompletedFgLight,
    warningBg = StatusWarningBgLight,
    warningFg = StatusWarningFgLight,
    runningBg = StatusRunningBgLight,
    runningFg = StatusRunningFgLight,
    errorBg = StatusErrorBgLight,
    errorFg = StatusErrorFgLight,
    thinkingBg = StatusThinkingBgLight,
    thinkingFg = StatusThinkingFgLight,
)

private val DarkStatusColors = StatusColors(
    completedBg = StatusCompletedBgDark,
    completedFg = StatusCompletedFgDark,
    warningBg = StatusWarningBgDark,
    warningFg = StatusWarningFgDark,
    runningBg = StatusRunningBgDark,
    runningFg = StatusRunningFgDark,
    errorBg = StatusErrorBgDark,
    errorFg = StatusErrorFgDark,
    thinkingBg = StatusThinkingBgDark,
    thinkingFg = StatusThinkingFgDark,
)

val LocalStatusColors = staticCompositionLocalOf { LightStatusColors }

private val DarkColorScheme = darkColorScheme(
    primary = LabTealPrimary,
    onPrimary = LabOnPrimary,
    primaryContainer = LabTealContainer,
    onPrimaryContainer = LabOnTealContainer,
    secondary = LabIndigoSecondary,
    onSecondary = LabOnSecondary,
    secondaryContainer = LabIndigoContainer,
    onSecondaryContainer = LabOnIndigoContainer,
    tertiary = LabAmberTertiary,
    onTertiary = LabOnTertiary,
    tertiaryContainer = LabAmberContainer,
    onTertiaryContainer = LabOnAmberContainer,
    background = LabDarkBackground,
    onBackground = LabDarkOnSurface,
    surface = LabDarkSurface,
    onSurface = LabDarkOnSurface,
    surfaceVariant = LabDarkSurfaceVariant,
    onSurfaceVariant = LabDarkOnSurfaceVariant,
    outline = LabDarkOutline,
    outlineVariant = LabDarkOutlineVariant,
)

private val LightColorScheme = lightColorScheme(
    primary = ClinicalTealPrimary,
    onPrimary = ClinicalOnPrimary,
    primaryContainer = ClinicalTealContainer,
    onPrimaryContainer = ClinicalOnTealContainer,
    secondary = ClinicalIndigoSecondary,
    onSecondary = ClinicalOnSecondary,
    secondaryContainer = ClinicalIndigoContainer,
    onSecondaryContainer = ClinicalOnIndigoContainer,
    tertiary = ClinicalCoralTertiary,
    onTertiary = ClinicalOnTertiary,
    tertiaryContainer = ClinicalCoralContainer,
    onTertiaryContainer = ClinicalOnCoralContainer,
    background = ClinicalLightBackground,
    onBackground = ClinicalLightOnSurface,
    surface = ClinicalLightSurface,
    onSurface = ClinicalLightOnSurface,
    surfaceVariant = ClinicalLightSurfaceVariant,
    onSurfaceVariant = ClinicalLightOnSurfaceVariant,
    outline = ClinicalLightOutline,
    outlineVariant = ClinicalLightOutlineVariant,
)

@Composable
fun NovartisMLTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme
    val statusColors = if (darkTheme) DarkStatusColors else LightStatusColors
    CompositionLocalProvider(LocalStatusColors provides statusColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            content = content,
        )
    }
}
