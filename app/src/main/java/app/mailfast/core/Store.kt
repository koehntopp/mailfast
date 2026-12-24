package app.mailfast.core

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject

/** The on-disk mail cache. The screens only ever read from here, never from the network. */
class Store(context: Context, name: String? = "mail.db") : SQLiteOpenHelper(context, name, null, 5) {
    init { setWriteAheadLoggingEnabled(name != null) }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE kv(key TEXT PRIMARY KEY, value TEXT) WITHOUT ROWID")
        db.execSQL("CREATE TABLE email(id TEXT PRIMARY KEY, received INTEGER, json TEXT)")
        db.execSQL("CREATE INDEX email_received ON email(received)")
        db.execSQL("CREATE TABLE membership(mailbox TEXT, email TEXT, PRIMARY KEY(mailbox, email)) WITHOUT ROWID")
        db.execSQL("CREATE INDEX membership_email ON membership(email)")
        // Bodies are split into chunks because Android cannot read a database row larger than about 2 MB.
        db.execSQL("CREATE TABLE body(id TEXT, part INTEGER, json TEXT, PRIMARY KEY(id, part)) WITHOUT ROWID")
        createContacts(db)
        createThreads(db)
        db.execSQL("CREATE TABLE ops(seq INTEGER PRIMARY KEY AUTOINCREMENT, email TEXT, json TEXT)")
    }

    /** Versions 2 and 4 know more about senders, version 5 about conversations. Forgetting the state makes the next sync fetch the list afresh; until then the old one stays. */
    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        if (old < 5) db.execSQL("DELETE FROM kv WHERE key='emailState'")
        if (old < 3) createContacts(db)
        if (old < 5) { createThreads(db); db.execSQL("INSERT OR IGNORE INTO thread SELECT id, id FROM email") }
    }

    private fun createContacts(db: SQLiteDatabase) = db.execSQL("CREATE TABLE IF NOT EXISTS contact(email TEXT, name TEXT, hints TEXT)")

    /** Which conversation a message is part of, and the conversations of which every message is here. */
    private fun createThreads(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS thread(email TEXT PRIMARY KEY, id TEXT) WITHOUT ROWID")
        db.execSQL("CREATE INDEX IF NOT EXISTS thread_id ON thread(id)")
        db.execSQL("CREATE TABLE IF NOT EXISTS whole(id TEXT PRIMARY KEY) WITHOUT ROWID")
    }

    fun <T> transaction(work: () -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        try { return work().also { db.setTransactionSuccessful() } } finally { db.endTransaction() }
    }

    private fun exec(sql: String, vararg args: Any?) = writableDatabase.execSQL(sql, args)
    private fun <T : Any> query(sql: String, vararg args: String, map: (Cursor) -> T?): List<T> =
        writableDatabase.rawQuery(sql, args).use { c -> buildList { while (c.moveToNext()) map(c)?.let(::add) } }

    // Values

    fun get(key: String): String? = query("SELECT value FROM kv WHERE key=?", key) { it.getString(0) }.firstOrNull()
    fun set(key: String, value: String?) =
        if (value == null) exec("DELETE FROM kv WHERE key=?", key) else exec("INSERT OR REPLACE INTO kv VALUES(?,?)", key, value)

    var mailboxes: List<Mailbox>
        get() = get("mailboxes")?.let { JSONArray(it).objects().map(Mailbox::of) }.orEmpty()
        set(v) = set("mailboxes", JSONArray(v.map { it.json() }).toString())
    var identities: List<Identity>
        get() = get("identities")?.let { JSONArray(it).objects().map(Identity::of) }.orEmpty()
        set(v) = set("identities", JSONArray(v.map { it.json() }).toString())
    var draft: Draft?
        get() = get("draft")?.let { Draft.of(JSONObject(it)) }
        set(v) = set("draft", v?.json()?.toString())
    var emailState: String?
        get() = get("emailState")
        set(v) = set("emailState", v)

    fun mailbox(role: String) = mailboxes.firstOrNull { it.role == role }

    /** Mail newer than the floor is complete. Older cached mail may have gaps, so lists stop there. */
    fun floor(mailbox: String): Long? = get("floor:$mailbox")?.toLong()
    fun reachedEnd(mailbox: String) = get("end:$mailbox") != null
    fun wasOpened(mailbox: String) = floor(mailbox) != null || reachedEnd(mailbox)
    fun setWindow(mailbox: String, floor: Long?, end: Boolean) {
        set("floor:$mailbox", floor?.toString())
        set("end:$mailbox", if (end) "1" else null)
    }

    // Messages

    fun email(id: String): Email? = query("SELECT json FROM email WHERE id=?", id) { Email.of(JSONObject(it.getString(0))) }.firstOrNull()

    fun list(mailbox: String, limit: Int = -1): List<Email> = query(
        "SELECT e.json FROM membership m JOIN email e ON e.id=m.email WHERE m.mailbox=? AND e.received>=CAST(? AS INTEGER) " +
            "ORDER BY e.received DESC, e.id LIMIT CAST(? AS INTEGER)", mailbox, "${if (reachedEnd(mailbox)) 0 else floor(mailbox) ?: 0}", "$limit",
    ) { Email.of(JSONObject(it.getString(0))) }

    /** Starred mail of any age. It comes from its own server query, so the floor does not apply. */
    fun starred(mailbox: String): List<Email> = query(
        "SELECT e.json FROM membership m JOIN email e ON e.id=m.email WHERE m.mailbox=? AND e.json LIKE '%\"\$flagged\":true%' " +
            "ORDER BY e.received DESC, e.id", mailbox,
    ) { Email.of(JSONObject(it.getString(0))) }

    /**
     * A folder as conversations. One is in the list if a message of it would be, and then has all its messages from this folder,
     * also those too old for the list. Otherwise archiving it would leave some behind.
     */
    fun conversations(mailbox: String, limit: Int = -1, starred: Boolean = false): List<Conversation> {
        val which = if (starred) "t.id IN ($STARRED)" else "e.received>=${if (reachedEnd(mailbox)) 0 else floor(mailbox) ?: 0}"
        val mail = query(
            "SELECT e.json FROM thread t JOIN membership m ON m.email=t.email AND m.mailbox=? JOIN email e ON e.id=t.email WHERE t.id IN " +
                "(SELECT t.id FROM membership m JOIN email e ON e.id=m.email JOIN thread t ON t.email=e.id WHERE m.mailbox=? AND $which ORDER BY e.received DESC LIMIT $limit) " +
                "ORDER BY e.received DESC, e.id", mailbox, mailbox,
        ) { Email.of(JSONObject(it.getString(0))) }
        return if (mailbox in asides()) Conversation.group(mail) else Conversation.group(mail, sizes(), starredThreads())
    }

    /** Folders whose messages only show when the folder itself is open. */
    private fun asides() = mailboxes.filter { it.role in ASIDES }.map { it.id }

    /** Conversations with a star on any message, in whatever folder it is. */
    fun starredThreads(): Set<String> = query(STARRED) { it.getString(0) }.toSet()

    fun sizes(): Map<String, Int> {
        val out = asides()
        return query("SELECT t.id, COUNT(DISTINCT m.email) FROM membership m JOIN thread t ON t.email=m.email WHERE m.mailbox NOT IN (${out.joinToString { "?" }}) " +
            "GROUP BY t.id HAVING COUNT(DISTINCT m.email)>1", *out.toTypedArray()) { it.getString(0) to it.getInt(1) }.toMap()
    }

    /** Every message of a conversation that is here, the oldest first. */
    fun thread(id: String): List<Email> = query("SELECT e.json FROM thread t JOIN email e ON e.id=t.email WHERE t.id=? ORDER BY e.received, e.id", id) { Email.of(JSONObject(it.getString(0))) }

    fun isWhole(thread: String) = query("SELECT 1 FROM whole WHERE id=?", thread) { true }.isNotEmpty()
    fun setWhole(thread: String) = exec("INSERT OR IGNORE INTO whole VALUES(?)", thread)

    /** Whether a folder's starred mail was fetched. With [threads], also the conversations with a star on a message in another folder. */
    fun hasStarred(mailbox: String, threads: Boolean) = get(starredKey(mailbox, threads)) != null
    fun setHasStarred(mailbox: String, threads: Boolean) = set(starredKey(mailbox, threads), "1")
    private fun starredKey(mailbox: String, threads: Boolean) = if (threads) "starred:threads:$mailbox" else "starred:$mailbox"

    /** Every company logo in use, each with the newest message that carries it. */
    fun brands(): Map<String, String> = query("SELECT json FROM email WHERE json LIKE '%\"brand\":\"%' ORDER BY received") {
        Email.of(JSONObject(it.getString(0)))
    }.mapNotNull { e -> e.brand?.let { it to e.id } }.toMap()

    fun search(text: String, limit: Int = 50): List<Email> {
        val hidden = mailboxes.filter { it.role == "trash" || it.role == "junk" }.map { it.id }.toSet()
        return query("SELECT json FROM email ORDER BY received DESC LIMIT 3000") { c ->
            Email.of(JSONObject(c.getString(0))).takeIf { e ->
                !hidden.containsAll(e.mailboxIds) &&
                    listOf(e.sender.display, e.sender.email, e.subject, e.preview).any { it.contains(text, ignoreCase = true) }
            }
        }.take(limit)
    }

    /** People from recent mail, most recent first, for address completion. */
    fun correspondents(): List<Address> =
        query("SELECT json FROM email ORDER BY received DESC LIMIT 1000") { Email.of(JSONObject(it.getString(0))) }
            .flatMap { it.from + it.to + it.cc }.filter { it.email.isNotEmpty() }.distinctBy { it.email.lowercase() }

    // Contacts

    val contactState: String? get() = get("contactState")

    fun setContacts(all: List<Contact>, state: String) = transaction {
        exec("DELETE FROM contact")
        for (c in all) exec("INSERT INTO contact VALUES(?,?,?)", c.address.email, c.address.name, c.hints)
        set("contactState", state)
    }

    fun contacts(): List<Contact> = query("SELECT email, name, hints FROM contact") { Contact(Address(it.getString(1), it.getString(0)), it.getString(2)) }

    fun contactCount(): Int = query("SELECT COUNT(*) FROM contact") { it.getInt(0) }.first()

    fun people() = People(contacts(), correspondents())

    private fun write(e: Email) {
        exec("INSERT OR REPLACE INTO email VALUES(?,?,?)", e.id, e.receivedAt, e.json().toString())
        exec("DELETE FROM membership WHERE email=?", e.id)
        for (mb in e.mailboxIds) exec("INSERT INTO membership VALUES(?,?)", mb, e.id)
        exec("INSERT OR REPLACE INTO thread VALUES(?,?)", e.id, e.threadId)
    }

    fun remove(id: String) {
        exec("DELETE FROM email WHERE id=?", id)
        exec("DELETE FROM membership WHERE email=?", id)
        exec("DELETE FROM body WHERE id=?", id)
        exec("DELETE FROM thread WHERE email=?", id)
    }

    /** Stores server data with any local changes that are still queued re-applied on top. */
    fun merge(e: Email) {
        val current = queuedOps(e.id).fold(e as Email?) { acc, q -> acc?.let(q.op::apply) }
        if (current == null) remove(e.id) else write(current)
    }

    fun clearMail() {
        for (t in listOf("email", "membership", "body", "thread", "whole")) exec("DELETE FROM $t")
        exec("DELETE FROM kv WHERE key LIKE 'floor:%' OR key LIKE 'end:%' OR key LIKE 'starred:%'")
    }

    fun wipe() = transaction { clearMail(); exec("DELETE FROM kv"); exec("DELETE FROM ops"); exec("DELETE FROM contact") }

    // Bodies

    fun body(id: String): Body? {
        val json = query("SELECT json FROM body WHERE id=? ORDER BY part", id) { it.getString(0) }.joinToString("")
        return if (json.isEmpty()) null else Body.stored(JSONObject(json))
    }

    fun setBody(id: String, body: Body) = transaction {
        exec("DELETE FROM body WHERE id=?", id)
        body.json().toString().chunked(200_000).forEachIndexed { i, s -> exec("INSERT INTO body VALUES(?,?,?)", id, i, s) }
    }

    fun missingBodies(mailbox: String, newest: Int): List<String> = query(
        "SELECT id FROM (SELECT e.id AS id FROM membership m JOIN email e ON e.id=m.email WHERE m.mailbox=? " +
            "ORDER BY e.received DESC LIMIT CAST(? AS INTEGER)) WHERE id NOT IN (SELECT id FROM body)", mailbox, "$newest",
    ) { it.getString(0) }

    // Local changes

    fun perform(op: MailOp, ids: Collection<String>) = transaction {
        val unread = mailboxes.associateTo(LinkedHashMap()) { it.id to it.unread }
        fun count(e: Email, delta: Int) {
            if (e.isUnread) for (mb in e.mailboxIds) unread.computeIfPresent(mb) { _, n -> maxOf(0, n + delta) }
        }
        for (id in ids) {
            val before = email(id) ?: continue
            val after = op.apply(before)
            if (after == before) continue
            count(before, -1)
            if (after == null) remove(id) else { write(after); count(after, 1) }
            exec("INSERT INTO ops(email,json) VALUES(?,?)", id, op.json().toString())
        }
        mailboxes = mailboxes.map { it.copy(unread = unread[it.id] ?: it.unread) }
    }

    /** Mail must be somewhere, so whatever loses its last label goes to the archive. */
    fun label(id: String, label: String, on: Boolean) = transaction {
        val last = email(id)?.mailboxIds == setOf(label)
        val rest = (mailbox("archive") ?: mailbox("inbox"))?.id
        perform(if (!on && last && rest != null) MailOp.Move(label, rest) else MailOp.Label(label, on), listOf(id))
    }

    private fun op(c: Cursor) = QueuedOp(c.getLong(0), c.getString(1), MailOp.of(JSONObject(c.getString(2))))
    fun queuedOps(id: String) = query("SELECT seq,email,json FROM ops WHERE email=? ORDER BY seq", id, map = ::op)
    fun nextOps(limit: Int) = query("SELECT seq,email,json FROM ops ORDER BY seq LIMIT $limit", map = ::op)
    fun finishOp(seq: Long) = exec("DELETE FROM ops WHERE seq=?", seq)

    companion object {
        val ASIDES = setOf("trash", "junk", "drafts")
        private const val STARRED = "SELECT t.id FROM email e JOIN thread t ON t.email=e.id WHERE e.json LIKE '%\"\$flagged\":true%'"
    }
}
