package com.gmaingret.notes.data.sync

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Runs server writes so that they survive going offline.
 *
 * When a write fails because the request never left the phone (no DNS, no
 * route, connection refused), it waits for the network to come back and sends
 * it again — in order, since callers already serialize their writes. Writes
 * that may have reached the server (timeouts, HTTP errors) are NOT retried:
 * repeating a create or an indent would apply it twice.
 *
 * [count] is the number of writes not yet confirmed by the server; the UI shows
 * it as "N changes waiting". Writes live in memory: if Android kills the app
 * while offline, the pending ones are lost (the screen reloads from the server).
 */
@Singleton
class PendingWrites @Inject constructor(
    private val networkStatus: NetworkStatus
) {
    private val _count = MutableStateFlow(0)
    val count: StateFlow<Int> = _count.asStateFlow()

    suspend fun <T> run(block: suspend () -> Result<T>): Result<T> {
        _count.update { it + 1 }
        try {
            var backoffMs = INITIAL_BACKOFF_MS
            while (true) {
                val result = block()
                val error = result.exceptionOrNull()
                if (error == null || !isNotSent(error)) return result
                networkStatus.isOnline.first { it }
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(MAX_BACKOFF_MS)
            }
        } finally {
            _count.update { it - 1 }
        }
    }

    companion object {
        internal const val INITIAL_BACKOFF_MS = 1_000L
        internal const val MAX_BACKOFF_MS = 30_000L

        /** True when the request certainly never reached the server, so a retry is safe. */
        fun isNotSent(e: Throwable): Boolean =
            e is UnknownHostException || e is ConnectException || e is NoRouteToHostException
    }
}
