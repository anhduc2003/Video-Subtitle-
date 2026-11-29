package dev.videosub.vi.ui.theme

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Whether continuous motion runs. On a phone it always does; the screenshot tests switch it off so a
 * snapshot is a still of a settled screen instead of whatever frame an endless animation happened to
 * be on. Nothing about layout depends on it.
 */
val LocalMotionEnabled = staticCompositionLocalOf { true }
