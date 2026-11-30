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

private const val TAG = "WidgetToggle"

/**
 * Tap on a bullet's dot in the widget: tick or untick it.
 *
 * Optimistic: the widget updates at once and the tick is recorded as pending so a
 * refresh can't flip it back; [ToggleCompleteWorker] sends the PATCH.
 */
class ToggleCompleteActionCallback : ActionCallback {

    companion object {
        val BULLET_ID_PARAM = ActionParameters.Key<String>("bullet_id")
        val NEW_STATE_PARAM = ActionParameters.Key<Boolean>("is_complete")
    }

    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val bulletId = parameters[BULLET_ID_PARAM] ?: return
        val isComplete = parameters[NEW_STATE_PARAM] ?: return
        WidgetDebugLog.log(context, TAG, "toggle $bulletId → $isComplete")

        val store = WidgetStateStore.getInstance(context)
        store.setPendingComplete(bulletId, isComplete)
        NotesWidget.pushStateToGlance(context)

        val request = OneTimeWorkRequestBuilder<ToggleCompleteWorker>()
            .setInputData(workDataOf(
                ToggleCompleteWorker.KEY_BULLET_ID to bulletId,
                ToggleCompleteWorker.KEY_IS_COMPLETE to isComplete
            ))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        // A second tap on the same bullet replaces the first (only the final state matters).
        WorkManager.getInstance(context)
            .enqueueUniqueWork("widget-toggle-$bulletId", ExistingWorkPolicy.REPLACE, request)
    }
}
