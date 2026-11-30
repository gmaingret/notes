package com.gmaingret.notes.data.sync

import com.gmaingret.notes.presentation.bullet.SyncStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException
import java.net.UnknownHostException

private class FakeNetwork(online: Boolean) : NetworkStatus {
    override val isOnline = MutableStateFlow(online)
}

@OptIn(ExperimentalCoroutinesApi::class)
class PendingWritesTest {

    @Test
    fun `a write that never left the phone waits for the network, then succeeds`() = runTest {
        val network = FakeNetwork(online = false)
        val writes = PendingWrites(network)
        var calls = 0

        val result = async {
            writes.run {
                calls++
                if (calls == 1) Result.failure(UnknownHostException("offline")) else Result.success("ok")
            }
        }
        runCurrent()
        assertEquals(1, calls)
        assertEquals("pending while offline", 1, writes.count.value)

        network.isOnline.value = true
        advanceUntilIdle()

        assertEquals("ok", result.await().getOrNull())
        assertEquals(2, calls)
        assertEquals(0, writes.count.value)
    }

    @Test
    fun `a write that may have reached the server is not retried`() = runTest {
        val writes = PendingWrites(FakeNetwork(online = true))
        var calls = 0
        val result = writes.run<Unit> {
            calls++
            Result.failure(SocketTimeoutException("timeout"))
        }
        assertTrue(result.isFailure)
        assertEquals(1, calls)
        assertEquals(0, writes.count.value)
    }

    @Test
    fun `successful writes pass straight through`() = runTest {
        val writes = PendingWrites(FakeNetwork(online = true))
        assertEquals(42, writes.run { Result.success(42) }.getOrNull())
        assertEquals(0, writes.count.value)
    }
}

class SseParsingTest {

    @Test
    fun `parses events, skips keepalives, resets between events`() {
        val p = SseLineParser()
        assertNull(p.feed("retry: 5000"))
        assertNull(p.feed(""))
        assertNull(p.feed(": keepalive"))
        assertNull(p.feed(""))
        assertNull(p.feed("event: changed"))
        assertNull(p.feed("data: {\"origin\":\"x\"}"))
        assertEquals(SseEvent("changed", "{\"origin\":\"x\"}"), p.feed(""))
        assertNull(p.feed("data: plain"))
        assertEquals(SseEvent("message", "plain"), p.feed(""))
    }

    @Test
    fun `own changes are ignored, other devices and anonymous origins are not`() {
        val own = "me"
        assertFalse(isForeignChange(SseEvent("changed", "{\"type\":\"changed\",\"origin\":\"me\"}"), own))
        assertTrue(isForeignChange(SseEvent("changed", "{\"type\":\"changed\",\"origin\":\"web-tab\"}"), own))
        assertTrue(isForeignChange(SseEvent("changed", "{\"type\":\"changed\",\"origin\":null}"), own))
        assertFalse(isForeignChange(SseEvent("message", "{\"origin\":\"web\"}"), own))
    }
}

class SyncStatusLabelTest {

    @Test
    fun `labels`() {
        assertNull(SyncStatus(isOnline = true, pendingWrites = 0).label)
        assertEquals("Syncing…", SyncStatus(isOnline = true, pendingWrites = 2).label)
        assertEquals("Offline · showing your last saved copy", SyncStatus(isOnline = false, pendingWrites = 0).label)
        assertEquals("Offline · 1 change waiting to sync", SyncStatus(isOnline = false, pendingWrites = 1).label)
        assertEquals("Offline · 3 changes waiting to sync", SyncStatus(isOnline = false, pendingWrites = 3).label)
    }
}
