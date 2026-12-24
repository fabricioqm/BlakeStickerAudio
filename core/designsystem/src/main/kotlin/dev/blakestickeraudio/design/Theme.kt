package dev.blakestickeraudio.design

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/**
 * Visual identity: charcoal surfaces, electric violet for what can be done or is selected, and one color per kind of
 * content, always the same everywhere: violet for pictures and video, pink for sound, amber for text and graphics.
 */
object Studio {
    val Background = Color(0xFF0E0E12)
    val Surface = Color(0xFF17171D)
    val SurfaceHigh = Color(0xFF212129)
    val SurfaceHighest = Color(0xFF2C2C36)
    val Line = Color(0xFF30303B)

    val Text = Color(0xFFF5F4F8)
    val TextSoft = Color(0xFFB4B1C0)
    val TextFaint = Color(0xFF8A8798)

    val Violet = Color(0xFF7C3AED)
    val VioletBright = Color(0xFFA78BFA)
    val VioletDeep = Color(0xFF2A1B4D)

    val Sound = Color(0xFFFF7AB0)
    val SoundDeep = Color(0xFF45182E)
    val Graphics = Color(0xFFFFC24B)
    val GraphicsDeep = Color(0xFF43320F)

    val Good = Color(0xFF4ADE80)
    val Danger = Color(0xFFFF6B5E)

    /** Reserved for the main action of a screen. */
    val Action = Brush.linearGradient(listOf(Color(0xFF8B45F7), Color(0xFF6A2BE0)))

    val Gap = 8.dp
    val Edge = 16.dp
}

private val scheme = darkColorScheme(
    primary = Studio.Violet,
    onPrimary = Color.White,
    primaryContainer = Studio.VioletDeep,
    onPrimaryContainer = Color(0xFFE4D9FF),
    secondary = Studio.VioletBright,
    onSecondary = Color(0xFF1B1030),
    secondaryContainer = Studio.VioletDeep,
    onSecondaryContainer = Color(0xFFE4D9FF),
    tertiary = Studio.Sound,
    onTertiary = Color(0xFF3A0D22),
    background = Studio.Background,
    onBackground = Studio.Text,
    surface = Studio.Background,
    onSurface = Studio.Text,
    surfaceVariant = Studio.SurfaceHigh,
    onSurfaceVariant = Studio.TextSoft,
    surfaceContainerLowest = Studio.Background,
    surfaceContainerLow = Studio.Surface,
    surfaceContainer = Studio.Surface,
    surfaceContainerHigh = Studio.SurfaceHigh,
    surfaceContainerHighest = Studio.SurfaceHighest,
    outline = Color(0xFF55525F),
    outlineVariant = Studio.Line,
    error = Studio.Danger,
    onError = Color(0xFF2B0602),
    inverseSurface = Studio.SurfaceHighest,
    inverseOnSurface = Studio.Text,
    inversePrimary = Studio.VioletBright,
)

@OptIn(ExperimentalTextApi::class)
private fun figtree(weight: FontWeight) =
    Font(R.font.figtree, weight, variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)))

val Figtree = FontFamily(
    figtree(FontWeight.Normal), figtree(FontWeight.Medium), figtree(FontWeight.SemiBold), figtree(FontWeight.Bold), figtree(FontWeight.ExtraBold),
)

private fun style(size: Int, line: Int, weight: FontWeight, spacing: Float = 0f) =
    TextStyle(fontFamily = Figtree, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight, letterSpacing = spacing.em)

private val typography = Typography(
    displaySmall = style(34, 38, FontWeight.ExtraBold, -0.02f),
    headlineMedium = style(26, 32, FontWeight.Bold, -0.015f),
    headlineSmall = style(22, 28, FontWeight.Bold, -0.01f),
    titleLarge = style(20, 26, FontWeight.Bold, -0.01f),
    titleMedium = style(16, 22, FontWeight.SemiBold),
    titleSmall = style(14, 20, FontWeight.SemiBold),
    bodyLarge = style(16, 24, FontWeight.Normal),
    bodyMedium = style(14, 20, FontWeight.Normal),
    bodySmall = style(13, 18, FontWeight.Normal),
    labelLarge = style(15, 20, FontWeight.SemiBold),
    labelMedium = style(12, 16, FontWeight.Medium),
    labelSmall = style(11, 14, FontWeight.Medium),
)

private val shapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(26.dp),
)

@Composable
fun BlakeStickerTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, typography = typography, shapes = shapes) {
        // Screens draw their own background instead of using Surface, which is what normally sets this.
        CompositionLocalProvider(LocalContentColor provides Studio.Text, content = content)
    }
}
