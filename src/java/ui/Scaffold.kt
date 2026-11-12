package de.wagnerflo.keytender.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import de.wagnerflo.keytender.R

enum class Tab(val label: Int, val icon: Int) {
    CERTIFICATES(R.string.tab_certificates, R.drawable.ic_notification),
    ACCESS(R.string.tab_access, R.drawable.ic_apps),
    LOG(R.string.tab_log, R.drawable.ic_list),
}

/**
 * Every screen's frame. Top-level screens pass [tab] and get the bottom
 * bar and the Settings button; the others pass [onBack].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KeyTenderScaffold(
    title: String,
    nav: AppNavigation,
    tab: Tab? = null,
    onBack: (() -> Unit)? = null,
    snackbar: SnackbarHostState? = null,
    actions: @Composable RowScope.() -> Unit = {},
    floatingActionButton: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            val back = R.drawable.ic_arrow_back
                            Icon(
                                painterResource(back),
                                stringResource(R.string.back),
                            )
                        }
                    }
                },
                actions = {
                    actions()
                    if (tab != null) {
                        IconButton(onClick = nav::openSettings) {
                            Icon(
                                painterResource(R.drawable.ic_wrench),
                                stringResource(R.string.settings),
                            )
                        }
                    }
                },
            )
        },
        bottomBar = {
            if (tab != null) {
                NavigationBar {
                    Tab.entries.forEach { t ->
                        NavigationBarItem(
                            selected = t == tab,
                            onClick = {
                                if (t != tab)
                                    nav.openTab(t)
                            },
                            icon = {
                                Icon(painterResource(t.icon), null)
                            },
                            label = { Text(stringResource(t.label)) },
                        )
                    }
                }
            }
        },
        snackbarHost = {
            if (snackbar != null)
                SnackbarHost(snackbar)
        },
        floatingActionButton = floatingActionButton,
        content = content,
    )
}
