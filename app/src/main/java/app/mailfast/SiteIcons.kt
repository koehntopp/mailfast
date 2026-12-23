package app.mailfast

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/** Finds the icon on a company's own website. Everything that comes from there is untrusted. */
class SiteIcons(http: OkHttpClient) {
    // No step down to plain http, and nothing inside the home network, wherever a site may point.
    private val open = http.newBuilder().callTimeout(10, TimeUnit.SECONDS).followSslRedirects(false).build()
    private val guarded = open.newBuilder().addNetworkInterceptor { chain ->
        val address = chain.connection()?.route()?.socketAddress?.address
        if (!chain.request().isHttps || address == null || !isPublic(address)) throw IOException("Not a public website.")
        chain.proceed(chain.request())
    }.build()

    /** A PNG, or an empty array if the site has no usable icon. Throws if the site could not be asked. [test] stands in for all sites. */
    fun find(domain: String, test: String? = null): ByteArray {
        val http = if (test == null) guarded else open
        var answered = false
        var problem: IOException? = null
        val homes = if (test != null) listOf("$test/site/$domain/") else listOf("https://$domain/", "https://www.$domain/")
        for (home in homes) try {
            val base = home.toHttpUrl()
            // The usual place first: it saves loading a whole page.
            icon(http, base.resolve("apple-touch-icon.png"))?.let { return it }
            answered = true
            val links = get(http, base) { r -> links(String(r.start(PAGE)), r.request.url) }.orEmpty()
            for (link in links.take(3) + listOfNotNull(base.resolve("favicon.ico")))
                try { icon(http, link)?.let { return it } } catch (_: IOException) { /* the next one may work */ }
        } catch (e: IOException) { problem = e }
        if (!answered) throw problem ?: IOException("No answer.")
        return ByteArray(0)
    }

    private fun <T> get(http: OkHttpClient, url: HttpUrl, read: (Response) -> T): T? =
        http.newCall(Request.Builder().url(url).header("User-Agent", "MailFast").build()).execute().use { if (it.isSuccessful) read(it) else null }

    private fun icon(http: OkHttpClient, url: HttpUrl?): ByteArray? {
        val data = url?.let { get(http, it) { r -> r.start(IMAGE + 1) } } ?: return null
        if (data.size > IMAGE) return null
        val start = String(data, 0, minOf(data.size, 1000))
        return if ("<svg" in start && "<html" !in start.lowercase()) Avatars.draw(String(data)) else paint(data)
    }

    private fun Response.start(limit: Long): ByteArray { val s = body.source(); s.request(limit); return s.buffer.readByteArray(minOf(limit, s.buffer.size)) }

    companion object {
        private const val PAGE = 400_000L
        private const val IMAGE = 500_000L
        private const val SIZE = 192
        private val link = Regex("<link\\b[^>]*>", RegexOption.IGNORE_CASE)
        private val attribute = Regex("([a-z-]+)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))", RegexOption.IGNORE_CASE)

        /** The icons a page names, the most suitable first. */
        fun links(html: String, page: HttpUrl): List<HttpUrl> = link.findAll(html).mapNotNull { tag ->
            val a = attribute.findAll(tag.value).associate { m -> m.groupValues[1].lowercase() to m.groupValues.drop(2).first { it.isNotEmpty() || m.groupValues.drop(2).all(String::isEmpty) } }
            val rel = a["rel"].orEmpty().lowercase().split(' ')
            val size = a["sizes"]?.lowercase()?.substringBefore('x')?.trim()?.toIntOrNull()
            val score = when {
                rel.any { it.startsWith("apple-touch-icon") } -> 1000 + (size ?: 180)
                "icon" !in rel -> return@mapNotNull null
                a["type"] == "image/svg+xml" || a["href"].orEmpty().substringBefore('?').endsWith(".svg") -> 500
                else -> minOf(size ?: 32, 400)
            }
            a["href"]?.replace("&amp;", "&")?.let(page::resolve)?.let { score to it }
        }.sortedByDescending { it.first }.map { it.second }.distinct().toList()

        /** Fits a picture into a round frame. One with see-through corners gets a white margin, so nothing is cut off. */
        fun paint(data: ByteArray): ByteArray? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
            if (bounds.outWidth !in 32..2048 || bounds.outHeight !in 32..2048) return null
            val image = BitmapFactory.decodeByteArray(data, 0, data.size) ?: return null
            val (w, h) = image.width to image.height
            val open = listOf(0 to 0, w - 1 to 0, 0 to h - 1, w - 1 to h - 1).any { (x, y) -> Color.alpha(image.getPixel(x, y)) < 128 }
            val scale = SIZE * (if (open) 0.7f else 1f) / maxOf(w, h)
            val out = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
            out.eraseColor(Color.WHITE)
            val left = (SIZE - w * scale) / 2
            val top = (SIZE - h * scale) / 2
            Canvas(out).drawBitmap(image, null, RectF(left, top, SIZE - left, SIZE - top), Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
            return ByteArrayOutputStream().also { out.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        }

        fun isPublic(a: InetAddress) = !(a.isAnyLocalAddress || a.isLoopbackAddress || a.isLinkLocalAddress || a.isSiteLocalAddress || a.isMulticastAddress ||
            (a.address.size == 16 && a.address[0].toInt() and 0xfe == 0xfc) || (a.address.size == 4 && a.address[0].toInt() == 100 && a.address[1].toInt() and 0xc0 == 64))
    }
}
