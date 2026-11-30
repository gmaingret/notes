package com.gmaingret.notes.widget

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.crypto.tink.Aead
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Unit tests for WidgetStateStore.
 *
 * Uses Robolectric to provide a real Context for DataStore.
 * Tink Aead is mocked to pass plaintext through (identity cipher) so tests
 * are not dependent on Android Keystore availability in the Robolectric environment.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class WidgetStateStoreTest {

    private lateinit var context: Context
    private lateinit var store: WidgetStateStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()

        // Mock Aead as identity cipher: encrypt returns plaintext bytes, decrypt returns same
        val mockAead = mockk<Aead>()
        every { mockAead.encrypt(any(), any()) } answers {
            firstArg<ByteArray>()
        }
        every { mockAead.decrypt(any(), any()) } answers {
            firstArg<ByteArray>()
        }

        store = WidgetStateStore.createForTest(context, mockAead)
    }

    @After
    fun tearDown() = runTest {
        // Clear DataStore state between tests to prevent cross-test contamination.
        // Robolectric reuses the same DataStore backing file within a test class run.
        store.clearAll()
    }

    // ---------------------------------------------------------------------------
    // Existing tests — document ID persistence
    // ---------------------------------------------------------------------------

    @Test
    fun `saveDocumentId then getDocumentId returns same value`() = runTest {
        store.saveDocumentId(appWidgetId = 42, docId = "doc-uuid-123")
        val result = store.getDocumentId(appWidgetId = 42)
        assertEquals("doc-uuid-123", result)
    }

    @Test
    fun `getDocumentId for unknown id returns null`() = runTest {
        val result = store.getDocumentId(appWidgetId = 999)
        assertNull(result)
    }

    @Test
    fun `clearDocumentId then getDocumentId returns null`() = runTest {
        store.saveDocumentId(appWidgetId = 42, docId = "doc-uuid-abc")
        store.clearDocumentId(appWidgetId = 42)
        val result = store.getDocumentId(appWidgetId = 42)
        assertNull(result)
    }

    @Test
    fun `clearDocumentId does not affect other widget ids`() = runTest {
        store.saveDocumentId(appWidgetId = 1, docId = "doc-1")
        store.saveDocumentId(appWidgetId = 2, docId = "doc-2")
        store.clearDocumentId(appWidgetId = 1)
        assertNull(store.getDocumentId(appWidgetId = 1))
        assertEquals("doc-2", store.getDocumentId(appWidgetId = 2))
    }

    // ---------------------------------------------------------------------------
    // New tests — bullet cache persistence
    // ---------------------------------------------------------------------------

    @Test
    fun `saveBullets then getBullets returns same list`() = runTest {
        val bullets = listOf(
            WidgetBullet(id = "b1", content = "First bullet", isComplete = false),
            WidgetBullet(id = "b2", content = "Done item", isComplete = true)
        )
        store.saveBullets(bullets)
        val result = store.getBullets()
        assertEquals(2, result.size)
        assertEquals("b1", result[0].id)
        assertEquals("First bullet", result[0].content)
        assertEquals(false, result[0].isComplete)
        assertEquals("b2", result[1].id)
        assertEquals(true, result[1].isComplete)
    }

    @Test
    fun `getBullets returns empty list when nothing saved`() = runTest {
        val result = store.getBullets()
        assertTrue(result.isEmpty())
    }

    // ---------------------------------------------------------------------------
    // New tests — display state persistence
    // ---------------------------------------------------------------------------

    @Test
    fun `saveDisplayState then getDisplayState returns same value`() = runTest {
        store.saveDisplayState(DisplayState.CONTENT)
        val result = store.getDisplayState()
        assertEquals(DisplayState.CONTENT, result)
    }

    @Test
    fun `getDisplayState returns NOT_CONFIGURED when nothing saved`() = runTest {
        val result = store.getDisplayState()
        assertEquals(DisplayState.NOT_CONFIGURED, result)
    }

    // ---------------------------------------------------------------------------
    // New tests — getFirstDocumentId
    // ---------------------------------------------------------------------------

    @Test
    fun `getFirstDocumentId returns stored docId`() = runTest {
        store.saveDocumentId(appWidgetId = 10, docId = "doc-first")
        val result = store.getFirstDocumentId()
        assertEquals("doc-first", result)
    }

    @Test
    fun `getFirstDocumentId returns null when no widgets configured`() = runTest {
        val result = store.getFirstDocumentId()
        assertNull(result)
    }

    // ---------------------------------------------------------------------------
    // Pending deletes — a server refresh must not bring back a widget-deleted bullet
    // ---------------------------------------------------------------------------

    private val milk = WidgetBullet("b1", "milk", false)
    private val raisins = WidgetBullet("b2", "raisin secs", true)
    private val bread = WidgetBullet("b3", "bread", false)

    @Test
    fun `addPendingDelete removes the bullet from the cache`() = runTest {
        store.saveBullets(listOf(milk, raisins, bread))
        val remaining = store.addPendingDelete("b2")
        assertEquals(listOf("b1", "b3"), remaining.map { it.id })
        assertEquals(listOf("b1", "b3"), store.getBullets().map { it.id })
        assertEquals(setOf("b2"), store.getPendingDeleteIds())
    }

    @Test
    fun `server refresh fetched before the DELETE does not resurrect the bullet`() = runTest {
        store.saveBullets(listOf(milk, raisins, bread))
        store.addPendingDelete("b2")

        // Periodic sync returns the list as it was before the DELETE reached the server
        val saved = store.saveBullets(listOf(milk, raisins, bread))

        assertEquals(listOf("b1", "b3"), saved.map { it.id })
        assertEquals(listOf("b1", "b3"), store.getBullets().map { it.id })
    }

    @Test
    fun `after the delete is confirmed refreshes are stored unfiltered`() = runTest {
        store.saveBullets(listOf(milk, raisins))
        store.addPendingDelete("b2")
        store.resolvePendingDelete("b2")

        assertTrue(store.getPendingDeleteIds().isEmpty())
        val saved = store.saveBullets(listOf(milk, bread))
        assertEquals(listOf("b1", "b3"), saved.map { it.id })
    }

    @Test
    fun `rollback restores only the failed bullet at its original position`() = runTest {
        store.saveBullets(listOf(milk, raisins, bread))
        store.addPendingDelete("b2")
        store.addPendingDelete("b3") // a second delete in flight must stay deleted

        val restored = store.resolvePendingDelete("b2", restore = raisins, restoreIndex = 1)

        assertEquals(listOf("b1", "b2"), restored.map { it.id })
        assertEquals(listOf("b1", "b2"), store.getBullets().map { it.id })
        assertEquals(setOf("b3"), store.getPendingDeleteIds())
    }

    @Test
    fun `rollback does not duplicate a bullet already back in the cache`() = runTest {
        store.saveBullets(listOf(milk))
        store.addPendingDelete("b2")
        store.resolvePendingDelete("b2")
        store.saveBullets(listOf(milk, raisins))

        val result = store.resolvePendingDelete("b2", restore = raisins, restoreIndex = 0)
        assertEquals(listOf("b1", "b2"), result.map { it.id })
    }

    @Test
    fun `pending deletes expire after the TTL`() = runTest {
        store.saveBullets(listOf(milk, raisins))
        val longAgo = System.currentTimeMillis() - WidgetStateStore.PENDING_DELETE_TTL_MS - 1
        store.addPendingDelete("b2", now = longAgo)

        assertTrue(store.getPendingDeleteIds().isEmpty())
        val saved = store.saveBullets(listOf(milk, raisins))
        assertEquals(listOf("b1", "b2"), saved.map { it.id })
    }

    // ---------------------------------------------------------------------------
    // Pending ticks and Undo
    // ---------------------------------------------------------------------------

    @Test
    fun `a widget tick survives a refresh fetched before the PATCH`() = runTest {
        store.saveBullets(listOf(milk, raisins))
        store.setPendingComplete("b1", true)

        // Server list still has milk unticked
        val saved = store.saveBullets(listOf(milk, raisins))
        assertEquals(true, saved.first { it.id == "b1" }.isComplete)

        store.resolvePendingComplete("b1")
        assertEquals(false, store.saveBullets(listOf(milk)).single().isComplete)
    }

    @Test
    fun `a refused tick rolls back to the previous state`() = runTest {
        store.saveBullets(listOf(milk))
        store.setPendingComplete("b1", true)
        val after = store.resolvePendingComplete("b1", rollbackTo = false)
        assertEquals(false, after.single().isComplete)
    }

    @Test
    fun `last deleted is stored and only cleared for the same bullet`() = runTest {
        val undo = WidgetUndo("b2", "raisin secs", true, 1)
        store.saveLastDeleted(undo)
        assertEquals(undo, store.getLastDeleted())

        store.clearLastDeleted("other")
        assertEquals(undo, store.getLastDeleted())

        store.clearLastDeleted("b2")
        assertNull(store.getLastDeleted())
    }

    // ---------------------------------------------------------------------------
    // New tests — clearAll
    // ---------------------------------------------------------------------------

    @Test
    fun `clearAll removes bullets display state and document IDs`() = runTest {
        store.saveDocumentId(appWidgetId = 5, docId = "doc-clear")
        store.saveBullets(listOf(WidgetBullet("b1", "content", false)))
        store.saveDisplayState(DisplayState.CONTENT)

        store.clearAll()

        assertNull(store.getDocumentId(appWidgetId = 5))
        assertTrue(store.getBullets().isEmpty())
        assertEquals(DisplayState.NOT_CONFIGURED, store.getDisplayState())
        assertNull(store.getFirstDocumentId())
    }
}
