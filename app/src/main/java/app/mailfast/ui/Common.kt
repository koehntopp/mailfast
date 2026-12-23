package app.mailfast.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.key as composeKey
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import app.mailfast.Avatars
import app.mailfast.core.Address

@Immutable
class Palette(val background: Color, val field: Color, val text: Color, val secondary: Color, val faint: Color, val line: Color, val accent: Color) {
    val star = Color(0xFFFFC107)
    val red = Color(0xFFFF3B30)
    val green = Color(0xFF34C759)
}

private val light = Palette(Color.White, Color(0xFFE9EAEE), Color.Black, Color(0xFF747B86), Color(0xFFA3A9B3), Color(0xFFE6E7EA), Color(0xFF007AFF))
private val dark = Palette(Color.Black, Color(0xFF1C1C1F), Color(0xFFF2F2F5), Color(0xFF9A9FA8), Color(0xFF6E737C), Color(0xFF26272B), Color(0xFF3B96FF))
private val LocalPalette = staticCompositionLocalOf { light }
val palette: Palette @Composable @ReadOnlyComposable get() = LocalPalette.current

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val isDark = isSystemInDarkTheme()
    val p = if (isDark) dark else light
    val activity = LocalActivity.current
    SideEffect {
        activity?.window?.let { w ->
            WindowCompat.getInsetsController(w, w.decorView).run { isAppearanceLightStatusBars = !isDark; isAppearanceLightNavigationBars = !isDark }
        }
    }
    val scheme = if (isDark) darkColorScheme(primary = p.accent, onPrimary = Color.White, background = p.background, surface = p.background, onSurface = p.text)
    else lightColorScheme(primary = p.accent, background = p.background, surface = p.background, onSurface = p.text)
    CompositionLocalProvider(LocalPalette provides p) {
        val type = Typography()
        MaterialTheme(scheme, typography = type.copy(bodyLarge = type.bodyLarge.copy(letterSpacing = 0.sp), labelLarge = type.labelLarge.copy(letterSpacing = 0.sp)), content = content)
    }
}

/** A full-screen page that slides over what is below. Keeps showing its last value while it leaves. */
@Composable
fun <T : Any> Overlay(value: T?, key: (T) -> Any = { it }, fromBottom: Boolean = false, content: @Composable (T) -> Unit) {
    var last by remember { mutableStateOf(value) }
    if (value != null && last != value) last = value
    AnimatedVisibility(
        value != null,
        enter = fadeIn(tween(160)) + if (fromBottom) slideInVertically(tween(240)) { it / 3 } else slideInHorizontally(tween(240)) { it / 3 },
        exit = fadeOut(tween(160)) + if (fromBottom) slideOutVertically(tween(200)) { it / 3 } else slideOutHorizontally(tween(200)) { it / 3 },
    ) {
        Surface(Modifier.fillMaxSize(), color = palette.background) { last?.let { v -> composeKey(key(v)) { content(v) } } }
    }
}

class Pictures(val avatars: Avatars, val server: String)

/** Null when sender pictures are turned off. */
val LocalPictures = staticCompositionLocalOf<Pictures?> { null }

private val gradients = listOf(
    0xFF22C1F5 to 0xFFB026FF, 0xFF38F5C8 to 0xFF4BE36B, 0xFF14E0F0 to 0xFF4DA3FF, 0xFFE8788F to 0xFFF0A08C,
    0xFF8ADBD0 to 0xFF00CDAA, 0xFFE09CF5 to 0xFFD268EC, 0xFFFFB457 to 0xFFFF7A59, 0xFF7F9CFF to 0xFF6B5BFF,
).map { (a, b) -> Brush.verticalGradient(listOf(Color(a), Color(b))) }

fun initials(a: Address): String {
    val words = a.display.substringBefore('@').split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
    return when (words.size) {
        0 -> "?"
        1 -> words[0].take(2)
        else -> "${words.first().first()}${words.last().first()}"
    }.uppercase()
}

@Composable
fun Avatar(address: Address, size: Dp = 52.dp, brand: String? = null) {
    val brush = gradients[Math.floorMod(address.email.lowercase().hashCode(), gradients.size)]
    val pictures = LocalPictures.current
    var picture by remember(address.email, pictures) { mutableStateOf(pictures?.avatars?.stored(address.email)) }
    LaunchedEffect(address.email, pictures) { if (pictures != null) picture = pictures.avatars.load(address.email, pictures.server) }
    Box(Modifier.size(size).background(brush, CircleShape).clearAndSetSemantics { }, Alignment.Center) {
        // A picture the person chose comes first, then the logo of a verified company.
        val shown = picture ?: remember(brand, pictures, pictures?.avatars?.logosAdded) { pictures?.avatars?.storedLogo(brand) }
        if (shown != null) Image(shown, null, Modifier.size(size).clip(CircleShape).background(Color.White), contentScale = ContentScale.Crop)
        else Text(initials(address), color = Color.White, fontSize = (size.value * 0.33f).sp, fontWeight = FontWeight.Medium)
    }
}
