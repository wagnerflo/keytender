package de.wagnerflo.keytender.ui.common

import androidx.compose.ui.platform.Clipboard

/** The clipboard's text, trimmed; null if it holds none. */
suspend fun Clipboard.pasteText(): String? =
    getClipEntry()?.clipData
        ?.takeIf { it.itemCount > 0 }
        ?.getItemAt(0)
        ?.text?.toString()?.trim()
