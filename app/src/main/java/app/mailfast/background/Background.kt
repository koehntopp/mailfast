package app.mailfast.background

import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.mailfast.App
import app.mailfast.core.MailOp
import app.mailfast.core.Unauthorized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/** While this runs, the process stays alive and Repo keeps Fastmail's push connection open. */
class PushService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val repo = (application as App).repo
        // On the main thread, like onDestroy, so the notice cannot come back after the service has ended.
        scope.launch { repo.unreadOnIcon.drop(1).collect { refresh() } }
        ContextCompat.registerReceiver(this, hidden, IntentFilter(NotificationManager.ACTION_NOTIFICATION_CHANNEL_BLOCK_STATE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    /** Someone hid the notice, or brought it back. */
    private val hidden = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) = refresh()
    }

    private fun refresh() {
        val repo = (application as App).repo
        if (repo.serviceRunning.value) Notifications.update(this, repo.unreadOnIcon.value, holding, ::enterForeground)
    }

    /** The id of the notice this service holds on to. */
    private var holding = 0

    /** Always with the plain notice: Android ignores that someone hid it until it has been shown once. */
    private fun enterForeground(id: Int): Boolean {
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        return try { ServiceCompat.startForeground(this, id, Notifications.service(this, 0), type); holding = id; true }
        catch (e: IllegalStateException) { Log.i("MailFast", "Foreground refused", e); false }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val repo = (application as App).repo
        if (!enterForeground(if (Notifications.connectionShown(this)) Notifications.SERVICE_ID else Notifications.HIDDEN_ID)) { // the system does not allow a start right now
            stopSelf()
            return START_NOT_STICKY
        }
        if (repo.engine.value == null || !repo.instantDelivery) {
            stopSelf()
            return START_NOT_STICKY
        }
        repo.serviceRunning.value = true
        refresh()
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        unregisterReceiver(hidden)
        Notifications.clearUnread(this)
        (application as App).repo.serviceRunning.value = false
        super.onDestroy()
    }

    companion object {
        /** Starts or stops the service to match the account and the setting. */
        fun update(c: Context) {
            val repo = (c.applicationContext as App).repo
            val intent = Intent(c, PushService::class.java)
            if (repo.engine.value == null || !repo.instantDelivery) { c.stopService(intent); return }
            if (repo.serviceRunning.value) return
            // Android may refuse a start from the background. The periodic sync covers that case and tries again.
            try { ContextCompat.startForegroundService(c, intent) } catch (e: IllegalStateException) { Log.i("MailFast", "Push start deferred", e) }
        }
    }
}

/** The safety net: a sync every 15 minutes even if the push connection could not be kept. */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val repo = (applicationContext as App).repo
        PushService.update(applicationContext)
        return try {
            repo.sync()
            Result.success()
        } catch (e: CancellationException) { throw e
        } catch (_: Unauthorized) { Result.failure()
        } catch (_: Exception) { Result.retry() }
    }

    companion object {
        private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        fun schedule(c: Context) {
            WorkManager.getInstance(c).enqueueUniquePeriodicWork("sync", ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES).setConstraints(online).build())
        }

        fun flush(c: Context) {
            WorkManager.getInstance(c).enqueueUniqueWork("flush", ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(online).setInitialDelay(5, TimeUnit.SECONDS).build())
        }

        fun cancel(c: Context) { WorkManager.getInstance(c).cancelAllWork() }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) PushService.update(c)
    }
}

/** Buttons on new-mail notifications. */
class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        val id = intent.data?.schemeSpecificPart ?: return
        val repo = (c.applicationContext as App).repo
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val inbox = repo.store.mailbox("inbox")?.id
                val archive = repo.store.mailbox("archive")?.id
                if (intent.action == READ) repo.perform(MailOp.Keyword("\$seen", true), listOf(id))
                else if (inbox != null && archive != null) repo.perform(MailOp.Move(inbox, archive), listOf(id))
                Notifications.clearRead(c, repo.store)
            } finally { pending.finish() }
        }
    }

    companion object {
        const val ARCHIVE = "app.mailfast.ARCHIVE"
        const val READ = "app.mailfast.READ"
    }
}
