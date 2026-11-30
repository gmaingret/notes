package com.gmaingret.notes.presentation.bullet

import android.app.Application
import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.OpenableColumns
import com.gmaingret.notes.data.local.TokenStore
import com.gmaingret.notes.domain.model.Attachment
import com.gmaingret.notes.domain.usecase.DeleteAttachmentUseCase
import com.gmaingret.notes.domain.usecase.GetAttachmentsUseCase
import com.gmaingret.notes.domain.usecase.UploadAttachmentUseCase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Attachment state and actions for the bullet screen, split out of
 * [BulletTreeViewModel]: the lazily loaded list per bullet, which lists are
 * expanded, the "open the file picker for this bullet" signal, and
 * download / upload / delete.
 *
 * Runs in the ViewModel's [scope]; user-facing messages go through [showMessage].
 */
class BulletAttachments(
    private val scope: CoroutineScope,
    private val application: Application,
    private val getAttachmentsUseCase: GetAttachmentsUseCase,
    private val uploadAttachmentUseCase: UploadAttachmentUseCase,
    private val deleteAttachmentUseCase: DeleteAttachmentUseCase,
    private val tokenStore: TokenStore,
    private val showMessage: suspend (String) -> Unit
) {
    /** Lazily loaded attachments per bullet ID. Only populated after first load. */
    private val _attachments = MutableStateFlow<Map<String, List<Attachment>>>(emptyMap())
    val attachments: StateFlow<Map<String, List<Attachment>>> = _attachments.asStateFlow()

    /** Bullet IDs whose attachment list is currently expanded. */
    private val _expanded = MutableStateFlow<Set<String>>(emptySet())
    val expanded: StateFlow<Set<String>> = _expanded.asStateFlow()

    /**
     * When non-null, the UI should open a file picker for this bullet ID.
     * Cleared after the picker is launched (set to null by the UI).
     */
    private val _pendingUploadBulletId = MutableStateFlow<String?>(null)
    val pendingUploadBulletId: StateFlow<String?> = _pendingUploadBulletId.asStateFlow()

    /** Collapses or expands [bulletId]'s list, loading it on first expansion. */
    fun toggleExpansion(bulletId: String) {
        val current = _expanded.value
        if (bulletId in current) {
            _expanded.value = current - bulletId
        } else {
            _expanded.value = current + bulletId
            loadIfMissing(bulletId)
        }
    }

    /** Loads [bulletId]'s attachments from the server unless already cached. */
    fun loadIfMissing(bulletId: String) {
        if (bulletId in _attachments.value) return
        scope.launch {
            getAttachmentsUseCase(bulletId).onSuccess { list ->
                _attachments.value = _attachments.value + (bulletId to list)
            }
        }
    }

    /** Downloads [attachment] via DownloadManager with the auth header. */
    fun download(attachment: Attachment) {
        scope.launch {
            val token = tokenStore.getAccessToken() ?: return@launch
            val request = DownloadManager.Request(Uri.parse(attachment.downloadUrl))
                .setTitle(attachment.filename)
                .setDescription("Downloading...")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, attachment.filename)
                .addRequestHeader("Authorization", "Bearer $token")
            val dm = application.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            dm.enqueue(request)
        }
    }

    /** Asks the UI to open a file picker for [bulletId]. */
    fun requestUpload(bulletId: String) {
        _pendingUploadBulletId.value = bulletId
    }

    /** Clears the file-picker signal once the UI has launched the picker. */
    fun clearPendingUpload() {
        _pendingUploadBulletId.value = null
    }

    /**
     * Uploads the file at [uri] to [bulletId], then shows it in the (expanded)
     * attachment list.
     */
    fun upload(bulletId: String, uri: Uri) {
        scope.launch {
            var filename = "attachment"
            val mimeType = application.contentResolver.getType(uri) ?: "application/octet-stream"
            application.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (cursor.moveToFirst() && nameIndex >= 0) {
                    filename = cursor.getString(nameIndex)
                }
            }
            uploadAttachmentUseCase(bulletId, uri, filename, mimeType).fold(
                onSuccess = { newAttachment ->
                    val existing = _attachments.value[bulletId] ?: emptyList()
                    _attachments.value = _attachments.value + (bulletId to existing + newAttachment)
                    _expanded.value = _expanded.value + bulletId
                    showMessage("File uploaded successfully")
                },
                onFailure = { showMessage("Upload failed: ${it.message}") }
            )
        }
    }

    /** Removes [attachment] optimistically; reloads the list if the server refuses. */
    fun delete(attachment: Attachment) {
        val bulletId = attachment.bulletId
        val existing = _attachments.value[bulletId] ?: emptyList()
        _attachments.value = _attachments.value + (bulletId to existing.filter { it.id != attachment.id })

        scope.launch {
            deleteAttachmentUseCase(attachment.id).onFailure {
                showMessage("Failed to remove attachment: ${it.message}")
                getAttachmentsUseCase(bulletId).onSuccess { attachments ->
                    _attachments.value = _attachments.value + (bulletId to attachments)
                }
            }
        }
    }
}
