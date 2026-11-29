package dev.videosub.vi.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.videosub.vi.AppContainer
import dev.videosub.vi.R
import dev.videosub.vi.ui.components.TranslationSettingsSheet
import dev.videosub.vi.ui.screens.FailureScreen
import dev.videosub.vi.ui.screens.PickScreen
import dev.videosub.vi.ui.screens.PreparingScreen
import dev.videosub.vi.ui.screens.ProcessScreen
import dev.videosub.vi.ui.screens.ResultScreen
import dev.videosub.vi.ui.screens.ReviewScreen

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoSubViApp(container: AppContainer) {
    val viewModel: AppViewModel = viewModel(factory = AppViewModel.factory(container))
    val screen by viewModel.screen.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    var showSettings by rememberSaveable { mutableStateOf(false) }

    val pickMedia = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let { viewModel.selectVideo(it.toString()) }
    }
    val openDocument = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    it,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            viewModel.selectVideo(it.toString())
        }
    }
    val storagePermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> if (granted) viewModel.start() }

    val pickVideo: () -> Unit = {
        runCatching {
            pickMedia.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
        }.onFailure {
            openDocument.launch(arrayOf("video/*"))
        }
    }

    // Saving into Movies/ needs a runtime permission only on API 26-28; newer versions write through
    // MediaStore without one.
    val startWithPermission: () -> Unit = {
        val needsPermission = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
            ) != PackageManager.PERMISSION_GRANTED
        if (needsPermission) {
            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            viewModel.start()
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.notices.collect { notice ->
            val message = when (notice) {
                UiNotice.SRT_SAVED -> context.getString(R.string.srt_saved)
                UiNotice.SRT_FAILED -> context.getString(R.string.error_generic)
                UiNotice.SHARE_UNSUPPORTED -> context.getString(R.string.not_supported_share)
                UiNotice.CANCELLED -> context.getString(R.string.cancelled)
            }
            snackbarHostState.showSnackbar(message)
        }
    }

    val title = when (screen) {
        is ScreenState.Picking -> stringResource(R.string.app_name)
        is ScreenState.Preparing -> stringResource(R.string.preparing_video)
        is ScreenState.Review -> stringResource(R.string.review_title)
        is ScreenState.Processing -> stringResource(R.string.processing_title)
        is ScreenState.Result -> stringResource(R.string.result_title)
        is ScreenState.Failed -> stringResource(R.string.error_title)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
                navigationIcon = {
                    if (screen !is ScreenState.Picking && screen !is ScreenState.Processing) {
                        IconButton(onClick = { viewModel.reset() }) {
                            Icon(Icons.Rounded.ArrowBack, contentDescription = stringResource(R.string.back))
                        }
                    }
                },
                actions = {
                    if (screen is ScreenState.Review) {
                        IconButton(onClick = { showSettings = true }) {
                            Icon(
                                Icons.Rounded.Settings,
                                contentDescription = stringResource(R.string.settings_cta),
                            )
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        val contentModifier = Modifier.padding(padding)
        when (val state = screen) {
            is ScreenState.Picking -> PickScreen(
                onPick = pickVideo,
                onBrowse = { openDocument.launch(arrayOf("video/*")) },
                modifier = Modifier.padding(padding),
            )

            is ScreenState.Preparing -> PreparingScreen(modifier = contentModifier)

            is ScreenState.Review -> ReviewScreen(
                state = state,
                settings = settings,
                providers = container.providerOptions,
                onBandChange = viewModel::updateBand,
                onRetryDetection = viewModel::retryBandDetection,
                onMaskStyle = viewModel::chooseMaskStyle,
                onScriptChange = viewModel::chooseScript,
                scripts = container.scripts,
                onStart = startWithPermission,
                onOpenSettings = { showSettings = true },
                modifier = contentModifier,
            )

            is ScreenState.Processing -> ProcessScreen(
                state = state,
                onCancel = viewModel::cancel,
                modifier = contentModifier,
            )

            is ScreenState.Result -> ResultScreen(
                result = state.result,
                onSaveSrt = viewModel::saveSrt,
                onNewVideo = viewModel::reset,
                onShareUnavailable = viewModel::notifyShareUnavailable,
                modifier = contentModifier,
            )

            is ScreenState.Failed -> FailureScreen(
                title = stringResource(state.failure.messageRes()),
                onRetry = viewModel::reset,
                modifier = contentModifier,
                secondaryLabel = stringResource(R.string.back),
                onSecondary = viewModel::reset,
            )
        }
    }

    if (showSettings) {
        TranslationSettingsSheet(
            settings = settings,
            providers = container.providerOptions,
            onSelectProvider = viewModel::chooseProvider,
            onSelectMaskStyle = viewModel::chooseMaskStyle,
            onSaveCloud = viewModel::saveCloudSettings,
            onClearKey = viewModel::clearApiKey,
            onDismiss = { showSettings = false },
        )
    }
}

private fun LoadFailure.messageRes(): Int = when (this) {
    LoadFailure.UNREADABLE -> R.string.error_unreadable
    LoadFailure.NO_VIDEO_TRACK -> R.string.error_no_video_track
    LoadFailure.UNSUPPORTED_CODEC -> R.string.error_unsupported_codec
    LoadFailure.EMPTY -> R.string.error_empty
    LoadFailure.UNKNOWN -> R.string.error_generic
}
