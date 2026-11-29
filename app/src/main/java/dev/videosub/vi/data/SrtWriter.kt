package dev.videosub.vi.data

import dev.videosub.vi.pipeline.Cue
import java.util.Locale

/** Minimal SubRip writer for the "save subtitles" action; translated text wins when present. */
object SrtWriter {

    fun write(cues: List<Cue>): String {
        val builder = StringBuilder()
        cues.sortedBy { it.startMs }.forEachIndexed { index, cue ->
            builder.append(index + 1).append('\n')
            builder.append(timestamp(cue.startMs))
                .append(" --> ")
                .append(timestamp(cue.endMs))
                .append('\n')
            builder.append(cue.displayText().trim()).append("\n\n")
        }
        return builder.toString()
    }

    fun timestamp(milliseconds: Long): String {
        val clamped = milliseconds.coerceAtLeast(0)
        val hours = clamped / 3_600_000
        val minutes = (clamped % 3_600_000) / 60_000
        val seconds = (clamped % 60_000) / 1000
        val millis = clamped % 1000
        return String.format(Locale.US, "%02d:%02d:%02d,%03d", hours, minutes, seconds, millis)
    }
}
