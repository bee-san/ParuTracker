package app.parutracker.core.model

enum class MainSection(val route: String) {
    MAP("map"),
    TIMELINE("timeline"),
    PLACES("places"),
    CIRCLES("circles"),
    SETTINGS("settings"),
}

sealed interface AppRoute {
    data class Main(val section: MainSection) : AppRoute
    data object Diagnostics : AppRoute
}

data class NavigationState(
    val route: AppRoute = AppRoute.Main(MainSection.MAP),
    val lastMainSection: MainSection = MainSection.MAP,
)

sealed interface NavigationAction {
    data class SelectSection(val section: MainSection) : NavigationAction
    data object OpenDiagnostics : NavigationAction
    data object Back : NavigationAction
}

object NavigationReducer {
    fun reduce(state: NavigationState, action: NavigationAction): NavigationState = when (action) {
        is NavigationAction.SelectSection -> NavigationState(
            route = AppRoute.Main(action.section),
            lastMainSection = action.section,
        )
        NavigationAction.OpenDiagnostics -> state.copy(route = AppRoute.Diagnostics)
        NavigationAction.Back -> state.copy(route = AppRoute.Main(state.lastMainSection))
    }
}
