package de.wagnerflo.keytender.ui.common

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import de.wagnerflo.keytender.R
import de.wagnerflo.keytender.core.Failure

/**
 * What to show for a failure. The kinds KeyTender words itself get
 * their translated text; for errors from the CA and the platform the
 * English message stays, plus the CA's own text if there is one.
 */
fun Context.failureText(failure: Failure): String {
    val own = when (failure.kind) {
        Failure.Kind.INTERRUPTED -> R.string.failure_interrupted
        Failure.Kind.KEY_MISSING -> R.string.failure_key_missing
        Failure.Kind.NO_CERTIFICATE -> R.string.failure_no_certificate
        else -> null
    }
    if (own != null)
        return getString(own)
    val server = failure.serverMessage
        ?: return failure.message
    return getString(R.string.failure_ca_said, failure.message, server)
}

/** [failureText], for messages a ViewModel sets. */
fun AndroidViewModel.text(failure: Failure): String =
    getApplication<Application>().failureText(failure)
