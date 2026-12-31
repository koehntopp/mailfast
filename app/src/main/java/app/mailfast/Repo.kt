package app.mailfast

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.PowerManager
import androidx.core.content.edit
import app.mailfast.background.Notifications
import app.mailfast.background.PushService
import app.mailfast.background.SyncWorker
import app.mailfast.core.Auth
import app.mailfast.core.Credentials
import app.mailfast.core.Email
import app.mailfast.core.JmapClient
import app.mailfast.core.MailOp
import app.mailfast.core.OAuth
import app.mailfast.core.SignInError
import app.mailfast.core.Store
import app.mailfast.core.SyncEngine
import app.mailfast.core.Draft
import app.mailfast.core.Identity
import app.mailfast.core.MethodError
import app.mailfast.core.Unsubscribe
import app.mailfast.core.publicOnly
import app.mailfast.core.Unauthorized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import org.json.JSONObject

/** The one place that knows about the account, the cache and the connection. Lives as long as the process. */
class Repo(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val vault = Vault(context)
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val wakeLock = context.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mailfast:sync")
    val store = Store(context)

    /** Goes up whenever the cache changes. The screens re-read the cache in response. */
    val version = MutableStateFlow(0)
    val engine = MutableStateFlow(vault.credentials?.let(::makeEngine))
    val signInExpired = MutableStateFlow(false)
    val connected = MutableStateFlow(false)
    val foreground = MutableStateFlow(false)
    val serviceRunning = MutableStateFlow(false)
    private val network = MutableStateFlow<Network?>(null)

    var instantDelivery: Boolean
        get() = prefs.getBoolean("instant", true)
        set(v) { prefs.edit { putBoolean("instant", v) }; PushService.update(context) }
    var remoteImages: Boolean
        get() = prefs.getBoolean("images", false)
        set(v) = prefs.edit { putBoolean("images", v) }
    var favouritesFirst: Boolean
        get() = prefs.getBoolean("favourites", true)
        set(v) { prefs.edit { putBoolean("favourites", v) }; version.update { it + 1 } }
    var conversations: Boolean
        get() = prefs.getBoolean("conversations", true)
        set(v) { prefs.edit { putBoolean("conversations", v) }; version.update { it + 1 }; if (v) syncSoon() }
    /** The identity new mail goes out from, or null for the address of the account. */
    var defaultSender: String?
        get() = prefs.getString("defaultSender", null)
        set(v) = prefs.edit { putString("defaultSender", v) }
    /** Whether a reply goes out from the address the message was sent to, rather than the default. */
    var replyFromReceived: Boolean
        get() = prefs.getBoolean("replyFromReceived", true)
        set(v) = prefs.edit { putBoolean("replyFromReceived", v) }
    val unreadDot = MutableStateFlow(prefs.getBoolean("unreadDot", true))
    fun setUnreadDot(on: Boolean) { prefs.edit { putBoolean("unreadDot", on) }; unreadDot.value = on }

    /** The number of unread inbox messages, or 0 if the icon should not show them. */
    val unreadOnIcon = combine(version, unreadDot) { _, on -> unread(on) }.stateIn(scope, SharingStarted.Eagerly, unread(unreadDot.value))
    private fun unread(on: Boolean) = if (on) store.mailbox("inbox")?.unread ?: 0 else 0

    val senderPictures = MutableStateFlow(prefs.getBoolean("pictures", true))
    val avatars = Avatars(context)
    val server get() = engine.value?.client?.auth?.credentials?.server ?: OAuth.FASTMAIL

    fun setSenderPictures(on: Boolean) {
        prefs.edit { putBoolean("pictures", on) }
        senderPictures.value = on
        if (on) scope.launch { prepareAvatars() } else avatars.clear()
    }

    /** Runs whenever mail was fetched, so pictures are here before their messages are looked at. */
    suspend fun prepareAvatars() {
        if (!senderPictures.value) return
        engine.value?.let { engine ->
            // Pictures are an extra: a problem with them must never look like a problem with the mail.
            try { avatars.prepareLogos(store.brands(), engine::logos) } catch (e: CancellationException) { throw e } catch (_: Exception) { }
        }
        val inbox = store.mailbox("inbox") ?: return
        avatars.prepare(store.list(inbox.id, limit = 50).map { it.sender.email }, server)
        // Websites can be slow, so nothing waits for them. Only inbox mail counts: junk must not make the app contact anyone.
        val sites = store.list(inbox.id, limit = 200).filter { it.site != null && avatars.stored(it.sender.email) == null && avatars.storedLogo(it.brand) == null }
        if (engine.value != null) scope.launch { avatars.prepareSites(sites.mapNotNull { it.site }, server) }
    }

    val attachments = Attachments(context)

    private val outside by lazy { OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build().publicOnly() }

    /** Leaves a mailing list. Throws if that did not work. [from] is the address the list knows. */
    suspend fun unsubscribe(way: Unsubscribe.Way, from: Identity?) = withContext(Dispatchers.IO) {
        when (way) {
            is Unsubscribe.Click -> Unsubscribe.click(outside, way.url)
            is Unsubscribe.Mail -> {
                val engine = engine.value ?: throw Unauthorized()
                engine.send(Draft(to = way.to, subject = way.subject, text = way.text), from ?: throw MethodError("noIdentity", "This account has no address to send from."))
                syncSoon()
            }
            is Unsubscribe.Page -> Unit // the browser does the rest
        }
    }

    /** Fetches the small PDFs of the newest inbox mail, but not at the cost of mobile data. */
    private fun preparePdfs() {
        val client = engine.value?.client ?: return
        val inbox = store.mailbox("inbox") ?: return
        if (context.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered) return
        val files = store.list(inbox.id, limit = 20).filter { it.hasAttachment }.flatMap { store.body(it.id)?.listed.orEmpty() }
        scope.launch { try { attachments.prepare(client, files) } catch (e: CancellationException) { throw e } catch (_: Exception) { } }
    }

    /** Goes up when the contacts change. */
    val contactsVersion = MutableStateFlow(0)
    val contactsAllowed get() = engine.value?.client?.auth?.credentials?.contacts == true
    @Volatile private var contactsChecked = 0L

    /** Looks for changed contacts, but not with every single message. */
    suspend fun syncContacts(atLeastEvery: Long = 15 * 60_000L) {
        val engine = engine.value ?: return
        val now = System.currentTimeMillis()
        if (now - contactsChecked in 0..<atLeastEvery) return
        contactsChecked = now
        // Contacts are an extra: a problem with them must never look like a problem with the mail.
        try { if (engine.syncContacts()) contactsVersion.update { it + 1 } } catch (e: CancellationException) { throw e } catch (_: Exception) { contactsChecked = 0 }
    }

    var batteryAsked: Boolean
        get() = prefs.getBoolean("batteryAsked", false)
        set(v) = prefs.edit { putBoolean("batteryAsked", v) }
    var noticeAsked: Boolean
        get() = prefs.getBoolean("noticeAsked", false)
        set(v) = prefs.edit { putBoolean("noticeAsked", v) }

    val username: String get() = store.get("session")?.let { JSONObject(it).optString("username") }.orEmpty()
    val lastSync: Long? get() = store.get("lastSync")?.toLong()

    init {
        context.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) { network.value = n }
            override fun onLost(n: Network) { network.update { if (it == n) null else it } }
        })
        scope.launch {
            combine(engine, network, foreground, serviceRunning) { e, n, f, s -> Triple(e, n, f || s) }
                .distinctUntilChanged()
                .collectLatest { (engine, network, wanted) ->
                    connected.value = false
                    if (engine != null && network != null && wanted) stayConnected(engine)
                }
        }
        if (engine.value != null) SyncWorker.schedule(context)
    }

    private fun makeEngine(c: Credentials, session: JSONObject? = store.get("session")?.let(::JSONObject)): SyncEngine {
        val auth = Auth(c) { vault.credentials = it }
        return SyncEngine(store, JmapClient(auth, session), onChange = { version.update { it + 1 } }, onArrived = ::arrived, conversations = { conversations })
    }

    private fun arrived(mail: List<Email>) {
        if (!foreground.value) Notifications.show(context, mail)
    }

    private suspend fun stayConnected(engine: SyncEngine) {
        var wait = 2_000L
        while (true) {
            try {
                engine.client.listen(
                    // Catch up on whatever happened while there was no connection.
                    onConnected = { connected.value = true; wait = 2_000L; syncSoon() },
                    onChange = ::syncSoon,
                )
            } catch (e: CancellationException) { throw e
            } catch (e: Unauthorized) { signInExpired.value = true; return
            } catch (_: Exception) { /* dropped: try again below */ }
            connected.value = false
            delay(wait)
            wait = (wait * 2).coerceAtMost(300_000)
        }
    }

    fun syncSoon() { scope.launch { runCatching { sync() } } }

    /** Throws when the server cannot be reached. */
    suspend fun sync() {
        val engine = engine.value ?: return
        wakeLock.acquire(60_000)
        try {
            engine.sync()
            signInExpired.value = false
            Notifications.clearRead(context, store)
            prepareAvatars()
            syncContacts()
            preparePdfs()
        } catch (e: Unauthorized) {
            signInExpired.value = true
            throw e
        } finally {
            if (wakeLock.isHeld) wakeLock.release()
        }
    }

    /** Changes the cache now and tells the server as soon as possible. */
    fun perform(op: MailOp, ids: Collection<String>) = changing { store.perform(op, ids) }
    fun label(id: String, label: String, on: Boolean) = changing { store.label(id, label, on) }

    private fun changing(change: () -> Unit) {
        change()
        version.update { it + 1 }
        syncSoon()
        SyncWorker.flush(context) // finishes the job if the app is closed or offline right now
    }

    /** Prepares a sign-in and returns the page to open in the browser. */
    suspend fun beginSignIn(server: String = OAuth.FASTMAIL): String {
        val oauth = OAuth(server)
        val pending = oauth.begin(BuildConfig.VERSION_NAME)
        vault.pending = pending
        return oauth.authorizeUrl(pending)
    }

    /** Completes a sign-in with the address the browser sent back. */
    suspend fun finishSignIn(answer: Uri) {
        val pending = vault.pending ?: throw SignInError("This sign-in has already been used. Please try again.")
        vault.pending = null // a code works only once
        val credentials = OAuth(pending.server).finish(pending, answer.queryParameterNames.associateWith(answer::getQueryParameter))
        val candidate = makeEngine(credentials, session = null)
        val session = candidate.client.session()
        // Signing in again to the same account keeps the cache and any changes still waiting to be sent.
        val known = store.get("session")?.let(::JSONObject)
        val same = known != null && listOf("apiUrl", "accountId", "username").all { known.optString(it) == session.optString(it) }
        val replaced = engine.value?.client?.auth
        replaced?.close()
        engine.value = null
        if (!same) { delay(300); store.wipe() }
        store.set("session", session.toString())
        // From here on tokens are saved as they are renewed, so the first ones have to be saved before them.
        vault.credentials = candidate.client.auth.credentials
        signInExpired.value = false
        // Even if this fails halfway, the account is signed in and the connection tries again.
        try { candidate.sync() } finally { engine.value = candidate }
        runCatching { candidate.loadIdentities() }
        if (replaced != null) scope.launch { replaced.revoke() } // the old sign-in is of no more use
        contactsChecked = 0
        syncContacts()
        SyncWorker.schedule(context)
        PushService.update(context)
    }

    suspend fun signOut() {
        val leaving = engine.value
        leaving?.client?.auth?.close()
        engine.value = null
        vault.credentials = null
        signInExpired.value = false
        SyncWorker.cancel(context)
        PushService.update(context)
        Notifications.clearAll(context)
        if (leaving != null) scope.launch { leaving.client.auth.revoke() } // tells Fastmail to forget this phone
        delay(300) // lets a running request notice before its data goes away
        store.wipe()
        defaultSender = null // its id belongs to this account
        avatars.clear()
        attachments.clear()
        version.update { it + 1 }
    }
}
