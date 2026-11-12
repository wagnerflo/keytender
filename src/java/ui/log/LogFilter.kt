package de.wagnerflo.keytender.ui.log

import de.wagnerflo.keytender.data.LogEvent
import de.wagnerflo.keytender.data.displayAlias

/**
 * What the Log screen shows: newest first, optionally one profile
 * and/or errors only.
 */
fun filterLog(
    events: List<LogEvent>,
    alias: String?,
    errorsOnly: Boolean,
): List<LogEvent> =
    events.asReversed().filter {
        (alias == null || it.alias == alias) &&
            (!errorsOnly || it.isError)
    }

/**
 * The aliases the log mentions, also of deleted profiles; for the
 * filter chips.
 */
fun loggedAliases(events: List<LogEvent>): List<String> =
    events.mapNotNull { it.alias }.distinct().sorted()

/**
 * The shared text, one line per event. Only what the log holds: time,
 * type, profile, detail; the log never contains tokens, keys or
 * certificate contents.
 */
fun logText(
    events: List<LogEvent>,
    format: (LogEvent) -> String,
): String =
    events.joinToString("\n") { e ->
        listOfNotNull(
            format(e), e.type.name, e.alias?.let(::displayAlias),
            e.detail.ifEmpty { null },
        ).joinToString("  ")
    }
