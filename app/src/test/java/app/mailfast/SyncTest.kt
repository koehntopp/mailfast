package app.mailfast

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import app.mailfast.core.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.net.ServerSocket
import java.net.URI
import java.net.HttpURLConnection

/** Runs the real client, cache and sync engine against tools/mock_jmap.py. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SyncTest {
    private lateinit var server: Process
    private lateinit var store: Store
    private lateinit var engine: SyncEngine
    private var base = ""
    private val arrived = mutableListOf<Email>()

    @Before fun start() {
        val port = ServerSocket(0).use { it.localPort }
        base = "http://127.0.0.1:$port"
        val script = listOf("tools/mock_jmap.py", "../tools/mock_jmap.py").map(::File).first { it.exists() }
        server = ProcessBuilder("python3", script.absolutePath, "$port").redirectErrorStream(true).start()
        server.inputStream.bufferedReader().readLine()
        store = Store(ApplicationProvider.getApplicationContext(), null)
        engine = connect(base)
    }

    @After fun stop() { store.close(); server.destroy() }

    private fun connect(url: String) = SyncEngine(store, JmapClient(Auth(Credentials(url, "", "", "demo")) {}), {}, { arrived += it })
    private fun http(path: String, body: JSONObject? = null): String {
        val c = URI(base + path).toURL().openConnection() as HttpURLConnection
        if (body != null) { c.requestMethod = "POST"; c.doOutput = true; c.outputStream.use { it.write(body.toString().toByteArray()) } }
        return c.inputStream.bufferedReader().readText()
    }
    private fun deliver(subject: String, box: String = "in") = JSONObject(http("/ctl/deliver",
        JSONObject().put("name", "New").put("email", "new@example.com").put("subject", subject).put("text", "Hi").put("box", box))).getString("id")
    private fun patch(id: String, key: String, vararg on: String) =
        http("/ctl/patch", JSONObject().put("id", id).put(key, JSONObject().also { o -> on.forEach { o.put(it, true) } }))
    private fun inbox() = store.list("in")
    private val seen = MailOp.Keyword("\$seen", true)

    @Test fun firstSyncFillsInboxAndBodies() = runBlocking {
        engine.sync()
        assertEquals(50, inbox().size)
        assertEquals("Briefing suggestion", inbox().first().subject)
        assertEquals(4, store.mailbox("inbox")!!.unread)
        assertTrue(store.missingBodies("in", 50).isEmpty())
        val html = store.body(inbox()[1].id)!!
        assertTrue(html.html!!.contains("cid:dot@x"))
        assertTrue(html.listed.isEmpty())
        assertEquals("agenda.txt", store.body(inbox()[0].id)!!.listed.single().name)
        assertTrue(arrived.isEmpty())
    }

    @Test fun deltaBringsOnlyDifferences() = runBlocking {
        engine.sync()
        http("/ctl/clearlog", JSONObject())
        engine.sync()
        assertEquals(listOf("Mailbox/get", "Email/changes", "Email/get", "Email/get"), JSONArray(http("/ctl/log")).strings())
        val fresh = deliver("Fresh")
        val read = inbox()[0].id
        patch(read, "keywords", "\$seen")
        patch(inbox()[1].id, "mailboxIds", "ar")
        engine.sync()
        assertEquals("Fresh", inbox().first().subject)
        assertEquals(listOf(fresh), arrived.map { it.id })
        assertNotNull(store.body(fresh))
        assertFalse(store.email(read)!!.isUnread)
        assertEquals(50, inbox().size)
    }

    @Test fun olderMailMovedInDoesNotHideAGap() = runBlocking {
        engine.sync()
        patch("M1", "mailboxIds", "in", "tv") // the oldest message, far below the loaded window
        engine.sync()
        assertNotNull(store.email("M1"))
        assertFalse(inbox().any { it.id == "M1" })
    }

    @Test fun pagingReachesTheEndWithoutGaps() = runBlocking {
        engine.sync()
        var rounds = 0
        while (!store.reachedEnd("in") && rounds++ < 10) engine.loadMore("in")
        assertEquals(138, inbox().size)
        assertEquals(inbox().sortedByDescending { it.receivedAt }.map { it.id }.toSet().size, inbox().size)
    }

    @Test fun offlineChangesSurviveAndAreDelivered() = runBlocking {
        engine.sync()
        val id = inbox()[0].id
        val offline = connect("http://127.0.0.1:1")
        store.perform(seen, listOf(id))
        store.perform(MailOp.Move("in", "ar"), listOf(id))
        assertEquals(3, store.mailbox("inbox")!!.unread)
        assertThrows(java.io.IOException::class.java) { runBlocking { offline.sync() } }
        assertEquals(2, store.nextOps(10).size)
        assertFalse(inbox().any { it.id == id })
        engine.sync()
        assertTrue(store.nextOps(10).isEmpty())
        store.wipe()
        connect(base).run { sync(); openMailbox("ar") }
        assertEquals(id, store.list("ar").single().id)
        assertFalse(store.email(id)!!.isUnread)
    }

    @Test fun rejectedChangeFallsBackToServer() = runBlocking {
        engine.sync()
        val gone = Email.of(inbox()[0].json().put("id", "ghost"))
        store.transaction { store.merge(gone) }
        store.perform(seen, listOf("ghost"))
        engine.sync()
        assertNull(store.email("ghost"))
        assertTrue(store.nextOps(10).isEmpty())
    }

    @Test fun lostHistoryTriggersFullSync() = runBlocking {
        engine.sync()
        deliver("While away")
        http("/ctl/forget", JSONObject())
        engine.sync()
        assertEquals("While away", inbox().first().subject)
        assertEquals(50, inbox().size)
    }

    @Test fun favouritesIncludeOldMailAndStayCurrent() = runBlocking {
        engine.sync()
        assertEquals(listOf("Briefing suggestion", "Older message 100"), store.starred("in").map { it.subject })
        assertFalse(inbox().any { it.subject == "Older message 100" }) // too old for the loaded part of the list
        patch("M5", "keywords", "\$seen", "\$flagged") // starred on another device, never seen here
        engine.sync()
        assertEquals(3, store.starred("in").size)
        store.perform(MailOp.Keyword("\$flagged", false), store.starred("in").map { it.id })
        assertTrue(store.starred("in").isEmpty())
        engine.sync()
        store.wipe()
        connect(base).sync()
        assertTrue(store.starred("in").isEmpty())
    }

    @Test fun picturesAreStoredAndAskedForOnce() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        http("/ctl/clearlog", JSONObject())
        val avatars = Avatars(context)
        assertNull(avatars.stored("news@example.com"))
        avatars.prepare(listOf("news@example.com", "News@Example.com", "fred@example.com"), base)
        assertNotNull(avatars.stored("news@example.com"))
        val restarted = Avatars(context)
        assertNotNull(restarted.stored("news@example.com"))
        assertNull(restarted.load("fred@example.com", base))
        assertEquals("two addresses, two requests", 2, JSONArray(http("/ctl/log")).strings().count { it == "avatar" })
        restarted.clear()
        assertNull(restarted.stored("news@example.com"))
    }

    private val mx = "phl-mx-01.messagingengine.com;"
    private val bimi = "$mx bimi=pass header.d=shop.example header.selector=default policy.authority=pass policy.mark-type=\"Registered Mark\""
    private val dmarc = "$mx dkim=pass header.d=shop.example; dmarc=pass policy.applied-disposition=none (p=reject,d=none) header.from=shop.example; spf=pass"
    private fun brand(vararg headers: String, from: String = "news@shop.example") = Bimi.brand(headers.toList(), listOf(Address("Shop", from)))

    @Test fun logosNeedFastmailsOwnVerdict() {
        val logo = "default._bimi.shop.example"
        assertEquals(logo, brand("$mx x-csa=none", bimi, "$mx arc=none", dmarc))
        assertEquals("a subdomain may use its parent's logo", logo,
            brand(bimi, dmarc.replace("header.from=shop", "header.from=mail.shop"), from = "a@Mail.Shop.example"))
        val refused = mapOf(
            "no headers" to brand(),
            "no dmarc" to brand(bimi),
            "dmarc failed" to brand(bimi, dmarc.replace("dmarc=pass", "dmarc=fail")),
            "no certificate" to brand(bimi.replace("authority=pass", "authority=none"), dmarc),
            "bimi skipped" to brand("$mx bimi=skipped (bimi=pass policy.authority=pass)", dmarc),
            "other sender" to brand(bimi, dmarc, from = "a@evil.example"),
            "similar ending" to brand(bimi, dmarc.replace("header.from=shop", "header.from=evilshop"), from = "a@evilshop.example"),
            "logo of another domain" to brand(bimi.replace("header.d=shop", "header.d=bank"), dmarc),
            "another server's word" to brand(bimi.replace(mx, "mx.evil.example;"), dmarc.replace(mx, "mx.evil.example;")),
            "lookalike server" to brand(bimi.replace(mx, "evilmessagingengine.com;"), dmarc.replace(mx, "evilmessagingengine.com;")),
            "forged copy below the real one" to brand("$mx bimi=none", dmarc.replace("dmarc=pass", "dmarc=fail"), bimi, dmarc),
            "forged copy after a foreign header" to brand("$mx x-csa=none", "mx.evil.example; spf=pass", bimi, dmarc),
            "verdict inside a comment" to brand("$mx spf=pass (; bimi=pass header.d=shop.example policy.authority=pass;)", dmarc),
            "verdict inside quotes" to brand("$mx spf=pass smtp.mailfrom=\"; bimi=pass header.d=shop.example policy.authority=pass;\"", dmarc),
        )
        assertEquals(emptyMap<String, String?>(), refused.filterValues { it != null })
        assertNull("two senders", Bimi.brand(listOf(bimi, dmarc), listOf(Address(null, "a@shop.example"), Address(null, "b@shop.example"))))
    }

    private fun company(domain: String, svg: String, auth: JSONArray? = null) = JSONObject(http("/ctl/deliver", JSONObject().put("name", "Shop")
        .put("email", "news@$domain").put("subject", domain).put("text", "Hi").put("svg", svg).putOpt("auth", auth))).getString("id")

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) fun logosArriveWithTheMailOnce() = runBlocking {
        val svg = "<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 10 10'><rect width='10' height='10' fill='#ff0000'/></svg>"
        engine.sync()
        company("shop.example", svg)
        company("shop.example", svg)
        company("broken.example", "<svg this is not XML")
        val fake = company("fake.example", svg, JSONArray(listOf("mx.evil.example; bimi=pass header.d=fake.example policy.authority=pass; dmarc=pass header.from=fake.example")))
        engine.sync()
        assertNull(store.email(fake)!!.brand)
        assertEquals(setOf("default._bimi.shop.example", "default._bimi.broken.example"), store.brands().keys)
        val avatars = Avatars(ApplicationProvider.getApplicationContext())
        var asked = 0
        repeat(2) { avatars.prepareLogos(store.brands()) { ids -> asked += ids.size; engine.logos(ids) } }
        assertEquals("one message per logo, and only once", 2, asked)
        val logo = avatars.storedLogo("default._bimi.shop.example")!!.asAndroidBitmap()
        assertEquals(0xFFFF0000.toInt(), logo.getPixel(logo.width / 2, logo.height / 2))
        assertNull(avatars.storedLogo("default._bimi.broken.example"))
        // A change from another device must not lose the logo.
        val id = store.brands().getValue("default._bimi.shop.example")
        patch(id, "keywords", "\$seen")
        engine.sync()
        assertFalse(store.email(id)!!.isUnread)
        assertEquals("default._bimi.shop.example", store.email(id)!!.brand)
        avatars.clear()
    }

    @Test fun updateFromVersion1RefreshesTheList() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        fun open() = Store(context, "old.db")
        store.close()
        store = open(); engine = connect(base); engine.sync()
        val waiting = inbox()[0].id
        store.perform(seen, listOf(waiting))
        store.writableDatabase.version = 1
        store.close()
        store = open(); engine = connect(base)
        assertEquals("the old list stays until the new one is here", 50, inbox().size)
        assertNull(store.emailState)
        engine.sync()
        assertEquals(50, inbox().size)
        assertFalse(store.email(waiting)!!.isUnread)
        assertTrue(store.nextOps(1).isEmpty())
    }

    @Test fun searchAsksTheServer() = runBlocking {
        engine.sync()
        assertEquals("Older message 129", engine.search("message 129").single().subject)
        assertEquals("Your ticket 1", engine.search("ticket 1").single().subject)
    }

    @Test fun sendingMovesToSentAndFailureLeavesNothing() = runBlocking {
        engine.sync()
        engine.loadIdentities()
        val me = store.identities.single()
        val file = engine.client.upload("a.txt", okhttp3.RequestBody.create(null, "hello"))
        engine.send(Draft(to = "Bob <bob@example.com>", subject = "Hi", text = "Hello", attachments = listOf(file)), me)
        assertThrows(MethodError::class.java) { runBlocking { engine.send(Draft(to = "reject@example.com", subject = "No"), me) } }
        engine.sync()
        engine.openMailbox("se"); engine.openMailbox("dr")
        assertEquals("Hi", store.list("se").single().subject)
        assertTrue(store.list("dr").isEmpty())
    }

    @Test fun pushReportsNewMail() = runBlocking {
        engine.sync()
        val connected = CompletableDeferred<Unit>()
        val changed = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.IO) { engine.client.listen({ connected.complete(Unit) }, { changed.complete(Unit) }) }
        withTimeout(5_000) { connected.await() }
        deliver("Pushed")
        withTimeout(5_000) { changed.await() }
        withTimeout(5_000) { job.cancelAndJoin() } // closing must not hang on the open stream
    }

    @Test fun wrongTokenIsReported() {
        val bad = JmapClient(Auth(Credentials(base, "c", "nope", "nope")) {})
        assertThrows(Unauthorized::class.java) { runBlocking { bad.session() } }
    }

    /** Stands in for the browser: opens the page and returns the address behind one of its links. */
    private fun browse(page: String, link: String): Map<String, String?> {
        val html = URI(page).toURL().readText()
        val address = Regex("href=\"([^\"]+)\">$link<").find(html)!!.groupValues[1].replace("&amp;", "&")
        assertTrue(address.startsWith(OAuth.REDIRECT + "?"))
        val uri = android.net.Uri.parse(address)
        return uri.queryParameterNames.associateWith(uri::getQueryParameter)
    }

    @Test fun signInAndRenewal() = runBlocking<Unit> {
        val oauth = OAuth(base)
        val pending = oauth.begin("test")
        val saved = mutableListOf(oauth.finish(pending, browse(oauth.authorizeUrl(pending), "Allow")))
        val client = JmapClient(Auth(saved[0]) { saved += it })
        engine = SyncEngine(store, client, {}, {})
        engine.sync()
        assertEquals(50, inbox().size)
        http("/ctl/expire", JSONObject())
        http("/ctl/clearlog", JSONObject())
        coroutineScope { repeat(5) { launch(Dispatchers.IO) { client.call(MethodCall("Mailbox/get", JSONObject(), "m")) } } }
        assertEquals("five failures, one renewal", 1, JSONArray(http("/ctl/log")).strings().count { it == "refresh_token" })
        assertEquals(2, saved.size)
        // What was saved last is what works after a restart, also for the push connection.
        http("/ctl/expire", JSONObject())
        val restarted = JmapClient(Auth(saved.last()) { saved += it })
        val connected = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.IO) { restarted.listen({ connected.complete(Unit) }, {}) }
        withTimeout(5_000) { connected.await() }
        job.cancelAndJoin()
        assertEquals(3, saved.size)
        // Signing out ends it for good.
        restarted.auth.revoke()
        assertThrows(Unauthorized::class.java) { runBlocking { restarted.call(MethodCall("Mailbox/get", JSONObject(), "m")) } }
    }

    @Test fun suspiciousOrDeniedSignInsAreRefused() {
        val oauth = OAuth(base)
        val pending = runBlocking { oauth.begin("test") }
        val good = browse(oauth.authorizeUrl(pending), "Allow")
        fun refused(answer: Map<String, String?>, p: PendingSignIn = pending) =
            assertThrows(SignInError::class.java) { runBlocking { oauth.finish(p, answer) } }.message!!
        refused(good + ("state" to "other"))
        refused(good + ("iss" to "https://evil.example.com"))
        refused(good - "iss")
        assertEquals("Sign-in was cancelled.", refused(browse(oauth.authorizeUrl(pending), "Deny")))
        refused(good, pending.copy(verifier = "x".repeat(43))) // a stolen code is useless without the verifier
    }

    @Test fun bigBodiesFitTheDatabase() {
        val big = Body("x".repeat(5_000_000), "é", emptyList(), false)
        store.setBody("big", big)
        assertEquals(big, store.body("big"))
    }

    @Test fun addresses() {
        assertEquals(listOf(Address("Doe, Jane", "j@x.org"), Address(null, "b@y.org")), Address.parse("\"Doe, Jane\" <j@x.org>, b@y.org,"))
        assertNull(Address.parse("nonsense"))
        assertEquals("a\nb & c", "<style>x</style><p>a</p>b &amp; c".htmlToText())
    }
}
