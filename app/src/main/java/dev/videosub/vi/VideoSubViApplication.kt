package dev.videosub.vi

import android.app.Application

class VideoSubViApplication : Application() {

    val container: AppContainer by lazy { AppContainer(this) }

    override fun onCreate() {
        super.onCreate()
        // Installed before anything else can throw, so a crash on the very first screen is recorded.
        container.crashRecorder.install()
        container.journal.cleanStale()?.let { stale ->
            container.sessionLog.note("app", "discarded a run left at ${stale.stage}")
        }
        container.sessionLog.note(
            "app",
            "started; maxMemory=${Runtime.getRuntime().maxMemory() / (1024 * 1024)} MB",
        )
    }
}
