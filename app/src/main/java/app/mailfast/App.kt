package app.mailfast

import android.app.Application
import android.os.Process
import app.mailfast.background.Notifications

class App : Application() {
    lateinit var repo: Repo
        private set

    override fun onCreate() {
        super.onCreate()
        // PDFs are read in a process of their own that may touch nothing, not even our files. See Attachments.open.
        if (Process.isIsolated()) return
        Notifications.createChannels(this)
        repo = Repo(this)
    }
}
