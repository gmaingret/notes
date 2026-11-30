package com.gmaingret.notes.widget

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.gmaingret.notes.data.model.PatchBulletRequest
import dagger.hilt.android.EntryPointAccessors
import retrofit2.HttpException

private const val TAG = "ToggleCompleteWorker"

/** Sends a widget tick/untick to the server; rolls the widget back if it is refused. */
class ToggleCompleteWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    companion object {
        const val KEY_BULLET_ID = "bullet_id"
        const val KEY_IS_COMPLETE = "is_complete"
    }

    override suspend fun doWork(): Result {
        val bulletId = inputData.getString(KEY_BULLET_ID) ?: return Result.failure()
        val isComplete = inputData.getBoolean(KEY_IS_COMPLETE, true)
        val store = WidgetStateStore.getInstance(applicationContext)

        val repo = EntryPointAccessors.fromApplication(applicationContext, WidgetEntryPoint::class.java)
            .bulletRepository()
        val result = repo.patchBullet(bulletId, PatchBulletRequest.updateIsComplete(isComplete))

        if (result.isSuccess) {
            WidgetDebugLog.log(applicationContext, TAG, "PATCH ok $bulletId → $isComplete")
            store.resolvePendingComplete(bulletId)
            return Result.success()
        }

        val ex = result.exceptionOrNull()
        WidgetDebugLog.error(applicationContext, TAG, "PATCH failed for $bulletId", ex)
        val permanent = ex is HttpException && ex.code() in 400..499
        if (!permanent && runAttemptCount < 3) return Result.retry()

        // Refused (deleted elsewhere, session expired…) or out of retries: undo locally.
        store.resolvePendingComplete(bulletId, rollbackTo = !isComplete)
        if (ex is HttpException && ex.code() == 401) store.saveDisplayState(DisplayState.SESSION_EXPIRED)
        NotesWidget.pushStateToGlance(applicationContext)
        return Result.failure()
    }
}
