package app.mailfast.core

import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.InetAddress
import java.net.URLDecoder

/** What a message from a mailing list says about leaving the list (RFC 2369 and RFC 8058). */
data class Unsubscribe(val links: List<String>, val oneClick: Boolean) {
    sealed interface Way
    /** One request to the sender's server and nothing else. */
    data class Click(val url: HttpUrl) : Way
    data class Mail(val to: String, val subject: String, val text: String) : Way
    data class Page(val url: HttpUrl) : Way

    /** The page to open if the easier way did not work. */
    val page: HttpUrl? = links.mapNotNull { it.trim().toHttpUrlOrNull() }.let { all -> all.firstOrNull { it.isHttps } ?: all.firstOrNull() }
    /** The way that asks the least of the person. Null if there is none this app can use. */
    val way: Way? get() = page?.takeIf { oneClick && it.isHttps }?.let(::Click) ?: links.firstNotNullOfOrNull { mail(it.trim()) } ?: page?.let(::Page)

    fun json(): JSONObject = JSONObject().put("links", JSONArray(links)).put("oneClick", oneClick)

    companion object {
        const val LINKS = "header:List-Unsubscribe:asURLs"
        const val POST = "header:List-Unsubscribe-Post:asText"

        fun of(o: JSONObject): Unsubscribe? = when {
            o.has(LINKS) -> Unsubscribe(o.strings(LINKS), o.str(POST).orEmpty().replace(" ", "").contains("List-Unsubscribe=One-Click", true))
            else -> o.optJSONObject("unsubscribe")?.let { Unsubscribe(it.strings("links"), it.optBoolean("oneClick")) }
        }?.takeIf { it.way != null }

        /** Only one recipient, a subject and a text count. A sender must not be able to add anything else to mail we send. */
        private fun mail(link: String): Mail? {
            if (!link.startsWith("mailto:", true)) return null
            fun plain(s: String) = try { URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") } catch (_: IllegalArgumentException) { s }
            val to = Address.parse(plain(link.drop(7).substringBefore('?')))?.singleOrNull() ?: return null
            val fields = link.substringAfter('?', "").split('&').associate { it.substringBefore('=').lowercase() to plain(it.substringAfter('=', "")) }
            val subject = fields["subject"].orEmpty().replace(Regex("[\\r\\n]+"), " ").trim()
            return Mail(to.email, subject.ifEmpty { "unsubscribe" }, fields["body"].orEmpty().ifBlank { "unsubscribe" })
        }

        /** Asks the sender's server to take this address off the list. Throws unless it agrees. */
        fun click(http: OkHttpClient, url: HttpUrl) {
            // A redirect counts as a no: the standard forbids it, and following it could lead anywhere.
            val client = http.newBuilder().followRedirects(false).build()
            val request = Request.Builder().url(url).header("User-Agent", "MailFast").post(FormBody.Builder().add("List-Unsubscribe", "One-Click").build()).build()
            client.newCall(request).execute().use { if (!it.isSuccessful) throw IOException("The sender's server answered with an error (${it.code}).") }
        }
    }
}

/** Never plain http, and nothing inside the home network, wherever a link from outside may point. */
fun OkHttpClient.publicOnly(): OkHttpClient = newBuilder().followSslRedirects(false).addNetworkInterceptor { chain ->
    val address = chain.connection()?.route()?.socketAddress?.address
    if (!chain.request().isHttps || address == null || !isPublic(address)) throw IOException("Not a public website.")
    chain.proceed(chain.request())
}.build()

fun isPublic(a: InetAddress) = !(a.isAnyLocalAddress || a.isLoopbackAddress || a.isLinkLocalAddress || a.isSiteLocalAddress || a.isMulticastAddress ||
    (a.address.size == 16 && a.address[0].toInt() and 0xfe == 0xfc) || (a.address.size == 4 && a.address[0].toInt() == 100 && a.address[1].toInt() and 0xc0 == 64))
