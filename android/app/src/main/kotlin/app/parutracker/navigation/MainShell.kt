package app.parutracker.navigation

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import app.parutracker.core.model.MainSection
import app.parutracker.feature.circles.CirclesScreen
import app.parutracker.feature.diagnostics.DiagnosticsScreen
import app.parutracker.feature.map.LiveMapScreen
import app.parutracker.feature.places.PlacesScreen
import app.parutracker.feature.settings.SettingsScreen
import app.parutracker.feature.timeline.TimelineScreen
import app.parutracker.ui.MainUiState

private data class NavigationItem(
    val section: MainSection,
    val label: String,
    val icon: ImageVector,
)

private val navigationItems = listOf(
    NavigationItem(MainSection.MAP, "Map", Icons.Rounded.Map),
    NavigationItem(MainSection.TIMELINE, "Timeline", Icons.AutoMirrored.Rounded.List),
    NavigationItem(MainSection.PLACES, "Places", Icons.Rounded.Place),
    NavigationItem(MainSection.CIRCLES, "Circles", Icons.Rounded.Groups),
    NavigationItem(MainSection.SETTINGS, "Settings", Icons.Rounded.Settings),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainShell(
    state: MainUiState,
    onSelectSection: (MainSection) -> Unit,
    onOpenDiagnostics: () -> Unit,
    onCloseDiagnostics: () -> Unit,
    onTrackingChanged: (Boolean) -> Unit,
    onSharingCommitted: (Boolean) -> Unit,
    onSharingRequested: (Boolean) -> Unit,
    onResetEnrollment: () -> Unit,
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val route = backStackEntry?.destination?.route ?: MainSection.MAP.route
    val diagnosticsRoute = "diagnostics"

    Scaffold(
        topBar = {
            if (route != MainSection.MAP.route && route != diagnosticsRoute) {
                TopAppBar(
                    title = {
                        Text(
                            navigationItems.firstOrNull { it.section.route == route }?.label
                                ?: "ParuTracker",
                        )
                    },
                )
            }
        },
        bottomBar = {
            if (route != diagnosticsRoute) {
                NavigationBar {
                    navigationItems.forEach { item ->
                        NavigationBarItem(
                            selected = route == item.section.route,
                            onClick = {
                                onSelectSection(item.section)
                                navController.navigate(item.section.route) {
                                    popUpTo(navController.graph.findStartDestination().id) {
                                        saveState = true
                                    }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = {
                                Icon(item.icon, contentDescription = item.label)
                            },
                            label = { Text(item.label) },
                        )
                    }
                }
            }
        },
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = state.navigation.lastMainSection.route,
        ) {
            composable(MainSection.MAP.route) {
                LiveMapScreen(
                    contentPadding = padding,
                    trackingEnabled = state.trackingEnabled,
                    onTrackingChanged = onTrackingChanged,
                    styleUrl = state.mapStyleUrl,
                )
            }
            composable(MainSection.TIMELINE.route) {
                TimelineScreen(
                    contentPadding = padding,
                    members = state.timelineMembers,
                    timezone = state.timelineTimezone,
                    mapStyleUrl = state.mapStyleUrl,
                )
            }
            composable(MainSection.PLACES.route) {
                PlacesScreen(
                    contentPadding = padding,
                    geocoderAttribution = state.geocoderAttribution,
                )
            }
            composable(MainSection.CIRCLES.route) {
                CirclesScreen(
                    contentPadding = padding,
                    sharingEnabled = state.sharingEnabled,
                    onSharingChanged = onSharingCommitted,
                )
            }
            composable(MainSection.SETTINGS.route) {
                SettingsScreen(
                    contentPadding = padding,
                    trackingEnabled = state.trackingEnabled,
                    sharingEnabled = state.sharingEnabled,
                    sharingAvailable = state.sharingControlAvailable,
                    sharingUpdatePending = state.sharingUpdatePending,
                    onTrackingChanged = onTrackingChanged,
                    onSharingChanged = onSharingRequested,
                    onOpenDiagnostics = {
                        onOpenDiagnostics()
                        navController.navigate(diagnosticsRoute)
                    },
                    onResetEnrollment = onResetEnrollment,
                )
            }
            composable(diagnosticsRoute) {
                DiagnosticsScreen(
                    contentPadding = padding,
                    state = state,
                    onBack = {
                        onCloseDiagnostics()
                        navController.popBackStack()
                    },
                )
            }
        }
    }
}
