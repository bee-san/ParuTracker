package app.parutracker.feature.map

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.parutracker.core.map.MapContent
import app.parutracker.core.map.MapLibreViewport
import app.parutracker.core.map.MapStyles
import app.parutracker.core.model.MemberLocation

data class MapViewportState(
    val styleUrl: String? = null,
    val members: List<MemberLocation>,
    val selectedMemberId: String? = null,
)

@Composable
fun MapViewport(
    state: MapViewportState,
    modifier: Modifier = Modifier,
) {
    MapLibreViewport(
        content = MapContent(
            styleUrl = state.resolvedStyleUrl(),
            members = state.members,
            selectedMemberId = state.selectedMemberId,
        ),
        modifier = modifier,
    )
}

internal fun MapViewportState.resolvedStyleUrl(): String = styleUrl ?: MapStyles.DEMO

fun freshnessColor(freshness: app.parutracker.core.model.Freshness): Color = when (freshness) {
    app.parutracker.core.model.Freshness.LIVE -> Color(0xFF006A60)
    app.parutracker.core.model.Freshness.STALE -> Color(0xFF8A5700)
    app.parutracker.core.model.Freshness.LOST -> Color(0xFF6F7976)
}
