package com.bistaitrader.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.ShowChart
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.bistaitrader.app.AppContainer
import com.bistaitrader.app.ui.components.SourceBanner
import com.bistaitrader.app.ui.screens.AnalysisScreen
import com.bistaitrader.app.ui.screens.BotScreen
import com.bistaitrader.app.ui.screens.DetailScreen
import com.bistaitrader.app.ui.screens.MarketScreen
import com.bistaitrader.app.ui.screens.PortfolioScreen
import com.bistaitrader.app.ui.screens.SettingsScreen
import com.bistaitrader.core.data.SelectionState

private data class Tab(val route: String, val label: String, val icon: ImageVector)

private val TABS = listOf(
    Tab("market", "Piyasa", Icons.Filled.ShowChart),
    Tab("analysis", "Analiz", Icons.Filled.Analytics),
    Tab("portfolio", "Portföy", Icons.Filled.AccountBalanceWallet),
    Tab("bot", "Bot", Icons.Filled.SmartToy),
    Tab("settings", "Ayarlar", Icons.Filled.Settings),
)

@Composable
fun AppRoot(container: AppContainer) {
    val vm: AppViewModel = viewModel(factory = AppViewModel.Factory(container))
    val nav = rememberNavController()
    val snack = remember { SnackbarHostState() }
    val message by vm.message.collectAsStateWithLifecycle()
    val source by vm.source.collectAsStateWithLifecycle()
    val selection by vm.selection.collectAsStateWithLifecycle()
    val back by nav.currentBackStackEntryAsState()

    LaunchedEffect(message) {
        message?.let { snack.showSnackbar(it); vm.clearMessage() }
    }

    // The licensed API failed: ask, never switch to the sites silently.
    if (selection is SelectionState.LicensedFailing) {
        val err = (selection as SelectionState.LicensedFailing).error
        AlertDialog(
            onDismissRequest = {},
            modifier = Modifier.testTag("licensed_failing_dialog"),
            title = { Text("Lisanslı API'ye ulaşılamıyor") },
            text = { Text("${err.userMessage()}\n\nTekrar denensin mi, yoksa bu oturum için herkese açık sitelerden (kişisel kullanım, gecikmeli) veri mi alınsın?") },
            confirmButton = { TextButton(onClick = { vm.retryLicensed() }) { Text("Tekrar dene") } },
            dismissButton = { TextButton(onClick = { vm.approvePublicFallback() }, modifier = Modifier.testTag("approve_public")) { Text("Site moduna geç") } },
        )
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snack) },
        bottomBar = {
            NavigationBar {
                TABS.forEach { t ->
                    NavigationBarItem(
                        selected = back?.destination?.route == t.route,
                        onClick = { nav.navigate(t.route) { popUpTo("market") { saveState = true }; launchSingleTop = true; restoreState = true } },
                        icon = { Icon(t.icon, contentDescription = t.label) },
                        label = { Text(t.label) },
                        modifier = Modifier.testTag("tab_${t.route}"),
                    )
                }
            }
        },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            SourceBanner(source)
            NavHost(nav, startDestination = "market", modifier = Modifier.weight(1f)) {
                composable("market") { MarketScreen(vm) { nav.navigate("detail/$it") } }
                composable("analysis") { AnalysisScreen(vm) }
                composable("portfolio") { PortfolioScreen(vm) }
                composable("bot") { BotScreen(vm) }
                composable("settings") { SettingsScreen(vm) }
                composable("detail/{symbol}", arguments = listOf(navArgument("symbol") { type = NavType.StringType })) { e ->
                    DetailScreen(vm, e.arguments?.getString("symbol").orEmpty()) { nav.popBackStack() }
                }
            }
        }
    }
}
