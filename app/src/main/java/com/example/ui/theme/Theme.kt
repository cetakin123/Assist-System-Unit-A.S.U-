package com.example.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val AndeeDarkColorScheme = darkColorScheme(
    primary = ElectricCyan,
    onPrimary = SpaceVoid,
    primaryContainer = DeepCyanContainer,
    onPrimaryContainer = Color(0xFFA5F3FC),
    secondary = IndigoAura,
    onSecondary = SpaceVoid,
    secondaryContainer = DeepIndigoContainer,
    onSecondaryContainer = Color(0xFFE0E7FF),
    tertiary = MintSignal,
    onTertiary = SpaceVoid,
    background = SpaceVoid,
    onBackground = IceInk,
    surface = SpaceSurface,
    onSurface = IceInk,
    surfaceVariant = SpaceSurfaceVariant,
    onSurfaceVariant = SlateMuted,
    surfaceContainerHigh = SpaceSurfaceHigh,
    outline = OutlineSubtle,
    error = CoralAlert,
    onError = SpaceVoid
)

private val AndeeLightColorScheme = lightColorScheme(
    primary = LightPrimaryCyan,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE0F2FE),
    onPrimaryContainer = Color(0xFF0C4A6E),
    secondary = LightIndigo,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE0E7FF),
    onSecondaryContainer = Color(0xFF1E1B4B),
    tertiary = Color(0xFF059669),
    onTertiary = Color.White,
    background = LightCloudSurface,
    onBackground = LightInk,
    surface = LightCardSurface,
    onSurface = LightInk,
    surfaceVariant = LightSurfaceVariant,
    onSurfaceVariant = LightMuted,
    outline = Color(0xFFCBD5E1),
    error = Color(0xFFE11D48),
    onError = Color.White
)

@Composable
fun AndeeTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> AndeeDarkColorScheme
        else -> AndeeLightColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = AndeeTypography,
        content = content
    )
}
