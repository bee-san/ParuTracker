package app.parutracker.data.circles

import app.parutracker.core.database.dao.ResponseCacheDao
import app.parutracker.core.database.entity.ResponseCacheEntity
import app.parutracker.data.auth.ActiveServerSession
import app.parutracker.data.auth.ActiveSessionStore
import app.parutracker.data.auth.ScopedTokenStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

internal class FakeResponseCacheDao : ResponseCacheDao {
    val entries = mutableMapOf<Pair<String, String>, ResponseCacheEntity>()

    override suspend fun get(serverScope: String, cacheKey: String) =
        entries[serverScope to cacheKey]

    override fun observe(
        serverScope: String,
        cacheKey: String,
    ): Flow<ResponseCacheEntity?> = flowOf(entries[serverScope to cacheKey])

    override suspend fun upsert(entry: ResponseCacheEntity) {
        entries[entry.serverScope to entry.cacheKey] = entry
    }

    override suspend fun delete(serverScope: String, cacheKey: String) {
        entries.remove(serverScope to cacheKey)
    }

    override suspend fun deletePrefix(serverScope: String, prefix: String) {
        entries.keys.removeAll { it.first == serverScope && it.second.startsWith(prefix) }
    }

    override suspend fun clearServer(serverScope: String) {
        entries.keys.removeAll { it.first == serverScope }
    }
}

internal class FakeSessionStore(
    private var session: ActiveServerSession?,
) : ActiveSessionStore {
    var authenticationFailed = false
        private set

    override fun current() = session
    override fun clientInstanceId() = CLIENT_ID

    override fun activate(session: ActiveServerSession) {
        this.session = session
        authenticationFailed = false
    }

    override fun markAuthFailed(serverScope: String) {
        if (session?.serverScope == serverScope) {
            authenticationFailed = true
            session = session?.copy(authFailed = true)
        }
    }

    override fun clear() {
        session = null
    }

    companion object {
        const val CLIENT_ID = "018f5f8c-7f3b-7d1a-9a31-2b9979af1201"
    }
}

internal class FakeTokenStore(
    private val tokens: MutableMap<String, String>,
) : ScopedTokenStore {
    override fun put(serverScope: String, token: String) {
        tokens[serverScope] = token
    }

    override fun get(serverScope: String) = tokens[serverScope]

    override fun remove(serverScope: String) {
        tokens.remove(serverScope)
    }
}
