package app.fit100companion.ui.components

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * The locale of every date and time the app shows: its texts are English only, so weekday and month
 * names are too, while the phone's region keeps the clock and the date order. It is for showing
 * only; the watch's language, the week's first day and numbers follow the phone's own locale. Read
 * it, and the formatters below, at each use, so a changed region takes effect.
 */
fun uiLocale(): Locale = Locale.Builder().setLanguage("en").setRegion(Locale.getDefault().country).build()

fun uiDatePattern(pattern: String): DateTimeFormatter = DateTimeFormatter.ofPattern(pattern, uiLocale())

fun uiDate(style: FormatStyle): DateTimeFormatter = DateTimeFormatter.ofLocalizedDate(style).withLocale(uiLocale())

fun uiTime(style: FormatStyle): DateTimeFormatter = DateTimeFormatter.ofLocalizedTime(style).withLocale(uiLocale())

fun uiDateTime(date: FormatStyle, time: FormatStyle = date): DateTimeFormatter =
    DateTimeFormatter.ofLocalizedDateTime(date, time).withLocale(uiLocale())

/** Shows [content], such as Material's date picker with its own texts and date names, in [uiLocale]. */
@Composable
fun InUiLocale(content: @Composable () -> Unit) {
    val base = LocalContext.current
    val configuration = Configuration(LocalConfiguration.current).apply { setLocale(uiLocale()) }
    val context = remember(base, configuration) { base.createConfigurationContext(configuration) }
    CompositionLocalProvider(LocalContext provides context, LocalConfiguration provides configuration, content = content)
}
