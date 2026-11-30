package com.gmaingret.notes.data.sync

import java.util.UUID

/**
 * Identifies this app process in realtime events (sent as X-Client-Id on every
 * request), so the app can ignore the echo of its own changes.
 */
object ClientId {
    val value: String = UUID.randomUUID().toString()
}
