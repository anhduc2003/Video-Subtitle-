package dev.videosub.vi

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import dev.videosub.vi.ocr.OcrModelPromptHost
import dev.videosub.vi.ui.VideoSubViApp
import dev.videosub.vi.ui.theme.VideoSubViTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as VideoSubViApplication).container
        setContent {
            VideoSubViTheme {
                Box(Modifier.fillMaxSize()) {
                    VideoSubViApp(container)
                    // Above the flow, so the model prompt is not lost when a screen changes underneath.
                    OcrModelPromptHost(container.ocrModels)
                }
            }
        }
    }
}
