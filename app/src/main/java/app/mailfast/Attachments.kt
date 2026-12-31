package app.mailfast

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.ext.SdkExtensions
import android.provider.MediaStore
import android.util.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.pdf.PdfDocument
import androidx.pdf.PdfLoader
import androidx.pdf.SandboxedPdfLoader
import app.mailfast.core.Attachment
import app.mailfast.core.JmapClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Attached files on the phone, and pictures of the first page of PDFs. Android may clear both when space runs out. */
class Attachments(private val context: Context) {
    private val files = File(context.cacheDir, "attachments")
    private val previews = File(context.cacheDir, "previews")
    private val busy = ConcurrentHashMap<String, Mutex>()
    private val fetching = Mutex()
    private val drawing = Mutex()

    class Preview(val image: ImageBitmap, val pages: Int)

    // Both names come from the message, so only harmless characters get through.
    private fun safe(id: String) = id.replace(Regex("[^A-Za-z0-9_-]"), "_")
    private fun target(a: Attachment) = File(File(files, safe(a.blobId)), a.name.replace(Regex("[/\\\\\\p{Cntrl}:*?\"<>|]"), "_").trimStart('.').takeLast(120).ifEmpty { "attachment" })

    fun isHere(a: Attachment) = target(a).exists()

    /** Whether to show the first page without being asked: large files wait for a tap. */
    fun previews(a: Attachment) = canShow(a) && (a.size <= SMALL || isHere(a))

    /** The file, fetched if it is not here yet. */
    suspend fun file(client: JmapClient, a: Attachment): File = withContext(Dispatchers.IO) {
        busy.getOrPut(a.blobId) { Mutex() }.withLock {
            val file = target(a)
            if (!file.exists()) {
                val data = client.download(a)
                val folder = file.parentFile!!.apply { mkdirs() }
                // Moved into place when complete, so nobody ever opens half a file.
                val part = File(folder, ".part")
                part.writeBytes(data)
                if (!part.renameTo(file)) throw IOException("The file could not be stored.")
            }
            file.also { it.setLastModified(System.currentTimeMillis()) }
        }
    }

    /** Fetches small PDFs ahead, so their first page shows at once when the message is opened. Drawing waits until then. */
    suspend fun prepare(client: JmapClient, all: List<Attachment>) {
        if (!fetching.tryLock()) return
        try {
            for (a in all) if (canShow(a) && a.size <= SMALL && !isHere(a)) file(client, a)
            withContext(Dispatchers.IO) {
                val old = System.currentTimeMillis() - KEEP
                for (f in files.listFiles().orEmpty()) if ((f.listFiles().orEmpty().maxOfOrNull { it.lastModified() } ?: 0) < old && f.lastModified() < old) f.deleteRecursively()
                for (f in previews.listFiles().orEmpty()) if (f.lastModified() < old) f.delete()
            }
        } finally { fetching.unlock() }
    }

    /** The top of the first page. Null if the file is damaged or locked. Throws if it cannot be fetched. */
    suspend fun preview(client: JmapClient, a: Attachment): Preview? = withContext(Dispatchers.IO) {
        val name = safe(a.blobId) + "-"
        fun stored() = previews.listFiles { f -> f.name.startsWith(name) && f.name.endsWith(".png") }?.firstOrNull()?.let { f ->
            val pages = f.name.removePrefix(name).removeSuffix(".png").toIntOrNull() ?: return@let null
            BitmapFactory.decodeFile(f.path)?.let { Preview(it.asImageBitmap(), pages) }
        }
        stored()?.let { return@withContext it }
        val file = file(client, a)
        drawing.withLock {
            try {
                open(context, file).use { doc ->
                    val page = doc.getPageInfo(0)
                    val height = (WIDTH.toLong() * page.height / page.width).coerceIn(1, 20_000).toInt()
                    val image = doc.getPageBitmapSource(0).use { it.getBitmap(Size(WIDTH, height), Rect(0, 0, WIDTH, minOf(height, WIDTH))) }
                    previews.mkdirs()
                    val part = File(previews, "$name.part")
                    part.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    part.renameTo(File(previews, "$name${doc.pageCount}.png"))
                    Preview(image.asImageBitmap(), doc.pageCount)
                }
            } catch (e: CancellationException) { ensureActive(); null } catch (_: Exception) { null } // a strange file must not stop the message
        }
    }

    /**
     * Copies the file into the phone's Downloads folder, where other apps and the Files app find it. Android 10 needs no permission
     * for this, and it picks a new name if one is taken. Returns the name the file got.
     */
    suspend fun save(client: JmapClient, a: Attachment): String {
        val source = file(client, a)
        return withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, source.name)
                put(MediaStore.Downloads.MIME_TYPE, if (isPdf(a)) "application/pdf" else a.type.ifBlank { "application/octet-stream" })
                put(MediaStore.Downloads.IS_PENDING, 1) // hidden from other apps until it is complete
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw IOException("The file could not be saved.")
            try {
                (resolver.openOutputStream(uri) ?: throw IOException("The file could not be saved.")).use { out -> source.inputStream().use { it.copyTo(out) } }
                resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            } catch (e: Throwable) {
                resolver.delete(uri, null, null) // no half file left in Downloads
                throw if (e is RuntimeException && e !is CancellationException) IOException("The file could not be saved.", e) else e
            }
            resolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: source.name
        }
    }

    fun clear() { files.deleteRecursively(); previews.deleteRecursively() }

    companion object {
        const val SMALL = 2_000_000L
        private const val WIDTH = 1080
        private val KEEP = TimeUnit.DAYS.toMillis(30)

        fun isPdf(a: Attachment) = a.type.equals("application/pdf", true) || (a.type.equals("application/octet-stream", true) && a.name.endsWith(".pdf", true))

        /** The PDF library needs Android 12 with later updates. Other phones hand PDFs to another app. Changed only by tests. */
        var supported = Build.VERSION.SDK_INT >= 31 && SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13
        fun canShow(a: Attachment) = isPdf(a) && supported

        /** Opens a PDF in a separate process without any rights. A malicious file that takes it over finds nothing there. */
        suspend fun open(context: Context, file: File, password: String? = null): PdfDocument {
            val loader: PdfLoader = SandboxedPdfLoader(context)
            return loader.openDocument(Uri.fromFile(file), ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY), password)
        }
    }
}
