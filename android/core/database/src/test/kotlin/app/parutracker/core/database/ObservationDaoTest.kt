package app.parutracker.core.database

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.parutracker.core.database.dao.RejectedObservation
import app.parutracker.core.database.entity.ObservationEntity
import app.parutracker.core.database.entity.UploadState
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
class ObservationDaoTest {
    private lateinit var database: ParuTrackerDatabase

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            ParuTrackerDatabase::class.java,
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun pendingBatch_isOrderedAndCappedAt500() = runBlocking {
        val dao = database.observationDao()
        (500 downTo 0).forEach { dao.insert(observation(sequence = it.toLong())) }

        val batch = dao.pendingBatch(SERVER, nowMs = 1)

        assertEquals(500, batch.size)
        assertEquals((0L until 500L).toList(), batch.map { it.sequenceNumber })
    }

    @Test
    fun uuidAndDeviceSequence_areUniqueWithinServerScope() = runBlocking {
        val dao = database.observationDao()
        val original = observation(sequence = 7)
        dao.insert(original)

        assertThrows(Exception::class.java) {
            runBlocking { dao.insert(original.copy(capturedAtMs = 2)) }
        }
        assertThrows(Exception::class.java) {
            runBlocking { dao.insert(observation(sequence = 7)) }
        }

        dao.insert(observation(sequence = 7, clientId = UUID.randomUUID().toString()))
        dao.insert(observation(sequence = 7, server = "https://other.example"))
    }

    @Test
    fun serverResponse_purgesOnlyAcceptedAndDuplicateRows() = runBlocking {
        val dao = database.observationDao()
        val accepted = observation(sequence = 1)
        val duplicate = observation(sequence = 2)
        val rejected = observation(sequence = 3)
        listOf(accepted, duplicate, rejected).forEach { dao.insert(it) }

        dao.applyServerResponse(
            serverScope = SERVER,
            requestedIds = setOf(accepted.id, duplicate.id, rejected.id),
            acknowledgedIds = setOf(accepted.id, duplicate.id),
            rejected = listOf(RejectedObservation(rejected.id, "invalid_sample", "invalid")),
        )

        assertNull(dao.findById(SERVER, accepted.id))
        assertNull(dao.findById(SERVER, duplicate.id))
        assertEquals(UploadState.REJECTED, dao.findById(SERVER, rejected.id)?.uploadState)
        assertEquals(0, dao.pendingCount(SERVER))
    }

    @Test
    fun invalidResponse_rollsBackEntireAcknowledgementTransaction() = runBlocking {
        val dao = database.observationDao()
        val first = observation(sequence = 1)
        val second = observation(sequence = 2)
        dao.insert(first)
        dao.insert(second)

        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                dao.applyServerResponse(
                    serverScope = SERVER,
                    requestedIds = setOf(first.id, second.id),
                    acknowledgedIds = setOf(first.id),
                    rejected = emptyList(),
                )
            }
        }

        assertNotNull(dao.findById(SERVER, first.id))
        assertNotNull(dao.findById(SERVER, second.id))
    }

    private fun observation(
        sequence: Long,
        clientId: String = CLIENT,
        server: String = SERVER,
    ) = ObservationEntity(
        serverScope = server,
        id = UUID.randomUUID().toString(),
        clientInstanceId = clientId,
        sequenceNumber = sequence,
        capturedAtMs = sequence,
        latitude = 1.0,
        longitude = 2.0,
        accuracyMetres = 3.0,
        isMock = false,
        provider = "gps",
        createdAtMs = 0,
    )

    private companion object {
        const val SERVER = "https://tracker.example"
        const val CLIENT = "018f5f8c-7f3b-7d1a-9a31-2b9979af1201"
    }
}
