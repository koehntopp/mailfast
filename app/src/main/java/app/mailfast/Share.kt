package app.mailfast

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.IntentCompat
import app.mailfast.core.Attachment
import app.mailfast.core.Draft
import app.mailfast.core.JmapClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody
import okio.BufferedSink
import okio.source
import java.io.IOException

/** What another app hands over through Android's share sheet. */
class Shared(val draft: Draft, val files: List<Uri>) {
    val isEmpty get() = files.isEmpty() && draft == Draft()

    /** Adds this to a message that is already being written. */
    fun addTo(d: Draft) = d.copy(
        to = d.to.ifBlank { draft.to }, cc = d.cc.ifBlank { draft.cc }, bcc = d.bcc.ifBlank { draft.bcc }, subject = d.subject.ifBlank { draft.subject },
        text = listOf(d.text.trimEnd(), draft.text).filter { it.isNotBlank() }.joinToString("\n\n"),
    )

    companion object {
        /** Null if this is not a share. Any app can send one, so nothing in it is trusted. */
        fun of(context: Context, intent: Intent): Shared? {
            if (intent.action != Intent.ACTION_SEND && intent.action != Intent.ACTION_SEND_MULTIPLE) return null
            // Opened again from the list of recent apps: Android repeats the old share.
            if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
            return try {
                fun text(key: String) = intent.getCharSequenceExtra(key)?.toString().orEmpty()
                fun people(key: String) = intent.getStringArrayExtra(key)?.joinToString(", ").orEmpty()
                val files = if (intent.action == Intent.ACTION_SEND) listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
                else IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty().filterNotNull()
                Shared(
                    Draft(to = people(Intent.EXTRA_EMAIL), cc = people(Intent.EXTRA_CC), bcc = people(Intent.EXTRA_BCC),
                        subject = text(Intent.EXTRA_SUBJECT).replace(Regex("\\s+"), " ").trim(), text = text(Intent.EXTRA_TEXT)),
                    files.distinct().filter { foreign(context, it) },
                )
            } catch (_: RuntimeException) { Shared(Draft(), emptyList()) } // a broken parcel
        }

        /** Files must come from another app. Otherwise one could make this app attach its own private files. */
        private fun foreign(context: Context, uri: Uri): Boolean {
            if (uri.scheme != "content") return false
            val authority = uri.authority?.substringAfterLast('@') ?: return false // "10@..." names a user of the phone
            return !authority.startsWith(context.packageName) && context.packageManager.resolveContentProvider(authority, 0)?.packageName != context.packageName
        }
    }
}

suspend fun upload(context: Context, client: JmapClient, uri: Uri): Attachment = withContext(Dispatchers.IO) {
    val resolver = context.contentResolver
    // The other app answers these calls, and may answer with any error. Here they all mean that the file cannot be read.
    fun <T> ask(what: () -> T): T = try { what() } catch (e: RuntimeException) { throw IOException("The file cannot be read.", e) }
    val name = ask { resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } } ?: "attachment"
    val type = (ask { resolver.getType(uri) } ?: "").toMediaTypeOrNull() ?: "application/octet-stream".toMediaTypeOrNull()
    client.upload(name, object : RequestBody() {
        override fun contentType() = type
        override fun writeTo(sink: BufferedSink) {
            (ask { resolver.openInputStream(uri) } ?: throw IOException("The file cannot be read.")).source().use { sink.writeAll(it) }
        }
    })
}
