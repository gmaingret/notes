package com.gmaingret.notes.data.sync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import retrofit2.Retrofit
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

/** One Server-Sent Event. */
data class SseEvent(val event: String, val data: String)

/** Line-by-line SSE parser: feed lines, get an event back on each blank line. */
class SseLineParser {
    private var event = "message"
    private val data = StringBuilder()

    fun feed(line: String): SseEvent? {
        if (line.isEmpty()) {
            val result = if (data.isNotEmpty()) SseEvent(event, data.toString()) else null
            event = "message"
            data.setLength(0)
            return result
        }
        when {
            line.startsWith(":") -> Unit // keepalive comment
            line.startsWith("event:") -> event = line.removePrefix("event:").trim()
            line.startsWith("data:") -> {
                if (data.isNotEmpty()) data.append('\n')
                data.append(line.removePrefix("data:").trimStart())
            }
        }
        return null
    }
}

private val ORIGIN_REGEX = Regex("\"origin\"\\s*:\\s*\"([^\"]*)\"")

/** True for a "changed" event that another device (not this app) caused. */
fun isForeignChange(e: SseEvent, ownClientId: String = ClientId.value): Boolean =
    e.event == "changed" && ORIGIN_REGEX.find(e.data)?.groupValues?.get(1) != ownClientId

/**
 * Listens to GET /api/events while the app is in the foreground and emits on
 * [changes] whenever another device changed the user's data (and once after each
 * (re)connection, to catch up on what happened while disconnected).
 */
@Singleton
class RealtimeClient @Inject constructor(
    okHttpClient: OkHttpClient,
    retrofit: Retrofit
) {
    private val url = retrofit.baseUrl().resolve("api/events")!!

    // Same auth interceptor/authenticator, but no read timeout for the long-lived stream.
    private val streamClient = okHttpClient.newBuilder().readTimeout(0, TimeUnit.SECONDS).build()

    private val _changes = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val changes: SharedFlow<Unit> = _changes.asSharedFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    @Synchronized
    fun start() {
        if (job?.isActive == true) return
        job = scope.launch {
            var backoffMs = 1_000L
            while (isActive) {
                try {
                    listenOnce()
                    backoffMs = 1_000L
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // network error or server restart: reconnect below
                }
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
            }
        }
    }

    @Synchronized
    fun stop() {
        job?.cancel()
        job = null
    }

    private suspend fun listenOnce() = withContext(Dispatchers.IO) {
        val call = streamClient.newCall(
            Request.Builder().url(url).header("Accept", "text/event-stream").build()
        )
        val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { call.cancel() }
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) throw IOException("events stream: HTTP ${response.code}")
                _changes.tryEmit(Unit) // catch up after (re)connecting
                val source = response.body?.source() ?: return@use
                val parser = SseLineParser()
                while (true) {
                    val line = source.readUtf8Line() ?: break
                    val event = parser.feed(line) ?: continue
                    if (isForeignChange(event)) _changes.tryEmit(Unit)
                }
            }
        } finally {
            cancelHandle?.dispose()
        }
    }
}
