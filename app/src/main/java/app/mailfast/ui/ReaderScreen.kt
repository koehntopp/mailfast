package app.mailfast.ui

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Rect
import android.net.Uri
import android.text.format.Formatter
import android.view.MotionEvent
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import app.mailfast.Attachments
import app.mailfast.MailViewModel
import app.mailfast.Reading
import app.mailfast.core.Address
import app.mailfast.core.Attachment
import app.mailfast.core.Body
import app.mailfast.core.Conversation
import app.mailfast.core.Email
import app.mailfast.core.JmapClient
import app.mailfast.core.Unsubscribe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayInputStream
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.abs
import kotlin.math.roundToInt

/** The open conversation. Swiping left or right turns to the next or previous one in the list. */
@Composable
fun ReaderScreen(model: MailViewModel, reading: Reading) {
    val pager = rememberPagerState(reading.start) { reading.ids.size }
    LaunchedEffect(pager.settledPage, reading.ids.size) { model.turnedTo(reading, pager.settledPage) }
    // A message that was tapped keeps the focus, and with it its page in memory, until it is taken away.
    val focus = LocalFocusManager.current
    LaunchedEffect(pager.settledPage) { focus.clearFocus() }
    // The neighbours are prepared once the opening movement is over, so they do not slow it down.
    var ahead by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { delay(400); ahead = 1 }
    var panning by remember { mutableStateOf(false) }
    val loaded = remember { mutableStateMapOf<String, Boolean>() }

    val id = reading.ids[pager.currentPage]
    val mail = currentMail(model, reading, id)
    val e = mail.lastOrNull()
    val row = Conversation(id, mail.asReversed())
    fun subjects() = model.subjects(reading, id, mail)
    var menu by remember { mutableStateOf(false) }
    var labelling by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    BackHandler { model.close() }

    fun leaving(action: () -> Unit) { model.close(); action() }
    Scaffold(
        containerColor = palette.background,
        topBar = {
            Row(Modifier.background(palette.background).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                BarButton(Icons.AutoMirrored.Filled.ArrowBack, "Back") { model.close() }
                Spacer(Modifier.weight(1f))
                if (e == null) return@Row
                BarButton(if (row.isStarred) Icons.Default.Star else Icons.Outlined.StarOutline, if (row.isStarred) "Remove star" else "Star", if (row.isStarred) palette.star else palette.accent) { model.star(listOf(Conversation(id, subjects().asReversed())), !row.isStarred) }
                BarButton(Icons.AutoMirrored.Outlined.Label, "Labels") { labelling = true }
                BarButton(Icons.Outlined.Archive, "Archive") { leaving { model.archive(subjects()) } }
                BarButton(Icons.Outlined.Delete, "Delete") { if (subjects().all { model.box("trash")?.id in it.mailboxIds }) deleting = true else leaving { model.trash(subjects()) } }
                Box {
                    BarButton(Icons.Default.MoreVert, "More") { menu = true }
                    DropdownMenu(menu, { menu = false }) {
                        @Composable fun item(label: String, run: () -> Unit) = DropdownMenuItem({ Text(label) }, { menu = false; run() })
                        item("Mark as unread") { leaving { model.mark(subjects().takeLast(1), "\$seen", false) } }
                        item("Move to…") { moving = true }
                        item(if (e.isMuted) "Unmute" else "Mute") { model.mark(mail, "\$muted", !e.isMuted) }
                        model.box("junk")?.takeIf { it.id !in e.mailboxIds }?.let { junk -> item("Report spam") { leaving { model.move(subjects(), junk) } } }
                    }
                }
            }
        },
        bottomBar = {
            Column(Modifier.background(palette.background)) {
                HorizontalDivider(thickness = 0.7.dp, color = palette.line)
                Row(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars).height(56.dp), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
                    val ready = e != null && loaded[e.id] == true
                    ReplyButton(Icons.AutoMirrored.Outlined.Reply, "Reply", ready) { e?.let { model.reply(it, false) } }
                    ReplyButton(Icons.AutoMirrored.Outlined.ReplyAll, "Reply all", ready) { e?.let { model.reply(it, true) } }
                    ReplyButton(Icons.AutoMirrored.Outlined.Forward, "Forward", ready) { e?.let { model.forward(it) } }
                }
            }
        },
    ) { padding ->
        HorizontalPager(
            pager,
            // A zoomed message holds the page while a finger is on it. Lifting the finger lets go.
            Modifier.padding(padding).fillMaxSize().pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(false, PointerEventPass.Initial)
                    while (awaitPointerEvent(PointerEventPass.Final).changes.any { it.pressed }) { /* still down */ }
                    panning = false
                }
            },
            beyondViewportPageCount = ahead,
            userScrollEnabled = !panning,
            key = { reading.ids[it] },
        ) { page ->
            val seen by remember(page) { derivedStateOf { pager.layoutInfo.visiblePagesInfo.any { it.index == page && it.offset < pager.layoutInfo.pageSize && it.offset > -pager.layoutInfo.pageSize } } }
            // Android crashes when it fades out a web view that lies outside the screen, so those are not drawn at all.
            Box(Modifier.fillMaxSize().drawWithContent { if (seen) drawContent() }) {
                ConversationPage(model, reading, reading.ids[page], seen, { panning = true }) { loaded[it] = true }
            }
        }
    }
    if (e == null) return
    if (labelling) LabelSheet(model.labels, mail.flatMapTo(HashSet()) { it.mailboxIds }, { labelling = false }) { label, on -> model.label(mail, label, on) }
    if (moving) FolderSheet(model.mailboxes, model.mailbox?.id, "Move to", { moving = false }) { box -> leaving { model.move(subjects(), box) } }
    if (deleting) ConfirmDelete(subjects().size, { deleting = false }) { leaving { model.destroy(subjects()) } }
}

/** The messages of a conversation, the oldest first. Those last seen stay when the whole of it goes, while the page closes. */
@Composable
private fun currentMail(model: MailViewModel, reading: Reading, id: String): List<Email> {
    val version by model.repo.version.collectAsState()
    var mail by remember(id) { mutableStateOf(model.messages(reading, id)) }
    LaunchedEffect(id, version) { withContext(Dispatchers.IO) { model.messages(reading, id) }.let { if (it.isNotEmpty()) mail = it } }
    return mail
}

/** One conversation without the bars. [visible] is false while it only waits next to the one being read. */
@Composable
private fun ConversationPage(model: MailViewModel, reading: Reading, id: String, visible: Boolean, onPan: () -> Unit, onLoaded: (String) -> Unit) {
    val mail = currentMail(model, reading, id)
    if (mail.isEmpty()) {
        Text("This message is no longer here.", Modifier.fillMaxWidth().padding(40.dp), palette.secondary, textAlign = TextAlign.Center)
        return
    }
    // Open are the newest, those that were unread, and those a search found. The others take one line each.
    fun opening(e: Email) = e.isUnread || e.id in reading.fresh[id].orEmpty() || e.id in reading.hits[id].orEmpty()
    var known by rememberSaveable { mutableStateOf(mail.map { it.id }) }
    var open by rememberSaveable { mutableStateOf(mail.filter(::opening).map { it.id } + mail.last().id) }
    LaunchedEffect(mail) {
        val added = mail.filter { it.id !in known }
        if (added.isNotEmpty()) { known = known + added.map { it.id }; open = open + added.filter(::opening).map { it.id } }
    }
    // Replying is about the newest message, so it is open even if it has just become the newest.
    LaunchedEffect(mail.last().id) { if (mail.last().id !in open) open = open + mail.last().id }
    val scroll = rememberScrollState()
    val first = mail.first { it.id in open || it === mail.last() }.id
    var top by remember { mutableIntStateOf(0) }
    var placed by rememberSaveable { mutableStateOf(false) }
    // A long row of older messages must not hide the first one worth reading. A few may stay in view above it.
    LaunchedEffect(top) {
        if (placed || top == 0) return@LaunchedEffect
        if (top > scroll.viewportSize / 2) withTimeoutOrNull(1500) { snapshotFlow { scroll.maxValue }.first { it >= top } }
        if (scroll.value == 0 && top > scroll.viewportSize / 2) scroll.scrollTo(top)
        placed = true
    }
    // Every part sits directly in this column, so a message knows how far down the page it is.
    Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
        Text(mail.first().displaySubject, Modifier.padding(horizontal = 16.dp, vertical = 8.dp).semantics { heading() }, palette.text, fontSize = 23.sp, lineHeight = 29.sp, fontWeight = FontWeight.Bold)
        for (e in mail) key(e.id) {
            val place = Modifier.onPlaced { if (e.id == first && !placed) top = it.positionInParent().y.roundToInt() }
            if (e.id in open) MessageView(model, e, mail.size > 1, visible, e.id == first, scroll, place, onPan, { onLoaded(e.id) }) { open = open - e.id }
            else FoldedMessage(e, place) { open = open + e.id }
        }
    }
}

@Composable
private fun FoldedMessage(e: Email, modifier: Modifier, unfold: () -> Unit) {
    Row(modifier.fillMaxWidth().clickable(onClickLabel = "Show message", onClick = unfold).padding(horizontal = 16.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        Avatar(e.sender, 32.dp, e.brand, e.site)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(e.sender.display, color = palette.text, fontSize = 15.sp, lineHeight = 19.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(e.preview, color = palette.secondary, fontSize = 14.sp, lineHeight = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (e.isStarred) Icon(Icons.Default.Star, "Starred", Modifier.padding(end = 6.dp).size(16.dp), palette.star)
        Text(shortDate(e.receivedAt), color = palette.secondary, fontSize = 13.sp)
    }
    HorizontalDivider(Modifier.padding(horizontal = 16.dp), 0.7.dp, palette.line)
}

/** One message in full. [several] says whether it shares the page with others, [first] whether it is the first one to read. */
@Composable
private fun MessageView(model: MailViewModel, e: Email, several: Boolean, visible: Boolean, first: Boolean, scroll: ScrollState, modifier: Modifier, onPan: () -> Unit, onLoaded: () -> Unit, fold: () -> Unit) {
    val id = e.id
    val store = model.repo.store
    val engine by model.repo.engine.collectAsState()
    var body by remember { mutableStateOf(store.body(id)) }
    var problem by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        if (body?.truncated == false) return@LaunchedEffect
        problem = null
        try { body = model.repo.engine.value?.body(id) } catch (e: IOException) { problem = MailViewModel.explain(e) }
    }
    LaunchedEffect(body != null) { if (body != null) onLoaded() }
    var images by rememberSaveable { mutableStateOf(model.repo.remoteImages) }
    // Remote images tell the sender that a message was opened, so they wait until it really is on screen.
    var shown by remember { mutableStateOf(visible) }
    LaunchedEffect(visible) { if (visible) shown = true }
    // Web views are heavy. In a long conversation each one waits until the reader comes near it.
    var near by remember { mutableStateOf(first) }
    var top by remember { mutableIntStateOf(Int.MAX_VALUE) }
    LaunchedEffect(Unit) { snapshotFlow { scroll.viewportSize > 0 && top < scroll.value + 2 * scroll.viewportSize }.first { it }; near = true }

    MessageHeader(model, e, several, modifier.onPlaced { top = it.positionInParent().y.roundToInt() }, fold)
    val b = body
    when {
        b != null -> {
            if (b.html != null) {
                val remote = remember(b) { hasRemoteImages(b.html) }
                if (!images && remote) Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(palette.field).clickable { images = true }.padding(12.dp),
                    Arrangement.SpaceBetween,
                ) {
                    Text("Remote images are hidden", color = palette.secondary, fontSize = 14.sp)
                    Text("Show", color = palette.accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
                val web = engine
                if (web != null && near && (shown || !images || !remote)) HtmlView(b, images, web.client, scroll, onPan) else Spacer(Modifier.height(240.dp))
            } else SelectionContainer {
                Text(linked(b.text.trimEnd()), Modifier.padding(16.dp), palette.text, fontSize = 16.sp, lineHeight = 23.sp)
            }
            b.listed.forEach { a -> if (model.repo.attachments.previews(a)) PdfCard(model, a) { AttachmentRow(model, a) } else AttachmentRow(model, a) }
            if (b.listed.isNotEmpty()) Spacer(Modifier.height(16.dp))
        }
        problem != null -> Column(Modifier.fillMaxWidth().padding(40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(problem!!, color = palette.secondary)
            TextButton({ attempt++ }) { Text("Try again") }
        }
        else -> Text(e.preview, Modifier.padding(16.dp), palette.secondary, fontSize = 16.sp, lineHeight = 23.sp)
    }
    if (several) HorizontalDivider(Modifier.padding(horizontal = 16.dp), 0.7.dp, palette.line)
}

@Composable
fun BarButton(icon: ImageVector, label: String, tint: androidx.compose.ui.graphics.Color = palette.accent, onClick: () -> Unit) =
    IconButton(onClick) { Icon(icon, label, tint = tint) }

@Composable
private fun ReplyButton(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) = TextButton(onClick, enabled = enabled) {
    Icon(icon, null, Modifier.size(20.dp))
    Text(label, Modifier.padding(start = 6.dp), fontSize = 15.sp)
}

@Composable
private fun MessageHeader(model: MailViewModel, e: Email, several: Boolean, modifier: Modifier, fold: () -> Unit) {
    var details by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf<Unsubscribe.Way?>(null) }
    val context = LocalContext.current
    val date = remember(e.receivedAt) {
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).format(Instant.ofEpochMilli(e.receivedAt).atZone(ZoneId.systemDefault()))
    }
    Row(modifier.fillMaxWidth().clickable(onClickLabel = if (several) "Fold message" else "Show addresses") { if (several) fold() else details = !details }.padding(start = 16.dp, end = if (several) 4.dp else 16.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Avatar(e.sender, 44.dp, e.brand, e.site)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(e.sender.display, color = palette.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            // The real address is always visible, since a display name can claim to be anyone.
            Text(e.sender.email, color = palette.secondary, fontSize = 13.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(date, color = palette.secondary, fontSize = 13.sp)
            // Spam gets no answer: it would only learn that someone reads this address.
            val way = e.unsubscribe?.way?.takeIf { model.box("junk")?.id !in e.mailboxIds }
            if (way != null) {
                val left = e.sender.email in model.left
                Text(if (left) "Unsubscribed" else "Unsubscribe", Modifier.clip(RoundedCornerShape(6.dp)).clickable(!left && !model.leaving) { asking = way }.padding(start = 12.dp, top = 5.dp, bottom = 5.dp),
                    if (left || model.leaving) palette.faint else palette.accent, fontSize = 13.5.sp)
            }
        }
        if (several) Box {
            BarButton(Icons.Default.MoreVert, "More about this message", palette.secondary) { menu = true }
            DropdownMenu(menu, { menu = false }) {
                @Composable fun item(label: String, run: () -> Unit) = DropdownMenuItem({ Text(label) }, { menu = false; run() })
                item("Reply") { model.reply(e, false) }
                item("Reply all") { model.reply(e, true) }
                item("Forward") { model.forward(e) }
                item(if (e.isStarred) "Remove star" else "Star") { model.mark(listOf(e), "\$flagged", !e.isStarred) }
                item(if (details) "Hide addresses" else "Show addresses") { details = !details }
                if (model.box("trash")?.id !in e.mailboxIds) item("Delete this message") { model.trash(listOf(e)) }
            }
        }
    }
    if (details) SelectionContainer {
        Column(Modifier.padding(start = 72.dp, end = 16.dp, bottom = 8.dp)) {
            fun line(label: String, a: List<Address>) = if (a.isEmpty()) null else "$label: ${a.joinToString { it.formatted }}"
            listOfNotNull(line("To", e.to), line("Cc", e.cc), line("Reply to", e.replyTo)).forEach { Text(it, color = palette.secondary, fontSize = 13.5.sp) }
        }
    }
    if (!several) HorizontalDivider(Modifier.padding(horizontal = 16.dp), 0.7.dp, palette.line)
    asking?.let { way ->
        AlertDialog(
            onDismissRequest = { asking = null },
            title = { Text("Unsubscribe from ${e.sender.display}?") },
            text = { Text(when (way) {
                is Unsubscribe.Click -> "MailFast asks ${way.url.host} to take you off this list."
                is Unsubscribe.Mail -> "MailFast sends a mail to ${way.to}" + (model.addressFor(e)?.let { " from ${it.email}" } ?: "") + ", asking to take you off this list."
                is Unsubscribe.Page -> "This opens ${way.url.host} in the browser. You finish it there."
            }) },
            confirmButton = { TextButton({ asking = null; model.unsubscribe(e, way) { openLink(context, it) } }) { Text(if (way is Unsubscribe.Page) "Open page" else "Unsubscribe") } },
            dismissButton = { TextButton({ asking = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun AttachmentRow(model: MailViewModel, a: Attachment) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    Row(
        Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(palette.field)
            .clickable(!busy, onClickLabel = "Open") {
                if (Attachments.canShow(a)) model.pdf = a else scope.launch {
                    busy = true
                    try { openAttachment(context, model, a) }
                    catch (e: IOException) { model.notices.trySend(app.mailfast.Notice(MailViewModel.explain(e))) }
                    catch (_: ActivityNotFoundException) { model.notices.trySend(app.mailfast.Notice("No app on this phone can open this file.")) }
                    finally { busy = false }
                }
            }.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) else Icon(Icons.Outlined.AttachFile, null, Modifier.size(20.dp), palette.accent)
        Text(a.name, Modifier.weight(1f).padding(horizontal = 10.dp), palette.text, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(Formatter.formatShortFileSize(context, a.size), color = palette.secondary, fontSize = 13.sp)
        DownloadButton(model, a)
    }
}

/** Saves the attachment to the phone's Downloads folder. */
@Composable
fun DownloadButton(model: MailViewModel, a: Attachment, inBar: Boolean = false) {
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    Box(Modifier.padding(start = if (inBar) 0.dp else 4.dp).size(if (inBar) 48.dp else 40.dp), Alignment.Center) {
        if (saving) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        else IconButton({
            val client = model.repo.engine.value?.client ?: return@IconButton
            scope.launch {
                saving = true
                try { model.notices.trySend(app.mailfast.Notice("Saved to Downloads as ${model.repo.attachments.save(client, a)}")) }
                catch (e: IOException) { model.notices.trySend(app.mailfast.Notice("Could not save the file. ${MailViewModel.explain(e)}")) }
                finally { saving = false }
            }
        }) { Icon(Icons.Outlined.FileDownload, "Download ${a.name}", Modifier.size(if (inBar) 24.dp else 20.dp), palette.accent) }
    }
}

suspend fun openAttachment(context: Context, model: MailViewModel, a: Attachment) {
    val client = model.repo.engine.value?.client ?: return
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", model.repo.attachments.file(client, a))
    val type = if (Attachments.isPdf(a)) "application/pdf" else a.type
    context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
}

private val remoteImage = Regex("(?i)(<img[^>]+src\\s*=\\s*[\"']?\\s*(https?:)?//|url\\(\\s*[\"']?\\s*(https?:)?//|background\\s*=\\s*[\"']?https?:)")
private val remoteSource = Regex("(?i)(<img\\b[^>]*?\\s)src\\s*=(?=\\s*[\"']?\\s*(https?:)?//)")
private fun hasRemoteImages(html: String) = remoteImage.containsMatchIn(html)

private val webLink = Regex("https?://[^\\s<>\"]+[^\\s<>\"'.,;:!?)\\]]")

@Composable
private fun linked(text: String): AnnotatedString {
    val style = TextLinkStyles(SpanStyle(color = palette.accent))
    val context = LocalContext.current
    return remember(text) {
        buildAnnotatedString {
            var at = 0
            for (m in webLink.findAll(text)) {
                append(text.substring(at, m.range.first))
                withLink(LinkAnnotation.Url(m.value, style) { openLink(context, m.value.toUri()) }) { append(m.value) }
                at = m.range.last + 1
            }
            append(text.substring(at))
        }
    }
}

internal fun openLink(context: Context, uri: Uri) {
    if (uri.scheme?.lowercase() !in setOf("http", "https", "mailto", "tel")) return
    try { context.startActivity(Intent(if (uri.scheme == "tel") Intent.ACTION_DIAL else Intent.ACTION_VIEW, uri)) } catch (_: ActivityNotFoundException) { }
}

/**
 * A web view as tall as a long message runs out of memory when it is zoomed, and then draws nothing. So this frame has the
 * height of the message, and the web view in it only that of the screen and a bit. It moves along with the part being read.
 */
private class Window(context: Context) : FrameLayout(context) {
    val web = object : WebView(context) {
        override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
            super.onScrollChanged(l, t, oldl, oldt)
            // Zooming moves the content to keep the spot between the fingers in place. The whole page has to move for that.
            if (!following && !pinching && t != oldt) onMoved(t - oldt)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (limited && abs(computeVerticalScrollRange() - full) > 2) this@Window.post { this@Window.requestLayout() }
        }
    }
    var onMoved: (Int) -> Unit = {}
    /** The height of the screen area the message is read in. */
    var screen = 0
        set(v) { if (field != v) { field = v; requestLayout() } }
    private var following = false
    /** While two fingers are down everything here stays where it is. Otherwise the web view would take its own movement for one of the fingers. */
    private var pinching = false
    private val settle = Runnable {
        pinching = false
        val moved = web.scrollY - web.translationY.roundToInt()
        if (moved != 0) onMoved(moved) else follow(start)
    }
    private var limited = false
    private var full = 0
    private var start = 0

    init { addView(web, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)) }

    override fun onMeasure(width: Int, height: Int) {
        val w = MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(width), MeasureSpec.EXACTLY)
        web.forceLayout() // zooming changes its height without it saying so, and Android would reuse the old one
        web.measure(w, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        full = web.measuredHeight.coerceAtMost(200_000)
        val most = screen + screen / 2
        limited = full > most
        if (limited) web.measure(w, MeasureSpec.makeMeasureSpec(most, MeasureSpec.AT_MOST))
        setMeasuredDimension(MeasureSpec.getSize(width), full)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        web.layout(0, 0, web.measuredWidth, web.measuredHeight)
        follow(start)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> if (pinching) { removeCallbacks(settle); settle.run() }
            MotionEvent.ACTION_POINTER_DOWN -> pinching = true
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (pinching) postDelayed(settle, 100) // the last step of the zoom is still on its way
        }
        return super.dispatchTouchEvent(event)
    }

    /** Moves the web view to where the screen begins, [y] below the top of the message, and its content back by as much. */
    fun follow(y: Int) {
        start = y
        if (pinching) return
        val to = if (limited) (y - screen / 4).coerceIn(0, maxOf(0, full - web.height)) else 0
        following = true
        web.scrollTo(web.scrollX, to)
        following = false
        web.translationY = web.scrollY.toFloat()
    }

    /** A web view asks to be scrolled into view while it zooms. Sideways that would turn to another message, and up and down it is done above. */
    override fun requestChildRectangleOnScreen(child: View, rectangle: Rect, immediate: Boolean) = false
}

/** Shows a message's HTML with scripts off and, unless allowed, without contacting any outside server. */
@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
@Composable
private fun HtmlView(body: Body, images: Boolean, client: JmapClient, scroll: ScrollState, onPan: () -> Unit) {
    val page = remember(body, images) {
        val from = if (images) "cid: data: https: http:" else "cid: data:"
        // An image without a source takes no space, where a blocked one would show as broken.
        val content = if (images) body.html else body.html?.replace(remoteSource, "$1data-src=")
        """<!DOCTYPE html><html><head><meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; img-src $from">
        <meta name="viewport" content="width=device-width"><meta name="referrer" content="no-referrer">
        <style>body{margin:16px;font:16px/1.45 sans-serif;color:#000;background:#fff;overflow-wrap:break-word}img{max-width:100%;height:auto}</style></head><body>$content</body></html>"""
    }
    var window by remember { mutableStateOf<Window?>(null) }
    var top by remember { mutableIntStateOf(0) }
    LaunchedEffect(window) { window?.let { w -> snapshotFlow { Triple(scroll.viewportSize, scroll.value, top) }.collect { (height, at, top) -> w.screen = height; w.follow(at - top) } } }
    AndroidView(
        factory = { context ->
            Window(context).apply { screen = scroll.viewportSize; onMoved = { scroll.dispatchRawDelta(it.toFloat()); follow(scroll.value - top) } }.also { window = it }.apply { web.apply {
                isVerticalScrollBarEnabled = false
                settings.apply {
                    javaScriptEnabled = false
                    allowFileAccess = false
                    allowContentAccess = false
                    useWideViewPort = true
                    loadWithOverviewMode = true
                    builtInZoomControls = true
                    displayZoomControls = false
                }
                setOnTouchListener { view, event ->
                    when (event.actionMasked) {
                        // Zoomed in, a finger moves around in the message instead of turning to the next one.
                        MotionEvent.ACTION_DOWN -> if (view.canScrollHorizontally(1) || view.canScrollHorizontally(-1)) onPan()
                        MotionEvent.ACTION_POINTER_DOWN -> view.parent.requestDisallowInterceptTouchEvent(true)
                    }
                    false
                }
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        if (request.hasGesture()) openLink(context, request.url)
                        return true
                    }

                    // Runs on a WebView worker thread, so waiting for the download is fine.
                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                        if (request.url.scheme != "cid") return null
                        val cid = Uri.decode(request.url.schemeSpecificPart)
                        val part = body.attachments.firstOrNull { it.cid == cid }
                        val data = part?.let { runCatching { runBlocking { client.download(it) } }.getOrNull() } ?: ByteArray(0)
                        return WebResourceResponse(part?.type ?: "image/png", null, ByteArrayInputStream(data))
                    }
                }
            } }
        },
        update = { frame ->
            val view = frame.web
            if (view.tag != page) {
                view.tag = page
                view.settings.blockNetworkLoads = !images
                view.loadDataWithBaseURL(null, page, "text/html", "utf-8", null)
            }
        },
        onRelease = { it.web.destroy() },
        modifier = Modifier.fillMaxWidth().onPlaced { top = it.positionInParent().y.roundToInt() },
    )
}
