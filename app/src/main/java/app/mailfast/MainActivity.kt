package app.mailfast

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.widget.Toast
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.background
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mailfast.background.Notifications
import app.mailfast.background.PushService
import app.mailfast.core.Draft
import app.mailfast.core.OAuth
import app.mailfast.ui.AppTheme
import app.mailfast.ui.ComposeScreen
import app.mailfast.ui.HomeScreen
import app.mailfast.ui.LocalPictures
import app.mailfast.ui.LoginScreen
import app.mailfast.ui.Overlay
import app.mailfast.ui.PdfScreen
import app.mailfast.ui.Pictures
import app.mailfast.ui.ReaderScreen
import app.mailfast.ui.SettingsScreen
import app.mailfast.ui.palette

class MainActivity : ComponentActivity() {
    private val model: MailViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) handle(intent)
        setContent { AppTheme { Root(model) } }
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); handle(intent) }

    private fun handle(intent: Intent) {
        intent.getStringExtra(EMAIL_ID)?.let { model.openFromOutside(it); return }
        intent.data?.takeIf { it.scheme == OAuth.REDIRECT.substringBefore(':') }?.let { model.finishSignIn(it); return }
        Shared.of(this, intent)?.let {
            if (model.repo.engine.value != null) model.receive(it) else Toast.makeText(this, "Sign in to MailFast first, then share again.", Toast.LENGTH_LONG).show()
            return
        }
        val link = intent.data?.takeIf { it.scheme == "mailto" } ?: return
        if (model.repo.engine.value == null) return
        val (to, params) = link.encodedSchemeSpecificPart.split("?", limit = 2).let { it[0] to it.getOrNull(1).orEmpty() }
        val fields = params.split("&").filter { "=" in it }.associate { Uri.decode(it.substringBefore("=")).lowercase() to Uri.decode(it.substringAfter("=")) }
        // Never throw away something that is already being written.
        if (model.draft == null) model.compose(Draft(to = Uri.decode(to), cc = fields["cc"].orEmpty(), subject = fields["subject"].orEmpty(), text = fields["body"].orEmpty()))
    }

    override fun onStart() {
        super.onStart()
        model.repo.foreground.value = true
        model.repo.syncSoon()
        PushService.update(this)
    }

    override fun onStop() {
        model.repo.foreground.value = false
        super.onStop()
    }

    companion object { const val EMAIL_ID = "emailId" }
}

@Composable
private fun Root(model: MailViewModel) {
    val engine by model.repo.engine.collectAsStateWithLifecycle()
    if (engine == null) { LoginScreen(model); return }

    BackgroundSetup(model.repo)
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) {
        for (n in model.notices) {
            snackbar.currentSnackbarData?.dismiss()
            if (snackbar.showSnackbar(n.text, if (n.undo != null) n.action else null, duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) n.undo?.invoke()
        }
    }
    val withPictures by model.repo.senderPictures.collectAsStateWithLifecycle()
    val pictures = remember(withPictures, engine) { if (withPictures) Pictures(model.repo.avatars, model.repo.server) else null }
    val covered = model.reading != null || model.showSettings || model.draft != null
    CompositionLocalProvider(LocalPictures provides pictures) { Box(Modifier.fillMaxSize().background(palette.background)) {
        Box(if (covered) Modifier.clearAndSetSemantics { } else Modifier) { HomeScreen(model) }
        Overlay(model.reading) { ReaderScreen(model, it) }
        Overlay(model.pdf) { PdfScreen(model, it) }
        Overlay(if (model.showSettings) Unit else null) { SettingsScreen(model) }
        Overlay(model.draft, key = { Unit }, fromBottom = true) { ComposeScreen(model, it) }
        model.waiting?.let { s -> if (!model.sending) AlertDialog(
            onDismissRequest = { model.waiting = null },
            title = { Text("You are already writing a message") },
            text = { Text("Add what you shared to it, or discard it and start a new one?") },
            confirmButton = { TextButton({ model.waiting = null; model.add(s) }) { Text("Add") } },
            dismissButton = { TextButton({ model.waiting = null; model.start(s) }) { Text("Discard and start new", color = palette.red) } },
        ) }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = if (covered) 60.dp else 84.dp).imePadding())
    } }
}

/** Asks once for what reliable background delivery needs: notifications, then freedom from battery restrictions. Then offers to hide the notice that comes with it. */
@SuppressLint("BatteryLife")
@Composable
private fun BackgroundSetup(repo: Repo) {
    val context = LocalContext.current
    var explain by remember { mutableStateOf(false) }
    var offer by remember { mutableStateOf(false) }
    fun offerHiding() {
        if (repo.noticeAsked || !repo.instantDelivery || !Notifications.connectionShown(context)) return
        repo.noticeAsked = true
        offer = true
    }
    fun next() {
        val free = context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
        if (!free) explain = true else offerHiding()
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { next() }
    LaunchedEffect(Unit) {
        if (repo.batteryAsked) { offerHiding(); return@LaunchedEffect }
        repo.batteryAsked = true
        if (Build.VERSION.SDK_INT >= 33) ask.launch(Manifest.permission.POST_NOTIFICATIONS) else next()
    }
    if (explain) AlertDialog(
        onDismissRequest = { explain = false },
        title = { Text("Keep mail up to date") },
        text = { Text("Android pauses apps to save battery. Let MailFast run in the background, and new mail will be here before you open the app.") },
        confirmButton = { TextButton({ explain = false; offerHiding(); context.startActivity(batteryRequest(context.packageName)) }) { Text("Continue") } },
        dismissButton = { TextButton({ explain = false; offerHiding() }) { Text("Not now") } },
    )
    if (offer) AlertDialog(
        onDismissRequest = { offer = false },
        title = { Text("Hide the standing notice?") },
        text = { Text("While MailFast listens for new mail, Android shows a notice and an icon at the top of the screen. Only you can hide them: turn off the switch on the next page. New mail still arrives and is announced.") },
        confirmButton = { TextButton({ offer = false; context.startActivity(Notifications.connectionSettings(context)) }) { Text("Continue") } },
        dismissButton = { TextButton({ offer = false }) { Text("Keep it") } },
    )
}

@SuppressLint("BatteryLife")
fun batteryRequest(pkg: String) = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.fromParts("package", pkg, null))
