package app.parutracker.core.database

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.parutracker.core.database.entity.ResponseCacheEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ResponseCacheDaoTest {
    private lateinit var database: ParuTrackerDatabase

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            ParuTrackerDatabase::class.java,
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun cacheIsServerScopedAndPrefixInvalidationIsScoped() = runBlocking {
        val dao = database.responseCacheDao()
        dao.upsert(entry("server-a", "timeline:one", "a"))
        dao.upsert(entry("server-a", "latest:one", "b"))
        dao.upsert(entry("server-b", "timeline:one", "c"))

        dao.deletePrefix("server-a", "timeline:")

        assertNull(dao.get("server-a", "timeline:one"))
        assertEquals("b", dao.get("server-a", "latest:one")?.payloadJson)
        assertEquals("c", dao.get("server-b", "timeline:one")?.payloadJson)
    }

    private fun entry(scope: String, key: String, payload: String) = ResponseCacheEntity(
        serverScope = scope,
        cacheKey = key,
        etag = "\"etag\"",
        payloadJson = payload,
        cachedAtMs = 10,
    )
}
