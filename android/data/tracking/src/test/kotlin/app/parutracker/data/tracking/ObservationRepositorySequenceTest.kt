package app.parutracker.data.tracking

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.parutracker.core.database.ParuTrackerDatabase
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ObservationRepositorySequenceTest {
    private lateinit var context: Context
    private lateinit var database: ParuTrackerDatabase
    private lateinit var trigger: CountingUploadTrigger
    private val databaseName = "sequence-${UUID.randomUUID()}.db"
    private val clock = Clock.fixed(Instant.parse("2026-07-21T12:00:00Z"), ZoneOffset.UTC)

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = openDatabase()
        trigger = CountingUploadTrigger()
    }

    @After
    fun tearDown() {
        database.close()
        context.deleteDatabase(databaseName)
    }

    @Test
    fun sequenceSurvivesAcknowledgedQueueDrain() = runBlocking {
        val repository = repository()
        val first = repository.enqueue(SERVER, CLIENT_ID, draft())
        database.observationDao().applyServerResponse(
            serverScope = SERVER,
            requestedIds = setOf(first.id),
            acknowledgedIds = setOf(first.id),
            rejected = emptyList(),
        )

        val second = repository.enqueue(SERVER, CLIENT_ID, draft())

        assertEquals(first.sequenceNumber + 1, second.sequenceNumber)
        assertEquals(2, trigger.count)
    }

    @Test
    fun sequenceSurvivesDatabaseReopenAfterQueueDrain() = runBlocking {
        val first = repository().enqueue(SERVER, CLIENT_ID, draft())
        database.observationDao().applyServerResponse(
            serverScope = SERVER,
            requestedIds = setOf(first.id),
            acknowledgedIds = setOf(first.id),
            rejected = emptyList(),
        )
        database.close()
        database = openDatabase()

        val second = repository().enqueue(SERVER, CLIENT_ID, draft())

        assertEquals(first.sequenceNumber + 1, second.sequenceNumber)
        assertTrue(second.sequenceNumber > first.sequenceNumber)
    }

    @Test
    fun failedInsertRollsBackReservedSequence() = runBlocking {
        val duplicateId = UUID.randomUUID().toString()
        val first = repository().enqueue(SERVER, CLIENT_ID, draft(duplicateId))
        val duplicate = runCatching {
            repository().enqueue(SERVER, CLIENT_ID, draft(duplicateId))
        }

        val second = repository().enqueue(SERVER, CLIENT_ID, draft())

        assertTrue(duplicate.isFailure)
        assertEquals(first.sequenceNumber + 1, second.sequenceNumber)
    }

    @Test
    fun concurrentEnqueuesReserveDistinctContiguousSequences() = runBlocking {
        val repository = repository()
        val observations = coroutineScope {
            List(20) {
                async(Dispatchers.IO) {
                    repository.enqueue(SERVER, CLIENT_ID, draft())
                }
            }.awaitAll()
        }
        val sorted = observations.map { it.sequenceNumber }.sorted()

        assertEquals(20, sorted.toSet().size)
        assertEquals((sorted.first()..sorted.first() + 19).toList(), sorted)
    }

    private fun repository() = ObservationRepository(
        database = database,
        observationDao = database.observationDao(),
        uploadTrigger = trigger,
        clock = clock,
    )

    private fun openDatabase(): ParuTrackerDatabase =
        Room.databaseBuilder(context, ParuTrackerDatabase::class.java, databaseName).build()

    private fun draft(id: String = UUID.randomUUID().toString()) = ObservationDraft(
        id = id,
        capturedAt = Instant.parse("2026-07-21T11:59:00Z"),
        latitude = 51.5,
        longitude = -0.1,
        accuracyMetres = 8.0,
        isMock = false,
        provider = "gps",
    )

    private class CountingUploadTrigger : OutboxUploadTrigger {
        var count = 0

        override fun schedule() {
            count += 1
        }
    }

    private companion object {
        const val SERVER = "https://example.test"
        const val CLIENT_ID = "123e4567-e89b-12d3-a456-426614174000"
    }
}
