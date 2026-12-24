package app.mailfast.core

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.atomic.AtomicLong

/** Keeps the store in step with the server. Only differences travel: an idle sync is one small request. */
class SyncEngine(val store: Store, val client: JmapClient, private val onChange: () -> Unit, private val onArrived: (List<Email>) -> Unit,
                 private val conversations: () -> Boolean = { true }) {
    // Everything that reads server state and writes it to the store holds this, so old answers never overwrite newer ones.
    private val lock = Mutex()
    private val requested = AtomicLong()
    private var served = 0L

    /** Calls made while a sync is running share a single follow-up run. */
    suspend fun sync() {
        val ticket = requested.incrementAndGet()
        lock.withLock {
            if (served >= ticket) return
            val upTo = requested.get()
            flushOps()
            val state = store.emailState
            val arrived = if (state == null) fullSync() else try {
                delta(state)
            } catch (e: MethodError) {
                if (e.type != "cannotCalculateChanges") throw e
                fullSync()
            }
            store.mailbox("inbox")?.let { loadStarred(it.id) }
            store.set("session", client.session?.toString())
            store.set("lastSync", System.currentTimeMillis().toString())
            served = upTo
            onChange()
            if (arrived.isNotEmpty()) onArrived(arrived)
        }
        prefetchBodies()
        val inbox = store.mailbox("inbox") ?: return
        lock.withLock { loadThreads(store.list(inbox.id, PAGE).map { it.threadId }) }
    }

    private fun mailboxGet() = MethodCall("Mailbox/get", JSONObject().put("ids", JSONObject.NULL).put("properties", JSONArray(Mailbox.PROPERTIES)), "mb")
    private fun mailboxes(r: Results) = r["mb"].objects("list").map(Mailbox::of)
    private fun emails(o: JSONObject) = o.objects("list").map(Email::of)
    private fun emailGet(args: JSONObject, id: String) = MethodCall("Email/get", args.put("properties", JSONArray(Email.PROPERTIES)), id)

    private suspend fun fullSync(): List<Email> {
        // The state is read before the query, so whatever changes in between is replayed by the next delta.
        val r = client.call(MethodCall("Email/get", JSONObject().put("ids", JSONArray()), "st"), mailboxGet())
        val state = r["st"].getString("state")
        val boxes = mailboxes(r)
        val inbox = boxes.firstOrNull { it.role == "inbox" } ?: throw MethodError("noInbox", "This account has no inbox.")
        val page = query(JSONObject().put("inMailbox", inbox.id), PAGE)
        // On a phone that already had mail, whatever is newer than all of it has arrived since.
        val newest = store.list(inbox.id, limit = 1).firstOrNull()?.receivedAt
        val arrived = if (newest == null) emptyList() else page.filter { it.isUnread && it.receivedAt > newest && store.email(it.id) == null }
        store.transaction {
            store.clearMail()
            store.mailboxes = boxes
            store.emailState = state
            page.forEach(store::merge)
            store.setWindow(inbox.id, page.lastOrNull()?.receivedAt, page.size < PAGE)
        }
        return arrived.reversed()
    }

    private suspend fun delta(start: String): List<Email> {
        val arrived = mutableListOf<Email>()
        var state = start
        do {
            val r = client.call(
                mailboxGet(),
                MethodCall("Email/changes", JSONObject().put("sinceState", state).put("maxChanges", 200), "ch"),
                emailGet(JSONObject().put("#ids", ref("ch", "Email/changes", "/created")), "new"),
                MethodCall("Email/get", JSONObject().put("#ids", ref("ch", "Email/changes", "/updated"))
                    .put("properties", JSONArray(listOf("id", "mailboxIds", "keywords"))), "upd"),
            )
            val changes = r["ch"]
            val boxes = mailboxes(r)
            val inbox = boxes.firstOrNull { it.role == "inbox" }?.id
            val created = emails(r["new"])
            val patches = r["upd"].objects("list")
            // Mail we never cached can still be moved into a folder we show, or get a star that makes its conversation a favourite.
            fun starred(p: JSONObject) = conversations() && p.optJSONObject("keywords")?.optBoolean("\$flagged") == true
            val unknown = patches.filter { p ->
                store.email(p.getString("id")) == null && (Email.mailboxesOf(p).any(store::wasOpened) || starred(p))
            }.map { it.getString("id") }
            val fetched = if (unknown.isEmpty()) emptyList() else get(unknown)
            // Before the new state is stored: if this fails, the next sync starts here again.
            loadThreads(fetched.filter { it.isStarred }.map { it.threadId })
            store.transaction {
                for (e in created) {
                    if (store.email(e.id) == null && e.isUnread && inbox in e.mailboxIds) arrived += e
                    store.merge(e)
                }
                fetched.forEach(store::merge)
                for (p in patches) store.email(p.getString("id"))?.let { store.merge(Email.patched(it, p)) }
                changes.strings("destroyed").forEach(store::remove)
                store.mailboxes = boxes
                store.emailState = changes.getString("newState")
            }
            val more = changes.optBoolean("hasMoreChanges") && changes.getString("newState") != state
            state = changes.getString("newState")
        } while (more)
        return arrived
    }

    private suspend fun flushOps() {
        while (true) {
            val batch = store.nextOps(14)
            if (batch.isEmpty()) return
            // One call per change, in order, so a later change to the same message wins.
            val r = client.call(*batch.map { MethodCall("Email/set", it.op.setArguments(it.emailId), "${it.seq}") }.toTypedArray())
            val rejected = mutableSetOf<String>()
            for (q in batch) {
                try {
                    val result = r["${q.seq}"]
                    if (listOf("notUpdated", "notDestroyed").any { result.optJSONObject(it)?.has(q.emailId) == true }) rejected += q.emailId
                } catch (e: MethodError) {
                    if (e.type in TEMPORARY) throw e
                    rejected += q.emailId
                }
                store.finishOp(q.seq)
            }
            // The server said no, so show what it really has.
            if (rejected.isNotEmpty()) {
                val truth = get(rejected.toList()).associateBy { it.id }
                store.transaction { for (id in rejected) truth[id]?.let(store::merge) ?: store.remove(id) }
            }
        }
    }

    private suspend fun get(ids: List<String>) = emails(client.call(emailGet(JSONObject().put("ids", JSONArray(ids)), "g"))["g"])

    private suspend fun query(filter: JSONObject, limit: Int, collapse: Boolean = false): List<Email> {
        val sort = JSONArray(listOf(JSONObject().put("property", "receivedAt").put("isAscending", false)))
        val r = client.call(
            MethodCall("Email/query", JSONObject().put("filter", filter).put("limit", limit).put("sort", sort).put("collapseThreads", collapse), "q"),
            emailGet(JSONObject().put("#ids", ref("q", "Email/query", "/ids")), "g"),
        )
        val byId = emails(r["g"]).associateBy { it.id }
        return r["q"].strings("ids").mapNotNull(byId::get)
    }

    // Pages, favourites, search

    /** Fills a folder the first time it is opened. From then on the normal sync keeps it current. */
    suspend fun openMailbox(id: String) = lock.withLock {
        if (!store.wasOpened(id)) loadPage(id, null)
        loadStarred(id)
    }

    suspend fun loadMore(id: String) = lock.withLock {
        val floor = store.floor(id)
        if (floor != null && !store.reachedEnd(id)) loadPage(id, floor)
    }

    private suspend fun loadPage(id: String, before: Long?) {
        val filter = JSONObject().put("inMailbox", id)
        // One second of overlap, because several messages can share a timestamp.
        if (before != null) filter.put("before", Instant.ofEpochMilli(before).truncatedTo(ChronoUnit.SECONDS).plusSeconds(1).toString())
        val page = query(filter, PAGE)
        val floor = page.lastOrNull()?.receivedAt ?: before
        store.transaction {
            page.forEach(store::merge)
            store.setWindow(id, floor, page.size < PAGE || floor == before)
        }
        onChange()
        loadThreads(page.map { it.threadId })
    }

    /**
     * Fetches the rest of these conversations, once. From then on the normal sync keeps them whole, because it hears of every new
     * message in the account.
     */
    private suspend fun loadThreads(ids: List<String>) {
        if (!conversations()) return
        for (part in ids.distinct().filterNot(store::isWhole).chunked(50)) {
            val threads = client.call(MethodCall("Thread/get", JSONObject().put("ids", JSONArray(part)), "t"))["t"].objects("list")
            val missing = threads.flatMap { it.strings("emailIds").takeLast(200) }.filter { store.email(it) == null }
            val mail = missing.chunked(100).flatMap { get(it) }
            store.transaction { mail.forEach(store::merge); part.forEach(store::setWhole) }
            if (mail.isNotEmpty()) onChange()
        }
    }

    suspend fun openThread(id: String) = lock.withLock { loadThreads(listOf(id)) }

    /**
     * Fetches a folder's starred mail once, however old. From then on the normal sync keeps it current. For conversations the star
     * may be on a message in another folder, such as a reply in Sent.
     */
    private suspend fun loadStarred(id: String) {
        val threads = conversations()
        if (store.hasStarred(id, threads)) return
        suspend fun messages() = query(JSONObject().put("inMailbox", id).put("hasKeyword", "\$flagged"), 100)
        val page = if (!threads) messages() else try {
            query(JSONObject().put("inMailbox", id).put("someInThreadHaveKeyword", "\$flagged"), 100, collapse = true)
        } catch (e: MethodError) {
            if (e.type in TEMPORARY) throw e
            messages() // a server that cannot answer this must not hold up the mail
        }
        store.transaction { page.forEach(store::merge) }
        loadThreads(page.map { it.threadId })
        store.setHasStarred(id, threads)
        onChange()
    }

    suspend fun search(text: String): List<Email> = lock.withLock {
        val hidden = store.mailboxes.filter { it.role == "trash" || it.role == "junk" }.map { it.id }
        val hits = query(JSONObject().put("text", text).put("inMailboxOtherThan", JSONArray(hidden)), 50)
        store.transaction { hits.forEach(store::merge) }
        hits.mapNotNull { store.email(it.id) }
    }

    // Bodies

    /** The newest inbox messages open instantly, and offline, because their contents are already here. */
    private suspend fun prefetchBodies() {
        val inbox = store.mailbox("inbox") ?: return
        store.missingBodies(inbox.id, PAGE).chunked(10).forEach { fetchBodies(it, 300_000) }
    }

    private suspend fun fetchBodies(ids: List<String>, maxBytes: Int) {
        val args = JSONObject().put("ids", JSONArray(ids))
            .put("properties", JSONArray(listOf("id", "htmlBody", "textBody", "attachments", "bodyValues")))
            .put("bodyProperties", JSONArray(listOf("partId", "blobId", "type", "name", "size", "cid")))
            .put("fetchHTMLBodyValues", true).put("fetchTextBodyValues", true).put("maxBodyValueBytes", maxBytes)
        for (o in client.call(MethodCall("Email/get", args, "b"))["b"].objects("list")) store.setBody(o.getString("id"), Body.fromJmap(o))
    }

    suspend fun body(id: String): Body {
        store.body(id)?.takeUnless { it.truncated }?.let { return it }
        fetchBodies(listOf(id), 0)
        return store.body(id) ?: throw MethodError("notFound", "This message no longer exists.")
    }

    /** The company logos carried by these messages, as SVG. Null where a message has no usable one. */
    suspend fun logos(ids: Collection<String>): Map<String, String?> = ids.chunked(20).flatMap { part ->
        val args = JSONObject().put("ids", JSONArray(part)).put("properties", JSONArray(listOf("id", Bimi.LOGO)))
        client.call(MethodCall("Email/get", args, "l"))["l"].objects("list").map { it.getString("id") to it.str(Bimi.LOGO)?.let(Bimi::svg) }
    }.toMap()

    private val contactsLock = Mutex()

    /** Brings the contacts up to date. Returns whether anything changed. Usually this is one tiny request. */
    suspend fun syncContacts(): Boolean = contactsLock.withLock {
        if (!client.auth.credentials.contacts) return false
        val state = client.call(MethodCall("ContactCard/get", JSONObject().put("ids", JSONArray()), "s"), contacts = true)["s"].getString("state")
        if (state == store.contactState) return false
        // Contacts rarely change, so any change fetches them all. The state was read first: later changes show up next time.
        val found = mutableListOf<Contact>()
        var position = 0
        while (true) {
            val r = client.call(
                MethodCall("ContactCard/query", JSONObject().put("position", position).put("limit", 250), "q"),
                MethodCall("ContactCard/get", JSONObject().put("#ids", ref("q", "ContactCard/query", "/ids"))
                    .put("properties", JSONArray(listOf("id", "name", "nicknames", "organizations", "emails"))), "g"),
                contacts = true,
            )
            r["g"].objects("list").flatMapTo(found, Contact::of)
            val size = r["q"].strings("ids").size
            if (size == 0) break
            position += size
        }
        store.setContacts(found, state)
        true
    }

    // Sending

    suspend fun loadIdentities() {
        val r = client.call(MethodCall("Identity/get", JSONObject().put("ids", JSONObject.NULL), "i"), submission = true)
        // Fastmail lists catch-all identities as *@domain; those cannot be used as they are.
        store.identities = r["i"].objects("list").map(Identity::of).filterNot { it.email.startsWith("*") }
    }

    suspend fun send(d: Draft, from: Identity) {
        val drafts = store.mailbox("drafts")?.id
        val sent = store.mailbox("sent")?.id
        if (drafts == null || sent == null) throw MethodError("noMailbox", "The Drafts or Sent folder is missing.")
        fun list(text: String) = JSONArray(Address.parse(text).orEmpty().map { it.json() })
        val mail = JSONObject()
            .put("mailboxIds", JSONObject().put(drafts, true))
            .put("keywords", JSONObject().put("\$draft", true).put("\$seen", true))
            .put("from", JSONArray(listOf(Address(from.name, from.email).json())))
            .put("to", list(d.to)).put("cc", list(d.cc)).put("bcc", list(d.bcc)).put("subject", d.subject)
            .put("textBody", JSONArray(listOf(JSONObject().put("partId", "t").put("type", "text/plain"))))
            .put("bodyValues", JSONObject().put("t", JSONObject().put("value", d.text)))
        if (d.inReplyTo.isNotEmpty()) mail.put("inReplyTo", JSONArray(d.inReplyTo))
        if (d.references.isNotEmpty()) mail.put("references", JSONArray(d.references))
        if (d.attachments.isNotEmpty()) mail.put("attachments", JSONArray(d.attachments.map {
            JSONObject().put("blobId", it.blobId).put("type", it.type).put("name", it.name).put("disposition", "attachment")
        }))
        val whenSent = JSONObject().put("mailboxIds/$drafts", JSONObject.NULL).put("mailboxIds/$sent", true).put("keywords/\$draft", JSONObject.NULL)
        val r = client.call(
            MethodCall("Email/set", JSONObject().put("create", JSONObject().put("draft", mail)), "e"),
            MethodCall("EmailSubmission/set", JSONObject()
                .put("create", JSONObject().put("s", JSONObject().put("emailId", "#draft").put("identityId", from.id)))
                .put("onSuccessUpdateEmail", JSONObject().put("#s", whenSent)), "s"),
            submission = true,
        )
        fun refuseIfFailed(o: JSONObject, key: String) = o.optJSONObject("notCreated")?.optJSONObject(key)?.let {
            throw MethodError(it.optString("type"), it.str("description"))
        }
        refuseIfFailed(r["e"], "draft")
        try {
            refuseIfFailed(r["s"], "s")
        } catch (e: MethodError) {
            // Not sent: remove the copy left in Drafts, since the compose screen still has the text.
            r["e"].optJSONObject("created")?.optJSONObject("draft")?.str("id")?.let { id ->
                runCatching { client.call(MethodCall("Email/set", JSONObject().put("destroy", JSONArray(listOf(id))), "d")) }
            }
            throw e
        }
    }

    companion object {
        const val PAGE = 50
        private val TEMPORARY = setOf("serverUnavailable", "serverFail", "serverPartialFail", "rateLimit", "missingResult", "requestTooLarge")
    }
}
