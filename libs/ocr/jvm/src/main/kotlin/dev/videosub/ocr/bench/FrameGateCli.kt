package dev.videosub.ocr.bench

import dev.videosub.ocr.BlankRegion
import dev.videosub.ocr.FrameGate
import dev.videosub.ocr.RgbImage
import dev.videosub.ocr.TextFingerprint
import dev.videosub.ocr.TextMask
import java.io.File
import javax.imageio.ImageIO

/**
 * Measures what the frame gate saves on a real video, in frames of reference a phone pipeline
 * actually uses.
 *
 * Frames come from `ffmpeg -vf fps=4`; cue windows come from `libs/detect`'s CLI over the same
 * frames, so both numbers describe one video and one decode.
 *
 * Two questions, because the app has two paths:
 *
 * - **scan** — a frame-driven reader, the one CapCap runs: sample every frame, crop the band, and
 *   only call the recogniser when the text mask changed. Output: how many recognitions a full video
 *   costs this way, against how many frames it sampled.
 * - **cues** — the per-cue reader the app ships today: one crop at each cue's midpoint. The gate can
 *   still remove calls there, because a caption that repeats still fingerprints the same as the cue
 *   before it, and an empty crop needs no recognition at all. Output: how many of the cue midpoints
 *   are fingerprint-identical to the previous cue's, and how many are blank.
 *
 * Usage:
 * ```
 * frameGate --frames /tmp/frames --fps 4 --rect 0,0.68,1,0.17 \
 *           --cues /tmp/cues.csv --report /tmp/gate.txt
 * ```
 */
fun main(args: Array<String>) {
    val opts = parse(args)
    if (args.isEmpty() || opts.containsKey("help")) {
        println(USAGE)
        return
    }
    val framesDir = File(opts["frames"] ?: run { println(USAGE); return })
    if (!framesDir.isDirectory) {
        System.err.println("frames directory not found: $framesDir")
        return
    }
    val fps = opts["fps"]?.toDoubleOrNull() ?: 4.0
    val frames = framesDir.listFiles { file -> file.extension.lowercase() in setOf("jpg", "jpeg", "png") }
        ?.sortedBy { it.name }
        ?: emptyList()
    if (frames.isEmpty()) {
        System.err.println("no frames in $framesDir")
        return
    }
    val tolerance = opts["tolerance"]?.toIntOrNull() ?: FrameGate.DEFAULT_TOLERANCE
    val rect = opts["rect"]?.let(::parseRect)
    val cues: List<CueRow> = opts["cues"]?.let { readCues(File(it)) } ?: emptyList()
    val report = StringBuilder()

    if (rect != null) {
        report.append(scan(frames, fps, rect, tolerance))
    } else {
        report.append("scan skipped: pass --rect x,y,w,h (normalised) to measure the frame-driven path\n")
    }
    if (cues.isNotEmpty()) {
        report.append('\n').append(perCue(frames, fps, cues, rect))
    }
    val text = report.toString()
    print(text)
    opts["report"]?.let { File(it).writeText(text) }
}

private data class Rect(val x: Float, val y: Float, val w: Float, val h: Float)

private fun parseRect(value: String): Rect? {
    val parts = value.split(',').mapNotNull { it.trim().toFloatOrNull() }
    if (parts.size != 4) return null
    return Rect(parts[0], parts[1], parts[2], parts[3])
}

private fun parse(args: Array<String>): Map<String, String> {
    val out = HashMap<String, String>()
    var i = 0
    while (i < args.size) {
        val arg = args[i]
        if (!arg.startsWith("--")) {
            i++
            continue
        }
        val key = arg.removePrefix("--")
        val next = args.getOrNull(i + 1)
        if (next == null || next.startsWith("--")) {
            out[key] = "1"
            i++
        } else {
            out[key] = next
            i += 2
        }
    }
    return out
}

private fun load(file: File): RgbImage {
    val img = ImageIO.read(file) ?: error("cannot read $file")
    val w = img.width
    val h = img.height
    val pixels = IntArray(w * h)
    img.getRGB(0, 0, w, h, pixels, 0, w)
    return RgbImage(w, h, pixels)
}

private fun crop(source: RgbImage, left: Int, top: Int, right: Int, bottom: Int): RgbImage {
    val l = left.coerceIn(0, source.width - 1)
    val t = top.coerceIn(0, source.height - 1)
    val r = right.coerceIn(l + 1, source.width)
    val b = bottom.coerceIn(t + 1, source.height)
    val w = r - l
    val h = b - t
    val pixels = IntArray(w * h)
    for (y in 0 until h) {
        System.arraycopy(source.pixels, (t + y) * source.width + l, pixels, y * w, w)
    }
    return RgbImage(w, h, pixels)
}

private fun cropNormalised(source: RgbImage, rect: Rect): RgbImage {
    val l = (rect.x * source.width).toInt()
    val t = (rect.y * source.height).toInt()
    val r = ((rect.x + rect.w) * source.width).toInt()
    val b = ((rect.y + rect.h) * source.height).toInt()
    return crop(source, l, t, r, b)
}

private fun scan(frames: List<File>, fps: Double, rect: Rect, tolerance: Int): String {
    val gate = FrameGate(tolerance = tolerance)
    var sampled = 0
    var changed = 0
    var same = 0
    var blank = 0
    var blankMasks = 0
    var textGone = 0
    var changedAndBlank = 0
    var maskNanos = 0L
    var maskPixels = 0L
    val started = System.nanoTime()
    for (file in frames) {
        val frame = load(file)
        val crop = cropNormalised(frame, rect)
        maskPixels += crop.pixels.size.toLong()
        val t0 = System.nanoTime()
        val mask = TextFingerprint.maskOf(crop)
        maskNanos += System.nanoTime() - t0
        if (mask.activePixels == 0) blankMasks++
        when (gate.classifyMask(mask)) {
            FrameGate.Decision.SameAsPrevious -> same++
            FrameGate.Decision.Blank -> blank++
            FrameGate.Decision.ChangedWithNoText -> textGone++
            FrameGate.Decision.Changed -> {
                changed++
                if (BlankRegion.isBlank(crop)) changedAndBlank++
            }
        }
        sampled++
    }
    val elapsed = (System.nanoTime() - started) / 1e9
    val ocrCalls = changed - changedAndBlank
    val sb = StringBuilder()
    sb.append("== frame-driven path (CapCap's policy) ==\n")
    sb.append("gate tolerance            : $tolerance px\n")
    sb.append("frames sampled            : $sampled (${"%.2f".format(fps)} fps)\n")
    sb.append("mask unchanged, no OCR    : $same\n")
    sb.append("blank, no OCR             : $blank\n")
    sb.append("caption left, no OCR      : $textGone\n")
    sb.append("mask changed              : $changed\n")
    sb.append("  of which blank by luma  : $changedAndBlank (dropped by the blank test)\n")
    sb.append("OCR calls                 : $ocrCalls\n")
    sb.append("frames with an empty mask : $blankMasks\n")
    if (sampled > 0) {
        sb.append("skip rate                 : ${"%.1f".format(100.0 * (sampled - ocrCalls) / sampled)} %\n")
        sb.append("mask cost                 : ${"%.3f".format(maskNanos / 1e6 / sampled)} ms/frame")
        sb.append(" (${maskPixels / sampled} px/frame)\n")
    }
    sb.append("wall                      : ${"%.1f".format(elapsed)} s for masking engine + decode\n")
    return sb.toString()
}

private fun perCue(frames: List<File>, fps: Double, cues: List<CueRow>, rect: Rect?): String {
    var previous: TextMask? = null
    var identicalToPrevious = 0
    var identicalWithSlack = 0
    var blankMidpoint = 0
    var measured = 0
    var missing = 0
    var distanceSum = 0.0
    var distanceCount = 0
    var maskNanos = 0L
    val started = System.nanoTime()
    for (row in cues) {
        val mid = (row.startMs + row.endMs) / 2
        val index = Math.round(mid / 1000.0 * fps).toInt()
        val file = frames.getOrNull(index)
        if (file == null) {
            missing++
            continue
        }
        val frame = load(file)
        val crop = if (rect != null) {
            cropNormalised(frame, rect)
        } else {
            crop(frame, row.left, row.top, row.right, row.bottom)
        }
        val t0 = System.nanoTime()
        val mask = TextFingerprint.maskOf(crop)
        maskNanos += System.nanoTime() - t0
        measured++
        val last = previous
        if (mask.activePixels == 0) {
            blankMidpoint++
        } else if (last != null && last.activePixels > 0) {
            val distance = TextFingerprint.distance(mask, last)
            distanceSum += distance
            distanceCount++
            if (distance < TextFingerprint.DEFAULT_THRESHOLD) identicalToPrevious++
            if (TextFingerprint.distance(mask, last, tolerance = 1) < TextFingerprint.DEFAULT_THRESHOLD) {
                identicalWithSlack++
            }
        }
        previous = mask
    }
    val elapsed = (System.nanoTime() - started) / 1e9
    val sb = StringBuilder()
    sb.append("== per-cue path (what the app ships) ==\n")
    sb.append("cues                      : ${cues.size}\n")
    sb.append("cue midpoints measured    : $measured")
    if (missing > 0) sb.append(" ($missing skipped, no frame)")
    sb.append('\n')
    sb.append("midpoint crop blank       : $blankMidpoint (no recognition needed)\n")
    sb.append("identical to previous cue, exact   : $identicalToPrevious\n")
    sb.append("identical to previous cue, 1 px slack: $identicalWithSlack\n")
    sb.append("OCR calls removed         : ${blankMidpoint + identicalWithSlack}")
    if (measured > 0) {
        sb.append(" (${"%.1f".format(100.0 * (blankMidpoint + identicalWithSlack) / measured)} %)\n")
        sb.append("mask cost                 : ${"%.3f".format(maskNanos / 1e6 / measured)} ms/cue\n")
    }
    if (distanceCount > 0) {
        sb.append("mean distance to previous cue: ${"%.3f".format(distanceSum / distanceCount)}\n")
    }
    sb.append("wall                      : ${"%.1f".format(elapsed)} s decode + mask\n")
    return sb.toString()
}

/** One cue row from `libs/detect`'s CSV: `idx,startMs,endMs,left,top,right,bottom,...`. */
private data class CueRow(
    val startMs: Long,
    val endMs: Long,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
)

private fun readCues(file: File): List<CueRow> {
    val rows = ArrayList<CueRow>()
    file.forEachLine { line ->
        val parts = line.split(',')
        if (parts.size < 7 || parts[0].toLongOrNull() == null) return@forEachLine
        rows += CueRow(
            startMs = parts[1].toLong(),
            endMs = parts[2].toLong(),
            left = parts[3].toInt(),
            top = parts[4].toInt(),
            right = parts[5].toInt(),
            bottom = parts[6].toInt(),
        )
    }
    return rows
}

private const val USAGE = """
frameGate — what the text-mask gate saves on a video

  --frames DIR          frames from `ffmpeg -vf fps=4` (jpg or png, sorted by name)
  --fps N               sampling rate the frames were extracted at, default 4
  --rect x,y,w,h        normalised crop, e.g. 0,0.68,1,0.17
  --cues FILE           cue CSV from libs/detect's CLI (idx,startMs,endMs,left,top,right,bottom)
  --tolerance N         pixels of slack before a glyph edge counts as moved, default 1
  --report FILE         write the report as well as printing it

The cue CSV's box is used per cue when --rect is absent; with both, the fixed rect wins so the
two paths are measured on identical pixels.
"""
