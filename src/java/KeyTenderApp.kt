package de.wagnerflo.keytender

import android.app.Application
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.dataStoreFile
import de.wagnerflo.keytender.ca.caBackendFor
import de.wagnerflo.keytender.core.KeyTenderCore
import de.wagnerflo.keytender.data.Config
import de.wagnerflo.keytender.data.JsonSerializer
import de.wagnerflo.keytender.data.KeyTenderRepository
import de.wagnerflo.keytender.data.RuntimeState
import de.wagnerflo.keytender.notify.Notifier
import de.wagnerflo.keytender.platform.AndroidCredentialPlatform
import de.wagnerflo.keytender.work.Scheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.time.Clock

/**
 * Holds the app-wide objects; screens and the worker get them from
 * here.
 */
class KeyTenderApp : Application() {
    private val scope =
        CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * The one clock for repository, core and CA backends, so they never
     * disagree about the time.
     */
    private val clock: Clock = Clock.systemUTC()

    /**
     * Created once per process: two DataStores on the same file would
     * fail. Both files are excluded from backup and device transfer
     * (data_extraction_rules.xml). A corrupt file is replaced with an
     * empty one; for config.json that loses the profiles, but the app
     * could not work with a corrupt file anyway.
     */
    val repository: KeyTenderRepository by lazy {
        KeyTenderRepository(
            DataStoreFactory.create(
                serializer =
                    JsonSerializer(Config(), Config.serializer()),
                corruptionHandler =
                    ReplaceFileCorruptionHandler { Config() },
                produceFile = { dataStoreFile("config.json") },
            ),
            DataStoreFactory.create(
                serializer = JsonSerializer(
                    RuntimeState(), RuntimeState.serializer()),
                corruptionHandler =
                    ReplaceFileCorruptionHandler { RuntimeState() },
                produceFile = { dataStoreFile("state.json") },
            ),
            clock,
        )
    }

    /**
     * One per process: its lock keeps worker and UI from running
     * operations at the same time.
     */
    val core: KeyTenderCore by lazy {
        KeyTenderCore(
            repository,
            AndroidCredentialPlatform(this),
            { caBackendFor(it, clock) },
            clock,
        )
    }

    val notifier: Notifier by lazy { Notifier(this) }

    override fun onCreate() {
        super.onCreate()
        // Schedules the periodic check, and again whenever the interval
        // changes.
        scope.launch {
            repository.settings
                .map { it.checkIntervalHours }
                .distinctUntilChanged()
                .collect {
                    Scheduler.schedulePeriodic(this@KeyTenderApp, it)
                }
        }
    }
}
