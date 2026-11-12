package de.wagnerflo.keytender.ui.settings

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.wagnerflo.keytender.KeyTenderApp
import de.wagnerflo.keytender.data.Settings
import de.wagnerflo.keytender.data.WorkerRun
import de.wagnerflo.keytender.work.Scheduler
import de.wagnerflo.keytender.ui.common.stateForUi
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class SettingsViewModel(app: Application) : AndroidViewModel(app) {
    private val repository = (app as KeyTenderApp).repository

    /** Null until loaded. */
    val settings: StateFlow<Settings?> =
        repository.settings.stateForUi(viewModelScope, null)

    /** Oldest first; null until loaded. */
    val runs: StateFlow<List<WorkerRun>?> =
        repository.workerRuns.stateForUi(viewModelScope, null)

    /**
     * KeyTenderApp reschedules the periodic job when the interval
     * changes.
     */
    fun setInterval(hours: Int) {
        viewModelScope.launch {
            repository.updateSettings {
                it.copy(checkIntervalHours = hours)
            }
        }
    }

    /**
     * A check follows, so the notifications appear or go right away.
     */
    fun setNotifications(on: Boolean) {
        viewModelScope.launch {
            repository.updateSettings { it.copy(notifications = on) }
            Scheduler.checkNow(getApplication())
        }
    }

    companion object {
        val INTERVALS = listOf(1, 3, 6, 12, 24)
    }
}
