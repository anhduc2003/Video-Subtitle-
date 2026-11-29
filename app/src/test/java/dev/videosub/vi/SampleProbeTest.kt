package dev.videosub.vi

import dev.videosub.vi.detect.BandScorer
import dev.videosub.vi.ocr.CueBuilder
import dev.videosub.vi.ocr.OcrSample
import dev.videosub.vi.pipeline.SubtitleBox
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Offline acceptance probe for the parts of the pipeline that run on the JVM: band scoring against
 * real extracted frames, and cue building against text produced from those same crops.
 *
 * The real media never enters the repository. The probe looks for an extracted-frame directory and
 * skips itself when there is none, so `./gradlew test` stays green on a clean checkout. Frames are
 * raw RGB24 plus a `dims.txt` because Android unit tests have no image decoder.
 */
class SampleProbeTest {

    private val report = StringBuilder()

    private fun framesDir(): File? {
        val candidates = listOfNotNull(
            System.getProperty("videosub.frames"),
            System.getenv("VIDEOSUB_FRAMES_DIR"),
            "/workspace/frames",
            File(System.getProperty("user.dir")).resolve("../frames").path,
        )
        return candidates.map(::File).firstOrNull { directory ->
            directory.isDirectory &&
                directory.listFiles()?.any { it.name.endsWith(".ppm") } == true
        }
    }

    private fun readDims(directory: File): Pair<Int, Int> {
        val line = File(directory, "dims.txt").readText().trim().split(Regex("\\s+"))
        return line[0].toInt() to line[1].toInt()
    }

    /** Binary PPM (P6): three ASCII header lines, then RGB24 rows. */
    private fun readPixels(file: File, width: Int, height: Int): IntArray {
        val bytes = file.readBytes()
        var offset = 0
        repeat(3) {
            while (offset < bytes.size && bytes[offset] != '\n'.code.toByte()) offset++
            offset++
        }
        val pixels = IntArray(width * height)
        for (index in pixels.indices) {
            val r = bytes[offset].toInt() and 0xFF
            val g = bytes[offset + 1].toInt() and 0xFF
            val b = bytes[offset + 2].toInt() and 0xFF
            pixels[index] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            offset += 3
        }
        return pixels
    }

    @Test
    fun `band scoring on real frames`() {
        val directory = framesDir()
        assumeTrue("no extracted frames available", directory != null)
        val (width, height) = readDims(directory!!)
        val files = directory.listFiles()!!.filter { it.name.endsWith(".ppm") }.sortedBy { it.name }

        val profiles = mutableListOf<FloatArray>()
        val perFrame = mutableListOf<String>()
        val boxes = mutableListOf<String>()

        for (file in files) {
            val pixels = readPixels(file, width, height)
            val searchTop = (height * BandScorer.SEARCH_TOP_FRACTION).toInt()
            val scores = BandScorer.rowScores(pixels, width, height, searchTop, height)
            profiles += scores
            val search = BandScorer.search(scores, height)
            perFrame += search.range?.let { "${it.first}..${it.last}" } ?: "none"
            search.range?.let { rows ->
                boxes += "${"%.3f".format(rows.first.toFloat() / height)}-${"%.3f".format((rows.last + 1f) / height)}"
            }
        }
        assumeTrue("no readable frames", profiles.isNotEmpty())

        val aggregate = BandScorer.aggregate(profiles)
        val search = BandScorer.search(aggregate, height)
        val range = search.range

        report.appendLine("frames=${profiles.size} size=${width}x$height")
        report.appendLine(
            "aggregate peak=${"%.3f".format(search.peak)} median=${"%.3f".format(search.median)} " +
                "gate=${search.thresholdReached}",
        )
        if (range == null) {
            report.appendLine("BAND: none")
        } else {
            report.appendLine(
                "BAND rows=${range.first}..${range.last} " +
                    "fraction=${"%.3f".format(range.first.toFloat() / height)}..${"%.3f".format((range.last + 1f) / height)} " +
                    "heightFraction=${"%.3f".format((range.last - range.first + 1f) / height)} " +
                    "confidence=${"%.3f".format(BandScorer.bandConfidence(aggregate, range))}",
            )
        }
        report.appendLine("detected in ${perFrame.count { it != "none" }}/${perFrame.size} frames")
        report.appendLine("per-frame rows: ${perFrame.joinToString(", ")}")
        writeReport()
    }

    @Test
    fun `cue building on real OCR text`() {
        val directory = framesDir()
        assumeTrue("no extracted frames available", directory != null)
        val ocrFile = File(directory!!, "ocr.tsv")
        assumeTrue("no ocr.tsv next to the frames", ocrFile.isFile)

        val samples = ocrFile.readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .mapNotNull { line ->
                val parts = line.split('\t')
                if (parts.size < 2) return@mapNotNull null
                val time = parts[0].trim().toLongOrNull() ?: return@mapNotNull null
                val box = if (parts.size >= 3) parseBox(parts[1]) else null
                OcrSample(time, parts.last(), box)
            }

        val cues = CueBuilder.build(samples, intervalMs = 250)
        report.appendLine("samples=${samples.size} cues=${cues.size}")
        report.appendLine("with boxes=${cues.count { it.boxes.isNotEmpty() }}")
        cues.take(10).forEach { cue ->
            report.appendLine("  ${cue.startMs}..${cue.endMs}  ${cue.sourceText}")
        }
        writeReport()
        assumeTrue("no cues built", cues.isNotEmpty())
    }

    private fun parseBox(text: String): SubtitleBox? = runCatching {
        val parts = text.split(',').map { it.toFloat() }
        SubtitleBox(parts[0], parts[1], parts[2], parts[3])
    }.getOrNull()

    private fun writeReport() {
        val text = report.toString()
        println(text)
        runCatching { File("/workspace/probe-report.txt").appendText(text) }
    }
}
