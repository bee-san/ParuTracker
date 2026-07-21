package app.parutracker.core.network

import app.parutracker.core.network.dto.SampleBatchResponseDto
import app.parutracker.core.network.dto.SampleRejectionDto
import app.parutracker.core.network.dto.DeletionScopeDto
import app.parutracker.core.network.dto.TimelineItemDto
import app.parutracker.core.network.model.DeletionScope
import app.parutracker.core.network.model.toModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class DtoMappingTest {
    @Test
    fun batchMappingRejectsOverlappingOutcomeIds() {
        val id = "018f5f8c-7f3b-7d1a-9a31-2b9979af1220"
        val dto = SampleBatchResponseDto(
            acceptedIds = listOf(id),
            duplicateIds = listOf(id),
            rejected = emptyList(),
            serverTime = "2026-07-21T12:00:00Z",
            nextCursor = null,
        )

        assertThrows(IllegalArgumentException::class.java) { dto.toModel() }
    }

    @Test
    fun batchMappingPreservesTypedRejection() {
        val id = "018f5f8c-7f3b-7d1a-9a31-2b9979af1220"
        val mapped = SampleBatchResponseDto(
            acceptedIds = emptyList(),
            duplicateIds = emptyList(),
            rejected = listOf(SampleRejectionDto(id, "duplicate_sequence", "used")),
            serverTime = "2026-07-21T12:00:00Z",
            nextCursor = null,
        ).toModel()

        assertEquals("duplicate_sequence", mapped.rejected.single().code)
    }

    @Test
    fun deletionScopeMappingRejectsFieldsFromAnotherVariant() {
        val dto = DeletionScopeDto(
            scope = "device",
            from = "2026-07-21T00:00:00Z",
            deviceId = "018f5f8c-7f3b-7d1a-9a31-2b9979af1203",
        )

        assertThrows(IllegalArgumentException::class.java) { dto.toModel() }
        assertEquals(
            DeletionScope.AllLocationData,
            DeletionScopeDto(scope = "all_location_data").toModel(),
        )
    }

    @Test
    fun timelineMappingRequiresPayloadMatchingDiscriminator() {
        val dto = TimelineItemDto(
            type = "journey",
            startedAt = "2026-07-21T00:00:00Z",
            endedAt = "2026-07-21T01:00:00Z",
        )

        assertThrows(IllegalArgumentException::class.java) { dto.toModel() }
    }

    @Test
    fun realtimeDecoderIsStrictAfterDiscriminatorDispatch() {
        val json = """
            {
              "event_id":"evt_1",
              "type":"sharing.changed",
              "circle_id":"018f5f8c-7f3b-7d1a-9a31-2b9979af1210",
              "member_id":"018f5f8c-7f3b-7d1a-9a31-2b9979af1202",
              "occurred_at":"2026-07-21T12:00:00Z",
              "payload":{"sharing_enabled":true},
              "unexpected":true
            }
        """.trimIndent()

        assertThrows(Exception::class.java) { ApiJson.realtimeEvent(json) }
    }
}
