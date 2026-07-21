package app.parutracker.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class NavigationReducerTest {
    @Test
    fun `diagnostics back returns to last selected main section`() {
        var state = NavigationReducer.reduce(
            NavigationState(),
            NavigationAction.SelectSection(MainSection.SETTINGS),
        )
        state = NavigationReducer.reduce(state, NavigationAction.OpenDiagnostics)
        assertEquals(AppRoute.Diagnostics, state.route)

        state = NavigationReducer.reduce(state, NavigationAction.Back)
        assertEquals(AppRoute.Main(MainSection.SETTINGS), state.route)
    }

    @Test
    fun `selecting section replaces stale nested route`() {
        val state = NavigationReducer.reduce(
            NavigationState(route = AppRoute.Diagnostics),
            NavigationAction.SelectSection(MainSection.TIMELINE),
        )
        assertEquals(AppRoute.Main(MainSection.TIMELINE), state.route)
        assertEquals(MainSection.TIMELINE, state.lastMainSection)
    }
}
