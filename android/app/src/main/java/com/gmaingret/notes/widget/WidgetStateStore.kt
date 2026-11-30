package com.gmaingret.notes.widget

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.google.crypto.tink.Aead
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.gmaingret.notes.data.local.EncryptedDataStoreFactory
import kotlinx.coroutines.flow.firstOrNull
import java.util.concurrent.atomic.AtomicLong

private val Context.widgetStateDataStore by preferencesDataStore(name = "widget_state")

/**
 * Represents the logical display state of the widget, persisted between process restarts.
 *
 * Written by WidgetSyncWorker after each background sync. Read by NotesWidget.provideGlance()
 * to render from cache without an additional network call.
 */
enum class DisplayState {
    NOT_CONFIGURED,
    LOADING,
    CONTENT,
    EMPTY,
    ERROR,
    SESSION_EXPIRED,
    DOCUMENT_NOT_FOUND
}

/**
 * Per-widget document ID, bullet cache, and display state persistence with Tink encryption.
 *
 * Each home screen widget has its own appWidgetId assigned by the launcher.
 * This store maps appWidgetId → documentId so the widget knows which document
 * to fetch after a process restart or device reboot.
 *
 * In addition to per-widget document IDs, the store also holds shared widget cache:
 * - bullets_json: latest fetched bullets (Gson-serialized List<WidgetBullet>, encrypted)
 * - display_state: latest display state name (encrypted)
 *
 * Uses the same Tink AES256-GCM pattern as TokenStore for consistency.
 * The keyset is stored in a separate SharedPreferences partition
 * ("widget_state_keyset") to avoid any cross-contamination with auth keys.
 *
 * Thread safety: DataStore internally serializes all writes, so concurrent
 * calls to save* methods are safe. getInstance() uses @Volatile + synchronized
 * double-check for safe singleton initialization.
 */
class WidgetStateStore private constructor(
    private val context: Context,
    private val aead: Aead
) {

    companion object {
        private val DISPLAY_STATE_KEY = stringPreferencesKey("display_state")
        private val BULLETS_KEY = stringPreferencesKey("bullets_json")
        private val DOC_TITLE_KEY = stringPreferencesKey("doc_title")
        private val PENDING_DELETES_KEY = stringPreferencesKey("pending_deletes")
        private val PENDING_COMPLETES_KEY = stringPreferencesKey("pending_completes")
        private val LAST_DELETED_KEY = stringPreferencesKey("last_deleted")

        /**
         * How long a pending delete keeps hiding its bullet if the delete worker never
         * reports back (process killed and work lost). Normally the worker clears the
         * entry within seconds; this is only a safety net so nothing stays hidden forever.
         */
        internal const val PENDING_DELETE_TTL_MS = 24 * 60 * 60 * 1000L

        private val pendingMapType = object : TypeToken<Map<String, Long>>() {}.type

        @Volatile
        private var instance: WidgetStateStore? = null

        /**
         * Returns the process-wide singleton, creating it on first call.
         *
         * Safe to call from any coroutine or thread. Aead initialization is
         * deferred to first use inside the returned instance.
         */
        fun getInstance(context: Context): WidgetStateStore {
            return instance ?: synchronized(this) {
                instance ?: run {
                    val appContext = context.applicationContext
                    val aead = EncryptedDataStoreFactory.getWidgetStateAead(appContext)
                    WidgetStateStore(appContext, aead).also { instance = it }
                }
            }
        }

        /**
         * In-memory timestamp of the last widget mutation (delete/add) start.
         * Used by [isMutationInFlight] to prevent refresh-from-server from
         * overwriting an optimistic update that hasn't completed yet.
         */
        private val mutationStartedAt = AtomicLong(0L)

        /** Guard window in milliseconds — refreshes are skipped within this window. */
        private const val MUTATION_GUARD_MS = 5_000L

        /**
         * Test-only factory that accepts an injected Aead (e.g. identity mock).
         * Not accessible from production code — use getInstance() there.
         */
        internal fun createForTest(context: Context, aead: Aead): WidgetStateStore {
            return WidgetStateStore(context, aead)
        }
    }

    // ---------------------------------------------------------------------------
    // Document ID (per-widget)
    // ---------------------------------------------------------------------------

    /**
     * Persists the document ID for a given widget instance.
     *
     * The value is encrypted before writing. Associated data = key name for
     * domain separation (prevents key confusion attacks across widget IDs).
     */
    suspend fun saveDocumentId(appWidgetId: Int, docId: String) {
        val key = prefKey(appWidgetId)
        val adStr = associatedData(appWidgetId)
        val encrypted = EncryptedDataStoreFactory.encrypt(aead, docId, adStr)
        context.widgetStateDataStore.edit { prefs ->
            prefs[key] = encrypted
        }
    }

    /**
     * Returns the persisted document ID for the given widget, or null if not set.
     */
    suspend fun getDocumentId(appWidgetId: Int): String? {
        val key = prefKey(appWidgetId)
        val adStr = associatedData(appWidgetId)
        val encrypted = context.widgetStateDataStore.data.firstOrNull()
            ?.get(key) ?: return null
        return EncryptedDataStoreFactory.decrypt(aead, encrypted, adStr)
    }

    /**
     * Removes the document ID for the given widget.
     *
     * Called by NotesWidgetReceiver.onDeleted() to avoid accumulating orphaned entries.
     */
    suspend fun clearDocumentId(appWidgetId: Int) {
        val key = prefKey(appWidgetId)
        context.widgetStateDataStore.edit { prefs ->
            prefs.remove(key)
        }
    }

    /**
     * Returns the document ID for any widget that has been configured, or null if none.
     *
     * Used by WidgetSyncWorker which has no appWidgetId in its context.
     * Reads all DataStore entries and returns the first decrypted value from a
     * "widget_doc_*" key.
     */
    suspend fun getFirstDocumentId(): String? {
        val prefs = context.widgetStateDataStore.data.firstOrNull() ?: return null
        for ((key, value) in prefs.asMap()) {
            val keyName = key.name
            if (keyName.startsWith("widget_doc_")) {
                val widgetId = keyName.removePrefix("widget_doc_").toIntOrNull() ?: continue
                val adStr = associatedData(widgetId)
                val decrypted = EncryptedDataStoreFactory.decrypt(aead, value as String, adStr)
                if (decrypted != null) return decrypted
            }
        }
        return null
    }

    // ---------------------------------------------------------------------------
    // Document title (shared across all widget instances)
    // ---------------------------------------------------------------------------

    suspend fun saveDocumentTitle(title: String) {
        val encrypted = EncryptedDataStoreFactory.encrypt(aead, title, "doc_title")
        context.widgetStateDataStore.edit { prefs ->
            prefs[DOC_TITLE_KEY] = encrypted
        }
    }

    suspend fun getDocumentTitle(): String? {
        val encrypted = context.widgetStateDataStore.data.firstOrNull()
            ?.get(DOC_TITLE_KEY) ?: return null
        return EncryptedDataStoreFactory.decrypt(aead, encrypted, "doc_title")
    }

    // ---------------------------------------------------------------------------
    // Bullet cache (shared across all widget instances)
    // ---------------------------------------------------------------------------

    /**
     * Persists the cached list of bullets serialized as JSON with Gson, encrypted with Tink.
     *
     * Bullets with a pending widget delete are dropped before writing. The filter runs
     * inside the same DataStore transaction that reads the pending set, so a server
     * refresh fetched before the DELETE reached the server can never bring a
     * just-deleted bullet back.
     *
     * Pending check/uncheck taps from the widget are applied the same way, so a
     * refresh cannot flip a just-ticked item back either.
     *
     * @return the list actually stored (after applying pending deletes and ticks).
     */
    suspend fun saveBullets(bullets: List<WidgetBullet>): List<WidgetBullet> {
        var saved = bullets
        context.widgetStateDataStore.edit { prefs ->
            saved = applyPending(bullets, prefs)
            val json = Gson().toJson(saved)
            prefs[BULLETS_KEY] = EncryptedDataStoreFactory.encrypt(aead, json, "bullets_json")
        }
        return saved
    }

    private fun applyPending(
        bullets: List<WidgetBullet>,
        prefs: androidx.datastore.preferences.core.Preferences
    ): List<WidgetBullet> {
        val deletes = readPendingDeletes(prefs[PENDING_DELETES_KEY]).keys
        val completes = readPendingCompletes(prefs[PENDING_COMPLETES_KEY])
        return bullets
            .filter { it.id !in deletes }
            .map { b -> completes[b.id]?.let { b.copy(isComplete = it.first) } ?: b }
    }

    // ---------------------------------------------------------------------------
    // Pending check/uncheck (persisted)
    // ---------------------------------------------------------------------------

    /**
     * Records a widget tick/untick of [bulletId] and applies it to the cached list,
     * in one transaction. Kept until [resolvePendingComplete].
     *
     * @return the cached list after the change.
     */
    suspend fun setPendingComplete(
        bulletId: String,
        isComplete: Boolean,
        now: Long = System.currentTimeMillis()
    ): List<WidgetBullet> {
        var current = emptyList<WidgetBullet>()
        context.widgetStateDataStore.edit { prefs ->
            val pending = readPendingCompletes(prefs[PENDING_COMPLETES_KEY]).toMutableMap()
            pending[bulletId] = isComplete to now
            prefs[PENDING_COMPLETES_KEY] = writePendingCompletes(pending)
            current = applyPending(decodeBullets(prefs[BULLETS_KEY]), prefs)
            prefs[BULLETS_KEY] = EncryptedDataStoreFactory.encrypt(aead, Gson().toJson(current), "bullets_json")
        }
        return current
    }

    /**
     * Clears the pending tick for [bulletId]. With [rollbackTo] (the server refused
     * it), the cached bullet is set back to that value.
     */
    suspend fun resolvePendingComplete(bulletId: String, rollbackTo: Boolean? = null): List<WidgetBullet> {
        var current = emptyList<WidgetBullet>()
        context.widgetStateDataStore.edit { prefs ->
            val pending = readPendingCompletes(prefs[PENDING_COMPLETES_KEY]).toMutableMap()
            pending.remove(bulletId)
            prefs[PENDING_COMPLETES_KEY] = writePendingCompletes(pending)
            current = decodeBullets(prefs[BULLETS_KEY]).map {
                if (it.id == bulletId && rollbackTo != null) it.copy(isComplete = rollbackTo) else it
            }
            prefs[BULLETS_KEY] = EncryptedDataStoreFactory.encrypt(aead, Gson().toJson(current), "bullets_json")
        }
        return current
    }

    private val pendingCompletesType = object : TypeToken<Map<String, List<Any>>>() {}.type

    /** id → (isComplete, recordedAt). Entries older than [PENDING_DELETE_TTL_MS] are dropped. */
    private fun readPendingCompletes(
        encrypted: String?,
        now: Long = System.currentTimeMillis()
    ): Map<String, Pair<Boolean, Long>> {
        if (encrypted == null) return emptyMap()
        val json = EncryptedDataStoreFactory.decrypt(aead, encrypted, "pending_completes") ?: return emptyMap()
        val raw: Map<String, List<Any>> = try {
            Gson().fromJson(json, pendingCompletesType) ?: emptyMap()
        } catch (_: Exception) {
            emptyMap()
        }
        return raw.mapNotNull { (id, v) ->
            val done = v.getOrNull(0) as? Boolean ?: return@mapNotNull null
            val at = (v.getOrNull(1) as? Number)?.toLong() ?: return@mapNotNull null
            if (now - at < PENDING_DELETE_TTL_MS) id to (done to at) else null
        }.toMap()
    }

    private fun writePendingCompletes(pending: Map<String, Pair<Boolean, Long>>): String =
        EncryptedDataStoreFactory.encrypt(
            aead,
            Gson().toJson(pending.mapValues { (_, v) -> listOf(v.first, v.second) }),
            "pending_completes"
        )

    // ---------------------------------------------------------------------------
    // Last deleted bullet (for the widget's Undo)
    // ---------------------------------------------------------------------------

    suspend fun saveLastDeleted(undo: WidgetUndo) {
        val encrypted = EncryptedDataStoreFactory.encrypt(aead, Gson().toJson(undo), "last_deleted")
        context.widgetStateDataStore.edit { it[LAST_DELETED_KEY] = encrypted }
    }

    suspend fun getLastDeleted(): WidgetUndo? {
        val encrypted = context.widgetStateDataStore.data.firstOrNull()?.get(LAST_DELETED_KEY) ?: return null
        val json = EncryptedDataStoreFactory.decrypt(aead, encrypted, "last_deleted") ?: return null
        return try { Gson().fromJson(json, WidgetUndo::class.java) } catch (_: Exception) { null }
    }

    /** Clears the Undo entry, only if it still refers to [bulletId] (a newer delete may have replaced it). */
    suspend fun clearLastDeleted(bulletId: String) {
        context.widgetStateDataStore.edit { prefs ->
            val encrypted = prefs[LAST_DELETED_KEY] ?: return@edit
            val json = EncryptedDataStoreFactory.decrypt(aead, encrypted, "last_deleted")
            val current = try { Gson().fromJson(json, WidgetUndo::class.java) } catch (_: Exception) { null }
            if (current == null || current.bulletId == bulletId) prefs.remove(LAST_DELETED_KEY)
        }
    }

    /**
     * Returns the cached bullet list, or an empty list if nothing is stored.
     */
    suspend fun getBullets(): List<WidgetBullet> {
        val encrypted = context.widgetStateDataStore.data.firstOrNull()
            ?.get(BULLETS_KEY) ?: return emptyList()
        val json = EncryptedDataStoreFactory.decrypt(aead, encrypted, "bullets_json")
            ?: return emptyList()
        val type = object : TypeToken<List<WidgetBullet>>() {}.type
        return Gson().fromJson(json, type) ?: emptyList()
    }

    // ---------------------------------------------------------------------------
    // Pending deletes (persisted, survive process death)
    // ---------------------------------------------------------------------------

    /**
     * Records that [bulletId] was deleted from the widget and removes it from the
     * cached list, in one transaction. Until [resolvePendingDelete] is called, every
     * [saveBullets] (server refreshes included) keeps this bullet out of the widget.
     *
     * @return the cached list after removal.
     */
    suspend fun addPendingDelete(
        bulletId: String,
        now: Long = System.currentTimeMillis()
    ): List<WidgetBullet> {
        var remaining = emptyList<WidgetBullet>()
        context.widgetStateDataStore.edit { prefs ->
            val pending = readPendingDeletes(prefs[PENDING_DELETES_KEY]).toMutableMap()
            pending[bulletId] = now
            prefs[PENDING_DELETES_KEY] = writePendingDeletes(pending)

            remaining = decodeBullets(prefs[BULLETS_KEY]).filter { it.id != bulletId }
            prefs[BULLETS_KEY] = EncryptedDataStoreFactory.encrypt(
                aead, Gson().toJson(remaining), "bullets_json"
            )
        }
        return remaining
    }

    /**
     * Clears the pending delete for [bulletId]. Call once the server confirmed the
     * delete, or when giving up on it (then pass [restore] to put the bullet back
     * at [restoreIndex], without touching any other bullet in the cache).
     *
     * @return the cached list after the change.
     */
    suspend fun resolvePendingDelete(
        bulletId: String,
        restore: WidgetBullet? = null,
        restoreIndex: Int = 0
    ): List<WidgetBullet> {
        var current = emptyList<WidgetBullet>()
        context.widgetStateDataStore.edit { prefs ->
            val pending = readPendingDeletes(prefs[PENDING_DELETES_KEY]).toMutableMap()
            pending.remove(bulletId)
            prefs[PENDING_DELETES_KEY] = writePendingDeletes(pending)

            current = decodeBullets(prefs[BULLETS_KEY])
            if (restore != null && current.none { it.id == bulletId }) {
                current = current.toMutableList().apply {
                    add(restoreIndex.coerceIn(0, size), restore)
                }
                prefs[BULLETS_KEY] = EncryptedDataStoreFactory.encrypt(
                    aead, Gson().toJson(current), "bullets_json"
                )
            }
        }
        return current
    }

    /** IDs currently hidden because their widget delete has not been confirmed yet. */
    suspend fun getPendingDeleteIds(): Set<String> =
        readPendingDeletes(context.widgetStateDataStore.data.firstOrNull()?.get(PENDING_DELETES_KEY)).keys

    /** Decrypts the pending map and drops entries older than [PENDING_DELETE_TTL_MS]. */
    private fun readPendingDeletes(
        encrypted: String?,
        now: Long = System.currentTimeMillis()
    ): Map<String, Long> {
        if (encrypted == null) return emptyMap()
        val json = EncryptedDataStoreFactory.decrypt(aead, encrypted, "pending_deletes")
            ?: return emptyMap()
        val map: Map<String, Long> = try {
            Gson().fromJson(json, pendingMapType) ?: emptyMap()
        } catch (_: Exception) {
            emptyMap()
        }
        return map.filterValues { now - it < PENDING_DELETE_TTL_MS }
    }

    private fun writePendingDeletes(pending: Map<String, Long>): String =
        EncryptedDataStoreFactory.encrypt(aead, Gson().toJson(pending), "pending_deletes")

    private fun decodeBullets(encrypted: String?): List<WidgetBullet> {
        if (encrypted == null) return emptyList()
        val json = EncryptedDataStoreFactory.decrypt(aead, encrypted, "bullets_json")
            ?: return emptyList()
        val type = object : TypeToken<List<WidgetBullet>>() {}.type
        return try { Gson().fromJson(json, type) ?: emptyList() } catch (_: Exception) { emptyList() }
    }

    // ---------------------------------------------------------------------------
    // Display state (shared across all widget instances)
    // ---------------------------------------------------------------------------

    /**
     * Persists the current display state. Written by WidgetSyncWorker after each sync.
     */
    suspend fun saveDisplayState(state: DisplayState) {
        val encrypted = EncryptedDataStoreFactory.encrypt(aead, state.name, "display_state")
        context.widgetStateDataStore.edit { prefs ->
            prefs[DISPLAY_STATE_KEY] = encrypted
        }
    }

    /**
     * Returns the persisted display state, or [DisplayState.NOT_CONFIGURED] if nothing is stored.
     */
    suspend fun getDisplayState(): DisplayState {
        val encrypted = context.widgetStateDataStore.data.firstOrNull()
            ?.get(DISPLAY_STATE_KEY) ?: return DisplayState.NOT_CONFIGURED
        val name = EncryptedDataStoreFactory.decrypt(aead, encrypted, "display_state")
            ?: return DisplayState.NOT_CONFIGURED
        return try {
            DisplayState.valueOf(name)
        } catch (e: IllegalArgumentException) {
            DisplayState.NOT_CONFIGURED
        }
    }

    // ---------------------------------------------------------------------------
    // Mutation guard (in-memory, not persisted)
    // ---------------------------------------------------------------------------

    /**
     * Marks that a widget mutation (optimistic delete/add) has started.
     * Call before the optimistic UI update. [isMutationInFlight] will return
     * true for [MUTATION_GUARD_MS] after this call, preventing concurrent
     * server-refresh from overwriting the optimistic state.
     */
    fun markMutationStarted() {
        mutationStartedAt.set(System.currentTimeMillis())
    }

    /**
     * Clears the mutation-in-flight flag. Call after the API call completes
     * (success or failure) and the final state has been pushed to Glance.
     */
    fun clearMutation() {
        mutationStartedAt.set(0L)
    }

    /**
     * Returns true if a widget mutation started recently (within [MUTATION_GUARD_MS]).
     * Used by [refreshWidgetIfDocMatches] to skip server-refresh during optimistic updates.
     */
    fun isMutationInFlight(): Boolean {
        val started = mutationStartedAt.get()
        if (started == 0L) return false
        return System.currentTimeMillis() - started < MUTATION_GUARD_MS
    }

    // ---------------------------------------------------------------------------
    // Clear all
    // ---------------------------------------------------------------------------

    /**
     * Clears all data from the DataStore — document IDs, bullet cache, and display state.
     *
     * Intended for use when all widgets are removed (NotesWidgetReceiver.onDeleted).
     */
    suspend fun clearAll() {
        context.widgetStateDataStore.edit { prefs ->
            prefs.clear()
        }
    }

    // ---------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------

    private fun prefKey(appWidgetId: Int) =
        stringPreferencesKey("widget_doc_$appWidgetId")

    private fun associatedData(appWidgetId: Int) =
        "widget_doc_$appWidgetId"
}
