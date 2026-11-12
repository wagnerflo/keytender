package de.wagnerflo.keytender.ui.common

import android.app.Application
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

/**
 * A flow as a ViewModel offers it to its screen: collected while the
 * screen is visible and five seconds longer, so a rotation does not
 * start it again.
 */
fun <T> Flow<T>.stateForUi(
    scope: CoroutineScope,
    initial: T,
): StateFlow<T> =
    stateIn(scope, SharingStarted.WhileSubscribed(5_000), initial)

/** A string resource, for messages a ViewModel sets. */
fun AndroidViewModel.text(
    @StringRes id: Int,
    vararg args: Any,
): String = getApplication<Application>().getString(id, *args)
