package app.parutracker.data.circles

import app.parutracker.core.database.dao.ResponseCacheDao
import app.parutracker.core.network.ApiFailure
import app.parutracker.core.network.ApiJson
import app.parutracker.core.network.ConnectionFailure
import app.parutracker.core.network.ServerClient
import app.parutracker.core.network.ServerClientFactory
import app.parutracker.core.network.classifyConnectionFailure
import app.parutracker.core.network.model.RealtimeEvent
import app.parutracker.data.auth.ActiveSessionStore
import app.parutracker.data.auth.ScopedTokenStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.isActive
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.util.LinkedHashSet
import kotlin.math.pow
import kotlin.random.Random
import javax.inject.Inject
import javax.inject.Singleton

sealed interface RealtimeState {
    data class Connecting(val attempt: Int) : RealtimeState
    data object Connected : RealtimeState
    data class Event(val value: RealtimeEvent) : RealtimeState
    data class Reconnecting(val attempt: Int, val delayMillis: Long) : RealtimeState
    data class Error(val failure: ApiFailure) : RealtimeState
}

@Singleton
class RealtimeRepository @Inject constructor(
    private val sessionStore: ActiveSessionStore,
    private val tokenStore: ScopedTokenStore,
    private val clientFactory: ServerClientFactory,
    private val cacheDao: ResponseCacheDao,
) {
    private var backoff = RealtimeBackoff()

    internal constructor(
        sessionStore: ActiveSessionStore,
        tokenStore: ScopedTokenStore,
        clientFactory: ServerClientFactory,
        cacheDao: ResponseCacheDao,
        backoff: RealtimeBackoff,
    ) : this(sessionStore, tokenStore, clientFactory, cacheDao) {
        this.backoff = backoff
    }

    /**
     * This cold flow owns one foreground-only socket. Cancelling collection closes it.
     */
    fun events(circleId: String): Flow<RealtimeState> = channelFlow {
        var attempt = 0
        var lastEventId: String? = null
        var boundPrincipal: Pair<String, String>? = null
        val seen = EventIdWindow(MAX_SEEN_EVENT_IDS)

        while (currentCoroutineContext().isActive) {
            send(RealtimeState.Connecting(attempt))
            val endpoint = when (val resolved = resolveEndpoint()) {
                is ClientResolution.Failure -> {
                    send(RealtimeState.Error(resolved.failure))
                    return@channelFlow
                }
                is ClientResolution.Success -> resolved.endpoint
            }
            val principal = endpoint.serverScope to endpoint.userId
            if (boundPrincipal == null) {
                boundPrincipal = principal
            } else if (boundPrincipal != principal) {
                send(
                    RealtimeState.Error(
                        ApiFailure.InvalidResponse(
                            IllegalStateException("Active server changed during realtime collection"),
                        ),
                    ),
                )
                return@channelFlow
            }

            val signals = Channel<SocketSignal>(Channel.UNLIMITED)
            val socket = try {
                endpoint.client.openRealtimeWebSocket(
                    circleId,
                    lastEventId,
                    SocketListener(signals),
                )
            } catch (error: Throwable) {
                error.rethrowCancellation()
                send(RealtimeState.Error(error.toApiFailure()))
                return@channelFlow
            }

            var terminalFailure: ApiFailure? = null
            try {
                for (signal in signals) {
                    when (signal) {
                        SocketSignal.Opened -> {
                            attempt = 0
                            send(RealtimeState.Connected)
                        }
                        is SocketSignal.Text -> {
                            val event = try {
                                ApiJson.realtimeEvent(signal.value)
                            } catch (error: Throwable) {
                                terminalFailure = ApiFailure.InvalidResponse(error)
                                socket.cancel()
                                break
                            }
                            if (event.circleId != circleId) {
                                terminalFailure = ApiFailure.InvalidResponse(
                                    IllegalStateException("Realtime event was for another circle"),
                                )
                                socket.cancel()
                                break
                            }
                            if (seen.add(event.eventId)) {
                                lastEventId = event.eventId
                                cacheDao.deletePrefix(endpoint.serverScope, LATEST_PREFIX)
                                send(RealtimeState.Event(event))
                            }
                        }
                        is SocketSignal.Failed -> {
                            terminalFailure = signal.failure
                            break
                        }
                        SocketSignal.Closed -> break
                    }
                }
            } finally {
                socket.close(NORMAL_CLOSURE, "collector reconnect")
                signals.cancel()
            }

            terminalFailure?.let { failure ->
                if (failure is ApiFailure.Http && failure.status == 401) {
                    sessionStore.markAuthFailed(endpoint.serverScope)
                    send(RealtimeState.Error(failure))
                    return@channelFlow
                }
                if (failure is ApiFailure.Http && failure.status in 400..499 && failure.status != 429) {
                    send(RealtimeState.Error(failure))
                    return@channelFlow
                }
                if (failure is ApiFailure.InvalidResponse) {
                    send(RealtimeState.Error(failure))
                    return@channelFlow
                }
            }

            attempt += 1
            val retryDelay = maxOf(
                backoff.delayMillis(attempt),
                (terminalFailure as? ApiFailure.Http)?.retryAfterSeconds?.times(1_000L) ?: 0L,
            )
            send(RealtimeState.Reconnecting(attempt, retryDelay))
            delay(retryDelay)
        }
    }

    private fun resolveEndpoint(): ClientResolution {
        val session = sessionStore.current()
            ?: return ClientResolution.Failure(ApiFailure.NoActiveSession)
        if (session.authFailed) {
            return ClientResolution.Failure(ApiFailure.SessionAuthenticationFailed)
        }
        val token = tokenStore.get(session.serverScope)
            ?: return ClientResolution.Failure(ApiFailure.MissingScopedToken)
        return try {
            ClientResolution.Success(
                ClientEndpoint(
                    session.serverScope,
                    session.userId,
                    clientFactory.createAuthenticatedClient(
                        session.baseUrl,
                        session.allowInsecureHttp,
                        token,
                    ),
                ),
            )
        } catch (error: Throwable) {
            ClientResolution.Failure(error.toApiFailure())
        }
    }

    private class SocketListener(
        private val signals: Channel<SocketSignal>,
    ) : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (response.header("Sec-WebSocket-Protocol") != ServerClient.REALTIME_SUBPROTOCOL) {
                signals.trySend(
                    SocketSignal.Failed(
                        ApiFailure.InvalidResponse(
                            IllegalStateException("Realtime subprotocol was not negotiated"),
                        ),
                    ),
                )
                webSocket.close(1002, "subprotocol required")
                return
            }
            signals.trySend(SocketSignal.Opened)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            signals.trySend(SocketSignal.Text(text))
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            signals.trySend(
                SocketSignal.Failed(
                    ApiFailure.InvalidResponse(
                        IllegalStateException("Binary realtime messages are unsupported"),
                    ),
                ),
            )
            webSocket.close(1003, "text required")
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            signals.trySend(SocketSignal.Closed)
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(code, null)
            signals.trySend(SocketSignal.Closed)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            val failure = if (response == null) {
                t.toApiFailure()
            } else {
                ApiFailure.Http(
                    status = response.code,
                    problem = runCatching {
                        response.body?.use { ApiJson.problem(it.string()) }
                    }.getOrNull(),
                    retryAfterSeconds = response.header("Retry-After")?.toLongOrNull(),
                )
            }
            signals.trySend(SocketSignal.Failed(failure))
        }
    }

    private sealed interface SocketSignal {
        data object Opened : SocketSignal
        data class Text(val value: String) : SocketSignal
        data class Failed(val failure: ApiFailure) : SocketSignal
        data object Closed : SocketSignal
    }

    private data class ClientEndpoint(
        val serverScope: String,
        val userId: String,
        val client: ServerClient,
    )

    private sealed interface ClientResolution {
        data class Success(val endpoint: ClientEndpoint) : ClientResolution
        data class Failure(val failure: ApiFailure) : ClientResolution
    }

    private companion object {
        const val NORMAL_CLOSURE = 1000
        const val MAX_SEEN_EVENT_IDS = 512
        const val LATEST_PREFIX = "latest:"
    }
}

class RealtimeBackoff(
    private val random: Random = Random.Default,
) {
    fun delayMillis(attempt: Int): Long {
        val boundedAttempt = attempt.coerceIn(1, 8)
        val exponential = INITIAL_DELAY_MILLIS * 2.0.pow((boundedAttempt - 1).toDouble())
        val capped = exponential.toLong().coerceAtMost(MAX_DELAY_MILLIS)
        val jitter = (capped * JITTER_FRACTION * random.nextDouble()).toLong()
        return (capped - jitter).coerceAtLeast(0)
    }

    private companion object {
        const val INITIAL_DELAY_MILLIS = 1_000L
        const val MAX_DELAY_MILLIS = 30_000L
        const val JITTER_FRACTION = 0.2
    }
}

internal class EventIdWindow(
    private val maximumSize: Int,
) {
    private val ids = LinkedHashSet<String>()

    fun add(id: String): Boolean {
        if (!ids.add(id)) return false
        if (ids.size > maximumSize) {
            ids.remove(ids.first())
        }
        return true
    }
}

private fun Throwable.toApiFailure(): ApiFailure {
    val classified = classifyConnectionFailure(this)
    return if (classified is ConnectionFailure.InvalidPayload) {
        ApiFailure.InvalidResponse(this)
    } else {
        ApiFailure.Connection(classified)
    }
}

private fun Throwable.rethrowCancellation() {
    if (this is CancellationException) throw this
}
