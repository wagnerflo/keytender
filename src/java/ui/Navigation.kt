package de.wagnerflo.keytender.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import de.wagnerflo.keytender.ui.access.AccessScreen
import de.wagnerflo.keytender.ui.log.LogScreen
import de.wagnerflo.keytender.ui.overview.OverviewScreen
import de.wagnerflo.keytender.ui.profile.ProfileScreen
import de.wagnerflo.keytender.ui.settings.SettingsScreen
import de.wagnerflo.keytender.ui.wizard.WizardScreen
import kotlinx.serialization.Serializable

// --- Routes ----------------------------------------------------------

@Serializable object CertificatesRoute
@Serializable object AccessRoute
@Serializable object LogRoute
@Serializable object SettingsRoute
@Serializable object WizardRoute
@Serializable data class ProfileRoute(val alias: String)

/** What screens may do; keeps NavController out of them. */
class AppNavigation(private val controller: NavHostController) {
    fun openTab(tab: Tab) {
        val route: Any = when (tab) {
            Tab.CERTIFICATES -> CertificatesRoute
            Tab.ACCESS -> AccessRoute
            Tab.LOG -> LogRoute
        }
        controller.navigate(route) {
            popUpTo(CertificatesRoute) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    fun openProfile(alias: String) =
        controller.navigate(ProfileRoute(alias)) {
            launchSingleTop = true
        }
    fun openWizard() = controller.navigate(WizardRoute)

    /**
     * Leaves the wizard for the new profile; Back then goes to the
     * overview.
     */
    fun finishWizard(alias: String) =
        controller.navigate(ProfileRoute(alias)) {
            popUpTo(CertificatesRoute)
        }
    fun openSettings() = controller.navigate(SettingsRoute)
    fun back() {
        controller.popBackStack()
    }
}

/**
 * The whole app. [openAlias]: a profile to show, e.g. from a
 * notification; [onAliasOpened] clears it so it is opened once.
 */
@Composable
fun KeyTenderUi(openAlias: String?, onAliasOpened: () -> Unit) {
    val controller = rememberNavController()
    val nav = AppNavigation(controller)

    LaunchedEffect(openAlias) {
        if (openAlias != null) {
            nav.openProfile(openAlias)
            onAliasOpened()
        }
    }

    NavHost(controller, startDestination = CertificatesRoute) {
        composable<CertificatesRoute> { OverviewScreen(nav) }
        composable<ProfileRoute> { entry ->
            ProfileScreen(nav, entry.toRoute<ProfileRoute>().alias)
        }
        composable<AccessRoute> { AccessScreen(nav) }
        composable<LogRoute> { LogScreen(nav) }
        composable<SettingsRoute> { SettingsScreen(nav) }
        composable<WizardRoute> { WizardScreen(nav) }
    }
}
