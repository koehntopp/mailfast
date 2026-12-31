package app.mailfast.ui

import android.content.ActivityNotFoundException
import android.graphics.RectF
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.pdf.ExperimentalPdfApi
import androidx.pdf.Highlight
import androidx.pdf.PdfDocument
import androidx.pdf.PdfPasswordException
import androidx.pdf.PdfPoint
import androidx.pdf.PdfRect
import androidx.pdf.compose.PdfViewer
import androidx.pdf.compose.rememberPdfViewerState
import app.mailfast.Attachments
import app.mailfast.MailViewModel
import app.mailfast.Notice
import app.mailfast.core.Attachment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.io.IOException

/** The top of a PDF's first page inside the message. Its height is fixed, so nothing moves when the picture arrives. */
@Composable
fun PdfCard(model: MailViewModel, a: Attachment, otherwise: @Composable () -> Unit) {
    val engine by model.repo.engine.collectAsState()
    var preview by remember(a.blobId) { mutableStateOf<Attachments.Preview?>(null) }
    var failed by remember(a.blobId) { mutableStateOf(false) }
    LaunchedEffect(a.blobId, engine) {
        val client = engine?.client ?: return@LaunchedEffect
        try { preview = model.repo.attachments.preview(client, a); failed = preview == null } catch (_: IOException) { failed = true }
    }
    if (failed) { otherwise(); return }
    Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(palette.field).clickable(onClickLabel = "Open") { model.pdf = a }) {
        Box(Modifier.fillMaxWidth().height(190.dp).padding(start = 1.dp, top = 1.dp, end = 1.dp).clip(RoundedCornerShape(topStart = 9.dp, topEnd = 9.dp)).background(if (preview == null) palette.field else Color.White)) {
            preview?.let { Image(it.image, "First page", Modifier.fillMaxSize(), Alignment.TopCenter, ContentScale.FillWidth) }
        }
        Row(Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.PictureAsPdf, null, Modifier.size(20.dp), palette.accent)
            Text(a.name, Modifier.weight(1f).padding(horizontal = 10.dp), palette.text, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            preview?.let { Text(if (it.pages == 1) "1 page" else "${it.pages} pages", color = palette.secondary, fontSize = 13.sp) }
            DownloadButton(model, a)
        }
    }
}

private class Match(val page: Int, val areas: List<RectF>)

@OptIn(ExperimentalPdfApi::class)
@Composable
fun PdfScreen(model: MailViewModel, a: Attachment) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val viewer = rememberPdfViewerState()
    var document by remember { mutableStateOf<PdfDocument?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var password by remember { mutableStateOf<String?>(null) }
    var locked by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        problem = null
        val client = model.repo.engine.value?.client ?: return@LaunchedEffect
        try { document = Attachments.open(context, model.repo.attachments.file(client, a), password) }
        catch (_: PdfPasswordException) { locked = true }
        catch (e: CancellationException) { ensureActive(); problem = "This PDF cannot be shown here." }
        catch (e: IOException) { problem = if (model.repo.attachments.isHere(a)) "This PDF cannot be shown here." else MailViewModel.explain(e) }
        catch (_: Exception) { problem = "This PDF cannot be shown here." }
    }
    DisposableEffect(Unit) { onDispose { document?.close() } }

    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var matches by remember { mutableStateOf<List<Match>?>(null) }
    var current by remember { mutableIntStateOf(0) }
    LaunchedEffect(query, document) {
        matches = null
        val doc = document
        if (doc == null || query.isBlank()) return@LaunchedEffect
        delay(300)
        try {
            val found = doc.searchDocument(query.trim(), 0 until doc.pageCount)
            current = 0
            matches = (0 until found.size()).flatMap { i -> found.valueAt(i).map { Match(found.keyAt(i), it.bounds) } }.filter { it.areas.isNotEmpty() }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { matches = emptyList() }
    }
    LaunchedEffect(matches, current) {
        val all = matches.orEmpty()
        viewer.setHighlights(all.flatMapIndexed { i, m -> m.areas.map { Highlight(PdfRect(m.page, it), if (i == current) 0xFFFFB84D.toInt() else 0xFFFFF09A.toInt()) } })
        all.getOrNull(current)?.let { m -> viewer.scrollToPosition(PdfPoint(m.page, m.areas[0].centerX(), m.areas[0].centerY())) }
    }
    fun step(by: Int) { matches?.size?.takeIf { it > 0 }?.let { current = Math.floorMod(current + by, it) } }
    fun stopSearching() { searching = false; query = "" }
    BackHandler { if (searching) stopSearching() else model.pdf = null }

    Column(Modifier.fillMaxSize().background(palette.background).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            BarButton(Icons.AutoMirrored.Filled.ArrowBack, if (searching) "End search" else "Back") { if (searching) stopSearching() else model.pdf = null }
            if (searching) {
                val focus = remember { FocusRequester() }
                LaunchedEffect(Unit) { focus.requestFocus() }
                Box(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                    if (query.isEmpty()) Text("Find in this PDF", color = palette.secondary, fontSize = 17.sp)
                    BasicTextField(query, { query = it }, Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = "Find in this PDF" }, singleLine = true,
                        textStyle = TextStyle(color = palette.text, fontSize = 17.sp), cursorBrush = SolidColor(palette.accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions { step(1) })
                }
                matches?.let { Text(if (it.isEmpty()) "None" else "${current + 1}/${it.size}", color = palette.secondary, fontSize = 14.sp) }
                BarButton(Icons.Default.KeyboardArrowUp, "Previous match") { step(-1) }
                BarButton(Icons.Default.KeyboardArrowDown, "Next match") { step(1) }
            } else {
                Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                    Text(a.name, color = palette.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    document?.let { Text("Page ${viewer.firstVisiblePage + 1} of ${it.pageCount}", color = palette.secondary, fontSize = 13.sp) }
                }
                if (document != null) BarButton(Icons.Outlined.Search, "Find") { searching = true }
                DownloadButton(model, a, inBar = true)
                BarButton(Icons.AutoMirrored.Outlined.OpenInNew, "Open in another app") {
                    scope.launch {
                        try { openAttachment(context, model, a) } catch (e: IOException) { model.notices.trySend(Notice(MailViewModel.explain(e))) }
                        catch (_: ActivityNotFoundException) { model.notices.trySend(Notice("No app on this phone can open this file.")) }
                    }
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().background(palette.field), Alignment.Center) {
            val doc = document
            when {
                doc != null -> PdfViewer(doc, viewer, Modifier.fillMaxSize(), onUrlLinkClicked = { openLink(context, it); true })
                problem != null -> Column(Modifier.padding(40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(problem!!, color = palette.secondary)
                    TextButton({ attempt++ }) { Text("Try again") }
                }
                !locked -> CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.5.dp)
            }
        }
    }
    if (locked) {
        var typed by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { locked = false; model.pdf = null },
            title = { Text("This PDF is locked") },
            text = {
                Column {
                    Text(if (password == null) "Enter its password to open it. MailFast does not store it." else "That password did not work.")
                    OutlinedTextField(typed, { typed = it }, Modifier.padding(top = 12.dp).fillMaxWidth(), label = { Text("Password") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                }
            },
            confirmButton = { TextButton({ password = typed; locked = false; attempt++ }, enabled = typed.isNotEmpty()) { Text("Open") } },
            dismissButton = { TextButton({ locked = false; model.pdf = null }) { Text("Cancel") } },
        )
    }
}
