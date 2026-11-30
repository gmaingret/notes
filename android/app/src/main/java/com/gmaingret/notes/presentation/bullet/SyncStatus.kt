package com.gmaingret.notes.presentation.bullet

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** What the sync bar shows: connectivity and writes not yet confirmed by the server. */
data class SyncStatus(val isOnline: Boolean, val pendingWrites: Int) {

    /** Null when everything is saved and online: the bar is hidden. */
    val label: String?
        get() = when {
            !isOnline && pendingWrites > 0 ->
                "Offline · $pendingWrites ${if (pendingWrites == 1) "change" else "changes"} waiting to sync"
            !isOnline -> "Offline · showing your last saved copy"
            pendingWrites > 0 -> "Syncing…"
            else -> null
        }
}

/** How long a write must stay pending (while online) before "Syncing…" is shown. */
private const val SYNCING_DELAY_MS = 1_500L

/**
 * Thin bar above the list. Offline states show immediately; "Syncing…" only
 * after [SYNCING_DELAY_MS], so normal sub-second writes don't make it flicker.
 */
@Composable
fun SyncStatusBar(status: SyncStatus, modifier: Modifier = Modifier) {
    var slowSync by remember { mutableStateOf(false) }
    val hasPending = status.pendingWrites > 0
    LaunchedEffect(hasPending) {
        slowSync = false
        if (hasPending) {
            delay(SYNCING_DELAY_MS)
            slowSync = true
        }
    }
    val label = if (status.isOnline && !slowSync) null else status.label
    AnimatedVisibility(visible = label != null, modifier = modifier) {
        val offline = !status.isOnline
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    if (offline) MaterialTheme.colorScheme.errorContainer
                    else MaterialTheme.colorScheme.secondaryContainer
                )
                .padding(horizontal = 16.dp, vertical = 6.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = if (offline) Icons.Filled.CloudOff else Icons.Filled.Sync,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = if (offline) MaterialTheme.colorScheme.onErrorContainer
                else MaterialTheme.colorScheme.onSecondaryContainer
            )
            Text(
                text = label ?: "",
                style = MaterialTheme.typography.labelMedium,
                color = if (offline) MaterialTheme.colorScheme.onErrorContainer
                else MaterialTheme.colorScheme.onSecondaryContainer
            )
        }
    }
}
