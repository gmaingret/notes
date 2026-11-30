package com.gmaingret.notes.widget

import android.content.Context
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.action.ActionCallback
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit

private const val TAG = "WidgetDelete"

class DeleteBulletActionCallback : ActionCallback {

    companion object {
        val BULLET_ID_PARAM = ActionParameters.Key<String>("bullet_id")

        /** How long the widget offers "Undo" before the DELETE is actually sent. */
        const val UNDO_WINDOW_MS = 4_000L

        fun workName(bulletId: String) = "widget-delete-$bulletId"

        /** Enqueues the server DELETE for [bulletId], after [delayMs] (the Undo window). */
        fun enqueueDelete(context: Context, bulletId: String, delayMs: Long = UNDO_WINDOW_MS) {
            val request = OneTimeWorkRequestBuilder<DeleteBulletWorker>()
                .setInputData(workDataOf(DeleteBulletWorker.KEY_BULLET_ID to bulletId))
                .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
                )
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(workName(bulletId), ExistingWorkPolicy.KEEP, request)
        }
    }

    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters
    ) {
        val bulletId = parameters[BULLET_ID_PARAM]
        WidgetDebugLog.log(context, TAG, "onAction fired — bulletId=$bulletId glanceId=$glanceId")

        if (bulletId == null) {
            WidgetDebugLog.warn(context, TAG, "bulletId is null, aborting")
            return
        }

        val store = WidgetStateStore.getInstance(context)

        // Optimistic UI update — remove bullet from widget immediately.
        // The bullet is recorded as a pending delete in the same transaction, so any
        // server refresh that lands before the DELETE (periodic sync, app refresh)
        // keeps it hidden instead of bringing it back.
        val originalBullets = store.getBullets()
        val originalIndex = originalBullets.indexOfFirst { it.id == bulletId }
        val original = originalBullets.getOrNull(originalIndex)
        val filtered = store.addPendingDelete(bulletId)
        val newDisplayState = if (filtered.isEmpty()) DisplayState.EMPTY else DisplayState.CONTENT
        WidgetDebugLog.log(context, TAG, "optimistic: original=${originalBullets.size} filtered=${filtered.size} newState=$newDisplayState")

        if (original == null) {
            WidgetDebugLog.warn(context, TAG, "bullet $bulletId NOT FOUND in cached list — ids: ${originalBullets.map { it.id }}")
        } else {
            // Offer "Undo" until the delayed DELETE runs.
            store.saveLastDeleted(WidgetUndo(bulletId, original.content, original.isComplete, originalIndex))
        }

        store.saveDisplayState(newDisplayState)

        try {
            NotesWidget.pushStateToGlance(context)
            WidgetDebugLog.log(context, TAG, "pushStateToGlance OK")
        } catch (e: Exception) {
            WidgetDebugLog.error(context, TAG, "pushStateToGlance FAILED", e)
        }

        // The DELETE runs in a WorkManager worker after the Undo window: ActionCallback
        // runs with strict time/network limits, WorkManager retries and survives restarts.
        enqueueDelete(context, bulletId)
        WidgetDebugLog.log(context, TAG, "enqueued DeleteBulletWorker for $bulletId (in ${UNDO_WINDOW_MS}ms)")
    }
}
