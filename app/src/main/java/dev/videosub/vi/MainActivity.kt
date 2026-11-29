package dev.videosub.vi

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.videosub.vi.ui.VideoSubViApp
import dev.videosub.vi.ui.theme.VideoSubViTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as VideoSubViApplication).container
        setContent {
            VideoSubViTheme {
                VideoSubViApp(container)
            }
        }
    }
}
