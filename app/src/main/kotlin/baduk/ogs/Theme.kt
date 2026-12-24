package baduk.ogs

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// The look of Baduk: keep it the same as its Theme.kt.

val BlackStone = Color(0xFF15171A)
val WhiteStone = Color(0xFFFDFDFB)
val WhiteStoneEdge = Color(0xFF4A3B1C)
val BoardLine = Color(0xFF5A4318)
val Vermilion = Color(0xFFB8321A)
val Green = Color(0xFF16803A)

private val Light = lightColorScheme(
    primary = BlackStone,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFCDD3D0),
    onPrimaryContainer = BlackStone,
    secondary = BlackStone,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFCDD3D0),
    onSecondaryContainer = BlackStone,
    background = Color(0xFFECEEEC),
    onBackground = BlackStone,
    surface = Color(0xFFECEEEC),
    onSurface = BlackStone,
    surfaceVariant = Color(0xFFCDD3D0),
    onSurfaceVariant = Color(0xFF50575C),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = Color.White,
    surfaceContainerHigh = Color.White,
    surfaceContainerHighest = Color(0xFFCDD3D0),
    outline = Color(0xFF50575C),
    outlineVariant = Color(0xFFCBD0CE),
    error = Vermilion,
    onError = Color.White,
)

private val Dark = darkColorScheme(
    primary = Color(0xFFF1F2F0),
    onPrimary = BlackStone,
    primaryContainer = Color(0xFF33393D),
    onPrimaryContainer = Color(0xFFF1F2F0),
    secondary = Color(0xFFF1F2F0),
    onSecondary = BlackStone,
    secondaryContainer = Color(0xFF33393D),
    onSecondaryContainer = Color(0xFFF1F2F0),
    background = Color(0xFF131517),
    onBackground = Color(0xFFF1F2F0),
    surface = Color(0xFF131517),
    onSurface = Color(0xFFF1F2F0),
    surfaceVariant = Color(0xFF33393D),
    onSurfaceVariant = Color(0xFFA9B0B4),
    surfaceContainerLowest = Color(0xFF1F2326),
    surfaceContainerLow = Color(0xFF1F2326),
    surfaceContainer = Color(0xFF1F2326),
    surfaceContainerHigh = Color(0xFF1F2326),
    surfaceContainerHighest = Color(0xFF33393D),
    outline = Color(0xFFA9B0B4),
    outlineVariant = Color(0xFF363C40),
    error = Color(0xFFFF8F76),
    onError = BlackStone,
)

/**
 * Only has the Latin characters: Android writes the others, such as the Japanese ones, with its own
 * font. Its ascent and descent were changed to 1000 and -300, to put the capitals in the middle of
 * the line: the original ones leave the text too low in the buttons.
 */
private val ZenKaku = FontFamily(
    Font(R.font.zen_kaku_medium, FontWeight.Medium),
    Font(R.font.zen_kaku_bold, FontWeight.Bold),
    Font(R.font.zen_kaku_black, FontWeight.Black),
)

private fun TextStyle.zenKaku(weight: FontWeight) =
    copy(fontFamily = ZenKaku, fontWeight = weight, letterSpacing = 0.sp, fontFeatureSettings = "tnum")

private val BadukTypography = Typography().run {
    Typography(
        displayLarge = displayLarge.zenKaku(FontWeight.Black),
        displayMedium = displayMedium.zenKaku(FontWeight.Black),
        displaySmall = displaySmall.zenKaku(FontWeight.Black),
        headlineLarge = headlineLarge.zenKaku(FontWeight.Black),
        headlineMedium = headlineMedium.zenKaku(FontWeight.Black),
        headlineSmall = headlineSmall.zenKaku(FontWeight.Black),
        titleLarge = titleLarge.zenKaku(FontWeight.Black).copy(fontSize = 20.sp),
        titleMedium = titleMedium.zenKaku(FontWeight.Bold),
        titleSmall = titleSmall.zenKaku(FontWeight.Bold),
        bodyLarge = bodyLarge.zenKaku(FontWeight.Medium),
        bodyMedium = bodyMedium.zenKaku(FontWeight.Medium),
        bodySmall = bodySmall.zenKaku(FontWeight.Medium).copy(fontSize = 13.sp),
        labelLarge = labelLarge.zenKaku(FontWeight.Bold).copy(fontSize = 15.sp),
        labelMedium = labelMedium.zenKaku(FontWeight.Bold).copy(fontSize = 13.sp),
        labelSmall = labelSmall.zenKaku(FontWeight.Bold),
    )
}

val wood: Color @Composable get() = Color(if (isSystemInDarkTheme()) 0xFFCDA04E else 0xFFE2B65E)

@Composable
fun AppTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = if (isSystemInDarkTheme()) Dark else Light,
    typography = BadukTypography,
    content = content,
)
