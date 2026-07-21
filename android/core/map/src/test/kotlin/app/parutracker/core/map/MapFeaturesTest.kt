package app.parutracker.core.map

import app.parutracker.core.model.ActivityType
import app.parutracker.core.model.Coordinate
import app.parutracker.core.model.Freshness
import app.parutracker.core.model.MemberLocation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Polygon
import java.time.Instant

class MapFeaturesTest {
    @Test
    fun `member features carry identity freshness color and selection`() {
        val content = MapContent(
            styleUrl = MapStyles.DEMO,
            members = listOf(
                member("member-1", "Ada Lovelace", Freshness.LIVE),
                member("member-2", "Grace", Freshness.STALE),
            ),
            selectedMemberId = "member-2",
        )

        val features = requireNotNull(memberFeatures(content).features())
        assertEquals("AL", features[0].getStringProperty("initials"))
        assertEquals("#0B6E99", features[0].getStringProperty("color"))
        assertEquals("#A45D00", features[1].getStringProperty("color"))
        assertEquals(true, features[1].getBooleanProperty("selected"))
    }

    @Test
    fun `accuracy geometry is a closed polygon`() {
        val features = requireNotNull(
            accuracyFeatures(
                MapContent(MapStyles.DEMO, listOf(member("member", "A", Freshness.LIVE))),
            ).features(),
        )
        val polygon = features.single().geometry() as Polygon
        val ring = polygon.coordinates().single()
        assertEquals(49, ring.size)
        assertEquals(ring.first(), ring.last())
    }

    @Test
    fun `unknown and low confidence paths are dashed source candidates`() {
        val content = MapContent(
            styleUrl = MapStyles.DEMO,
            members = emptyList(),
            paths = listOf(
                path("walk", ActivityType.WALKING, 0.9f),
                path("uncertain", ActivityType.WALKING, 0.5f),
                path("unknown", ActivityType.UNKNOWN, 0.9f),
            ),
        )

        val solid = requireNotNull(pathFeatures(content, lowConfidence = false).features())
        val dashed = requireNotNull(pathFeatures(content, lowConfidence = true).features())
        assertEquals(listOf("walk"), solid.map { it.id() })
        assertEquals(listOf("uncertain", "unknown"), dashed.map { it.id() })
        assertTrue(solid.single().geometry() is LineString)
    }

    private fun member(id: String, name: String, freshness: Freshness) = MemberLocation(
        id = id,
        displayName = name,
        coordinate = Coordinate(latitude = 51.5, longitude = -0.12),
        capturedAt = Instant.parse("2026-07-21T12:00:00Z"),
        accuracyMetres = 20f,
        activity = ActivityType.WALKING,
        batteryPercent = 80,
        freshness = freshness,
    )

    private fun path(id: String, activity: ActivityType, confidence: Float) = MapPathSegment(
        id = id,
        coordinates = listOf(
            Coordinate(51.5, -0.12),
            Coordinate(51.51, -0.11),
        ),
        activity = activity,
        confidence = confidence,
    )
}
