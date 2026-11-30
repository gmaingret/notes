package com.gmaingret.notes.widget.add

import android.content.Context
import android.os.Bundle
import android.widget.Toast
import android.widget.Toast.LENGTH_SHORT
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.SuggestionChip
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.ui.platform.LocalContext
import com.gmaingret.notes.data.api.DocumentApi
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.gmaingret.notes.data.model.CreateBulletRequest
import com.gmaingret.notes.domain.model.Bullet
import com.gmaingret.notes.domain.usecase.CreateBulletUseCase
import com.gmaingret.notes.presentation.theme.NotesTheme
import com.gmaingret.notes.widget.DisplayState
import com.gmaingret.notes.widget.NotesWidget
import com.gmaingret.notes.widget.WidgetBullet
import com.gmaingret.notes.widget.WidgetStateStore
import com.gmaingret.notes.widget.stripMarkdownSyntax
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import retrofit2.HttpException
import javax.inject.Inject

/**
 * Overlay Activity for adding bullets directly from the home screen widget.
 *
 * Launched by the [+] button in the widget header. Shows a transparent
 * floating dialog over the home screen with a pre-focused text field.
 *
 * On Enter: creates a bullet optimistically and closes on success.
 * On Cancel / tap-outside: dismisses without creating anything.
 * On API failure: stays open with text preserved and shows a toast.
 * On auth error: shows "Session expired" toast and closes.
 */
@AndroidEntryPoint
class AddBulletActivity : ComponentActivity() {

    @Inject
    lateinit var createBulletUseCase: CreateBulletUseCase

    @Inject
    lateinit var documentApi: DocumentApi

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Widget "+" passes the document. Quick capture (share sheet, the "Quick add"
        // launcher shortcut) passes none: the item goes to the Inbox.
        val explicitDocId = intent.getStringExtra("doc_id")
        val sharedText = if (intent.action == Intent.ACTION_SEND) {
            intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()?.take(MAX_SHARED_CHARS)
        } else null

        // Dismiss dialog when user taps outside (touches the dimmed background)
        setFinishOnTouchOutside(true)

        setContent {
            NotesTheme {
                var docId by remember { mutableStateOf(explicitDocId) }
                var targetLabel by remember { mutableStateOf<String?>(null) }
                LaunchedEffect(Unit) {
                    if (docId != null) return@LaunchedEffect
                    val inbox = try {
                        documentApi.getDocuments().firstOrNull { it.title == INBOX_TITLE }
                    } catch (_: Exception) {
                        null
                    }
                    if (inbox == null) {
                        Toast.makeText(applicationContext, "Couldn't reach your Inbox", LENGTH_SHORT).show()
                        finish()
                    } else {
                        docId = inbox.id
                        targetLabel = "Add to $INBOX_TITLE"
                    }
                }

                // "Add again" chips: past items of this list. Best effort — none offline.
                var suggestions by remember { mutableStateOf<List<String>>(emptyList()) }
                LaunchedEffect(docId) {
                    val id = docId ?: return@LaunchedEffect
                    suggestions = try {
                        documentApi.getSuggestions(id).map { it.content }
                    } catch (_: Exception) {
                        emptyList()
                    }
                }
                AddBulletDialog(
                    suggestions = suggestions,
                    initialText = sharedText.orEmpty(),
                    title = targetLabel,
                    enabled = docId != null,
                    onConfirm = { text ->
                        val targetDocId = docId ?: return@AddBulletDialog
                        lifecycleScope.launch {
                            val store = WidgetStateStore.getInstance(applicationContext)

                            val result = performAddBullet(
                                docId = targetDocId,
                                content = text,
                                store = store,
                                context = applicationContext,
                                createBulletUseCase = createBulletUseCase
                            )

                            when (result) {
                                is AddBulletResult.Success -> finish()
                                is AddBulletResult.Failure -> {
                                    Toast.makeText(
                                        applicationContext,
                                        result.message,
                                        LENGTH_SHORT
                                    ).show()
                                    // Dialog stays open — do NOT finish()
                                }
                                is AddBulletResult.AuthError -> {
                                    Toast.makeText(
                                        applicationContext,
                                        "Session expired",
                                        LENGTH_SHORT
                                    ).show()
                                    finish()
                                }
                            }
                        }
                    },
                    onDismiss = { finish() }
                )
            }
        }
    }

    private companion object {
        const val INBOX_TITLE = "Inbox"
        const val MAX_SHARED_CHARS = 2_000
    }
}

// ---------------------------------------------------------------------------
// Dialog composable
// ---------------------------------------------------------------------------

/**
 * Floating dialog composable shown inside AddBulletActivity.
 *
 * Auto-focuses the text field and shows the soft keyboard on first composition.
 * Pressing Enter/Done with non-blank text calls [onConfirm] with the trimmed text.
 * Cancel button calls [onDismiss].
 */
/** Normalises for matching: lowercase, accents removed ("Crème" matches "creme"). */
internal fun foldForMatch(s: String): String =
    java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "")
        .lowercase()

/**
 * Suggestions to show for what is typed: all of them (most frequent first) when
 * empty, otherwise those containing the text, words starting with it first.
 */
internal fun filterSuggestions(all: List<String>, typed: String, max: Int = 8): List<String> {
    val q = foldForMatch(typed.trim())
    if (q.isEmpty()) return all.take(max)
    val matches = all.filter { foldForMatch(it).contains(q) && foldForMatch(it) != q }
    val (prefix, rest) = matches.partition { s -> foldForMatch(s).split(' ').any { it.startsWith(q) } }
    return (prefix + rest).take(max)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AddBulletDialog(
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    suggestions: List<String> = emptyList(),
    initialText: String = "",
    title: String? = null,
    enabled: Boolean = true
) {
    var text by remember { mutableStateOf(initialText) }
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    // Voice input through the system speech recogniser (no microphone permission
    // needed: the recogniser app records, we only receive the text).
    val speechLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val spoken = result.data
            ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            ?.firstOrNull()
            ?.trim()
        if (!spoken.isNullOrBlank()) {
            text = if (text.isBlank()) spoken else "${text.trimEnd()} $spoken"
        }
    }
    val speechIntent = remember {
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
    }
    val context = LocalContext.current
    val canSpeak = remember { speechIntent.resolveActivity(context.packageManager) != null }

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
        keyboardController?.show()
    }

    val submit = {
        val trimmed = text.trim()
        if (enabled && trimmed.isNotBlank()) onConfirm(trimmed)
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            if (title != null) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(start = 4.dp, bottom = 8.dp)
                )
            }
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                placeholder = { Text("New bullet") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                trailingIcon = if (canSpeak) {
                    {
                        IconButton(onClick = { speechLauncher.launch(speechIntent) }) {
                            Icon(Icons.Filled.Mic, contentDescription = "Dictate")
                        }
                    }
                } else null,
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester)
            )

            val shown = filterSuggestions(suggestions, text)
            if (shown.isNotEmpty()) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    shown.forEach { suggestion ->
                        // One tap adds it: the fastest path for recurring items.
                        SuggestionChip(
                            onClick = { if (enabled) onConfirm(suggestion) },
                            label = { Text(suggestion) }
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = onDismiss) {
                    Text("Cancel")
                }
                Button(
                    onClick = { submit() },
                    enabled = enabled && text.isNotBlank()
                ) {
                    Text("OK")
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Result sealed class
// ---------------------------------------------------------------------------

/**
 * Result of a [performAddBullet] call.
 */
sealed class AddBulletResult {
    data object Success : AddBulletResult()
    data class Failure(val message: String) : AddBulletResult()
    data object AuthError : AddBulletResult()
}

// ---------------------------------------------------------------------------
// Core business logic (extracted for unit testability)
// ---------------------------------------------------------------------------

/**
 * Core add logic extracted for unit testability.
 *
 * Performs optimistic insert at the top of the list and pushes to Glance
 * immediately so the widget updates instantly. Then calls the API:
 * - On success: replaces the temp bullet with the server-assigned ID.
 * - On failure: rolls back to the original list.
 * - On auth error: additionally sets SESSION_EXPIRED display state.
 *
 * @param docId The document to add the bullet to.
 * @param content The raw user-typed content (may contain markdown syntax).
 * @param store The WidgetStateStore to read from and write to.
 * @param context Application context for pushing state to Glance.
 * @param createBulletUseCase Use case that calls the server create API.
 */
internal suspend fun performAddBullet(
    docId: String,
    content: String,
    store: WidgetStateStore,
    context: Context,
    createBulletUseCase: CreateBulletUseCase
): AddBulletResult {
    // Quick capture can target a document the widget does not show (the Inbox):
    // then there is no widget list to update, just create the bullet.
    if (store.getFirstDocumentId() != docId) {
        val result = createBulletUseCase(
            CreateBulletRequest(documentId = docId, parentId = null, afterId = null, content = content)
        )
        return when {
            result.isSuccess -> AddBulletResult.Success
            isAuthError(result.exceptionOrNull()) -> AddBulletResult.AuthError
            else -> AddBulletResult.Failure("Couldn't add bullet")
        }
    }

    val original = store.getBullets()
    val tempId = "temp-${System.nanoTime()}"
    val tempBullet = WidgetBullet(
        id = tempId,
        content = stripMarkdownSyntax(content),
        isComplete = false
    )

    // Mark mutation in-flight so concurrent widget refreshes don't overwrite
    store.markMutationStarted()

    // Optimistic insert at position 0 (top of list)
    val optimisticList = listOf(tempBullet) + original

    // Fast path: push directly to Glance for instant UI update
    NotesWidget.pushToGlanceDirect(context, DisplayState.CONTENT, optimisticList)

    // Persist to durable store (doesn't block UI)
    store.saveBullets(optimisticList)
    store.saveDisplayState(DisplayState.CONTENT)

    // API call
    val result = createBulletUseCase(
        CreateBulletRequest(
            documentId = docId,
            parentId = null,
            afterId = null,
            content = content
        )
    )

    return if (result.isSuccess) {
        val bullet: Bullet = result.getOrThrow()
        val realBullet = WidgetBullet(
            id = bullet.id,
            content = stripMarkdownSyntax(bullet.content),
            isComplete = bullet.isComplete
        )
        // Swap the temp bullet for the real one in the CURRENT list: anything that
        // changed meanwhile (a sync, a tick, a delete) must not be overwritten by the
        // snapshot taken before the request.
        val current = store.getBullets()
        store.saveBullets(
            if (current.any { it.id == tempId }) current.map { if (it.id == tempId) realBullet else it }
            else listOf(realBullet) + current.filter { it.id != realBullet.id }
        )
        store.saveDisplayState(DisplayState.CONTENT)
        store.clearMutation()
        NotesWidget.pushStateToGlance(context)
        AddBulletResult.Success
    } else {
        val ex = result.exceptionOrNull()
        if (isAuthError(ex)) {
            store.saveBullets(store.getBullets().filter { it.id != tempId })
            store.saveDisplayState(DisplayState.SESSION_EXPIRED)
            store.clearMutation()
            NotesWidget.pushStateToGlance(context)
            AddBulletResult.AuthError
        } else {
            store.saveBullets(store.getBullets().filter { it.id != tempId })
            store.saveDisplayState(
                if (original.isEmpty()) DisplayState.EMPTY else DisplayState.CONTENT
            )
            store.clearMutation()
            NotesWidget.pushStateToGlance(context)
            AddBulletResult.Failure("Couldn't add bullet")
        }
    }
}

/**
 * Returns true if the exception indicates an authentication failure (HTTP 401 or
 * messages containing "401", "unauthorized", or "unauthenticated").
 */
private fun isAuthError(e: Throwable?): Boolean {
    if (e == null) return false
    if (e is HttpException && e.code() == 401) return true
    val msg = e.message?.lowercase() ?: ""
    return msg.contains("401") || msg.contains("unauthorized") || msg.contains("unauthenticated")
}
