package app.mailfast

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.mailfast.core.Address
import app.mailfast.core.Attachment
import app.mailfast.core.Draft
import app.mailfast.core.Email
import app.mailfast.core.Identity
import app.mailfast.core.MailOp
import app.mailfast.core.Mailbox
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.ConnectException
import java.net.UnknownHostException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** An open message and those around it. The order stays as it was, so new mail never moves the page being read. */
class Reading(ids: List<String>, val start: Int, val inSearch: Boolean) {
    var ids by mutableStateOf(ids)
        private set

    /** Adds what [list] now holds below the last message. */
    fun extend(list: List<String>) {
        val at = list.indexOf(ids.last())
        if (at < 0) return
        val known = ids.toHashSet()
        val more = list.drop(at + 1).filterNot { it in known }
        if (more.isNotEmpty()) ids = ids + more
    }

    companion object {
        fun of(id: String, list: List<String>, inSearch: Boolean): Reading {
            val at = list.indexOf(id)
            return if (at < 0) Reading(listOf(id), 0, inSearch) else Reading(list, at, inSearch)
        }
    }
}

class Notice(val text: String, val undo: (() -> Unit)? = null)

class MailViewModel(app: Application) : AndroidViewModel(app) {
    val repo = (app as App).repo
    private val store = repo.store

    var mailboxes by mutableStateOf(store.mailboxes)
        private set
    private val selected = MutableStateFlow(store.mailbox("inbox")?.id)
    var mailbox by mutableStateOf(store.mailbox("inbox"))
        private set

    // Read right here, before the first frame, so the app opens with mail on screen.
    var emails by mutableStateOf(emptyList<Email>())
        private set

    /** How many of [emails], from the top, are favourites. */
    var favourites by mutableStateOf(0)
        private set
    var opening by mutableStateOf(false)
        private set
    var loadingMore by mutableStateOf(false)
        private set

    var query by mutableStateOf("")
        private set
    var results by mutableStateOf(emptyList<Email>())
        private set
    var searching by mutableStateOf(false)
        private set
    private var searchJob: Job? = null

    var reading by mutableStateOf<Reading?>(null)
        private set
    var showSettings by mutableStateOf(false)
    var draft by mutableStateOf(store.draft)
        private set
    var identities by mutableStateOf(store.identities)
        private set
    var sending by mutableStateOf(false)
        private set
    private var draftJob: Job? = null

    /** The draft as it was opened. Null for one restored after the app was closed, which must never be dropped silently. */
    var untouched: Draft? = null
        private set

    val notices = Channel<Notice>(Channel.CONFLATED)

    init {
        mailbox?.let { show(read(it, limit = 30)) }
        viewModelScope.launch {
            combine(selected, repo.version) { box, _ -> box }.collect(::reload)
        }
    }

    private fun read(box: Mailbox, limit: Int = -1): Pair<List<Email>, Int> {
        val top = if (repo.favouritesFirst && box.role != "trash" && box.role != "junk") store.starred(box.id) else emptyList()
        val ids = top.mapTo(HashSet()) { it.id }
        return top + store.list(box.id, limit).filterNot { it.id in ids } to top.size
    }

    private fun show(list: Pair<List<Email>, Int>) { emails = list.first; favourites = list.second }

    private suspend fun reload(id: String?) {
        val boxes = withContext(Dispatchers.IO) { store.mailboxes }
        val current = boxes.firstOrNull { it.id == id } ?: boxes.firstOrNull { it.role == "inbox" }
        val list = withContext(Dispatchers.IO) { current?.let { read(it) } ?: (emptyList<Email>() to 0) }
        val found = withContext(Dispatchers.IO) { results.mapNotNull { store.email(it.id) } }
        mailboxes = boxes
        mailbox = current
        show(list)
        if (query.isNotEmpty()) results = found
        reading?.let { r -> r.extend((if (r.inSearch) results else emails).map { it.id }) }
        if (selected.value == null) selected.value = current?.id
    }

    private fun quietly(work: suspend () -> Unit) = viewModelScope.launch {
        try { work() } catch (e: CancellationException) { throw e } catch (_: IOException) { /* offline: the cache stays on screen */ }
    }

    fun select(box: Mailbox) {
        setSearch("")
        show(read(box, limit = 30))
        mailbox = box
        selected.value = box.id
        quietly {
            opening = emails.isEmpty() && !store.wasOpened(box.id)
            try { repo.engine.value?.openMailbox(box.id) } finally { opening = false }
            repo.prepareAvatars()
        }
    }

    fun loadMore() {
        val id = selected.value ?: return
        if (loadingMore || store.reachedEnd(id)) return
        loadingMore = true
        quietly { try { repo.engine.value?.loadMore(id) } finally { loadingMore = false }; repo.prepareAvatars() }
    }

    suspend fun refresh() {
        try { repo.sync() } catch (e: IOException) { notices.trySend(Notice(explain(e))) }
    }

    fun setSearch(text: String) {
        query = text
        searchJob?.cancel()
        searching = false
        if (text.isBlank()) { results = emptyList(); return }
        searchJob = quietly {
            results = withContext(Dispatchers.IO) { store.search(text) }
            if (text.length < 2) return@quietly
            searching = true
            try {
                delay(300)
                repo.engine.value?.let { results = it.search(text) }
                searching = false
                repo.prepareAvatars()
            } finally { if (query == text) searching = false }
        }
    }

    // Messages

    fun open(id: String) {
        val inSearch = query.isNotEmpty()
        reading = Reading.of(id, (if (inSearch) results else emails).map { it.id }, inSearch)
        read(id)
    }

    /** The person turned to another message. */
    fun turnedTo(r: Reading, page: Int) {
        if (reading !== r) return // already closing
        read(r.ids[page])
        if (page >= r.ids.size - 5 && !r.inSearch) loadMore()
    }

    private fun read(id: String) {
        store.email(id)?.takeIf { it.isUnread }?.let { mark(listOf(it), "\$seen", true) }
    }

    /** The attached PDF on screen. */
    var pdf by mutableStateOf<Attachment?>(null)

    fun close() { reading = null; pdf = null }

    fun openFromOutside(id: String) {
        showSettings = false
        pdf = null
        if (store.email(id) != null) open(id)
    }

    private fun perform(op: MailOp, mail: List<Email>) = viewModelScope.launch(Dispatchers.IO) { repo.perform(op, mail.map { it.id }) }

    fun mark(mail: List<Email>, keyword: String, on: Boolean) { perform(MailOp.Keyword(keyword, on), mail) }

    fun move(mail: List<Email>, to: Mailbox) {
        val from = mailbox?.id
        // Take out of the folder on screen only, so messages keep any other labels they have.
        val op = if (from != null && to.role != "trash" && to.role != "junk" && mail.all { from in it.mailboxIds }) MailOp.Move(from, to.id)
        else MailOp.SetMailboxes(setOf(to.id))
        perform(op, mail)
        val what = if (mail.size == 1) "Moved" else "${mail.size} messages moved"
        notices.trySend(Notice("$what to ${to.name}") {
            viewModelScope.launch(Dispatchers.IO) {
                mail.groupBy { it.mailboxIds }.forEach { (boxes, group) -> repo.perform(MailOp.SetMailboxes(boxes), group.map { it.id }) }
            }
        })
    }

    /** Folders with a job of their own, like Inbox or Trash, are not labels. */
    val labels get() = mailboxes.filter { it.role == null }
    fun label(e: Email, label: Mailbox, on: Boolean) { viewModelScope.launch(Dispatchers.IO) { repo.label(e.id, label.id, on) } }

    fun box(role: String) = mailboxes.firstOrNull { it.role == role }
    fun archive(mail: List<Email>) = box("archive")?.let { move(mail, it) } ?: notices.trySend(Notice("This account has no Archive folder."))
    fun trash(mail: List<Email>) = box("trash")?.let { move(mail, it) } ?: notices.trySend(Notice("This account has no Trash folder."))
    fun destroy(mail: List<Email>) { perform(MailOp.Destroy, mail) }

    // Writing

    /** Files on their way to Fastmail for the message being written. */
    var uploading by mutableStateOf(0)
        private set
    private var uploads = Job()

    fun attach(files: List<Uri>) {
        val mine = uploads
        for (uri in files) viewModelScope.launch(mine) {
            uploading++
            try {
                val a = repo.engine.value?.let { upload(getApplication(), it.client, uri) } ?: return@launch
                draft?.let { edit(it.copy(attachments = it.attachments + a)) }
            } catch (e: IOException) { notices.trySend(Notice("Could not attach the file. ${explain(e)}")) } finally { uploading-- }
        }
    }

    /** A share that arrived while another message was being written. The person decides what happens to it. */
    var waiting by mutableStateOf<Shared?>(null)

    fun receive(s: Shared) {
        if (s.isEmpty) { notices.trySend(Notice("There was nothing in this that can be sent.")); return }
        if (sending || (draft != null && draft != Draft())) waiting = s else start(s)
    }

    fun start(s: Shared) {
        edit(null)
        compose(s.draft)
        attach(s.files)
    }

    fun add(s: Shared) {
        edit(s.addTo(draft ?: Draft()))
        attach(s.files)
    }

    fun edit(d: Draft?) {
        // What is still on its way belongs to the old message and must not land in the next one.
        if (d == null) { uploads.cancel(); uploads = Job() }
        draft = d
        draftJob?.cancel()
        draftJob = viewModelScope.launch(Dispatchers.IO) {
            if (d != null) delay(400)
            store.draft = d
        }
    }

    fun compose(d: Draft = Draft()) {
        untouched = d
        edit(d)
        quietly { repo.engine.value?.loadIdentities(); identities = store.identities }
    }

    fun reply(e: Email, all: Boolean) {
        val own = identities.map { it.email.lowercase() }.toSet() + repo.username.lowercase()
        val received = e.to + e.cc
        val mine = identities.firstOrNull { i -> received.any { it.email.equals(i.email, true) } }
        val fromMe = e.sender.email.lowercase() in own
        val to = if (fromMe) e.to else e.replyTo.ifEmpty { e.from }
        val taken = own + to.map { it.email.lowercase() }
        val cc = if (all) (if (fromMe) e.cc else received).filter { it.email.lowercase() !in taken } else emptyList()
        val date = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .format(Instant.ofEpochMilli(e.receivedAt).atZone(ZoneId.systemDefault()))
        val quote = store.body(e.id)?.text.orEmpty().trimEnd().lines().joinToString("\n") { if (it.startsWith(">")) ">$it" else "> $it" }
        compose(Draft(
            to = to.joinToString(", ") { it.formatted }, cc = cc.joinToString(", ") { it.formatted },
            subject = prefixed("Re:", e.subject), text = "\n\nOn $date, ${e.sender.display} wrote:\n$quote", identityId = mine?.id,
            inReplyTo = e.messageId, references = e.references + e.messageId, answers = e.id,
        ))
    }

    fun forward(e: Email) {
        val body = store.body(e.id)
        compose(Draft(
            subject = prefixed("Fwd:", e.subject), attachments = body?.listed.orEmpty(),
            text = "\n\n----- Forwarded message -----\nFrom: ${e.sender.formatted}\nTo: ${e.to.joinToString(", ") { it.formatted }}\n" +
                "Subject: ${e.subject}\n\n${body?.text.orEmpty()}",
        ))
    }

    private fun prefixed(prefix: String, subject: String) = if (subject.startsWith(prefix, ignoreCase = true)) subject else "$prefix $subject"

    fun identityFor(d: Draft): Identity? = identities.firstOrNull { it.id == d.identityId }
        ?: identities.firstOrNull { it.email.equals(repo.username, true) } ?: identities.firstOrNull()

    fun send() {
        val d = draft ?: return
        if (sending) return
        val problem = when {
            listOf(d.to, d.cc, d.bcc).any { Address.parse(it) == null } -> "One of the addresses is not valid."
            listOf(d.to, d.cc, d.bcc).all { Address.parse(it).isNullOrEmpty() } -> "Add at least one recipient."
            else -> null
        }
        if (problem != null) { notices.trySend(Notice(problem)); return }
        sending = true
        viewModelScope.launch {
            try {
                val engine = repo.engine.value ?: return@launch
                if (identities.isEmpty()) { engine.loadIdentities(); identities = store.identities }
                val from = identityFor(d)
                if (from == null) { notices.trySend(Notice("This account has no address to send from.")); return@launch }
                engine.send(d, from)
                edit(null)
                notices.trySend(Notice("Sent"))
                waiting?.let { waiting = null; start(it) } // the way is free now
                d.answers?.let { id -> withContext(Dispatchers.IO) { repo.perform(MailOp.Keyword("\$answered", true), listOf(id)) } }
                repo.syncSoon()
            } catch (e: IOException) {
                val reached = e is UnknownHostException || e is ConnectException ||
                    e is app.mailfast.core.MethodError || e is app.mailfast.core.HttpError || e is app.mailfast.core.Unauthorized
                notices.trySend(Notice(if (reached) "Not sent. ${explain(e)}" else "Could not confirm that this was sent. Check the Sent folder before you try again."))
            } finally { sending = false }
        }
    }

    // Signing in

    var signingIn by mutableStateOf(false)
        private set
    var signInProblem by mutableStateOf<String?>(null)
        private set

    private fun signInStep(work: suspend () -> Unit) {
        if (signingIn) return
        signingIn = true
        signInProblem = null
        viewModelScope.launch {
            try { withContext(Dispatchers.IO) { work() } } catch (e: IOException) {
                signInProblem = explain(e)
                if (repo.engine.value != null) notices.trySend(Notice(explain(e)))
            } finally { signingIn = false }
        }
    }

    fun signIn(server: String = repo.server, openPage: (String) -> Unit) = signInStep {
        val page = repo.beginSignIn(server)
        withContext(Dispatchers.Main) { openPage(page) }
    }

    fun finishSignIn(answer: Uri) = signInStep { repo.finishSignIn(answer); identities = store.identities }

    fun signedOut() {
        reading = null; pdf = null; showSettings = false; uploads.cancel(); uploads = Job(); waiting = null; draft = null; query = ""; results = emptyList(); emails = emptyList(); mailbox = null
        identities = emptyList(); favourites = 0; selected.value = null
    }

    companion object {
        fun explain(e: Exception) = when (e) {
            is UnknownHostException, is ConnectException -> "You appear to be offline."
            is java.io.InterruptedIOException -> "The mail server took too long to answer."
            else -> e.message ?: "Something went wrong."
        }
    }
}
