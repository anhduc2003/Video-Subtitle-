package dev.videosub.vi.ocr

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/**
 * The accurate-model prompt: one dialog, one decision at a time.
 *
 * It exists so the download is never a job the person discovers later. The size is on screen before
 * anything is fetched, the transfer can be stopped while it runs, a failure says what happened and
 * that the bundled tier still reads, and the offer can be deferred to the next launch. The copy lives
 * here rather than in `res/values` because the UI package owns those files; it can move there without
 * changing this logic.
 */
@Composable
fun OcrModelPromptHost(manager: OcrModelManager, modifier: Modifier = Modifier) {
    val state by manager.state.collectAsState()
    val deferred by manager.deferred.collectAsState()
    var asked by rememberSaveable { mutableStateOf(false) }

    val visible = !deferred && when (state) {
        OcrModelState.Unsupported -> false
        is OcrModelState.Available, is OcrModelState.Interrupted -> true
        is OcrModelState.Downloading, OcrModelState.Verifying -> true
        OcrModelState.Cancelled, is OcrModelState.Failed, OcrModelState.Installed -> asked
    }
    if (!visible) return

    // Read once: the delegated `state` cannot be smart-cast inside the button lambdas below.
    val current = state
    val dismiss = {
        asked = false
        manager.defer()
    }

    AlertDialog(
        onDismissRequest = {
            // A running transfer is stopped with its own button, never by tapping outside: a dialog
            // that vanishes while bytes keep flowing is exactly the silent job this prompt avoids.
            if (state !is OcrModelState.Downloading && state != OcrModelState.Verifying) dismiss()
        },
        modifier = modifier,
        title = { Text(OcrModelCopy.title) },
        text = { PromptBody(state = state, remainingBytes = manager.remainingBytes) },
        confirmButton = {
            when (state) {
                is OcrModelState.Available, is OcrModelState.Interrupted, OcrModelState.Cancelled -> {
                    TextButton(onClick = {
                        asked = true
                        manager.startInstall()
                    }) {
                        Text(OcrModelCopy.downloadLabel(manager.remainingBytes, manager.requiredBytes))
                    }
                }
                is OcrModelState.Failed -> {
                    if (current is OcrModelState.Failed && current.retryable) {
                        TextButton(onClick = {
                            asked = true
                            manager.startInstall()
                        }) {
                            Text(OcrModelCopy.downloadLabel(manager.remainingBytes, manager.requiredBytes))
                        }
                    } else {
                        TextButton(onClick = dismiss) { Text(OcrModelCopy.close) }
                    }
                }
                OcrModelState.Installed -> TextButton(onClick = dismiss) { Text(OcrModelCopy.close) }
                is OcrModelState.Downloading -> TextButton(onClick = { manager.cancel() }) {
                    Text(OcrModelCopy.cancel)
                }
                OcrModelState.Verifying -> Unit
                OcrModelState.Unsupported -> Unit
            }
        },
        dismissButton = {
            when (state) {
                is OcrModelState.Available, is OcrModelState.Interrupted, OcrModelState.Cancelled,
                is OcrModelState.Failed, is OcrModelState.Downloading,
                -> TextButton(onClick = dismiss) { Text(OcrModelCopy.later) }
                OcrModelState.Installed, OcrModelState.Verifying, OcrModelState.Unsupported -> Unit
            }
        },
    )
}

@Composable
private fun PromptBody(state: OcrModelState, remainingBytes: Long) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when (state) {
            is OcrModelState.Available -> Text(
                OcrModelCopy.offer(formatModelBytes(remainingBytes)),
                style = MaterialTheme.typography.bodyMedium,
            )
            is OcrModelState.Interrupted -> {
                Text(
                    OcrModelCopy.resume(formatModelBytes(state.kept), formatModelBytes(state.remaining)),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(OcrModelCopy.bundledFallback, style = MaterialTheme.typography.bodySmall)
            }
            is OcrModelState.Downloading -> {
                val fraction = if (state.total > 0) {
                    (state.downloaded.toFloat() / state.total.toFloat()).coerceIn(0f, 1f)
                } else {
                    0f
                }
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    OcrModelCopy.progress(
                        formatModelBytes(state.downloaded),
                        formatModelBytes(state.total),
                        (fraction * 100).toInt(),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            OcrModelState.Verifying -> Text(
                OcrModelCopy.verifying,
                style = MaterialTheme.typography.bodyMedium,
            )
            OcrModelState.Installed -> Text(
                OcrModelCopy.installed,
                style = MaterialTheme.typography.bodyMedium,
            )
            is OcrModelState.Failed -> {
                Text(
                    OcrModelCopy.failed(state.message),
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Start,
                )
                Text(
                    if (state.retryable) OcrModelCopy.bundledFallback else OcrModelCopy.notRetryable,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            OcrModelState.Cancelled -> {
                Text(OcrModelCopy.cancelled, style = MaterialTheme.typography.bodyMedium)
                Text(OcrModelCopy.bundledFallback, style = MaterialTheme.typography.bodySmall)
            }
            OcrModelState.Unsupported -> Unit
        }
    }
}

/** One place for the words, so a screen redesign moves them to resources without touching the flow. */
object OcrModelCopy {

    const val title = "Mô hình nhận dạng chính xác"

    fun offer(size: String) =
        "Bản đầy đủ của PP-OCRv6 đọc chữ tốt hơn bản có sẵn (2,50 % so với 3,89 % lỗi ký tự trên " +
            "bộ mẫu của ứng dụng). Cần tải thêm $size. Không tải thì video vẫn được xử lý bằng mô " +
            "hình có sẵn, không cần mạng."

    fun resume(kept: String, remaining: String) =
        "Lần tải trước dừng giữa chừng. $kept đã có trên máy, chỉ cần tải thêm $remaining."

    fun progress(downloaded: String, total: String, percent: Int) =
        "Đang tải $downloaded / $total ($percent %). Có thể huỷ bất cứ lúc nào."

    const val verifying = "Đang kiểm tra kích thước và mã băm của mô hình…"

    const val installed = "Đã cài mô hình chính xác. Lần đọc tiếp theo dùng PP-OCRv6 small."

    fun failed(message: String) = "Tải không thành công: $message"

    const val bundledFallback = "Video vẫn được xử lý bằng mô hình có sẵn."

    const val notRetryable = "Lỗi này sẽ lặp lại nếu tải lại, nên ứng dụng không thử nữa."

    const val cancelled = "Đã huỷ tải."

    /** "Tải 21,2 MB" the first time, "Tải tiếp 8,4 MB" after a stopped attempt kept bytes. */
    fun downloadLabel(remaining: Long, required: Long): String {
        val size = formatModelBytes(remaining)
        return if (remaining < required) "Tải tiếp $size" else "Tải $size"
    }

    const val later = "Để sau"

    const val cancel = "Huỷ"

    const val close = "Đóng"
}

/**
 * Bytes as the person reads them: decimal megabytes with one Vietnamese decimal comma, so the number
 * in the prompt is the number the transfer actually moves.
 */
fun formatModelBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 MB"
    val tenths = (bytes + 50_000L) / 100_000L
    return "${tenths / 10},${tenths % 10} MB"
}
