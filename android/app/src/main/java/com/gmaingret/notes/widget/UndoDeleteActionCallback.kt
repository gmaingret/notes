package com.gmaingret.notes.widget

import android.content.Context
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.action.ActionCallback
import androidx.work.WorkManager

/**
 * "Undo" in the widget footer: cancels the delayed DELETE of the last deleted
 * bullet and puts it back where it was.
 */
class UndoDeleteActionCallback : ActionCallback {

    companion object {
        val BULLET_ID_PARAM = ActionParameters.Key<String>("bullet_id")
    }

    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val bulletId = parameters[BULLET_ID_PARAM] ?: return
        val store = WidgetStateStore.getInstance(context)
        val undo = store.getLastDeleted()?.takeIf { it.bulletId == bulletId } ?: return

        WorkManager.getInstance(context).cancelUniqueWork(DeleteBulletActionCallback.workName(bulletId))
        val bullets = store.resolvePendingDelete(
            bulletId,
            restore = WidgetBullet(bulletId, undo.content, undo.isComplete),
            restoreIndex = undo.index
        )
        store.clearLastDeleted(bulletId)
        store.saveDisplayState(if (bullets.isEmpty()) DisplayState.EMPTY else DisplayState.CONTENT)
        WidgetDebugLog.log(context, "WidgetUndo", "restored $bulletId")
        NotesWidget.pushStateToGlance(context)
    }
}
