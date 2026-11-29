package dev.videosub.vi

import android.app.Application

class VideoSubViApplication : Application() {

    val container: AppContainer by lazy { AppContainer(this) }
}
