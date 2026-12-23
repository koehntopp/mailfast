package app.mailfast.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.mailfast.MailViewModel
import app.mailfast.Notice
import app.mailfast.core.Address
import app.mailfast.core.Attachment
import app.mailfast.core.Draft
import app.mailfast.core.JmapClient
import app.mailfast.core.People
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody
import okio.BufferedSink
import okio.source
import java.io.IOException

@Composable
fun ComposeScreen(model: MailViewModel, draft: Draft) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // With complete recipients the message comes next. A half-typed one, say after signing in, is continued.
    val replying = remember { !Address.parse(draft.to).isNullOrEmpty() }
    var asking by remember { mutableStateOf(false) }
    var copies by remember { mutableStateOf(draft.cc.isNotEmpty() || draft.bcc.isNotEmpty()) }
    var uploading by remember { mutableIntStateOf(0) }
    var fromMenu by remember { mutableStateOf(false) }
    var people by remember { mutableStateOf(People.NONE) }
    val contactsVersion by model.repo.contactsVersion.collectAsState()
    val engine by model.repo.engine.collectAsState()
    LaunchedEffect(contactsVersion) { people = withContext(Dispatchers.IO) { model.repo.store.people() } }
    LaunchedEffect(engine) { withContext(Dispatchers.IO) { model.repo.syncContacts(atLeastEvery = 10_000) } }
    // Shown under the suggestions while this sign-in does not cover contacts.
    val allowContacts: (() -> Unit)? = if (engine == null || model.repo.contactsAllowed) null else ({ model.signIn { openSignInPage(context, model, it) } })
    // Always edit the newest draft: uploads finish while typing goes on.
    fun change(f: (Draft) -> Draft) { model.draft?.let { model.edit(f(it)) } }
    fun close() { if (draft == model.untouched || draft == Draft()) model.edit(null) else asking = true }
    BackHandler { if (!model.sending) close() }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        for (uri in uris) scope.launch {
            uploading++
            try {
                val a = model.repo.engine.value?.let { upload(context, it.client, uri) }
                if (a != null) change { it.copy(attachments = it.attachments + a) }
            } catch (e: IOException) { model.notices.trySend(Notice("Could not attach the file. ${MailViewModel.explain(e)}")) }
            finally { uploading-- }
        }
    }

    Column(Modifier.fillMaxSize().background(palette.background).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            BarButton(Icons.Default.Close, "Close") { if (!model.sending) close() }
            Spacer(Modifier.weight(1f))
            BarButton(Icons.Default.AttachFile, "Attach files") { picker.launch(arrayOf("*/*")) }
            if (model.sending || uploading > 0) Box(Modifier.size(48.dp), Alignment.Center) { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) }
            else BarButton(Icons.AutoMirrored.Filled.Send, "Send") { model.send() }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            if (model.identities.size > 1) Field("From") {
                Text(model.identityFor(draft)?.email.orEmpty(), Modifier.fillMaxWidth().clickable { fromMenu = true }.padding(vertical = 14.dp), palette.text, fontSize = 16.sp)
                DropdownMenu(fromMenu, { fromMenu = false }) {
                    model.identities.forEach { i -> DropdownMenuItem({ Text(i.email) }, { fromMenu = false; change { it.copy(identityId = i.id) } }) }
                }
            }
            Recipients("To", draft.to, people, allowContacts, !replying, if (copies) null else ({ copies = true })) { v -> change { it.copy(to = v) } }
            if (copies) {
                Recipients("Cc", draft.cc, people, allowContacts) { v -> change { it.copy(cc = v) } }
                Recipients("Bcc", draft.bcc, people, allowContacts) { v -> change { it.copy(bcc = v) } }
            }
            val subject = remember { FocusRequester() }
            Field("Subject", subject) { Input(draft.subject, "Subject", Modifier.fillMaxWidth().padding(vertical = 14.dp).focusRequester(subject), KeyboardOptions(KeyboardCapitalization.Sentences)) { v -> change { it.copy(subject = v) } } }
            for (a in draft.attachments) Row(Modifier.padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.AttachFile, null, Modifier.size(18.dp), palette.secondary)
                Text(a.name, Modifier.weight(1f).padding(horizontal = 8.dp), palette.text, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                BarButton(Icons.Default.Close, "Remove ${a.name}", palette.secondary) { change { it.copy(attachments = it.attachments - a) } }
            }
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { if (replying) focus.requestFocus() }
            Input(draft.text, "Message", Modifier.fillMaxWidth().heightIn(min = 320.dp).padding(16.dp).focusRequester(focus), KeyboardOptions(KeyboardCapitalization.Sentences), single = false) { v -> change { it.copy(text = v) } }
        }
    }
    if (asking) AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text("Discard this message?") },
        confirmButton = { TextButton({ asking = false; model.edit(null) }) { Text("Discard", color = palette.red) } },
        dismissButton = { TextButton({ asking = false }) { Text("Keep writing") } },
    )
}

@Composable
private fun Field(label: String, focus: FocusRequester? = null, content: @Composable RowScope.() -> Unit) = Column {
    Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        // The field itself is named for screen readers, so the visible label only passes on taps.
        Text(label, Modifier.width(68.dp).then(if (focus != null) Modifier.pointerInput(focus) { detectTapGestures { focus.requestFocus() } }.clearAndSetSemantics { } else Modifier).padding(vertical = 14.dp), palette.secondary, fontSize = 16.sp)
        content()
    }
    HorizontalDivider(Modifier.padding(start = 16.dp), 0.7.dp, palette.line)
}

/** Keeps its own cursor, so changes from outside put it in a sensible place. */
@Composable
private fun Input(text: String, label: String, modifier: Modifier, options: KeyboardOptions, single: Boolean = true, atEnd: Boolean = false, onChange: (String) -> Unit) {
    var value by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(text, TextRange(if (atEnd) text.length else 0))) }
    if (value.text != text) value = TextFieldValue(text, TextRange(text.length))
    BasicTextField(value, { val changed = it.text != value.text; value = it; if (changed) onChange(it.text) }, modifier.semantics { contentDescription = label }, singleLine = single,
        textStyle = TextStyle(color = palette.text, fontSize = 16.sp, lineHeight = 23.sp), cursorBrush = SolidColor(palette.accent), keyboardOptions = options)
}

@Composable
private fun Recipients(label: String, text: String, people: People, allowContacts: (() -> Unit)?, focusNow: Boolean = false, onMore: (() -> Unit)? = null, onChange: (String) -> Unit) {
    val focus = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (focusNow) focus.requestFocus() }
    Field(label, focus) {
        Input(text, label, Modifier.weight(1f).padding(vertical = 14.dp).focusRequester(focus).onFocusChanged { focused = it.isFocused }, KeyboardOptions(keyboardType = KeyboardType.Email), atEnd = true, onChange = onChange)
        if (onMore != null) TextButton(onMore) { Text("Cc/Bcc", color = palette.secondary) }
    }
    val parts = Address.split(text)
    val typed = parts.last().trim()
    if (focused && typed.isNotEmpty()) {
        val found = remember(text, people) {
            people.find(typed, parts.flatMap { Address.parse(it).orEmpty() }.mapTo(HashSet()) { it.email.lowercase() })
        }
        found.forEach { a ->
            Row(Modifier.fillMaxWidth().clickable { onChange((parts.dropLast(1).map { it.trim() } + a.formatted).joinToString(", ") + ", ") }.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Avatar(a, 34.dp, fetch = false) // looking someone up should not tell Gravatar about them
                Column(Modifier.padding(start = 12.dp)) {
                    Text(a.display, color = palette.text, fontSize = 15.sp, maxLines = 1)
                    Text(a.email, color = palette.secondary, fontSize = 13.sp, maxLines = 1)
                }
            }
        }
        if (allowContacts != null) Text("Look in your Fastmail contacts too. Tap to sign in again and allow it.",
            Modifier.fillMaxWidth().clickable(onClick = allowContacts).padding(horizontal = 16.dp, vertical = 12.dp), palette.accent, fontSize = 14.sp)
    }
}

private suspend fun upload(context: Context, client: JmapClient, uri: Uri): Attachment = withContext(Dispatchers.IO) {
    val resolver = context.contentResolver
    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "attachment"
    client.upload(name, object : RequestBody() {
        override fun contentType() = resolver.getType(uri)?.toMediaTypeOrNull() ?: "application/octet-stream".toMediaTypeOrNull()
        override fun writeTo(sink: BufferedSink) {
            (resolver.openInputStream(uri) ?: throw IOException("The file cannot be read.")).source().use { sink.writeAll(it) }
        }
    })
}
