package de.wagnerflo.keytender.ui.log

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.wagnerflo.keytender.KeyTenderApp
import de.wagnerflo.keytender.data.LogEvent
import de.wagnerflo.keytender.ui.common.stateForUi
import kotlinx.coroutines.flow.StateFlow

class LogViewModel(app: Application) : AndroidViewModel(app) {
    /** Oldest first; null until loaded. */
    val events: StateFlow<List<LogEvent>?> =
        (app as KeyTenderApp).repository.log
            .stateForUi(viewModelScope, null)

    /** Filter: one profile, or all. */
    var alias by mutableStateOf<String?>(null)
    var errorsOnly by mutableStateOf(false)
}
