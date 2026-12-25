package sk.simondev.tabula.design

import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import android.provider.Settings
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import sk.simondev.tabula.l10n.l10n
import java.util.Locale

/** What SwiftUI reads from the environment: colour scheme, contrast, Reduce Motion, text size. */
data class DisplayTraits(
    val isDark: Boolean = false,
    val increasedContrast: Boolean = false,
    val reduceMotion: Boolean = false,
    val typeSize: DynamicTypeSize = DynamicTypeSize(1f),
    /** Inside a sheet, where iOS raises the dark surfaces by one step. */
    val isElevated: Boolean = false,
)

val LocalTraits = compositionLocalOf { DisplayTraits() }

/** The text colour that [Text] and [Icon] use when they get none (`foregroundStyle` of the parent). */
val LocalContentColor = compositionLocalOf { Color.Black }

/** The font that [Text] and [Icon] use when they get none (`font` of the parent). */
val LocalFont = compositionLocalOf<androidx.compose.ui.text.TextStyle> { error("TabulaTheme is missing") }

/** `\.isEnabled` of the parent. */
val LocalEnabled = compositionLocalOf { true }

private val LocalL10nContext = staticCompositionLocalOf<Context> { error("TabulaTheme is missing") }

/** The catalog text of an iOS [key] in the app's (or the test's) language. */
@Composable @ReadOnlyComposable
fun l10n(key: String, vararg args: Any): String = LocalL10nContext.current.l10n(key, *args)

/** The context that resolves [l10n], for code outside composition (formatters, renderers). */
val l10nContext: Context @Composable @ReadOnlyComposable get() = LocalL10nContext.current

/** Root of every screen and widget preview. [isDark]: null follows the system. [language]: screenshot runs only. */
@Composable
fun TabulaTheme(isDark: Boolean? = null, language: String? = null, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val dark = isDark ?: (configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES)
    val traits = remember(dark, configuration) {
        DisplayTraits(dark, context.hasIncreasedContrast(), context.reducesMotion(), DynamicTypeSize(configuration.fontScale))
    }
    val strings = remember(language, configuration) {
        if (language == null) context
        else context.createConfigurationContext(Configuration(configuration).apply { setLocales(LocaleList(Locale.forLanguageTag(language))) })
    }
    val fonts = remember(density, traits.typeSize) { FontTable(density, traits.typeSize) }
    CompositionLocalProvider(
        LocalTraits provides traits,
        LocalL10nContext provides strings,
        LocalFontTable provides fonts,
        LocalFont provides fonts[FontRole.Body],
        LocalContentColor provides if (dark) Color.White else Color.Black,
        LocalIndication provides PressHighlight,
    ) {
        val ink = Color.ink
        CompositionLocalProvider(LocalTextSelectionColors provides TextSelectionColors(ink, ink.copy(alpha = .25f))) {
            OverlayHost(content)
        }
    }
}

private fun Context.reducesMotion() =
    Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f

private fun Context.hasIncreasedContrast(): Boolean =
    Build.VERSION.SDK_INT >= 34 && getSystemService(UiModeManager::class.java).contrast >= .5f ||
        Settings.Secure.getInt(contentResolver, "high_text_contrast_enabled", 0) == 1
