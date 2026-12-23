package il.family.hub

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** Coral, teal and sunshine for what matters, on calm neutral grays (owner, Dec 2026: a clean look, few colours). */
object Palette {
    val Coral = Color(0xFFF25C3B)
    val Teal = Color(0xFF0B9A93)
    val Sun = Color(0xFFFFB020)
    val Ink = Color(0xFF1B1C21)

    // Status pill colors (readable in light and dark)
    val UrgentBg = Color(0xFFFFE0DB)
    val UrgentFg = Color(0xFFB3261E)
    val SoonBg = Color(0xFFFFF0C2)
    val SoonFg = Color(0xFF7A5200)
    val OkBg = Color(0xFFDDF5E8)
    val OkFg = Color(0xFF14673F)
}

private val LightColors = lightColorScheme(
    primary = Palette.Coral,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFE1D6),
    onPrimaryContainer = Color(0xFF5A1A0A),
    secondary = Palette.Teal,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD3F3EF),
    onSecondaryContainer = Color(0xFF053F3C),
    tertiary = Palette.Sun,
    onTertiary = Color(0xFF3A2600),
    tertiaryContainer = Color(0xFFFFEFC7),
    onTertiaryContainer = Color(0xFF4D3300),
    background = Color(0xFFF5F5F8),
    onBackground = Palette.Ink,
    surface = Color.White,
    onSurface = Palette.Ink,
    surfaceVariant = Color(0xFFE9EAEF),
    onSurfaceVariant = Color(0xFF666A75),
    outline = Color(0xFFD7D9E0),
    error = Color(0xFFD93F4B)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFFF8D6E),
    onPrimary = Color(0xFF3A0E02),
    primaryContainer = Color(0xFF5E2616),
    onPrimaryContainer = Color(0xFFFFDBCF),
    secondary = Color(0xFF4FD6CC),
    onSecondary = Color(0xFF003734),
    secondaryContainer = Color(0xFF0B4A46),
    onSecondaryContainer = Color(0xFFBFF4EF),
    tertiary = Color(0xFFFFC857),
    onTertiary = Color(0xFF3A2600),
    tertiaryContainer = Color(0xFF5A4000),
    onTertiaryContainer = Color(0xFFFFEFC7),
    background = Color(0xFF111215),
    onBackground = Color(0xFFF1F2F5),
    surface = Color(0xFF1D1F24),
    onSurface = Color(0xFFF1F2F5),
    surfaceVariant = Color(0xFF2B2E35),
    onSurfaceVariant = Color(0xFFA9AEBA),
    outline = Color(0xFF454953),
    error = Color(0xFFFF8A93)
)

private val HubShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(32.dp)
)

private fun hubTypography(): Typography {
    val b = Typography()
    return b.copy(
        headlineMedium = b.headlineMedium.copy(fontWeight = FontWeight.ExtraBold),
        headlineSmall = b.headlineSmall.copy(fontWeight = FontWeight.ExtraBold),
        titleLarge = b.titleLarge.copy(fontWeight = FontWeight.Bold),
        titleMedium = b.titleMedium.copy(fontWeight = FontWeight.Bold),
        labelLarge = b.labelLarge.copy(fontWeight = FontWeight.Bold)
    )
}

@Composable
fun HubTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors,
        shapes = HubShapes,
        typography = hubTypography(),
        content = content
    )
}

// ------------------------------------------------------------------ per-store colors

private val storeGradients = listOf(
    listOf(Color(0xFFFF7A59), Color(0xFFFFB347)),
    listOf(Color(0xFF14B8A6), Color(0xFF6EE7B7)),
    listOf(Color(0xFF8B5CF6), Color(0xFFF472B6)),
    listOf(Color(0xFF3B82F6), Color(0xFF67E8F9)),
    listOf(Color(0xFFEF4444), Color(0xFFFB923C)),
    listOf(Color(0xFF16A34A), Color(0xFFA3E635)),
    listOf(Color(0xFFEC4899), Color(0xFFFBBF24)),
    listOf(Color(0xFF6366F1), Color(0xFFA78BFA))
)

fun storeColors(name: String): List<Color> =
    storeGradients[(name.hashCode() and 0x7fffffff) % storeGradients.size]

fun storeBrush(name: String): Brush = Brush.linearGradient(storeColors(name))

fun storeInitial(name: String): String =
    name.trim().firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "•"
