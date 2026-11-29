package dev.videosub.vi.pipeline

/**
 * Chooses the band a video's subtitles actually live in.
 *
 * A frame can carry more than one piece of text: the caption near the bottom and a sticker, a
 * handle, a shop name or a channel bug somewhere else. The detectors track each of them separately,
 * and a run that reads and masks every track replaces the sticker and leaves the actual caption
 * untouched — the caption is only one of several candidates and nothing says which one.
 *
 * The rule here is which text behaves like dialogue: a caption is rewritten every line, so the band
 * the subtitles live in is the band the tracker splits into the most tracks. A sticker, a handle or
 * a channel bug sits there unchanged and becomes one track, however long it is on screen. Tracks are
 * grouped by where they sit, the group with the most tracks wins (total screen time breaks a tie),
 * and the rest is dropped before OCR and the renderer ever see it.
 */
object DominantBand {

    /** Where a track sat most of the time: the median box over its observations. */
    fun representative(track: SubtitleTrack): SubtitleBox? {
        val boxes = track.boxes
        if (boxes.isEmpty()) return null
        fun median(select: (SubtitleBox) -> Float): Float =
            boxes.map { select(it.box) }.sorted()[boxes.size / 2]
        return SubtitleBox(
            left = median { it.left },
            top = median { it.top },
            right = median { it.right },
            bottom = median { it.bottom },
        )
    }

    /**
     * The tracks that belong to the dominant band, in time order. A track joins the band when at
     * least [minimumOverlap] of the shorter box overlaps it vertically, so a caption that drifts a
     * little stays in and a sticker elsewhere does not.
     */
    fun select(tracks: List<SubtitleTrack>, minimumOverlap: Float = 0.5f): List<SubtitleTrack> {
        if (tracks.size < 2) return tracks
        val positioned = tracks.mapNotNull { track -> representative(track)?.let { track to it } }
        if (positioned.isEmpty()) return tracks

        val groups = mutableListOf<MutableList<Pair<SubtitleTrack, SubtitleBox>>>()
        for (entry in positioned.sortedBy { it.first.startMs }) {
            val home = groups.firstOrNull { group ->
                group.any { other -> other.second.verticalOverlap(entry.second) >= minimumOverlap }
            }
            if (home != null) home += entry else groups += mutableListOf(entry)
        }
        // Most tracks first: dialogue is rewritten every line, a sticker never is. Screen time
        // breaks the tie, so two caption areas in a video still resolve to the busier one.
        val dominant = groups.maxWithOrNull(
            compareBy<List<Pair<SubtitleTrack, SubtitleBox>>> { group ->
                group.size
            }.thenBy { group -> group.sumOf { it.first.endMs - it.first.startMs } },
        ) ?: return tracks
        return dominant.map { it.first }.sortedBy { it.startMs }
    }

    /** The band the kept tracks sit in: the median of their representative boxes. */
    fun band(
        tracks: List<SubtitleTrack>,
        confidence: Float = 0f,
        maskColor: Int = SubtitleBand.DEFAULT_MASK_COLOR,
    ): SubtitleBand? {
        val boxes = tracks.mapNotNull { representative(it) }
        if (boxes.isEmpty()) return null
        fun median(select: (SubtitleBox) -> Float): Float = boxes.map(select).sorted()[boxes.size / 2]
        val top = median { it.top }
        val bottom = median { it.bottom }.coerceAtLeast(top + 0.03f)
        val left = median { it.left }
        val right = median { it.right }.coerceAtLeast(left + 0.05f)
        return SubtitleBand(left, top, right, bottom, maskColor, confidence).clampToFrame()
    }
}
