package de.wagnerflo.keytender.ui.common

import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import de.wagnerflo.keytender.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private val DATE_TIME: DateTimeFormatter =
    DateTimeFormatter
        .ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .withZone(ZoneId.systemDefault())

fun formatInstant(instant: Instant): String = DATE_TIME.format(instant)

@Composable
fun remainingText(r: Remaining): String =
    pluralStringResource(
        when (r.unit) {
            Remaining.Unit.DAYS -> R.plurals.days_left
            Remaining.Unit.HOURS -> R.plurals.hours_left
            Remaining.Unit.MINUTES -> R.plurals.minutes_left
        },
        r.total.toInt(), r.left.toInt(), r.total.toInt(),
    )

/** "5 h 36 min", or "3 days 4 h" from two days on. */
@Composable
fun durationText(d: Duration): String =
    if (d.toHours() >= 48) {
        pluralStringResource(
            R.plurals.duration_dh,
            d.toDays().toInt(),
            d.toDays(),
            d.toHours() % 24,
        )
    } else {
        stringResource(
            R.string.duration_hm,
            d.toHours(),
            d.toMinutes() % 60,
        )
    }

/**
 * The current time, every minute: remaining validity and status move on
 * without a new check.
 */
val minuteTicker: Flow<Instant> = flow {
    while (true) {
        emit(Instant.now())
        delay(60_000)
    }
}

/**
 * The app's name as the launcher shows it; the package name if it is
 * not installed or not visible.
 */
fun appLabel(context: Context, packageName: String): String =
    try {
        val pm = context.packageManager
        val info = pm.getApplicationInfo(packageName, 0)
        pm.getApplicationLabel(info).toString()
    } catch (e: PackageManager.NameNotFoundException) {
        packageName
    }
