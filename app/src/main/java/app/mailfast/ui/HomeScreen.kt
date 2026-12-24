package app.mailfast.ui

import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.Lifecycle
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.toggleable
import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animate
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.mailfast.MailViewModel
import app.mailfast.R
import app.mailfast.core.Conversation
import app.mailfast.core.Email
import app.mailfast.core.Mailbox
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(model: MailViewModel) {
    var chosen by remember { mutableStateOf(emptySet<String>()) }
    val editing = chosen.isNotEmpty()
    var folders by remember { mutableStateOf(false) }
    var movePicker by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<List<Email>?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val context = LocalContext.current
    val list = rememberLazyListState()
    val inSearch = model.query.isNotEmpty()
    val shown = if (inSearch) model.results else model.rows
    val rejected by model.repo.signInExpired.collectAsState()
    val inTrash = model.mailbox?.role == "trash" && !inSearch
    val outgoing = !inSearch && (model.mailbox?.role == "sent" || model.mailbox?.role == "drafts")

    fun stopEditing() { chosen = emptySet() }
    /** To the top of the inbox, from wherever this is. */
    fun home() {
        focus.clearFocus()
        val inbox = model.box("inbox")
        if (inbox != null && inbox.id != model.mailbox?.id) { model.select(inbox); return } // a new folder starts at its top
        if (inSearch) { model.setSearch(""); return }
        scope.launch {
            if (list.firstVisibleItemIndex > 12) list.scrollToItem(12) // a long way back would take too long to watch
            list.animateScrollToItem(0)
        }
    }
    fun delete(mail: List<Email>) { if (inTrash) confirmDelete = mail else model.trash(mail) }

    // With the keyboard open, "back" only closes it, so the results can be read.
    BackHandler(inSearch && !WindowInsets.isImeVisible) { model.setSearch(""); focus.clearFocus() }
    BackHandler(!inSearch && !editing && model.mailbox != null && model.mailbox?.role != "inbox") { model.box("inbox")?.let(model::select) }
    BackHandler(editing) { stopEditing() }
    LaunchedEffect(model.mailbox?.id, inSearch) { list.scrollToItem(0) }

    // New mail appears above. Stay at the top if that is where the reader is.
    val newest = shown.firstOrNull()?.id
    LaunchedEffect(newest) { if (list.firstVisibleItemIndex <= 2 && !list.isScrollInProgress) list.scrollToItem(0) }
    val nearEnd by remember { derivedStateOf { (list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) > list.layoutInfo.totalItemsCount - 15 } }
    LaunchedEffect(nearEnd, model.loadedTo) { if (nearEnd && !inSearch) model.loadMore() }

    val row: @Composable LazyItemScope.(Conversation) -> Unit = { c ->
        SwipeRow(
            enabled = !editing, unread = c.isUnread, inArchive = model.mailbox?.role == "archive" || inTrash,
            onRead = { model.toggleRead(listOf(c)) },
            onArchive = { if (inTrash) delete(c.mail) else if (model.mailbox?.role == "archive") model.trash(c.mail) else model.archive(c.mail) },
            modifier = Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null),
        ) {
            EmailRow(c, c.mail.flatMap { it.labels(model.mailboxes, model.mailbox?.id.takeIf { !inSearch }) }.distinctBy { it.id }, outgoing, editing, c.id in chosen,
                onClick = {
                    if (editing) chosen = if (c.id in chosen) chosen - c.id else chosen + c.id
                    else { focus.clearFocus(); model.open(c.id) }
                },
                onLongClick = { chosen = chosen + c.id })
        }
    }

    Scaffold(
        containerColor = palette.background,
        topBar = {
            Column(Modifier.background(palette.background).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
                Header(model, chosen.size, ::home, ::stopEditing) { folders = true }
                SearchField(model.query, model::setSearch, model.searching)
                if (rejected) Text(
                    "Your Fastmail sign-in has ended. Tap to sign in again.", color = palette.red, fontSize = 14.sp,
                    modifier = Modifier.fillMaxWidth().clickable { model.signIn { openSignInPage(context, model, it) } }.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        },
        bottomBar = {
            if (editing) EditBar(shown.filter { it.id in chosen }, model, { movePicker = true }, ::delete, ::stopEditing)
        },
        floatingActionButton = {
            if (!editing) FloatingActionButton({ model.compose() }, containerColor = palette.accent, contentColor = Color.White, shape = CircleShape) {
                Icon(Icons.Outlined.Edit, "Write a message")
            }
        },
    ) { padding ->
        PullToRefreshBox(refreshing, { scope.launch { refreshing = true; model.refresh(); refreshing = false } }, Modifier.padding(top = padding.calculateTopPadding()).fillMaxSize()) {
            // The list runs on behind the gesture bar.
            LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(bottom = padding.calculateBottomPadding() + 88.dp)) {
                val top = if (inSearch) 0 else model.favourites
                if (top > 0) item("favourites") { GroupTitle("Favourites") }
                items(shown.take(top), key = { it.id }) { row(it) }
                if (top in 1..<shown.size) item("rest") { GroupTitle("Everything else") }
                items(shown.drop(top), key = { it.id }) { row(it) }
                if (shown.isEmpty()) item {
                    Box(Modifier.fillParentMaxHeight(0.8f).fillMaxWidth(), Alignment.Center) {
                        if (model.opening) CircularProgressIndicator()
                        else Text(when {
                            inSearch && model.searching -> "Searching…"
                            inSearch -> "No results"
                            else -> "No mail here"
                        }, color = palette.secondary)
                    }
                }
            }
        }
    }

    if (folders) FolderSheet(model.mailboxes, model.mailbox?.id, "Folders", { folders = false }) { stopEditing(); model.select(it) }
    if (movePicker) FolderSheet(model.mailboxes, model.mailbox?.id, "Move to", { movePicker = false }) { box ->
        model.move(shown.filter { it.id in chosen }.flatMap { it.mail }, box); stopEditing()
    }
    confirmDelete?.let { mail ->
        ConfirmDelete(mail.size, { confirmDelete = null }) { model.destroy(mail); stopEditing() }
    }
}

@Composable
fun ConfirmDelete(count: Int, dismiss: () -> Unit, delete: () -> Unit) = AlertDialog(
    onDismissRequest = dismiss,
    title = { Text(if (count == 1) "Delete this message?" else "Delete $count messages?") },
    text = { Text("This removes it from Fastmail for good. It cannot be undone.") },
    confirmButton = { TextButton({ dismiss(); delete() }) { Text("Delete", color = palette.red) } },
    dismissButton = { TextButton(dismiss) { Text("Cancel") } },
)

@Composable
private fun Header(model: MailViewModel, count: Int, onHome: () -> Unit, onDone: () -> Unit, onTitle: () -> Unit) {
    val editing = count > 0
    Box(Modifier.fillMaxWidth().height(56.dp)) {
        if (editing) TextButton(onDone, Modifier.align(Alignment.CenterStart).padding(start = 4.dp)) {
            Text("Done", color = palette.accent, fontSize = 17.sp, fontWeight = FontWeight.Normal)
        } else IconButton(onHome, Modifier.align(Alignment.CenterStart).padding(start = 8.dp)) {
            Icon(painterResource(R.drawable.ic_home), "Top of the inbox", Modifier.size(26.dp), Color.Unspecified)
        }
        Row(
            Modifier.align(Alignment.Center).clip(RoundedCornerShape(12.dp)).clickable(enabled = !editing, onClickLabel = "Choose folder", onClick = onTitle)
                .padding(horizontal = 12.dp, vertical = 8.dp).widthIn(max = 220.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(if (editing) "$count selected" else model.mailbox?.name ?: "Inbox", Modifier.weight(1f, false).semantics { heading() },
                color = palette.text, fontSize = 21.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!editing) Icon(Icons.Default.KeyboardArrowDown, null, Modifier.padding(start = 4.dp).size(22.dp), palette.accent)
        }
        if (!editing) IconButton({ model.showSettings = true }, Modifier.align(Alignment.CenterEnd).padding(end = 8.dp)) {
            Icon(Icons.Outlined.Settings, "Settings", tint = palette.accent)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SearchField(text: String, onChange: (String) -> Unit, busy: Boolean) {
    // Android brings the keyboard back for a field that still has the focus. So the field gives it up when the keyboard closes or the app is left.
    val focus = LocalFocusManager.current
    var focused by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { if (focused) focus.clearFocus() }
    val keyboard = WindowInsets.isImeVisible
    var wasOpen by remember { mutableStateOf(false) }
    LaunchedEffect(keyboard) { if (wasOpen && !keyboard && focused) focus.clearFocus(); wasOpen = keyboard }
    BasicTextField(
        text, onChange, Modifier.onFocusChanged { focused = it.isFocused }.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp), singleLine = true,
        textStyle = TextStyle(color = palette.text, fontSize = 17.sp), cursorBrush = SolidColor(palette.accent),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        decorationBox = { field ->
            Row(Modifier.background(palette.field, RoundedCornerShape(11.dp)).height(42.dp).padding(start = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Search, null, Modifier.size(21.dp), palette.secondary)
                Box(Modifier.weight(1f).padding(start = 8.dp)) {
                    if (text.isEmpty()) Text("Search for emails and files", color = palette.secondary, fontSize = 17.sp, maxLines = 1)
                    field()
                }
                if (busy) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = palette.faint)
                if (text.isNotEmpty()) IconButton({ onChange("") }) { Icon(Icons.Default.Cancel, "Clear search", Modifier.size(19.dp), palette.faint) }
            }
        },
    )
}

@Composable
private fun GroupTitle(title: String) = Text(
    title, Modifier.fillMaxWidth().background(palette.background).padding(start = 16.dp, top = 12.dp, bottom = 2.dp).semantics { heading() },
    palette.secondary, fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold,
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EmailRow(c: Conversation, labels: List<Mailbox>, outgoing: Boolean, editing: Boolean, chosen: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    val p = palette
    val e = c.newest
    val person = if (outgoing) e.to.firstOrNull() ?: e.sender else e.sender
    val who = if (outgoing && e.to.isNotEmpty()) "To: " + e.to.joinToString { it.display } else c.mail.map { it.sender.first }.distinct().let { all -> if (all.size == 1) e.sender.display else all.joinToString() }
    val bar = senderColor(person)
    val ink = if (c.isUnread) p.text else p.read
    val weight = if (c.isUnread) FontWeight.SemiBold else FontWeight.Normal
    Row(
        Modifier.fillMaxWidth().background(p.background).padding(horizontal = 8.dp).clip(RoundedCornerShape(12.dp)).background(if (chosen) p.field else p.background)
            .combinedClickable(onLongClickLabel = "Select", onLongClick = onLongClick, onClick = onClick)
            .semantics { if (editing) selected = chosen; if (c.isUnread) stateDescription = "Unread" }
            .padding(horizontal = 8.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (editing) Icon(if (chosen) Icons.Default.CheckBox else Icons.Default.CheckBoxOutlineBlank, null, Modifier.padding(end = 12.dp).size(24.dp), if (chosen) p.accent else p.faint)
        Column(Modifier.weight(1f).drawBehind { drawRoundRect(bar, size = Size(3.5.dp.toPx(), size.height), cornerRadius = CornerRadius(1.75.dp.toPx())) }.padding(start = 13.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(person, 24.dp, brand = if (outgoing) null else e.brand, site = if (outgoing) null else e.site)
                Row(Modifier.weight(1f).padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(who, Modifier.weight(1f, false), color = ink, fontSize = 16.sp, lineHeight = 21.sp, fontWeight = weight, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (c.size > 1) Text("${c.size}", Modifier.semantics { contentDescription = "${c.size} messages" }, p.secondary, fontSize = 13.sp, lineHeight = 18.sp)
                    if (e.isMuted) Icon(Icons.AutoMirrored.Filled.VolumeOff, "Muted", Modifier.size(15.dp), p.faint)
                    if (e.isAnswered) Icon(Icons.AutoMirrored.Filled.Reply, "Answered", Modifier.size(16.dp), p.faint)
                }
                if (c.mail.any { it.hasAttachment }) Icon(Icons.Default.AttachFile, "Has attachment", Modifier.padding(start = 6.dp).size(16.dp), p.faint)
                if (c.isUnread) Box(Modifier.padding(start = 8.dp).size(9.dp).background(p.accent, CircleShape))
                Text(shortDate(e.receivedAt), Modifier.padding(start = 7.dp), color = if (c.isUnread) p.text else p.secondary, fontSize = 14.sp, lineHeight = 18.sp, maxLines = 1)
            }
            Row(Modifier.padding(top = 1.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(e.displaySubject, Modifier.weight(1f), color = ink, fontSize = 15.5.sp, lineHeight = 20.sp, fontWeight = weight, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (c.isStarred) Icon(Icons.Default.Star, "Starred", Modifier.padding(start = 6.dp).size(17.dp), p.star)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(e.preview.ifEmpty { " " }, Modifier.weight(1f), color = p.secondary, fontSize = 15.sp, lineHeight = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                labels.take(2).forEach { LabelChip(it) }
                if (labels.size > 2) Text("+${labels.size - 2}", Modifier.semantics { contentDescription = "and ${labels.size - 2} more" }, p.secondary, fontSize = 12.sp, lineHeight = 17.sp)
            }
        }
    }
}

@Composable
internal fun shortDate(millis: Long): String {
    val context = LocalContext.current
    val time = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault())
    val today = LocalDate.now()
    val day = time.toLocalDate()
    return when {
        day == today -> DateFormat.getTimeFormat(context).format(java.util.Date(millis))
        day > today.minusDays(7) -> time.format(DateTimeFormatter.ofPattern("EEE"))
        day.year == today.year -> time.format(DateTimeFormatter.ofPattern("d MMM"))
        else -> time.format(DateTimeFormatter.ofPattern("d MMM yy"))
    }
}

/** Swipe right to change read state, left to archive. */
@Composable
private fun SwipeRow(
    enabled: Boolean, unread: Boolean, inArchive: Boolean, onRead: () -> Unit, onArchive: () -> Unit, modifier: Modifier, content: @Composable () -> Unit,
) {
    var offset by remember { mutableFloatStateOf(0f) }
    var width by remember { mutableIntStateOf(1) }
    val haptic = LocalHapticFeedback.current
    val far = abs(offset) > width * 0.3f
    LaunchedEffect(far) { if (far) haptic.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate) }
    val readLabel = if (unread) "Mark as read" else "Mark as unread"
    val leftLabel = if (inArchive) "Delete" else "Archive"
    Box(modifier.onSizeChanged { width = it.width }.semantics {
        customActions = listOf(CustomAccessibilityAction(readLabel) { onRead(); true }, CustomAccessibilityAction(leftLabel) { onArchive(); true })
    }) {
        if (offset != 0f) {
            val right = offset > 0
            val color = if (right) palette.accent else if (inArchive) palette.red else palette.green
            Box(Modifier.matchParentSize().background(if (far) color else color.copy(alpha = 0.55f)).padding(horizontal = 26.dp), if (right) Alignment.CenterStart else Alignment.CenterEnd) {
                Icon(if (right) (if (unread) Icons.Outlined.Drafts else Icons.Outlined.MarkEmailUnread) else if (inArchive) Icons.Outlined.Delete else Icons.Outlined.Archive, null, tint = Color.White)
            }
        }
        Box(Modifier.graphicsLayer { translationX = offset }.draggable(
            rememberDraggableState { d -> offset += d }, Orientation.Horizontal, enabled,
            onDragStopped = {
                val x = offset
                suspend fun glide(to: Float) = animate(offset, to) { v, _ -> offset = v }
                if (abs(x) > width * 0.3f) if (x > 0) onRead() else {
                    if (!inArchive) glide(-width.toFloat())
                    onArchive()
                }
                glide(0f)
            },
        )) { content() }
    }
}

@Composable
private fun EditBar(rows: List<Conversation>, model: MailViewModel, onMove: () -> Unit, onDelete: (List<Email>) -> Unit, done: () -> Unit) {
    val mail = rows.flatMap { it.mail }
    val any = mail.isNotEmpty()
    val unread = mail.any { it.isUnread }
    val star = rows.any { !it.isStarred }
    Column(Modifier.background(palette.background)) {
        HorizontalDivider(thickness = 0.7.dp, color = palette.line)
        Row(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars).height(60.dp), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
            val tint = if (any) palette.accent else palette.faint
            @Composable fun action(icon: ImageVector, label: String, run: () -> Unit) = IconButton(run, enabled = any) { Icon(icon, label, tint = tint) }
            action(if (unread || !any) Icons.Outlined.Drafts else Icons.Outlined.MarkEmailUnread, if (unread) "Mark as read" else "Mark as unread") { model.toggleRead(rows); done() }
            action(if (star || !any) Icons.Outlined.StarOutline else Icons.Default.Star, if (star) "Star" else "Remove star") { model.star(rows, star); done() }
            action(Icons.Outlined.Archive, "Archive") { model.archive(mail); done() }
            action(Icons.AutoMirrored.Outlined.DriveFileMove, "Move", onMove)
            action(Icons.Outlined.Delete, "Delete") { onDelete(mail); if (model.mailbox?.role != "trash") done() }
        }
    }
}

fun folderIcon(box: Mailbox): ImageVector = when (box.role) {
    "inbox" -> Icons.Outlined.Inbox
    "drafts" -> Icons.Outlined.EditNote
    "sent" -> Icons.AutoMirrored.Outlined.Send
    "archive" -> Icons.Outlined.Archive
    "junk" -> Icons.Outlined.Report
    "trash" -> Icons.Outlined.Delete
    else -> Icons.Outlined.Folder
}

/** Folders in tree order, each with its depth. The inbox and other special folders come first. */
fun folderTree(all: List<Mailbox>): List<Pair<Mailbox, Int>> {
    val ids = all.map { it.id }.toSet()
    val order = listOf("inbox", "drafts", "sent", "archive", "junk", "trash")
    fun rank(b: Mailbox) = order.indexOf(b.role).let { if (it < 0) order.size else it }
    fun level(parent: String?, depth: Int): List<Pair<Mailbox, Int>> = all.filter { (it.parentId?.takeIf(ids::contains)) == parent }
        .sortedWith(compareBy(::rank, { it.sortOrder }, { it.name.lowercase() })).flatMap { listOf(it to depth) + level(it.id, depth + 1) }
    return level(null, 0)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FolderSheet(boxes: List<Mailbox>, current: String?, title: String, dismiss: () -> Unit, pick: (Mailbox) -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    ModalBottomSheet(dismiss, sheetState = state, containerColor = palette.background) {
        Text(title, Modifier.padding(start = 20.dp, bottom = 8.dp).semantics { heading() }, palette.text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        LazyColumn {
            items(folderTree(boxes), key = { it.first.id }) { (box, depth) ->
                val on = box.id == current
                Row(
                    Modifier.fillMaxWidth().clickable { scope.launch { state.hide(); dismiss() }; pick(box) }.semantics { selected = on }
                        .padding(start = (20 + depth * 22).dp, end = 20.dp).height(50.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(folderIcon(box), null, Modifier.size(23.dp), palette.accent)
                    Text(box.name, Modifier.weight(1f).padding(horizontal = 14.dp), if (on) palette.accent else palette.text, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal)
                    if (box.unread > 0) Text("${box.unread}", color = palette.secondary, fontSize = 15.sp)
                }
            }
        }
    }
}

/** Stays open, because a message can have several labels. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LabelSheet(labels: List<Mailbox>, chosen: Set<String>, dismiss: () -> Unit, change: (Mailbox, Boolean) -> Unit) {
    ModalBottomSheet(dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = palette.background) {
        Text("Labels", Modifier.padding(start = 20.dp, bottom = 8.dp).semantics { heading() }, palette.text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        if (labels.isEmpty()) Text("There are no labels yet. You can create them in Fastmail.", Modifier.padding(start = 20.dp, end = 20.dp, bottom = 24.dp), palette.secondary, fontSize = 16.sp)
        LazyColumn {
            items(folderTree(labels), key = { it.first.id }) { (label, depth) ->
                val on = label.id in chosen
                Row(
                    Modifier.fillMaxWidth().toggleable(on, role = Role.Checkbox) { change(label, it) }.padding(start = (20 + depth * 22).dp, end = 20.dp).height(50.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.AutoMirrored.Filled.Label, null, Modifier.size(23.dp), labelColor(label))
                    Text(label.name, Modifier.weight(1f).padding(horizontal = 14.dp), palette.text, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Checkbox(on, null)
                }
            }
        }
    }
}
