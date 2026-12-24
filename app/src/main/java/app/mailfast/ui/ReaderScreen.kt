package app.mailfast.ui

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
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
import app.mailfast.core.Email
import app.mailfast.core.JmapClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** The open message. Swiping left or right turns to the next or previous one in the list. */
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
    val e = currentEmail(model, id)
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
                BarButton(if (e.isStarred) Icons.Default.Star else Icons.Outlined.StarOutline, if (e.isStarred) "Remove star" else "Star", if (e.isStarred) palette.star else palette.accent) { model.mark(listOf(e), "\$flagged", !e.isStarred) }
                BarButton(Icons.AutoMirrored.Outlined.Label, "Labels") { labelling = true }
                BarButton(Icons.Outlined.Archive, "Archive") { leaving { model.archive(listOf(e)) } }
                BarButton(Icons.Outlined.Delete, "Delete") { if (model.box("trash")?.id in e.mailboxIds) deleting = true else leaving { model.trash(listOf(e)) } }
                Box {
                    BarButton(Icons.Default.MoreVert, "More") { menu = true }
                    DropdownMenu(menu, { menu = false }) {
                        @Composable fun item(label: String, run: () -> Unit) = DropdownMenuItem({ Text(label) }, { menu = false; run() })
                        item("Mark as unread") { leaving { model.mark(listOf(e), "\$seen", false) } }
                        item("Move to…") { moving = true }
                        item(if (e.isMuted) "Unmute" else "Mute") { model.mark(listOf(e), "\$muted", !e.isMuted) }
                        model.box("junk")?.takeIf { it.id !in e.mailboxIds }?.let { junk -> item("Report spam") { leaving { model.move(listOf(e), junk) } } }
                    }
                }
            }
        },
        bottomBar = {
            Column(Modifier.background(palette.background)) {
                HorizontalDivider(thickness = 0.7.dp, color = palette.line)
                Row(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars).height(56.dp), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
                    val ready = e != null && loaded[id] == true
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
                MessagePage(model, reading.ids[page], seen, { panning = true }) { loaded[reading.ids[page]] = true }
            }
        }
    }
    if (e == null) return
    if (labelling) LabelSheet(model.labels, e.mailboxIds, { labelling = false }) { label, on -> model.label(e, label, on) }
    if (moving) FolderSheet(model.mailboxes, model.mailbox?.id, "Move to", { moving = false }) { box -> leaving { model.move(listOf(e), box) } }
    if (deleting) ConfirmDelete(1, { deleting = false }) { leaving { model.destroy(listOf(e)) } }
}

@Composable
private fun currentEmail(model: MailViewModel, id: String): Email? {
    val store = model.repo.store
    val version by model.repo.version.collectAsState()
    var email by remember(id) { mutableStateOf(store.email(id)) }
    LaunchedEffect(id, version) { withContext(Dispatchers.IO) { store.email(id) }?.let { email = it } }
    return email
}

/** One message without the bars. [visible] is false while it only waits next to the one being read. */
@Composable
private fun MessagePage(model: MailViewModel, id: String, visible: Boolean, onPan: () -> Unit, onLoaded: () -> Unit) {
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
    val e = currentEmail(model, id)
    if (e == null) {
        Text("This message is no longer here.", Modifier.fillMaxWidth().padding(40.dp), palette.secondary, textAlign = TextAlign.Center)
        return
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        MessageHeader(e)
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
                    if (shown || !images || !remote) engine?.let { HtmlView(b, images, it.client, onPan) }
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
    }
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
private fun MessageHeader(e: Email) {
    var details by remember { mutableStateOf(false) }
    val date = remember(e.receivedAt) {
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).format(Instant.ofEpochMilli(e.receivedAt).atZone(ZoneId.systemDefault()))
    }
    Text(e.displaySubject, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), palette.text, fontSize = 23.sp, lineHeight = 29.sp, fontWeight = FontWeight.Bold)
    Row(Modifier.fillMaxWidth().clickable(onClickLabel = "Show addresses") { details = !details }.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Avatar(e.sender, 44.dp, e.brand, e.site)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(e.sender.display, color = palette.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            // The real address is always visible, since a display name can claim to be anyone.
            Text(e.sender.email, color = palette.secondary, fontSize = 13.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(date, color = palette.secondary, fontSize = 13.sp)
    }
    if (details) SelectionContainer {
        Column(Modifier.padding(start = 72.dp, end = 16.dp, bottom = 8.dp)) {
            fun line(label: String, a: List<Address>) = if (a.isEmpty()) null else "$label: ${a.joinToString { it.formatted }}"
            listOfNotNull(line("To", e.to), line("Cc", e.cc), line("Reply to", e.replyTo)).forEach { Text(it, color = palette.secondary, fontSize = 13.5.sp) }
        }
    }
    HorizontalDivider(Modifier.padding(horizontal = 16.dp), 0.7.dp, palette.line)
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
            }.padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) else Icon(Icons.Outlined.AttachFile, null, Modifier.size(20.dp), palette.accent)
        Text(a.name, Modifier.weight(1f).padding(horizontal = 10.dp), palette.text, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(Formatter.formatShortFileSize(context, a.size), color = palette.secondary, fontSize = 13.sp)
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

/** A web view asks to be scrolled into view while it zooms. Up and down is fine, but sideways that would turn to another message. */
private class Upright(context: Context, val web: WebView) : FrameLayout(context) {
    init { addView(web, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)) }

    override fun requestChildRectangleOnScreen(child: View, rectangle: Rect, immediate: Boolean): Boolean {
        rectangle.left = child.scrollX
        rectangle.right = child.scrollX + width
        return super.requestChildRectangleOnScreen(child, rectangle, immediate)
    }
}

/** Shows a message's HTML with scripts off and, unless allowed, without contacting any outside server. */
@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
@Composable
private fun HtmlView(body: Body, images: Boolean, client: JmapClient, onPan: () -> Unit) {
    val page = remember(body, images) {
        val from = if (images) "cid: data: https: http:" else "cid: data:"
        // An image without a source takes no space, where a blocked one would show as broken.
        val content = if (images) body.html else body.html?.replace(remoteSource, "$1data-src=")
        """<!DOCTYPE html><html><head><meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; img-src $from">
        <meta name="viewport" content="width=device-width"><meta name="referrer" content="no-referrer">
        <style>body{margin:16px;font:16px/1.45 sans-serif;color:#000;background:#fff;overflow-wrap:break-word}img{max-width:100%;height:auto}</style></head><body>$content</body></html>"""
    }
    AndroidView(
        factory = { context ->
            Upright(context, WebView(context).apply {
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
            })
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
        modifier = Modifier.fillMaxWidth(),
    )
}
