package app.mailfast

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.mailfast.core.OAuth
import com.caverock.androidsvg.PreserveAspectRatio
import com.caverock.androidsvg.SVG
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Sender pictures from Gravatar, company logos that came with the mail, and icons of company websites. They are kept on the phone and fetched along with new mail, so lists never wait for them.
 * An empty file means Gravatar has no picture for that address.
 */
class Avatars(context: Context) {
    private val folder = File(context.cacheDir, "avatars")
    private val http = OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build()
    private val memory = LruCache<String, ImageBitmap>(200)
    private val missing = ConcurrentHashMap.newKeySet<String>()
    private val busy = ConcurrentHashMap<String, Mutex>()
    private val slots = Semaphore(4)
    private val drawing = Mutex()
    private val siteIcons = SiteIcons(http)
    private val siteSlots = Semaphore(4)
    private val siteRound = Mutex()
    private val siteTried = ConcurrentHashMap<String, Long>()

    /** Goes up when a logo is added, so that rows already on screen pick it up. */
    var logosAdded by mutableIntStateOf(0)
        private set

    private fun hash(email: String) = MessageDigest.getInstance("SHA-256").digest(email.trim().lowercase().toByteArray())
        .joinToString("") { "%02x".format(it) }

    private fun fresh(f: File) = f.exists() && System.currentTimeMillis() - f.lastModified() < KEEP

    /** The stored picture, if there is one. Quick enough to call while drawing: these files are a few kilobytes. */
    fun stored(email: String): ImageBitmap? {
        if (email.isBlank()) return null
        return read(email) { hash(email) }
    }

    /** The company logo named by [app.mailfast.core.Email.brand], if it is here. */
    fun storedLogo(brand: String?): ImageBitmap? = brand?.let { read(it) { logoName(it) } }

    /** The icon of the sender's website, if it is here. */
    fun storedSite(site: String?): ImageBitmap? = site?.let { read("site:$it") { siteName(it) } }

    private fun siteName(site: String) = "site-" + hash(site)

    /** Fetches website icons that are not here yet. A site that does not answer is left alone for some hours. */
    suspend fun prepareSites(sites: Collection<String>, server: String) {
        if (!siteRound.tryLock()) return // the round under way was started by an earlier sync; the next one picks up the rest
        try {
            withContext(Dispatchers.IO) {
                val now = System.currentTimeMillis()
                sites.distinct().filter { !fresh(File(folder, siteName(it))) && now - (siteTried[it] ?: 0) > RETRY }.forEach { site ->
                    launch {
                        siteSlots.withPermit {
                            try {
                                save("site:$site", siteName(site), siteIcons.find(site, server.takeIf { it != OAuth.FASTMAIL }))
                                synchronized(siteTried) { logosAdded++ }
                            } catch (_: IOException) { siteTried[site] = now }
                        }
                    }
                }
            }
        } finally { siteRound.unlock() }
    }

    private fun logoName(brand: String) = "logo-" + hash(brand)

    private fun read(key: String, name: () -> String): ImageBitmap? {
        memory.get(key)?.let { return it }
        if (key in missing) return null
        val file = File(folder, name())
        if (!file.exists()) return null
        val picture = if (file.length() > 0) BitmapFactory.decodeFile(file.path)?.asImageBitmap() else null
        if (picture == null) missing += key else memory.put(key, picture)
        return picture
    }

    /** Fetches the picture unless a recent answer is already stored. */
    suspend fun load(email: String, server: String): ImageBitmap? = withContext(Dispatchers.IO) {
        if (email.isBlank()) return@withContext null
        val name = hash(email)
        val file = File(folder, name)
        if (!fresh(file)) busy.getOrPut(name) { Mutex() }.withLock {
            if (!fresh(file)) try {
                val base = if (server == OAuth.FASTMAIL) "https://gravatar.com" else server
                val data = slots.withPermit {
                    http.newCall(Request.Builder().url("$base/avatar/$name?s=160&d=404&r=g").build()).execute().use { r ->
                        when {
                            r.isSuccessful -> r.body.bytes()
                            r.code == 404 -> ByteArray(0)
                            else -> null // not an answer: ask again another time
                        }
                    }
                }
                if (data != null) {
                    save(email, name, data)
                }
            } catch (_: IOException) { /* offline: the initials stay */ }
        }
        stored(email)
    }

    private fun save(key: String, name: String, data: ByteArray) {
        folder.mkdirs()
        val part = File(folder, "$name.part")
        part.writeBytes(data)
        part.renameTo(File(folder, name))
        memory.remove(key)
        missing -= key
    }

    /** Stores the logos that are not here yet. [fetch] gets message ids and returns the SVG each message carries. */
    suspend fun prepareLogos(brands: Map<String, String>, fetch: suspend (Collection<String>) -> Map<String, String?>) =
        withContext(Dispatchers.IO) {
            drawing.withLock {
                val wanted = brands.filterKeys { !fresh(File(folder, logoName(it))) }
                if (wanted.isEmpty()) return@withLock
                val found = fetch(wanted.values)
                for ((brand, id) in wanted) if (id in found) save(brand, logoName(brand), found[id]?.let(::draw) ?: ByteArray(0))
                logosAdded++
            }
        }

    suspend fun prepare(emails: Collection<String>, server: String) = coroutineScope {
        emails.map { it.lowercase() }.distinct().forEach { launch { load(it, server) } }
    }

    fun clear() {
        folder.deleteRecursively()
        memory.evictAll()
        missing.clear()
    }

    companion object {
        private val KEEP = TimeUnit.DAYS.toMillis(14)
        private val RETRY = TimeUnit.HOURS.toMillis(6)
        private const val SIZE = 192

        /** Draws a logo as PNG, on white like the brands expect. Null if it cannot be drawn. */
        fun draw(svg: String): ByteArray? = try {
            SVG.setInternalEntitiesEnabled(false) // logos need none, and nested ones can use up all memory
            val image = SVG.getFromString(svg)
            if (image.documentViewBox == null && image.documentWidth > 0 && image.documentHeight > 0)
                image.setDocumentViewBox(0f, 0f, image.documentWidth, image.documentHeight)
            image.setDocumentWidth("100%")
            image.setDocumentHeight("100%")
            image.documentPreserveAspectRatio = PreserveAspectRatio.LETTERBOX
            val bitmap = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.WHITE)
            image.renderToCanvas(Canvas(bitmap), RectF(0f, 0f, SIZE.toFloat(), SIZE.toFloat()))
            ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        } catch (_: Exception) { null } catch (_: StackOverflowError) { null }
    }
}
