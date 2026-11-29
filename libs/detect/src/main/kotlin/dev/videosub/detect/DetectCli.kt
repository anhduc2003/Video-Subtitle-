package dev.videosub.detect

import java.io.File
import java.io.PrintWriter
import javax.imageio.ImageIO
import kotlin.math.max
import kotlin.math.min

/**
 * Offline driver: read a directory of frames (as produced by `ffmpeg -vf fps=4`), run the
 * tracker over them and print one CSV line per cue.
 *
 * Launch with the Gradle `run` task or the `installDist` start script.
 */
fun main(args: Array<String>) {
    val opts = parseOptions(args)
    if (args.isEmpty() || opts.containsKey("help")) {
        printUsage()
        return
    }
    opts["bench"]?.let { spec ->
        runBench(spec, opts["frames"]?.toIntOrNull() ?: 40, buildConfig(opts))
        return
    }
    val dir = File(opts["dir"] ?: ".")
    if (!dir.isDirectory) {
        System.err.println("frames directory not found: $dir")
        return
    }
    val fps = opts["fps"]?.toDoubleOrNull() ?: 4.0
    val config = buildConfig(opts)
    val files = frameFiles(dir)
    if (files.isEmpty()) {
        System.err.println("no frames in $dir")
        return
    }
    val startMs = opts["start-ms"]?.toLongOrNull() ?: 0L
    val offsetMs = opts["offset-ms"]?.toLongOrNull() ?: 0L
    val limit = opts["limit"]?.toIntOrNull() ?: Int.MAX_VALUE
    val outFile = opts["out"]?.let { File(it) }
    val asciiAtMs = opts["ascii"]?.toLongOrNull()
    val statsMode = opts.containsKey("stats")
    val timing = ArrayList<Long>(min(files.size, 4096))

    opts["trace"]?.let { spec ->
        runTrace(files, fps, spec, config)
        return
    }
    opts["diff"]?.let { spec ->
        dumpDiff(files, fps, spec, config)
        return
    }
    if (asciiAtMs != null) {
        dumpAscii(files, fps, asciiAtMs, config, opts.containsKey("debug-lines"), opts.containsKey("view"))
        return
    }

    val tracker = SubtitleTracker(config)
    if (statsMode) {
        runStats(files, fps, tracker, startMs, opts["until-ms"]?.toLongOrNull() ?: Long.MAX_VALUE, offsetMs)
        return
    }
    val writer = outFile?.let { PrintWriter(it.bufferedWriter()) }
    val samplesFile = opts["emit-samples"]?.let { File(it) }
    val samplesWriter = samplesFile?.let { PrintWriter(it.bufferedWriter()) }
    samplesWriter?.println("cue,timeMs,left,top,right,bottom")
    writer?.println("idx,startMs,endMs,left,top,right,bottom,movePx,samples")
    var idx = 0
    var cueCount = 0
    var boxW = 0
    var boxH = 0
    var pixels = IntArray(0)
    val all = ArrayList<CueTrack>()
    val t0 = System.nanoTime()
    for (f in files) {
        val t = (idx * 1000.0 / fps).toLong() + offsetMs
        if (t < startMs) {
            idx++
            continue
        }
        if (cueCount >= limit) break
        val img = ImageIO.read(f) ?: continue
        val w = img.width
        val h = img.height
        if (w != boxW || h != boxH) {
            pixels = IntArray(w * h)
            boxW = w
            boxH = h
        }
        img.getRGB(0, 0, w, h, pixels, 0, w)
        val ts0 = System.nanoTime()
        val done = tracker.accept(pixels, w, h, t)
        timing.add(System.nanoTime() - ts0)
        for (cue in done) {
            all.add(cue)
            samplesWriter?.let { sw -> cue.boxes.forEach { tb -> sw.println("$cueCount,${tb.timeMs},${tb.box.left},${tb.box.top},${tb.box.right},${tb.box.bottom}") } }
            val move = movedPx(cue)
            val line = formatCue(cueCount, cue, move)
            println(line)
            writer?.println(line)
            cueCount++
        }
        idx++
    }
    for (cue in tracker.finish()) {
        all.add(cue)
        samplesWriter?.let { sw -> cue.boxes.forEach { tb -> sw.println("$cueCount,${tb.timeMs},${tb.box.left},${tb.box.top},${tb.box.right},${tb.box.bottom}") } }
        val line = formatCue(cueCount, cue, movedPx(cue))
        println(line)
        writer?.println(line)
        cueCount++
    }
    writer?.close()
    samplesWriter?.close()
    val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
    timing.sort()
    val p50 = if (timing.isEmpty()) 0.0 else timing[timing.size / 2] / 1e6
    val p95 = if (timing.isEmpty()) 0.0 else timing[(timing.size * 95 / 100).coerceAtMost(timing.size - 1)] / 1e6
    val maxMs = if (timing.isEmpty()) 0.0 else timing[timing.size - 1] / 1e6
    val session = tracker.session()
    val durations = all.map { it.endMs - it.startMs }.sorted()
    val median = if (durations.isEmpty()) 0L else durations[durations.size / 2]
    System.err.println(
        "frames=${session.framesSeen} analyzed=${session.framesAnalyzed} textFrames=${session.framesWithText} " +
            "cues=${all.size} medianCueMs=$median meanScore=${"%.2f".format(session.meanBestScore)} " +
            "frameMs p50=${"%.2f".format(p50)} p95=${"%.2f".format(p95)} max=${"%.2f".format(maxMs)} " +
            "total=${"%.1f".format(elapsedMs / 1000.0)}s fps=${"%.1f".format(session.framesSeen / (elapsedMs / 1000.0))}"
    )
}

/** Synthetic timing run: a caption band plus noisy texture, at an arbitrary resolution. */
private fun runBench(spec: String, frames: Int, config: TrackerConfig) {
    val parts = spec.lowercase().split("x")
    val w = parts.getOrNull(0)?.toIntOrNull() ?: 576
    val h = parts.getOrNull(1)?.toIntOrNull() ?: 1024
    val frame = IntArray(w * h)
    var seed = 12345
    for (i in frame.indices) {
        seed = seed * 1103515245 + 12345
        val v = (seed ushr 16) and 0xFF
        frame[i] = 0xFF000000.toInt() or (v shl 16) or (v shl 8) or v
    }
    // A caption-like line: bright bars with dark background, at 76% height.
    val lineH = max(10, h / 26)
    val y0 = (h * 0.76f).toInt()
    val x0 = w / 5
    val chars = 9
    val cellW = lineH
    for (y in y0 until min(y0 + lineH, h)) {
        for (x in x0 until min(x0 + chars * cellW, w)) {
            val inBar = ((y - y0) % max(3, lineH / 6) == 0) || ((x - x0) % cellW == 0)
            frame[y * w + x] = if (inBar) -0x1 else -0x1000000
        }
    }
    val tracker = SubtitleTracker(config)
    repeat(10) { i -> tracker.accept(frame, w, h, i * 250L) }
    val times = LongArray(frames)
    for (i in 0 until frames) {
        val t0 = System.nanoTime()
        tracker.accept(frame, w, h, i * 250L)
        times[i] = System.nanoTime() - t0
    }
    times.sort()
    val p50 = times[times.size / 2] / 1e6
    val p95 = times[(times.size * 95 / 100).coerceAtMost(times.size - 1)] / 1e6
    println("bench ${w}x$h frames=$frames p50=${"%.2f".format(p50)}ms p95=${"%.2f".format(p95)}ms max=${"%.2f".format(times.last() / 1e6)}ms")
}

private fun movedPx(cue: CueTrack): Int {
    var best = 0f
    for (i in 1 until cue.boxes.size) {
        val d = cue.boxes[i].box.centerDistanceTo(cue.boxes[i - 1].box)
        if (d > best) best = d
    }
    return best.toInt()
}

private fun formatCue(idx: Int, cue: CueTrack, move: Int): String {
    val b = cue.stableBox
    return "$idx,${cue.startMs},${cue.endMs},${b.left},${b.top},${b.right},${b.bottom},$move,${cue.boxes.size}"
}

private fun frameFiles(dir: File): List<File> {
    val exts = setOf("jpg", "jpeg", "png", "bmp")
    val list = dir.listFiles { f ->
        f.isFile && f.extension.lowercase() in exts
    } ?: return emptyList()
    return list.sortedBy { it.name }
}

private fun buildConfig(opts: Map<String, String>): TrackerConfig {
    var cfg = TrackerConfig()
    opts["sample-fps"]?.toIntOrNull()?.let { cfg = cfg.copy(sampleFps = it) }
    opts["max-gap"]?.toLongOrNull()?.let { cfg = cfg.copy(maxGapMs = it) }
    opts["min-cue"]?.toLongOrNull()?.let { cfg = cfg.copy(minCueMs = it) }
    opts["min-score"]?.toFloatOrNull()?.let { cfg = cfg.copy(minScore = it) }
    opts["motion"]?.toIntOrNull()?.let { cfg = cfg.copy(motionTolerancePx = it) }
    opts["bright"]?.toIntOrNull()?.let { cfg = cfg.copy(brightLuma = it) }
    opts["dark"]?.toIntOrNull()?.let { cfg = cfg.copy(darkLuma = it) }
    opts["edge"]?.toIntOrNull()?.let { cfg = cfg.copy(edgeThreshold = it) }
    opts["content-tol"]?.toFloatOrNull()?.let { cfg = cfg.copy(contentTolerance = it) }
    opts["line-merge"]?.toFloatOrNull()?.let { cfg = cfg.copy(lineMergeRatios = it) }
    if (opts.containsKey("no-throttle")) cfg = cfg.copy(throttleToSampleFps = false)
    return cfg
}

private fun parseOptions(args: Array<String>): Map<String, String> {
    val out = HashMap<String, String>()
    var i = 0
    while (i < args.size) {
        val a = args[i]
        if (!a.startsWith("--")) {
            i++
            continue
        }
        val key = a.removePrefix("--")
        if (i + 1 < args.size && !args[i + 1].startsWith("--")) {
            out[key] = args[i + 1]
            i += 2
        } else {
            out[key] = "true"
            i++
        }
    }
    return out
}

private fun printUsage() {
    println(
        """
        Subtitle detector CLI

          --dir <frames dir>     directory of jpg/png frames (required)
          --fps <n>              sampling fps of the frames (default 4)
          --out <file.csv>       also write the cue table to a file
          --limit <n>            stop after n cues
          --start-ms <ms>        skip frames before this timestamp
          --ascii <ms>           print the text mask of the frame at this time, with boxes
          --max-gap <ms>         TrackerConfig.maxGapMs
          --min-cue <ms>         TrackerConfig.minCueMs
          --min-score <f>        TrackerConfig.minScore
          --motion <px>          TrackerConfig.motionTolerancePx
          --sample-fps <n>       TrackerConfig.sampleFps (also the analysis throttle)
          --no-throttle          analyse every frame handed in
        """.trimIndent()
    )
}

private fun runStats(
    files: List<File>,
    fps: Double,
    tracker: SubtitleTracker,
    startMs: Long,
    untilMs: Long,
    offsetMs: Long,
) {
    var idx = 0
    var px = IntArray(0)
    var w0 = 0
    var h0 = 0
    for (f in files) {
        val t = (idx * 1000.0 / fps).toLong() + offsetMs
        idx++
        if (t < startMs) continue
        if (t > untilMs) break
        val img = ImageIO.read(f) ?: continue
        val w = img.width
        val h = img.height
        if (w != w0 || h != h0) {
            px = IntArray(w * h)
            w0 = w
            h0 = h
        }
        img.getRGB(0, 0, w, h, px, 0, w)
        tracker.accept(px, w, h, t)
        val st = tracker.lastFrameStats()
        val sb = StringBuilder()
        sb.append(t).append(',').append(if (st.analyzed) 1 else 0)
        sb.append(',').append(st.candidateBlocks).append(',').append(st.suppressedBlocks)
        sb.append(',').append(st.textPixels).append(',').append(st.blocks.size)
        for (b in st.blocks) {
            sb.append(',').append(b.box.left).append(':').append(b.box.top).append(':')
                .append(b.box.right).append(':').append(b.box.bottom).append(':')
                .append("%.2f".format(b.score))
        }
        println(sb)
    }
    val s = tracker.session()
    System.err.println("analyzed=${s.framesAnalyzed} textFrames=${s.framesWithText} ratio=${"%.3f".format(s.textFrameRatio)}")
}

/** Run the tracker over a window with association tracing. */
private fun runTrace(files: List<File>, fps: Double, spec: String, config: TrackerConfig) {
    val parts = spec.split(":")
    val from = parts.getOrNull(0)?.toLongOrNull() ?: 0L
    val to = parts.getOrNull(1)?.toLongOrNull() ?: Long.MAX_VALUE
    val tracker = SubtitleTracker(config)
    val trace = ArrayList<String>()
    tracker.debugTrace = trace
    var px = IntArray(0)
    var w0 = 0
    var h0 = 0
    var idx = 0
    for (f in files) {
        val t = (idx * 1000.0 / fps).toLong()
        idx++
        if (t < from) continue
        if (t > to) break
        val img = ImageIO.read(f) ?: continue
        val w = img.width
        val h = img.height
        if (w != w0 || h != h0) {
            px = IntArray(w * h)
            w0 = w
            h0 = h
        }
        img.getRGB(0, 0, w, h, px, 0, w)
        val done = tracker.accept(px, w, h, t)
        for (c in done) {
            trace.add("$t EMIT #? ${c.startMs}-${c.endMs} box=${c.stableBox.left},${c.stableBox.top},${c.stableBox.right},${c.stableBox.bottom}")
        }
    }
    trace.forEach { println(it) }
}

/** Compare the glyph mask of two frames: the same decision the tracker makes frame to frame. */
private fun dumpDiff(files: List<File>, fps: Double, spec: String, config: TrackerConfig) {
    val parts = spec.split(":")
    val t1 = parts.getOrNull(0)?.toLongOrNull() ?: return
    val t2 = parts.getOrNull(1)?.toLongOrNull() ?: return
    val a = analyzeAt(files, fps, t1, config) ?: return
    val b = analyzeAt(files, fps, t2, config) ?: return
    println("t1=${t1}ms t2=${t2}ms")
    for (i in 0 until a.analyzer.blockCount) {
        val boxA = a.analyzer.blockBox(i)
        var best = -1
        var bestOverlap = 0f
        for (j in 0 until b.analyzer.blockCount) {
            val boxB = b.analyzer.blockBox(j)
            val o = boxA.overlapOfSmaller(boxB)
            if (o > bestOverlap) {
                bestOverlap = o
                best = j
            }
        }
        if (best >= 0) {
            val boxB = b.analyzer.blockBox(best)
            val d = b.analyzer.contentDiff(a.analyzer.mask, boxA, a.width, boxB, b.width)
            println("a[$i]=${boxA.left},${boxA.top},${boxA.right},${boxA.bottom} b[$best]=${boxB.left},${boxB.top},${boxB.right},${boxB.bottom} overlap=${"%.2f".format(bestOverlap)} jaccard=${"%.3f".format(d)}")
        } else {
            println("a[$i]=${boxA.left},${boxA.top},${boxA.right},${boxA.bottom} no match")
        }
    }
}

private class Analyzed(val analyzer: FrameAnalyzer, val width: Int)

private fun analyzeAt(files: List<File>, fps: Double, atMs: Long, config: TrackerConfig): Analyzed? {
    val index = ((atMs / 1000.0) * fps).toInt().coerceIn(0, files.size - 1)
    val img = ImageIO.read(files[index]) ?: return null
    val w = img.width
    val h = img.height
    val pixels = IntArray(w * h)
    img.getRGB(0, 0, w, h, pixels, 0, w)
    val analyzer = FrameAnalyzer(config)
    analyzer.analyze(pixels, w, h)
    return Analyzed(analyzer, w)
}

// ------------------------------------------------------------------- ascii view

private fun dumpAscii(
    files: List<File>,
    fps: Double,
    atMs: Long,
    config: TrackerConfig,
    debug: Boolean,
    view: Boolean,
) {
    val index = ((atMs / 1000.0) * fps).toInt().coerceIn(0, files.size - 1)
    val img = ImageIO.read(files[index]) ?: return
    val w = img.width
    val h = img.height
    val pixels = IntArray(w * h)
    img.getRGB(0, 0, w, h, pixels, 0, w)
    val analyzer = FrameAnalyzer(config)
    val lines = if (debug) ArrayList<String>() else null
    val comps = if (debug) ArrayList<String>() else null
    analyzer.debugLines = lines
    analyzer.debugComponents = comps
    analyzer.analyze(pixels, w, h)
    analyzer.debugLines = null
    analyzer.debugComponents = null
    val step = 8
    val cols = (w + step - 1) / step
    val rows = (h + step - 1) / step
    val blocks = (0 until analyzer.blockCount).map { analyzer.blockBox(it) to analyzer.blockScore[it] }
    println("frame=${files[index].name} t=${atMs}ms size=${w}x$h blocks=${analyzer.blockCount} ink=${analyzer.textPixelCount}")
    for (r in 0 until rows) {
        val sb = StringBuilder(cols + 8)
        sb.append(String.format("%4d ", r * step))
        for (c in 0 until cols) {
            val x0 = c * step
            val y0 = r * step
            var on = 0
            var n = 0
            for (y in y0 until min(y0 + step, h)) {
                val base = y * w
                for (x in x0 until min(x0 + step, w)) {
                    if (analyzer.mask[base + x].toInt() != 0) on++
                    n++
                }
            }
            val cover = if (n == 0) 0f else on.toFloat() / n
            var ch = when {
                cover < 0.02f -> ' '
                cover < 0.10f -> '.'
                cover < 0.25f -> ':'
                cover < 0.45f -> '+'
                else -> '#'
            }
            if (view) {
                // Mean luma instead of mask coverage, so the picture is readable even when the
                // text mask misses the caption.
                var sum = 0
                var m = 0
                for (y in y0 until min(y0 + step, h)) {
                    val base = y * w
                    for (x in x0 until min(x0 + step, w)) {
                        sum += analyzer.luma[base + x]
                        m++
                    }
                }
                val mean = if (m == 0) 0 else sum / m
                ch = " .:-=+*#%@".getOrElse((mean * 10 / 256).coerceIn(0, 9)) { ' ' }
            }
            for ((b, _) in blocks) {
                val onBorder =
                    ((c * step) in (b.left - step + 1)..b.left || (c * step) in (b.right - step)..b.right) &&
                        r * step >= b.top - step && r * step <= b.bottom
                val onBorderY =
                    ((r * step) in (b.top - step + 1)..b.top || (r * step) in (b.bottom - step)..b.bottom) &&
                        c * step >= b.left - step && c * step <= b.right
                if (onBorder || onBorderY) {
                    ch = '|'
                    break
                }
            }
            sb.append(ch)
        }
        println(sb)
    }
    for ((b, s) in blocks) {
        println("box left=${b.left} top=${b.top} right=${b.right} bottom=${b.bottom} score=${"%.2f".format(s)}")
    }
    comps?.forEach { println(it) }
    lines?.forEach { println(it) }
}
