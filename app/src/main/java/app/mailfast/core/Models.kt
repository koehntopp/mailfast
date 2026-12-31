package app.mailfast.core

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

fun JSONObject.str(key: String): String? = if (isNull(key)) null else optString(key)
fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }
fun JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }
fun JSONObject.objects(key: String): List<JSONObject> = optJSONArray(key)?.objects().orEmpty()
fun JSONObject.strings(key: String): List<String> = optJSONArray(key)?.strings().orEmpty()
private fun JSONObject.trueKeys(key: String): Set<String> =
    optJSONObject(key)?.let { o -> o.keys().asSequence().filter { o.optBoolean(it) }.toSet() }.orEmpty()
private fun Collection<String>.trueMap() = JSONObject().also { o -> forEach { o.put(it, true) } }

data class Address(val name: String?, val email: String) {
    val display get() = name?.takeIf { it.isNotBlank() } ?: email.ifEmpty { "Unknown" }

    /** "Jane" for "Jane Doe" and for "Doe, Jane". */
    val first get() = display.let { if (',' in it) it.substringAfter(',') else it }.trim().substringBefore(' ').ifEmpty { display }

    val formatted: String
        get() {
            if (name.isNullOrBlank()) return email
            val safe = name.replace("\"", "")
            return if (safe.any { it in ",;" }) "\"$safe\" <$email>" else "$safe <$email>"
        }

    fun json(): JSONObject = JSONObject().put("name", name ?: JSONObject.NULL).put("email", email)

    companion object {
        fun of(o: JSONObject) = Address(o.str("name"), o.str("email").orEmpty())

        /** Splits on commas outside quotes. */
        fun split(text: String): List<String> {
            val out = mutableListOf(StringBuilder())
            var quoted = false
            for (c in text) {
                if (c == '"') quoted = !quoted
                if (!quoted && c in ",;") out += StringBuilder() else out.last().append(c)
            }
            return out.map { it.toString() }
        }

        /** Reads `Jane <jane@example.com>, bob@example.com`. Null if any entry is not an address. */
        fun parse(text: String): List<Address>? = split(text).map { it.trim() }.filter { it.isNotEmpty() }.map { entry ->
            val open = entry.lastIndexOf('<')
            val bracketed = entry.endsWith(">") && open >= 0
            val mail = if (bracketed) entry.substring(open + 1, entry.length - 1).trim() else entry
            if (!Regex("[^\\s@<>]+@[^\\s@<>]+").matches(mail)) return null
            Address(if (bracketed) entry.take(open).trim(' ', '"').ifEmpty { null } else null, mail)
        }
    }
}

data class Mailbox(val id: String, val name: String, val role: String?, val parentId: String?, val sortOrder: Int, val unread: Int) {
    fun json(): JSONObject = JSONObject().put("id", id).put("name", name).put("role", role ?: JSONObject.NULL)
        .put("parentId", parentId ?: JSONObject.NULL).put("sortOrder", sortOrder).put("unreadEmails", unread)

    companion object {
        val PROPERTIES = listOf("id", "name", "role", "parentId", "sortOrder", "unreadEmails")
        fun of(o: JSONObject) = Mailbox(o.getString("id"), o.getString("name"), o.str("role"), o.str("parentId"),
            o.optInt("sortOrder"), o.optInt("unreadEmails"))
    }
}

/** The list-level part of a message. Bodies are stored separately so lists stay cheap to load. */
data class Email(
    val id: String,
    val mailboxIds: Set<String>,
    val keywords: Set<String>,
    val from: List<Address>,
    val to: List<Address>,
    val cc: List<Address>,
    val replyTo: List<Address>,
    val subject: String,
    val receivedAt: Long,
    val preview: String,
    val hasAttachment: Boolean,
    val messageId: List<String>,
    val references: List<String>,
    /** Which verified company logo belongs to this message, if any. See [Bimi]. */
    val brand: String? = null,
    /** The website of the confirmed sender, for its icon. See [Bimi.site]. */
    val site: String? = null,
    /** The conversation this message is part of. Fastmail decides that. */
    val threadId: String = id,
    val unsubscribe: Unsubscribe? = null,
) {
    val isUnread get() = "\$seen" !in keywords
    val isStarred get() = "\$flagged" in keywords
    val isMuted get() = "\$muted" in keywords
    val isDraft get() = "\$draft" in keywords
    val isAnswered get() = "\$answered" in keywords

    /** The labels to show on this message. Folders with a job of their own are none, and [open] is on every message in view. */
    fun labels(all: List<Mailbox>, open: String?) = all.filter { it.role == null && it.id in mailboxIds && it.id != open }
    val sender get() = from.firstOrNull() ?: Address(null, "")
    val displaySubject get() = subject.ifBlank { "(no subject)" }

    fun json(): JSONObject {
        fun list(a: List<Address>) = JSONArray(a.map { it.json() })
        return JSONObject().put("id", id).put("mailboxIds", mailboxIds.trueMap()).put("keywords", keywords.trueMap())
            .put("from", list(from)).put("to", list(to)).put("cc", list(cc)).put("replyTo", list(replyTo))
            .put("subject", subject).put("receivedAt", Instant.ofEpochMilli(receivedAt).toString())
            .put("preview", preview).put("hasAttachment", hasAttachment)
            .put("messageId", JSONArray(messageId)).put("references", JSONArray(references))
            .putOpt("brand", brand).putOpt("site", site)
            .put("threadId", threadId).putOpt("unsubscribe", unsubscribe?.json())
    }

    companion object {
        val PROPERTIES = listOf("id", "mailboxIds", "keywords", "from", "to", "cc", "replyTo", "subject",
            "receivedAt", "preview", "hasAttachment", "messageId", "references", "threadId", Bimi.VERDICT, Unsubscribe.LINKS, Unsubscribe.POST)

        fun of(o: JSONObject): Email {
            fun list(k: String) = o.objects(k).map(Address::of)
            return Email(o.getString("id"), o.trueKeys("mailboxIds"), o.trueKeys("keywords"), list("from"), list("to"),
                list("cc"), list("replyTo"), o.str("subject").orEmpty(), Instant.parse(o.getString("receivedAt")).toEpochMilli(),
                o.str("preview").orEmpty().trim(), o.optBoolean("hasAttachment"), o.strings("messageId"), o.strings("references"),
                if (o.has(Bimi.VERDICT)) Bimi.brand(o.strings(Bimi.VERDICT), list("from")) else o.str("brand"),
                if (o.has(Bimi.VERDICT)) Bimi.site(o.strings(Bimi.VERDICT), list("from")) else o.str("site"),
                o.str("threadId") ?: o.getString("id"), Unsubscribe.of(o))
        }

        /** Applies the only two properties of a message that can change. */
        fun patched(e: Email, o: JSONObject) = e.copy(mailboxIds = o.trueKeys("mailboxIds"), keywords = o.trueKeys("keywords"))
        fun mailboxesOf(o: JSONObject) = o.trueKeys("mailboxIds")
    }
}

/**
 * One row of the list: the messages of a conversation that are in the folder on screen, the newest first.
 * [size] counts the whole conversation, with replies sent and messages filed elsewhere. A star on one of those counts as well.
 */
data class Conversation(val id: String, val mail: List<Email>, val size: Int = mail.size, private val starredElsewhere: Boolean = false) {
    val newest get() = mail.first()
    val isUnread get() = mail.any { it.isUnread }
    val isStarred get() = starredElsewhere || mail.any { it.isStarred }

    companion object {
        /** Keeps the order of [mail], which has the newest first. */
        fun group(mail: List<Email>, sizes: Map<String, Int> = emptyMap(), starred: Set<String> = emptySet()) =
            mail.groupBy { it.threadId }.map { (id, m) -> Conversation(id, m, maxOf(m.size, sizes[id] ?: 0), id in starred) }

        fun single(mail: List<Email>) = mail.map { Conversation(it.id, listOf(it)) }
    }
}

data class Attachment(val blobId: String, val name: String, val type: String, val size: Long, val cid: String?) {
    fun json(): JSONObject = JSONObject().put("blobId", blobId).put("name", name).put("type", type).put("size", size)
        .put("cid", cid ?: JSONObject.NULL)

    companion object {
        fun of(o: JSONObject) = Attachment(o.getString("blobId"), o.str("name") ?: "attachment",
            o.str("type") ?: "application/octet-stream", o.optLong("size"), o.str("cid"))
    }
}

data class Body(val html: String?, val text: String, val attachments: List<Attachment>, val truncated: Boolean) {
    /** Everything except inline images that the HTML itself shows. */
    val listed get() = attachments.filter { it.cid == null || html == null || "cid:${it.cid}" !in html }

    fun json(): JSONObject = JSONObject().put("html", html ?: JSONObject.NULL).put("text", text).put("truncated", truncated)
        .put("attachments", JSONArray(attachments.map { it.json() }))

    companion object {
        fun stored(o: JSONObject) = Body(o.str("html"), o.getString("text"), o.objects("attachments").map(Attachment::of), o.getBoolean("truncated"))

        fun fromJmap(o: JSONObject): Body {
            val values = o.optJSONObject("bodyValues") ?: JSONObject()
            fun value(p: JSONObject) = p.str("partId")?.let { values.optJSONObject(it)?.str("value") }.orEmpty()
            fun type(p: JSONObject) = p.str("type").orEmpty()
            val htmlParts = o.objects("htmlBody")
            val html = if (htmlParts.none { type(it) == "text/html" }) null else htmlParts.joinToString("") { p ->
                when {
                    type(p) == "text/html" -> value(p)
                    type(p).startsWith("text/") -> "<div style=\"white-space:pre-wrap\">${value(p).htmlEscaped()}</div>"
                    type(p).startsWith("image/") && p.str("cid") != null -> "<img src=\"cid:${p.str("cid")!!.htmlEscaped()}\">"
                    else -> ""
                }
            }
            val text = o.objects("textBody").filter { type(it).startsWith("text/") }
                .joinToString("\n") { if (type(it) == "text/html") value(it).htmlToText() else value(it) }
            val files = (o.objects("attachments") + htmlParts.filterNot { type(it).startsWith("text/") })
                .filter { it.str("blobId") != null }.map(Attachment::of).distinctBy { it.blobId }
            val truncated = values.keys().asSequence().any { values.getJSONObject(it).optBoolean("isTruncated") }
            return Body(html, text, files, truncated)
        }
    }
}

fun String.htmlEscaped() = replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

/** Rough plain-text rendering, used only to quote HTML-only messages. */
fun String.htmlToText(): String = replace(Regex("(?is)<(style|script|head)\\b.*?</\\1>"), "")
    .replace(Regex("\\s+"), " ").replace(Regex("(?i)<br\\s*/?>|</(p|div|tr|h[1-6]|li)>"), "\n").replace(Regex("<[^>]+>"), "")
    .replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")
    .replace(Regex(" *\\n *"), "\n").replace(Regex("\\n{3,}"), "\n\n").trim()

/** The address a message goes out from: the one [picked] for it, else the [default] chosen in the settings, else the account's own, else the first there is. */
fun senderFor(identities: List<Identity>, picked: String?, default: String?, username: String): Identity? =
    identities.firstOrNull { it.id == picked } ?: identities.firstOrNull { it.id == default }
        ?: identities.firstOrNull { it.email.equals(username, true) } ?: identities.firstOrNull()

data class Identity(val id: String, val name: String, val email: String) {
    fun json(): JSONObject = JSONObject().put("id", id).put("name", name).put("email", email)

    companion object {
        fun of(o: JSONObject) = Identity(o.getString("id"), o.str("name").orEmpty(), o.str("email").orEmpty())
    }
}

/** A local change. It shows at once and stays queued until the server has accepted it. */
sealed interface MailOp {
    data class Keyword(val name: String, val on: Boolean) : MailOp
    data class Move(val from: String, val to: String) : MailOp
    /** Adds or removes one label and leaves the others alone, also those changed elsewhere in the meantime. */
    data class Label(val id: String, val on: Boolean) : MailOp
    data class SetMailboxes(val ids: Set<String>) : MailOp
    data object Destroy : MailOp

    /** Null means the message is gone. */
    fun apply(e: Email): Email? = when (this) {
        is Keyword -> e.copy(keywords = if (on) e.keywords + name else e.keywords - name)
        is Move -> e.copy(mailboxIds = e.mailboxIds - from + to)
        is Label -> e.copy(mailboxIds = if (on) e.mailboxIds + id else e.mailboxIds - id)
        is SetMailboxes -> e.copy(mailboxIds = ids)
        Destroy -> null
    }

    fun setArguments(email: String): JSONObject {
        val patch = when (this) {
            is Keyword -> JSONObject().put("keywords/$name", if (on) true else JSONObject.NULL)
            is Move -> JSONObject().put("mailboxIds/$from", JSONObject.NULL).put("mailboxIds/$to", true)
            is Label -> JSONObject().put("mailboxIds/$id", if (on) true else JSONObject.NULL)
            is SetMailboxes -> JSONObject().put("mailboxIds", ids.trueMap())
            Destroy -> return JSONObject().put("destroy", JSONArray(listOf(email)))
        }
        return JSONObject().put("update", JSONObject().put(email, patch))
    }

    fun json(): JSONObject = when (this) {
        is Keyword -> JSONObject().put("t", "keyword").put("name", name).put("on", on)
        is Move -> JSONObject().put("t", "move").put("from", from).put("to", to)
        is Label -> JSONObject().put("t", "label").put("id", id).put("on", on)
        is SetMailboxes -> JSONObject().put("t", "set").put("ids", JSONArray(ids.toList()))
        Destroy -> JSONObject().put("t", "destroy")
    }

    companion object {
        fun of(o: JSONObject): MailOp = when (o.getString("t")) {
            "keyword" -> Keyword(o.getString("name"), o.getBoolean("on"))
            "move" -> Move(o.getString("from"), o.getString("to"))
            "label" -> Label(o.getString("id"), o.getBoolean("on"))
            "set" -> SetMailboxes(o.strings("ids").toSet())
            else -> Destroy
        }
    }
}

data class QueuedOp(val seq: Long, val emailId: String, val op: MailOp)

/** A message being written. Saved as you type, so it survives the app being closed. */
data class Draft(
    val to: String = "", val cc: String = "", val bcc: String = "", val subject: String = "", val text: String = "",
    val identityId: String? = null, val inReplyTo: List<String> = emptyList(), val references: List<String> = emptyList(),
    val attachments: List<Attachment> = emptyList(), val answers: String? = null,
) {
    fun json(): JSONObject = JSONObject().put("to", to).put("cc", cc).put("bcc", bcc).put("subject", subject).put("text", text)
        .put("identityId", identityId ?: JSONObject.NULL).put("inReplyTo", JSONArray(inReplyTo)).put("references", JSONArray(references))
        .put("attachments", JSONArray(attachments.map { it.json() })).put("answers", answers ?: JSONObject.NULL)

    companion object {
        fun of(o: JSONObject) = Draft(o.getString("to"), o.getString("cc"), o.getString("bcc"), o.getString("subject"), o.getString("text"),
            o.str("identityId"), o.strings("inReplyTo"), o.strings("references"), o.objects("attachments").map(Attachment::of), o.str("answers"))
    }
}
