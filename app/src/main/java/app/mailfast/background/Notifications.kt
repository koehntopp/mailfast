package app.mailfast.background

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.app.NotificationCompat
import app.mailfast.MainActivity
import app.mailfast.R
import app.mailfast.core.Email
import app.mailfast.core.Store

object Notifications {
    private const val MAIL = "mail"
    private const val CONNECTION = "connection"
    private const val UNREAD = "unread"
    private const val MAIL_ID = 1
    private const val SUMMARY_ID = 2
    const val SERVICE_ID = 3
    private const val UNREAD_ID = 4
    const val HIDDEN_ID = 5

    private fun manager(c: Context) = c.getSystemService(NotificationManager::class.java)

    fun createChannels(c: Context) {
        manager(c).createNotificationChannels(listOf(
            NotificationChannel(MAIL, "New mail", NotificationManager.IMPORTANCE_HIGH),
            NotificationChannel(CONNECTION, "Background connection", NotificationManager.IMPORTANCE_MIN).apply {
                description = "Shown while MailFast listens for new mail. You can turn this off without affecting delivery."
                setShowBadge(false)
            },
            // The same notice while there is unread mail. Android shows a dot on an app's icon only on behalf of a notification.
            NotificationChannel(UNREAD, "Unread mail", NotificationManager.IMPORTANCE_MIN).apply {
                description = "Puts the dot on MailFast's icon while the inbox has unread mail."
                setShowBadge(true)
            },
        ))
    }

    /** Whether the notice of the background connection can be seen. Android lets only the person hide it, never the app. */
    fun connectionShown(c: Context) = manager(c).areNotificationsEnabled() &&
        manager(c).getNotificationChannel(CONNECTION)?.importance != NotificationManager.IMPORTANCE_NONE

    /** Android's own page with the switch that hides the notice. */
    fun connectionSettings(c: Context) = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, c.packageName).putExtra(Settings.EXTRA_CHANNEL_ID, CONNECTION)

    private fun open(c: Context, id: String?) = PendingIntent.getActivity(
        c, 0,
        Intent(c, MainActivity::class.java).apply {
            action = Intent.ACTION_MAIN
            if (id != null) { data = Uri.fromParts("mailfast", id, null); putExtra(MainActivity.EMAIL_ID, id) }
        },
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun action(c: Context, name: String, id: String) = PendingIntent.getBroadcast(
        c, 0, Intent(c, ActionReceiver::class.java).setAction(name).setData(Uri.fromParts("mailfast", id, null)),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun base(c: Context, channel: String) = NotificationCompat.Builder(c, channel)
        .setSmallIcon(R.drawable.ic_mail).setColor(c.getColor(R.color.brand))

    fun show(c: Context, mail: List<Email>) {
        val m = manager(c)
        if (!m.areNotificationsEnabled()) return
        for (e in mail.filterNot { it.isMuted }.takeLast(20)) {
            m.notify(e.id, MAIL_ID, base(c, MAIL).setContentTitle(e.sender.display).setContentText(e.displaySubject)
                .setStyle(NotificationCompat.BigTextStyle().bigText("${e.displaySubject}\n${e.preview}"))
                .setWhen(e.receivedAt).setShowWhen(true).setAutoCancel(true).setGroup(MAIL).setCategory(Notification.CATEGORY_EMAIL)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setContentIntent(open(c, e.id))
                .addAction(0, "Archive", action(c, ActionReceiver.ARCHIVE, e.id))
                .addAction(0, "Mark as read", action(c, ActionReceiver.READ, e.id)).build())
        }
        m.notify(SUMMARY_ID, base(c, MAIL).setGroup(MAIL).setGroupSummary(true).setAutoCancel(true)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN).setContentIntent(open(c, null)).build())
    }

    /** Removes notifications for mail that was read, moved or deleted, here or on another device. */
    fun clearRead(c: Context, store: Store) {
        val inbox = store.mailbox("inbox")?.id
        val shown = manager(c).activeNotifications.filter { it.id == MAIL_ID }
        val stale = shown.filter { n -> n.tag?.let(store::email).let { it == null || !it.isUnread || inbox !in it.mailboxIds } }
        stale.forEach { manager(c).cancel(it.tag, MAIL_ID) }
        if (shown.size == stale.size) manager(c).cancel(SUMMARY_ID)
    }

    /**
     * Shows the unread mail in the service's own notice, or in one beside it when the person hid that. Android ignores an update that
     * moves a visible notice to a hidden channel, so the service then holds on to a different id, and [hold] makes it change over.
     */
    fun update(c: Context, unread: Int, holding: Int, hold: (Int) -> Unit) {
        val m = manager(c)
        val shown = connectionShown(c)
        val id = if (shown) SERVICE_ID else HIDDEN_ID
        if (holding != id) hold(id)
        if (shown) m.notify(SERVICE_ID, service(c, unread))
        if (!shown && unread > 0) m.notify(UNREAD_ID, service(c, unread)) else m.cancel(UNREAD_ID)
    }

    fun clearUnread(c: Context) = manager(c).cancel(UNREAD_ID)

    fun clearAll(c: Context) = manager(c).cancelAll()

    /** The standing notice of the background connection. With [unread] mail it also puts the dot on the icon. */
    fun service(c: Context, unread: Int): Notification = base(c, if (unread > 0) UNREAD else CONNECTION)
        .setContentTitle(when (unread) { 0 -> "Listening for new mail"; 1 -> "1 unread message"; else -> "$unread unread messages" })
        .setNumber(unread).setShowWhen(false).setOngoing(true).setSilent(true).setContentIntent(open(c, null)).build()
}
