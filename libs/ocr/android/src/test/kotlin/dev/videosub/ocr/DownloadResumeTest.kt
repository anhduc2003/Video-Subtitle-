package dev.videosub.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The resume decision, tested on its own because a wrong answer here does not fail loudly: appending
 * the remainder at the wrong offset gives a file of exactly the right size that is wrong in the
 * middle, and only the SHA-256 would notice.
 */
class DownloadResumeTest {

    private val total = 21_234_383L

    @Test
    fun `an empty partial starts from zero`() {
        assertNull(DownloadResume.start(0, total))
    }

    @Test
    fun `a partial shorter than the model resumes at its length`() {
        assertEquals(1L, DownloadResume.start(1, total))
        assertEquals(12_345_678L, DownloadResume.start(12_345_678, total))
        assertEquals(total - 1, DownloadResume.start(total - 1, total))
    }

    @Test
    fun `a partial that is already the full size is not a resume`() {
        // nothing left to fetch: the caller verifies and installs instead of asking for 0 bytes,
        // because a Range request for the last byte of the file would be a different request entirely
        assertNull(DownloadResume.start(total, total))
    }

    @Test
    fun `a partial larger than the model is discarded rather than continued`() {
        assertNull(DownloadResume.start(total + 1, total))
        assertNull(DownloadResume.start(total * 2, total))
    }

    @Test
    fun `a negative length is treated as no partial at all`() {
        assertNull(DownloadResume.start(-1, total))
    }

    @Test
    fun `a zero-length model cannot be resumed`() {
        assertNull(DownloadResume.start(0, 0))
    }
}
