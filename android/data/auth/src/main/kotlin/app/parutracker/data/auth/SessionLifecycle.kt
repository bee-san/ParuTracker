package app.parutracker.data.auth

import app.parutracker.core.database.ParuTrackerDatabase
import java.time.Instant
import java.util.concurrent.CancellationException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.jvm.JvmSuppressWildcards
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class SessionScopeExitReason {
    DISCONNECT,
    CHANGE_SERVER,
    CURRENT_DEVICE_REVOKED,
    SERVER_REPLACED,
    ACCOUNT_DELETED,
}

interface SessionScopeLifecycleHook {
    suspend fun onScopeLeaving(
        session: ActiveServerSession,
        reason: SessionScopeExitReason,
    )

    suspend fun onScopeActivated(session: ActiveServerSession)
}

enum class SessionCleanupIssue {
    SCOPE_LEAVE_HOOK,
    CACHE_CLEAR,
    TOKEN_CLEAR,
    SESSION_CLEAR,
    STATUS_CLEAR,
    SCOPE_ACTIVATION_HOOK,
}

data class SessionActivationResult(
    val session: ActiveServerSession,
    val cleanupIssues: Set<SessionCleanupIssue>,
)

sealed interface SessionResetResult {
    data object NoActiveSession : SessionResetResult

    data class ActiveSessionChanged(
        val activeServerScope: String,
    ) : SessionResetResult

    data class Cleared(
        val serverScope: String,
        val cleanupIssues: Set<SessionCleanupIssue>,
    ) : SessionResetResult
}

@Singleton
class SessionLifecycleManager @Inject constructor(
    private val tokenStore: ScopedTokenStore,
    private val sessionStore: ActiveSessionStore,
    private val statusStore: ScopedSessionStatusStore,
    private val database: ParuTrackerDatabase,
    private val hooks: Set<@JvmSuppressWildcards SessionScopeLifecycleHook>,
) {
    private val transitionMutex = Mutex()

    fun status(serverScope: String): ScopedSessionStatus = statusStore.get(serverScope)

    suspend fun recordSuccessfulSync(
        serverScope: String,
        completedAt: Instant,
    ): Boolean = transitionMutex.withLock {
        if (sessionStore.current()?.serverScope != serverScope) return@withLock false
        statusStore.recordSuccessfulSync(serverScope, completedAt)
        true
    }

    suspend fun activate(
        session: ActiveServerSession,
        token: String,
        serverVersion: String,
        mapStyleUrl: String?,
        geocoderAttribution: String?,
    ): SessionActivationResult = transitionMutex.withLock {
        require(!session.authFailed)
        require(token.isNotBlank())

        val oldSession = sessionStore.current()
        val replacingScope = oldSession?.takeIf { it.serverScope != session.serverScope }
        val issues = linkedSetOf<SessionCleanupIssue>()
        replacingScope?.let {
            runHooks(
                issue = SessionCleanupIssue.SCOPE_LEAVE_HOOK,
                issues = issues,
            ) { hook ->
                hook.onScopeLeaving(it, SessionScopeExitReason.SERVER_REPLACED)
            }
        }

        val previousToken = tokenStore.get(session.serverScope)
        tokenStore.put(session.serverScope, token)
        try {
            sessionStore.activate(session)
        } catch (error: Throwable) {
            restoreToken(session.serverScope, previousToken)
            replacingScope?.let { old ->
                runHooks(
                    issue = SessionCleanupIssue.SCOPE_ACTIVATION_HOOK,
                    issues = issues,
                ) { hook -> hook.onScopeActivated(old) }
            }
            throw error
        }

        replacingScope?.let { old ->
            runCleanup(SessionCleanupIssue.TOKEN_CLEAR, issues) {
                tokenStore.remove(old.serverScope)
            }
            runCleanup(SessionCleanupIssue.STATUS_CLEAR, issues) {
                statusStore.remove(old.serverScope)
            }
            runSuspendCleanup(SessionCleanupIssue.CACHE_CLEAR, issues) {
                database.clearServerCaches(old.serverScope)
            }
        }
        runCleanup(SessionCleanupIssue.STATUS_CLEAR, issues) {
            statusStore.recordServerInfo(
                serverScope = session.serverScope,
                version = serverVersion,
                mapStyleUrl = mapStyleUrl,
                geocoderAttribution = geocoderAttribution,
            )
        }
        runHooks(
            issue = SessionCleanupIssue.SCOPE_ACTIVATION_HOOK,
            issues = issues,
        ) { hook -> hook.onScopeActivated(session) }

        SessionActivationResult(session, issues)
    }

    suspend fun clearCurrent(
        reason: SessionScopeExitReason,
        expectedServerScope: String? = null,
    ): SessionResetResult = transitionMutex.withLock {
        val active = sessionStore.current() ?: return@withLock SessionResetResult.NoActiveSession
        if (expectedServerScope != null && active.serverScope != expectedServerScope) {
            return@withLock SessionResetResult.ActiveSessionChanged(active.serverScope)
        }

        val issues = linkedSetOf<SessionCleanupIssue>()
        runHooks(SessionCleanupIssue.SCOPE_LEAVE_HOOK, issues) { hook ->
            hook.onScopeLeaving(active, reason)
        }
        runCleanup(SessionCleanupIssue.TOKEN_CLEAR, issues) {
            tokenStore.remove(active.serverScope)
        }
        runCleanup(SessionCleanupIssue.SESSION_CLEAR, issues) {
            sessionStore.clear()
        }
        runCleanup(SessionCleanupIssue.STATUS_CLEAR, issues) {
            statusStore.remove(active.serverScope)
        }
        runSuspendCleanup(SessionCleanupIssue.CACHE_CLEAR, issues) {
            database.clearServerCaches(active.serverScope)
        }

        SessionResetResult.Cleared(active.serverScope, issues)
    }

    private fun restoreToken(serverScope: String, previousToken: String?) {
        if (previousToken == null) {
            tokenStore.remove(serverScope)
        } else {
            tokenStore.put(serverScope, previousToken)
        }
    }

    private suspend fun runHooks(
        issue: SessionCleanupIssue,
        issues: MutableSet<SessionCleanupIssue>,
        block: suspend (SessionScopeLifecycleHook) -> Unit,
    ) {
        hooks.forEach { hook ->
            try {
                block(hook)
            } catch (error: Throwable) {
                error.rethrowCancellation()
                issues += issue
            }
        }
    }

    private inline fun runCleanup(
        issue: SessionCleanupIssue,
        issues: MutableSet<SessionCleanupIssue>,
        block: () -> Unit,
    ) {
        try {
            block()
        } catch (error: Throwable) {
            error.rethrowCancellation()
            issues += issue
        }
    }

    private suspend inline fun runSuspendCleanup(
        issue: SessionCleanupIssue,
        issues: MutableSet<SessionCleanupIssue>,
        block: suspend () -> Unit,
    ) {
        try {
            block()
        } catch (error: Throwable) {
            error.rethrowCancellation()
            issues += issue
        }
    }
}

private fun Throwable.rethrowCancellation() {
    if (this is CancellationException) throw this
}
