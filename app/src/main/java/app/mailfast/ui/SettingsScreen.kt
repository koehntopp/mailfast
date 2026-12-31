package app.mailfast.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.provider.Settings
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.core.net.toUri
import app.mailfast.BuildConfig
import app.mailfast.MailViewModel
import app.mailfast.Notice
import app.mailfast.R
import app.mailfast.background.Notifications
import app.mailfast.batteryRequest
import app.mailfast.core.senderFor
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(model: MailViewModel) {
    val context = LocalContext.current
    val repo = model.repo
    val scope = rememberCoroutineScope()
    var instant by remember { mutableStateOf(repo.instantDelivery) }
    var images by remember { mutableStateOf(repo.remoteImages) }
    var favourites by remember { mutableStateOf(repo.favouritesFirst) }
    var conversations by remember { mutableStateOf(repo.conversations) }
    var sender by remember { mutableStateOf(repo.defaultSender) }
    var replyFromReceived by remember { mutableStateOf(repo.replyFromReceived) }
    var senderMenu by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { model.loadIdentities() }
    val pictures by repo.senderPictures.collectAsState()
    val dot by repo.unreadDot.collectAsState()
    var free by remember { mutableStateOf(true) }
    var notice by remember { mutableStateOf(Notifications.connectionShown(context)) }
    var leaving by remember { mutableStateOf(false) }
    val version by repo.version.collectAsState()
    val connected by repo.connected.collectAsState()
    val last = remember(version) { repo.lastSync }
    LifecycleResumeEffect(Unit) {
        free = context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
        notice = Notifications.connectionShown(context)
        onPauseOrDispose { }
    }
    BackHandler { model.showSettings = false }

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState())) {
        Row(Modifier.height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            BarButton(Icons.AutoMirrored.Filled.ArrowBack, "Back") { model.showSettings = false }
            Text("Settings", Modifier.padding(start = 8.dp).semantics { heading() }, palette.text, fontSize = 21.sp, fontWeight = FontWeight.Bold)
        }
        Section("Account")
        Item(repo.username.ifEmpty { "Fastmail" }, (if (connected) "Connected" else "Not connected") +
            (last?.let { ". Updated " + if (System.currentTimeMillis() - it < 60_000) "just now" else DateUtils.getRelativeTimeSpanString(it).toString() } ?: ""))
        val contacts by repo.contactsVersion.collectAsState()
        val engine by repo.engine.collectAsState()
        val allowed = remember(engine) { repo.contactsAllowed }
        val count = remember(contacts, engine) { repo.store.contactCount() }
        Item("Contacts", if (allowed) "$count addresses from Fastmail, for finding recipients" else "Not allowed yet. Tap to sign in again and find recipients in your Fastmail contacts.", !allowed) {
            model.signIn { openSignInPage(context, model, it) }
        }
        Section("Mail list")
        Toggle("Conversations", "Messages and their replies share one line in the list and one page.", conversations) { conversations = it; repo.conversations = it }
        Toggle("Favourites at the top", "Starred messages stay above the rest of the folder.", favourites) { favourites = it; repo.favouritesFirst = it }
        Toggle("Sender pictures", "Photos from Gravatar, which is sent a scrambled form of each sender's address, and the logos of companies, partly from their own websites.", pictures) { repo.setSenderPictures(it) }
        Section("New mail")
        Toggle("Instant delivery", "Keeps a connection to Fastmail open, so mail arrives within seconds. When off, MailFast checks about every 15 minutes.", instant) { instant = it; repo.instantDelivery = it }
        Item("Background use", if (free) "Allowed" else "Restricted by Android. Tap to allow, or mail may arrive late.", !free) { context.startActivity(batteryRequest(context.packageName)) }
        Toggle("Unread dot on the icon", "Shows while the inbox has unread mail. Needs instant delivery.", dot) { repo.setUnreadDot(it) }
        if (instant) Item("Connection notice", if (notice) "Shown while MailFast listens for new mail. Tap to hide it in Android's settings." else "Hidden. New mail still arrives.", true) {
            context.startActivity(Notifications.connectionSettings(context))
        }
        Item("Notifications", "Sounds, and what Android shows", true) {
            context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
        }
        if (model.identities.size > 1) {
            Section("Sending")
            Box {
                Item("Default sender", senderFor(model.identities, null, sender, repo.username)?.email.orEmpty() + ". New mail and forwards go out from it.", true) { senderMenu = true }
                DropdownMenu(senderMenu, { senderMenu = false }, Modifier.padding(start = 16.dp)) {
                    model.identities.forEach { i -> DropdownMenuItem({ Text(i.email) }, { senderMenu = false; sender = i.id; repo.defaultSender = i.id }) }
                }
            }
            Toggle("Reply from the address it was sent to", "When off, replies go out from the default sender too.", replyFromReceived) { replyFromReceived = it; repo.replyFromReceived = it }
        }
        Section("Reading")
        Toggle("Always show remote images", "Senders can use images to see when you open their mail.", images) { images = it; repo.remoteImages = it }
        Spacer(Modifier.height(24.dp))
        TextButton({ leaving = true }, Modifier.padding(horizontal = 8.dp)) { Text("Sign out", color = palette.red, fontSize = 16.sp) }
        Item("MailFast ${BuildConfig.VERSION_NAME}", "github.com/koehntopp/mailfast", true) { openLink(context, "https://github.com/koehntopp/mailfast".toUri()) }
        Spacer(Modifier.height(16.dp))
    }
    if (leaving) AlertDialog(
        onDismissRequest = { leaving = false },
        title = { Text("Sign out?") },
        text = { Text("Mail stored on this phone is removed, along with any changes that have not reached Fastmail yet.") },
        confirmButton = { TextButton({ leaving = false; model.signedOut(); scope.launch { repo.signOut() } }) { Text("Sign out", color = palette.red) } },
        dismissButton = { TextButton({ leaving = false }) { Text("Cancel") } },
    )
}

@Composable
private fun Section(title: String) = Text(title, Modifier.padding(start = 16.dp, top = 22.dp, bottom = 4.dp).semantics { heading() }, palette.accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)

@Composable
private fun Item(title: String, detail: String, enabled: Boolean = false, onClick: () -> Unit = {}) = Column(Modifier.fillMaxWidth().clickable(enabled, onClick = onClick).padding(horizontal = 16.dp, vertical = 11.dp)) {
    Text(title, color = palette.text, fontSize = 16.5.sp)
    Text(detail, color = palette.secondary, fontSize = 14.sp)
}

@Composable
private fun Toggle(title: String, detail: String, on: Boolean, onChange: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange).padding(horizontal = 16.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Text(title, color = palette.text, fontSize = 16.5.sp)
            Text(detail, color = palette.secondary, fontSize = 14.sp)
        }
        Switch(on, null)
    }

/** Opens the sign-in page in the browser, where passwords and passkeys already live and this app cannot see them. */
fun openSignInPage(context: Context, model: MailViewModel, page: String) {
    try { CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(context, page.toUri()) }
    catch (_: ActivityNotFoundException) { model.notices.trySend(Notice("Signing in needs a web browser.")) }
}

@Composable
fun LoginScreen(model: MailViewModel) {
    val context = LocalContext.current
    Surface(Modifier.fillMaxSize(), color = palette.background) {
        Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(28.dp), Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally) {
            Spacer(Modifier.height(96.dp))
            Box(Modifier.size(96.dp).clip(RoundedCornerShape(24.dp)), Alignment.Center) {
                Image(painterResource(R.drawable.ic_launcher_background), null, Modifier.fillMaxSize())
                Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.requiredSize(144.dp))
            }
            Text("MailFast", color = palette.text, fontSize = 30.sp, fontWeight = FontWeight.Bold)
            Text("Your Fastmail inbox, always up to date.", color = palette.secondary, fontSize = 16.sp, textAlign = TextAlign.Center)
            Spacer(Modifier.height(16.dp))
            Button({ model.signIn { openSignInPage(context, model, it) } }, Modifier.fillMaxWidth().height(50.dp), enabled = !model.signingIn, shape = RoundedCornerShape(12.dp)) {
                if (model.signingIn) CircularProgressIndicator(Modifier.size(22.dp), palette.accent, strokeWidth = 2.dp) else Text("Sign in with Fastmail", fontSize = 17.sp)
            }
            Text(model.signInProblem ?: "Fastmail opens in your browser and asks you to allow access.", color = if (model.signInProblem != null) palette.red else palette.secondary,
                fontSize = 14.sp, textAlign = TextAlign.Center)
            // Debug builds only: tools/mock_jmap.py, reached through "adb reverse".
            if (BuildConfig.DEBUG) TextButton({ model.signIn("http://127.0.0.1:8099") { openSignInPage(context, model, it) } }) { Text("Use test server") }
        }
    }
}
