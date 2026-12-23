package app.mailfast

import android.app.Application
import app.mailfast.background.Notifications

class App : Application() {
    lateinit var repo: Repo
        private set

    override fun onCreate() {
        super.onCreate()
        Notifications.createChannels(this)
        repo = Repo(this)
    }
}
