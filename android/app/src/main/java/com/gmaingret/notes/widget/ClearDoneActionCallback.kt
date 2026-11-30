package com.gmaingret.notes.widget

import android.content.Context
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.action.ActionCallback

/** "Clear done" in the widget footer: deletes every ticked bullet. */
class ClearDoneActionCallback : ActionCallback {

    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val store = WidgetStateStore.getInstance(context)
        val done = store.getBullets().filter { it.isComplete }
        if (done.isEmpty()) return

        var remaining = emptyList<WidgetBullet>()
        for (bullet in done) {
            remaining = store.addPendingDelete(bullet.id)
            DeleteBulletActionCallback.enqueueDelete(context, bullet.id, delayMs = 0)
        }
        store.saveDisplayState(if (remaining.isEmpty()) DisplayState.EMPTY else DisplayState.CONTENT)
        WidgetDebugLog.log(context, "WidgetClearDone", "cleared ${done.size}")
        NotesWidget.pushStateToGlance(context)
    }
}
