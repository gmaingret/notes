package com.gmaingret.notes.widget

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.hilt.android.EntryPointAccessors
import retrofit2.HttpException

private const val TAG = "DeleteBulletWorker"

/**
 * WorkManager worker that performs the actual API delete for a bullet.
 *
 * Runs with proper lifecycle guarantees — unlike ActionCallback which executes
 * in a BroadcastReceiver-like context with strict time/network restrictions.
 *
 * On success: logs and finishes (optimistic state already committed).
 * On auth error: sets SESSION_EXPIRED and rolls back.
 * On other failure: rolls back to original bullets and returns RETRY
 *   (WorkManager will retry with exponential backoff).
 */
class DeleteBulletWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    companion object {
        const val KEY_BULLET_ID = "bullet_id"
    }

    override suspend fun doWork(): Result {
        val context = applicationContext
        val bulletId = inputData.getString(KEY_BULLET_ID)
            ?: return Result.failure()

        WidgetDebugLog.log(context, TAG, "doWork: deleting bullet $bulletId (attempt ${runAttemptCount + 1})")

        val entryPoint = EntryPointAccessors.fromApplication(
            context,
            WidgetEntryPoint::class.java
        )
        val deleteBulletUseCase = entryPoint.deleteBulletUseCase()

        val result = deleteBulletUseCase.invoke(bulletId)

        return if (result.isSuccess || isNotFound(result.exceptionOrNull())) {
            // 404 = already gone on the server: the goal is reached, don't roll back.
            WidgetDebugLog.log(context, TAG, "API delete SUCCESS for $bulletId")
            val store = WidgetStateStore.getInstance(context)
            store.resolvePendingDelete(bulletId)
            store.clearLastDeleted(bulletId) // the Undo window is over
            NotesWidget.pushStateToGlance(context)
            Result.success()
        } else {
            val ex = result.exceptionOrNull()
            WidgetDebugLog.error(context, TAG, "API delete FAILED for $bulletId", ex)

            val store = WidgetStateStore.getInstance(context)

            if (isAuthError(ex)) {
                WidgetDebugLog.warn(context, TAG, "auth error — setting SESSION_EXPIRED")
                rollback(context, store)
                store.saveDisplayState(DisplayState.SESSION_EXPIRED)
                NotesWidget.pushStateToGlance(context)
                Result.failure()
            } else if (runAttemptCount < 3) {
                // Retry up to 3 times — WorkManager handles backoff
                WidgetDebugLog.warn(context, TAG, "will retry (attempt ${runAttemptCount + 1})")
                Result.retry()
            } else {
                WidgetDebugLog.warn(context, TAG, "max retries reached — rolling back")
                rollback(context, store)
                NotesWidget.pushStateToGlance(context)
                Result.failure()
            }
        }
    }

    /**
     * Puts the deleted bullet back and clears its pending delete. Other bullets —
     * including ones deleted since — are untouched. When the Undo entry still
     * describes this bullet it is restored in place at once; otherwise clearing the
     * pending delete lets the next sync bring it back from the server.
     */
    private suspend fun rollback(context: Context, store: WidgetStateStore) {
        val bulletId = inputData.getString(KEY_BULLET_ID) ?: return
        val undo = store.getLastDeleted()?.takeIf { it.bulletId == bulletId }
        val bullets = store.resolvePendingDelete(
            bulletId,
            restore = undo?.let { WidgetBullet(bulletId, it.content, it.isComplete) },
            restoreIndex = undo?.index ?: 0
        )
        store.clearLastDeleted(bulletId)
        store.saveDisplayState(if (bullets.isEmpty()) DisplayState.EMPTY else DisplayState.CONTENT)
        WidgetDebugLog.warn(context, TAG, "rolled back $bulletId — ${bullets.size} bullets")
    }

    private fun isNotFound(e: Throwable?): Boolean = e is HttpException && e.code() == 404

    private fun isAuthError(e: Throwable?): Boolean {
        if (e == null) return false
        if (e is HttpException && e.code() == 401) return true
        val msg = e.message?.lowercase() ?: ""
        return msg.contains("401") || msg.contains("unauthorized") || msg.contains("unauthenticated")
    }
}
