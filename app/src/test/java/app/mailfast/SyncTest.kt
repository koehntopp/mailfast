package app.mailfast

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import app.mailfast.background.Notifications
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
        okhttp3.OkHttp.initialize(ApplicationProvider.getApplicationContext()) // Android does this when the app starts
        val port = ServerSocket(0).use { it.localPort }
        base = "http://127.0.0.1:$port"
        val script = listOf("tools/mock_jmap.py", "../tools/mock_jmap.py").map(::File).first { it.exists() }
        server = ProcessBuilder("python3", script.absolutePath, "$port").redirectErrorStream(true).start()
        server.inputStream.bufferedReader().readLine()
        store = Store(ApplicationProvider.getApplicationContext(), null)
        engine = connect(base)
    }

    @After fun stop() { store.close(); server.destroy() }

    private fun connect(url: String) = SyncEngine(store, JmapClient(Auth(Credentials(url, "", "", "demo", contacts = true)) {}), {}, { arrived += it })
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

    @Test fun smallPdfsAreFetchedAheadOnce() = runBlocking {
        engine.sync()
        fun file(name: String, type: String, size: Int) = JSONObject().put("name", name).put("type", type).put("size", size).put("data", "JVBERi0=")
        http("/ctl/deliver", JSONObject().put("name", "A").put("email", "a@example.com").put("subject", "Files").put("text", "Hi").put("files", JSONArray(listOf(
            file("small.pdf", "application/pdf", 9), file("../../odd.PDF", "application/octet-stream", 9), file("large.pdf", "application/pdf", 9_000_000), file("notes.txt", "text/plain", 9)))))
        engine.sync()
        val all = store.body(inbox().first { it.subject == "Files" }.id)!!.listed
        assertEquals(listOf(true, true, true, false), all.map(Attachments::isPdf))
        val attachments = Attachments(ApplicationProvider.getApplicationContext())
        attachments.clear()
        Attachments.supported = false
        attachments.prepare(engine.client, all)
        assertFalse("not fetched where they cannot be shown", all.any(attachments::isHere))
        Attachments.supported = true
        repeat(2) { attachments.prepare(engine.client, all) }
        assertEquals("only the small PDFs", listOf(true, true, false, false), all.map(attachments::isHere))
        fun downloads() = JSONArray(http("/ctl/log")).strings().count { it == "download" }
        assertEquals("and only once", 2, downloads())
        val file = attachments.file(engine.client, all[1])
        assertEquals("%PDF-", file.readText())
        assertTrue("a name cannot leave the folder", file.canonicalPath.startsWith(File(ApplicationProvider.getApplicationContext<Application>().cacheDir, "attachments").canonicalPath + "/"))
        assertEquals(2, downloads())
        attachments.clear()
        assertFalse(attachments.isHere(all[0]))
    }

    @Test fun attachmentsAreSavedToDownloads() = runBlocking {
        engine.sync()
        http("/ctl/deliver", JSONObject().put("name", "A").put("email", "a@example.com").put("subject", "Keep").put("text", "Hi").put("files", JSONArray(listOf(
            JSONObject().put("name", "notes.txt").put("type", "text/plain").put("size", 5).put("data", "aGVsbG8=")))))
        engine.sync()
        val a = store.body(inbox().first { it.subject == "Keep" }.id)!!.listed.single()
        val context = ApplicationProvider.getApplicationContext<Application>()
        val attachments = Attachments(context)
        val name = attachments.save(engine.client, a)
        assertTrue(name, name.startsWith("notes"))
        val resolver = context.contentResolver
        val saved = resolver.query(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, arrayOf(android.provider.MediaStore.Downloads._ID, android.provider.MediaStore.Downloads.DISPLAY_NAME), null, null, null)!!.use { c ->
            buildList { while (c.moveToNext()) if (c.getString(1) == name) add(android.content.ContentUris.withAppendedId(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0))) }
        }.single()
        assertEquals("hello", resolver.openInputStream(saved)!!.use { it.readBytes().decodeToString() })
        attachments.clear()
    }

    @Test fun sharesBecomeDraftsButNeverWithOurOwnFiles() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val own = context.packageName
        fun share(vararg files: String) = Shared.of(context, Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(files.map(Uri::parse))))!!
        val page = Shared.of(context, Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_SUBJECT, "A\npage").putExtra(Intent.EXTRA_TEXT, "https://example.com"))!!
        assertEquals(Draft(subject = "A page", text = "https://example.com"), page.draft)
        assertEquals(listOf("content://photos/1", "content://photos/2"), share("content://photos/1", "content://photos/2", "content://photos/1").files.map { it.toString() })
        assertTrue(share("file:///data/data/$own/databases/mail", "content://$own.files/attachments/a", "content://0@$own.files/attachments/a").isEmpty)
        assertNull("an old share", Shared.of(context, Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, "x").addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)))
        assertNull(Shared.of(context, Intent(Intent.ACTION_MAIN)))
        val old = Draft(to = "a@example.com", subject = "Mine", text = "Hello")
        assertEquals(old.copy(text = "Hello\n\nhttps://example.com"), page.addTo(old))
    }

    @Test fun aRowShowsOnlyLabelsThatSaySomething() = runBlocking {
        engine.sync()
        fun box(id: String, role: String?) = Mailbox(id, id, role, null, 0, 0)
        val all = listOf(box("in", "inbox"), box("work", null), box("home", null), box("other", null))
        val e = inbox().first().copy(mailboxIds = setOf("in", "home", "work", "gone"))
        assertEquals(listOf("work", "home"), e.labels(all, "in").map { it.id })
        assertEquals("not the label being looked at", listOf("home"), e.labels(all, "work").map { it.id })
        assertEquals("both in search results", 2, e.labels(all, null).size)
    }

    @Test fun labelsAreAddedAndRemovedOneByOne() = runBlocking {
        engine.sync()
        val id = inbox()[0].id
        fun boxes() = store.email(id)!!.mailboxIds
        store.label(id, "tv", true)
        store.label(id, "rc", true)
        assertEquals("the inbox is not lost", setOf("in", "tv", "rc"), boxes())
        val waiting = store.nextOps(10).map { it.op }
        assertEquals("changes can be stored and read back", waiting, waiting.map { MailOp.of(it.json()) })
        engine.sync()
        assertEquals(setOf("in", "tv", "rc"), boxes())
        store.label(id, "tv", false)
        store.perform(MailOp.Label("in", false), listOf(id))
        engine.sync()
        assertEquals(setOf("rc"), boxes())
        store.label(id, "rc", false)
        assertEquals("mail must be somewhere", setOf("ar"), boxes())
        engine.sync()
        assertTrue(store.nextOps(10).isEmpty())
        store.wipe()
        connect(base).run { sync(); openMailbox("ar") }
        assertEquals("the server agrees", setOf("ar"), boxes())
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

    @Test fun websitesNeedAConfirmedSender() {
        fun site(vararg headers: String, from: String = "news@shop.example") = Bimi.site(headers.toList(), listOf(Address("Shop", from)))
        val signed = "$mx dkim=pass (2048-bit key) header.d=mg.shop.example; dmarc=none header.from=shop.example"
        assertEquals("no logo certificate needed", "shop.example", site(dmarc))
        assertEquals("always the main domain", "shop.example", site(dmarc.replace("header.from=shop", "header.from=you123.shop"), from = "a@you123.shop.example"))
        assertEquals("shop.co.uk", site(dmarc.replace("shop.example", "mail.shop.co.uk"), from = "a@mail.shop.co.uk"))
        assertEquals("no policy, but signed by the company", "shop.example", site(signed))
        val refused = mapOf(
            "no headers" to site(),
            "dmarc failed" to site(dmarc.replace("dmarc=pass", "dmarc=fail")),
            "signed by another" to site(signed.replace("mg.shop", "mg.other")),
            "signed, but failed the policy" to site(signed.replace("dmarc=none", "dmarc=fail")),
            "other sender" to site(dmarc, from = "a@evil.example"),
            "another server's word" to site(dmarc.replace(mx, "mx.evil.example;")),
            "mail provider" to site(dmarc.replace("shop.example", "gmail.com"), from = "a@gmail.com"),
            "mail provider in another country" to site(dmarc.replace("shop.example", "yahoo.co.uk"), from = "a@yahoo.co.uk"),
        )
        assertEquals(emptyMap<String, String?>(), refused.filterValues { it != null })
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) fun websiteIconsAreFetchedOnce() = runBlocking {
        engine.sync()
        fun mail(domain: String) = company(domain, "", JSONArray(listOf(dmarc.replace("shop.example", domain))))
        val id = mail("mail.paper.example")
        mail("market.example"); mail("nothing.example")
        engine.sync()
        assertEquals("paper.example", store.email(id)!!.site)
        val avatars = Avatars(ApplicationProvider.getApplicationContext())
        val sites = inbox().mapNotNull { it.site }
        assertEquals(setOf("paper.example", "market.example", "nothing.example"), sites.toSet())
        avatars.prepareSites(sites, base)
        assertNotNull("named by the page", avatars.storedSite("paper.example"))
        assertNotNull("in the usual place", avatars.storedSite("market.example"))
        assertNull(avatars.storedSite("nothing.example"))
        val asked = JSONArray(http("/ctl/log")).strings().filter { it.startsWith("/site/") }
        assertEquals("one request where the usual place is enough", 1, asked.count { "market" in it })
        avatars.prepareSites(sites, base)
        assertEquals("answers are kept, also the empty ones", asked.size, JSONArray(http("/ctl/log")).strings().count { it.startsWith("/site/") })
        avatars.clear()
        assertThrows("nothing inside the home network", java.io.IOException::class.java) { SiteIcons(okhttp3.OkHttpClient()).find("127.0.0.1") }
        for (a in listOf("127.0.0.1", "10.0.0.5", "192.168.1.1", "172.16.0.1", "169.254.1.1", "100.64.0.1", "::1", "fd00::1", "fe80::1"))
            assertFalse(a, isPublic(java.net.InetAddress.getByName(a)))
        assertTrue(isPublic(java.net.InetAddress.getByName("8.8.8.8")))
        // A change from another device must not lose the website.
        patch(id, "keywords", "\$seen"); engine.sync()
        assertEquals("paper.example", store.email(id)!!.site)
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

    @Test fun fullRefreshStillReportsNewMail() = runBlocking {
        engine.sync()
        assertTrue("a first sync is not news", arrived.isEmpty())
        Thread.sleep(1100) // the server counts in whole seconds
        val fresh = deliver("While away")
        http("/ctl/forget", JSONObject())
        engine.sync()
        assertEquals(listOf(fresh), arrived.map { it.id })
        store.emailState = null
        engine.sync()
        assertEquals("reported once", 1, arrived.size)
    }

    @Test fun onlyUnreadMailPutsADotOnTheIcon() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        Notifications.createChannels(context)
        val manager = context.getSystemService(android.app.NotificationManager::class.java)
        fun dot(unread: Int) = manager.getNotificationChannel(Notifications.service(context, unread).channelId).canShowBadge()
        assertFalse(dot(0))
        assertTrue(dot(3))
        assertEquals(3, Notifications.service(context, 3).number)
        assertEquals("1 unread message", Notifications.service(context, 1).extras.getString("android.title"))
    }

    @Test fun theAppKnowsWhetherItsNoticeIsHidden() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        Notifications.createChannels(context)
        assertTrue(Notifications.connectionShown(context))
        val id = Notifications.service(context, 0).channelId
        assertEquals(id, Notifications.connectionSettings(context).getStringExtra(android.provider.Settings.EXTRA_CHANNEL_ID))
        val manager = context.getSystemService(android.app.NotificationManager::class.java)
        fun shown() = manager.activeNotifications.map { it.id to it.notification.channelId }
        Notifications.update(context, 3, Notifications.SERVICE_ID) { fail() }
        assertEquals(listOf(Notifications.SERVICE_ID to "unread"), shown())
        manager.getNotificationChannel(id).importance = android.app.NotificationManager.IMPORTANCE_NONE
        assertFalse(Notifications.connectionShown(context))
        Notifications.update(context, 3, Notifications.SERVICE_ID) { assertEquals(Notifications.HIDDEN_ID, it); manager.cancel(Notifications.SERVICE_ID) }
        assertEquals("the unread notice now stands alone", listOf("unread"), shown().map { it.second })
        Notifications.update(context, 0, Notifications.HIDDEN_ID) { fail() }
        assertTrue(shown().isEmpty())
    }

    @Test fun contactsAreFetchedOnceAndFound() = runBlocking {
        engine.sync()
        assertTrue(engine.syncContacts())
        assertEquals("one entry per address, none for cards without one", 5, store.contactCount())
        http("/ctl/clearlog", JSONObject())
        assertFalse(engine.syncContacts())
        assertEquals("nothing changed, one request", listOf("ContactCard/get"), JSONArray(http("/ctl/log")).strings())
        val people = store.people()
        fun find(typed: String, vararg without: String) = people.find(typed, without.toSet()).map { it.formatted }
        assertEquals("accents do not matter, preferred address first", listOf("Zoë Köhler <zoe@example.com>", "Zoë Köhler <zoe.work@example.com>"), find("kohl"))
        assertEquals(listOf("Zoë Köhler <zoe.work@example.com>"), find("zoë kö", "zoe@example.com"))
        assertEquals("the parts of a name are put in order", listOf("Anna Meyer <am@example.com>"), find("mey an"))
        assertEquals("nickname", listOf("Anna Meyer <am@example.com>"), find("mum"))
        assertEquals("company", listOf("Railway Company <tickets@example.com>"), find("railw"))
        assertEquals("a contact replaces the same address from mail", listOf("Alisa Gito-Contact <Alisa@example.com>"), find("gito"))
        assertEquals("people from mail are still found", listOf("Nawimbe Mbape <nawimbe@example.com>"), find("mbape"))
        assertEquals("beginnings of words come before the middle", "Anna Meyer <am@example.com>", find("am").first())
        assertTrue(find(" ").isEmpty())
        http("/ctl/contact", JSONObject("""{"id":"K9","name":{"full":"New Friend"},"emails":{"x":{"address":"nf@example.com"}}}"""))
        assertTrue(engine.syncContacts())
        assertEquals(1, store.people().find("new friend").size)
        store.wipe()
        assertEquals(0, store.contactCount())
    }

    @Test fun olderSignInsKeepWorkingWithoutContacts() = runBlocking {
        val old = Credentials.of(JSONObject().put("server", base).put("clientId", "").put("refresh", "").put("access", "demo"))
        assertFalse(old.contacts)
        val before = SyncEngine(store, JmapClient(Auth(old) {}), {}, {})
        before.sync()
        assertFalse(before.syncContacts())
        assertFalse(JSONArray(http("/ctl/log")).strings().any { it.startsWith("Contact") })
        assertEquals(1, store.people().find("mbape").size)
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

    @Test fun senderIsPickedThenDefaultThenAccount() {
        val account = Identity("I1", "Demo", "demo@example.com")
        val alias = Identity("I2", "Demo", "alias@example.com")
        val all = listOf(alias, account)
        assertEquals(account, senderFor(all, null, null, "Demo@example.com"))
        assertEquals(alias, senderFor(all, null, "I2", "demo@example.com"))
        assertEquals(account, senderFor(all, "I1", "I2", "demo@example.com"))
        assertEquals(account, senderFor(all, null, "gone", "demo@example.com"))
        assertEquals(alias, senderFor(all, null, null, "other@example.com"))
        assertNull(senderFor(emptyList(), null, "I2", "demo@example.com"))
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

    private fun say(subject: String, thread: String, vararg more: Pair<String, Any>) = JSONObject(http("/ctl/deliver",
        JSONObject().put("name", "Ann").put("email", "ann@example.com").put("subject", subject).put("text", "Hi").put("thread", thread).also { o -> more.forEach { (k, v) -> o.put(k, v) } })).getString("id")

    @Test fun aConversationIsOneRowWithAllItsParts() = runBlocking {
        val day = 24 * 60
        val ancient = say("Plans", "T", "ago" to 90 * day, "keywords" to JSONArray(listOf("\$seen"))) // far below the loaded part of the inbox
        val sent = say("Re: Plans", "T", "ago" to 80 * day, "box" to "se", "keywords" to JSONArray(listOf("\$seen")))
        val binned = say("Re: Plans", "T", "ago" to 70 * day, "box" to "tr")
        val fresh = say("Re: Plans", "T")
        engine.sync()
        val row = store.conversations("in").first()
        assertEquals("T", row.id)
        assertEquals("the old one is in this folder too", listOf(fresh, ancient), row.mail.map { it.id })
        assertEquals("the reply counts, the deleted one does not", 3, row.size)
        assertTrue(row.isUnread)
        assertFalse("the plain list still stops where it may have gaps", inbox().any { it.id == ancient })
        assertEquals(listOf(ancient, sent, binned, fresh), store.thread("T").map { it.id })
        assertEquals(listOf(binned), store.conversations("tr").single().mail.map { it.id })
        assertEquals(1, store.conversations("tr").single().size)

        // Known conversations cost nothing more.
        http("/ctl/clearlog", JSONObject())
        engine.sync()
        assertFalse("Thread/get" in JSONArray(http("/ctl/log")).strings())
        // Archiving the row leaves nothing of it behind.
        store.perform(MailOp.Move("in", "ar"), row.mail.map { it.id })
        engine.sync()
        assertFalse(store.conversations("in").any { it.id == "T" })
        // A new message brings the row back, with itself only, and the conversation is still whole.
        val again = say("Re: Plans", "T")
        engine.sync()
        assertEquals(listOf(again), store.conversations("in").first().mail.map { it.id })
        assertEquals(4, store.conversations("in").first().size)
        store.perform(MailOp.Destroy, listOf(again))
        assertEquals(4, store.thread("T").size)
    }

    @Test fun conversationsCoverTheSameMailAsTheList() = runBlocking {
        engine.sync()
        val rows = store.conversations("in")
        assertEquals(inbox().map { it.id }, rows.flatMap { it.mail }.map { it.id })
        assertEquals(listOf("Briefing suggestion", "Older message 100"), store.conversations("in", starred = true).map { it.newest.subject })
        assertEquals(30, store.conversations("in", limit = 30).size)
        while (!store.reachedEnd("in")) engine.loadMore("in")
        assertEquals(138, store.conversations("in").size)
    }

    @Test fun aReplyJoinsItsConversation() = runBlocking {
        engine.sync()
        val first = inbox()[2]
        engine.send(Draft(to = "fred@example.com", subject = "Re: " + first.subject, text = "Yes", inReplyTo = first.messageId, references = first.messageId), Identity("I1", "Demo User", "demo@example.com"))
        engine.sync()
        assertEquals(listOf(first.subject, "Re: " + first.subject), store.thread(first.threadId).map { it.subject })
        assertEquals(2, store.conversations("in").first { it.id == first.threadId }.size)
    }

    @Test fun aStarOnAnyMessageMakesAFavourite() = runBlocking {
        val received = say("Trip", "S", "ago" to 9)
        val sent = say("Re: Trip", "S", "ago" to 8, "box" to "se")
        engine.sync()
        fun favourite() = store.conversations("in", starred = true).any { it.id == "S" && it.isStarred }
        fun starred() = store.conversations("in").first { it.id == "S" }.isStarred
        assertFalse(favourite() || starred())
        for (id in listOf(sent, received)) {
            store.perform(MailOp.Keyword("\$flagged", true), listOf(id))
            assertTrue(favourite() && starred())
            store.perform(MailOp.Keyword("\$flagged", false), listOf(id))
            assertFalse(favourite() || starred())
        }
        engine.sync() // or the changes still waiting here would be sent after the next one, and win
        patch(sent, "keywords", "\$flagged") // set in Fastmail, or on another device
        engine.sync()
        assertTrue(favourite() && starred())
    }

    @Test fun oldConversationsAreFavouritesWhereverTheirStarIs() = runBlocking {
        val old = 200_000 // minutes: far below the loaded part of the inbox
        say("Trip", "S", "ago" to old + 2, "keywords" to JSONArray(listOf("\$seen")))
        say("Re: Trip", "S", "ago" to old + 1, "box" to "se", "keywords" to JSONArray(listOf("\$seen", "\$flagged")))
        say("Later", "L", "ago" to old + 4, "keywords" to JSONArray(listOf("\$seen")))
        val reply = say("Re: Later", "L", "ago" to old + 3, "box" to "se", "keywords" to JSONArray(listOf("\$seen")))
        engine.sync()
        fun favourites() = store.conversations("in", starred = true).map { it.id }
        assertTrue("a star that was there before", "S" in favourites())
        assertFalse("L" in favourites())
        patch(reply, "keywords", "\$seen", "\$flagged")
        engine.sync()
        assertTrue("a star set later, on a message this phone had never seen", "L" in favourites())
        patch(reply, "keywords", "\$seen")
        engine.sync()
        assertFalse("and taken away again", "L" in favourites())
    }

    @Test fun aServerThatCannotSearchByConversationStillDeliversMail() = runBlocking {
        http("/ctl/plain", JSONObject())
        engine.sync()
        assertEquals(50, inbox().size)
        assertEquals(2, store.conversations("in", starred = true).size)
    }

    @Test fun conversationsCanBeSwitchedOff() = runBlocking {
        say("Plans", "T", "ago" to 200_000)
        say("Re: Plans", "T")
        SyncEngine(store, engine.client, {}, {}, { false }).sync()
        assertEquals(1, store.thread("T").size)
        assertFalse("Thread/get" in JSONArray(http("/ctl/log")).strings())
        engine.sync() // switched on again
        assertEquals(2, store.thread("T").size)
    }

    @Test fun mailingListsSayHowToLeave() = runBlocking {
        fun way(vararg links: String, oneClick: Boolean = false) = Unsubscribe(links.toList(), oneClick).way
        val web = "https://list.example/u?id=1"
        assertTrue(way("mailto:out@list.example", web, oneClick = true) is Unsubscribe.Click)
        assertTrue("without the promise of one click, only a person can do it there", way(web) is Unsubscribe.Page)
        assertTrue("never by plain http", way("http://list.example/u", oneClick = true) is Unsubscribe.Page)
        assertEquals(Unsubscribe.Mail("out@list.example", "leave me+you", "a\nb"), way(web, "mailto:out@list.example?subject=leave%20me+you&body=a%0Ab&bcc=x@evil.example"))
        assertEquals(Unsubscribe.Mail("out@list.example", "unsubscribe", "unsubscribe"), way("mailto:out@list.example"))
        assertEquals("a B", (way("mailto:out@list.example?subject=a%0D%0AB") as Unsubscribe.Mail).subject)
        assertNull(way("mailto:a@list.example,b@list.example"))
        assertNull(way("javascript:alert(1)", "mailto:"))

        say("News", "N", "unsubscribe" to JSONArray(listOf(web)), "oneClick" to true)
        engine.sync()
        assertTrue(inbox().first().unsubscribe!!.way is Unsubscribe.Click)
        assertNull("most mail is from no list", inbox()[1].unsubscribe)

        http("/ctl/clearlog", JSONObject())
        val client = okhttp3.OkHttpClient()
        Unsubscribe.click(client, okhttp3.HttpUrl.Builder().scheme("http").host("127.0.0.1").port(URI(base).port).addPathSegment("leave").build())
        assertEquals(listOf("/leave List-Unsubscribe=One-Click"), JSONArray(http("/ctl/log")).strings())
        fun refused(c: okhttp3.OkHttpClient, path: String) = assertThrows(java.io.IOException::class.java) {
            Unsubscribe.click(c, okhttp3.HttpUrl.Builder().scheme("http").host("127.0.0.1").port(URI(base).port).addPathSegment(path).build())
        }
        refused(client, "leave-moved")
        refused(client.publicOnly(), "leave")
        assertEquals("nothing inside the home network is asked", 2, JSONArray(http("/ctl/log")).length())
    }

    @Test fun swipingFollowsTheListAsItWasOpened() {
        val r = Reading.of("b", listOf("a", "b", "c"), false)
        assertEquals(1, r.start)
        r.extend(listOf("new", "a", "c", "d", "b", "e")) // new mail and one that moved do not disturb the order
        assertEquals(listOf("a", "b", "c", "d", "e"), r.ids)
        r.extend(listOf("x", "y")) // the last one left the folder
        assertEquals(5, r.ids.size)
        val alone = Reading.of("z", listOf("a"), false)
        assertEquals(listOf("z"), alone.ids)
        assertEquals(0, alone.start)
    }

    @Test fun addresses() {
        assertEquals(listOf(Address("Doe, Jane", "j@x.org"), Address(null, "b@y.org")), Address.parse("\"Doe, Jane\" <j@x.org>, b@y.org,"))
        assertNull(Address.parse("nonsense"))
        assertEquals("a\nb & c", "<style>x</style><p>a</p>b &amp; c".htmlToText())
    }
}
