package com.hipotv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaFileValidatorTest {
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    private fun padded(size: Int, build: (ByteArray) -> Unit) = ByteArray(size).also(build)

    private fun mp4Header() = padded(64) {
        "ftypisom".forEachIndexed { i, c -> it[4 + i] = c.code.toByte() }
    }
    private fun mkvHeader() = padded(64) { it[0] = 0x1A; it[1] = 0x45; it[2] = 0xDF.toByte(); it[3] = 0xA3.toByte() }
    private fun tsHeader() = padded(1024) { for (i in 0..2) it[i * 188] = 0x47 }
    private fun m2tsHeader() = padded(1024) { for (i in 0..2) it[4 + i * 192] = 0x47 }
    private fun text(s: String) = s.toByteArray()

    // --- Extension validation ---

    @Test fun extensionsAreNormalised() {
        assertEquals("mkv", MediaFileValidator.extensionOf("movie.MKV"))
        assertEquals("mp4", MediaFileValidator.extensionOf("Holiday.Mp4"))
        assertEquals("", MediaFileValidator.extensionOf("mp4"))
    }

    @Test fun candidateTable() {
        val candidates = listOf("movie.mp4", "movie.MKV", "holiday.mts", "config.mts", "Clip.M2TS")
        val rejected = listOf(
            "index.js", "package.json", "README.md", "video.mp4.txt", "image.jpg",
            "subtitles.srt", "document.pdf", "manifest.json", "mp4", "._movie.mp4", ".hidden.mkv",
        )
        candidates.forEach { assertTrue(it, MediaFileValidator.isCandidate(it)) }
        rejected.forEach { assertFalse(it, MediaFileValidator.isCandidate(it)) }
    }

    @Test fun typeScriptNamesCollideWithVideoExtensionsAndNeedContentChecks() {
        // .ts and .mts are legitimate video extensions, so the name alone cannot decide.
        assertTrue(MediaFileValidator.isCandidate("application.config.ts"))
        assertTrue(MediaFileValidator.isCandidate("config.d.ts"))
        assertTrue(MediaFileValidator.precheck("application.config.ts", "video/mp2t", text("export default {}\n")) is Precheck.Reject)
        assertTrue(MediaFileValidator.precheck("config.d.ts", null, text("declare module 'x';\n")) is Precheck.Reject)
    }

    // --- MIME validation ---

    @Test fun mimeClassification() {
        assertEquals(MimeVerdict.VIDEO, MediaFileValidator.classifyMime("video/mp4"))
        assertEquals(MimeVerdict.VIDEO, MediaFileValidator.classifyMime("Video/X-Matroska; charset=x"))
        assertEquals(MimeVerdict.INCONCLUSIVE, MediaFileValidator.classifyMime(null))
        assertEquals(MimeVerdict.INCONCLUSIVE, MediaFileValidator.classifyMime(""))
        assertEquals(MimeVerdict.INCONCLUSIVE, MediaFileValidator.classifyMime("application/octet-stream"))
        assertEquals(MimeVerdict.INCONCLUSIVE, MediaFileValidator.classifyMime("audio/mp4"))
        listOf("text/plain", "text/x-typescript", "application/json", "application/javascript",
            "application/typescript", "application/pdf", "image/jpeg", "application/vnd.ms-excel")
            .forEach { assertEquals(it, MimeVerdict.REJECTED, MediaFileValidator.classifyMime(it)) }
    }

    @Test fun clearlyIncompatibleMimeRejectsEvenGenuineLookingBytes() {
        assertTrue(MediaFileValidator.precheck("movie.mp4", "text/plain", mp4Header()) is Precheck.Reject)
    }

    @Test fun videoMimeAloneDoesNotAcceptTextContent() {
        assertTrue(MediaFileValidator.precheck("config.mts", "video/mp2t", text("import x from 'y';\n")) is Precheck.Reject)
    }

    @Test fun unusualMimeStillVerifiesRealContent() {
        val pre = MediaFileValidator.precheck("valid_video.mp4", "application/x-weird", mp4Header())
        assertEquals(Precheck.Probe("mp4"), pre)
        val none = MediaFileValidator.precheck("valid_video.mp4", null, mp4Header())
        assertEquals(Precheck.Probe("mp4"), none)
    }

    // --- Container signatures ---

    @Test fun sniffsKnownContainers() {
        assertEquals("mp4", MediaFileValidator.sniff(mp4Header()))
        assertEquals("matroska", MediaFileValidator.sniff(mkvHeader()))
        assertEquals("mpegts", MediaFileValidator.sniff(tsHeader()))
        assertEquals("m2ts", MediaFileValidator.sniff(m2tsHeader()))
        assertEquals("avi", MediaFileValidator.sniff(padded(32) { "RIFF".forEachIndexed { i, c -> it[i] = c.code.toByte() }; "AVI ".forEachIndexed { i, c -> it[8 + i] = c.code.toByte() } }))
        assertEquals("flv", MediaFileValidator.sniff(bytes(0x46, 0x4C, 0x56, 0x01, 0, 0, 0, 9)))
        assertEquals("ogg", MediaFileValidator.sniff(text("OggS\u0000\u0002")))
        assertEquals("mpegps", MediaFileValidator.sniff(bytes(0, 0, 1, 0xBA, 0x44)))
        assertNull(MediaFileValidator.sniff(text("just some text")))
    }

    @Test fun genuineAvchFilesAreCandidatesForVerification() {
        assertEquals(Precheck.Probe("m2ts"), MediaFileValidator.precheck("holiday.mts", null, m2tsHeader()))
        assertEquals(Precheck.Probe("mpegts"), MediaFileValidator.precheck("capture.ts", "video/mp2t", tsHeader()))
    }

    @Test fun textFilesAreRejectedWhateverTheirName() {
        assertEquals(Precheck.Reject("text"), MediaFileValidator.precheck("config.mts", null, text("export const a = 1;\n")))
        assertEquals(Precheck.Reject("name"), MediaFileValidator.precheck("video.mp4.txt", null, mp4Header()))
        assertEquals(Precheck.Reject("name"), MediaFileValidator.precheck("package.json", "application/json", text("{}")))
        assertEquals(Precheck.Reject("empty"), MediaFileValidator.precheck("empty.mp4", null, ByteArray(0)))
    }

    @Test fun unknownBinaryIsLeftToTheInspector() {
        // Some genuine formats have no signature we know; they must not be rejected on a guess.
        val binary = padded(256) { for (i in it.indices) it[i] = (i % 7).toByte() }
        assertEquals(Precheck.Probe(null), MediaFileValidator.precheck("old.mpg", null, binary))
    }

    // --- Final verdict ---

    @Test fun genuineVideoWithDecoderIsValid() {
        val v = MediaFileValidator.verdict(
            Precheck.Probe("mp4"), "video/mp4",
            ProbeData(true, "video/avc", 1920, 1080, 90_000, audioTracks = 2),
        )
        assertEquals(Validation.VALID, v.status)
        assertEquals(1920, v.width)
        assertEquals("video/avc", v.videoCodec)
        assertEquals(90_000L, v.durationMs)
    }

    @Test fun unsupportedCodecIsStillAVideo() {
        val v = MediaFileValidator.verdict(Precheck.Probe("mp4"), null, ProbeData(true, "video/hevc", 3840, 2160, 1000, decoderAvailable = false))
        assertEquals(Validation.UNSUPPORTED_CODEC, v.status)
        assertTrue(v.status.usable)
    }

    @Test fun audioOnlyContainerIsNotAVideo() {
        val v = MediaFileValidator.verdict(Precheck.Probe("mp4"), "audio/mp4", ProbeData(false, audioTracks = 1))
        assertEquals(Validation.NOT_VIDEO, v.status)
        assertFalse(v.status.usable)
    }

    @Test fun corruptedMediaIsRejectedAsPlayable() {
        val truncated = MediaFileValidator.verdict(Precheck.Probe("mp4"), null, null)
        assertEquals(Validation.UNREADABLE, truncated.status)
        val garbage = MediaFileValidator.verdict(Precheck.Probe(null), null, null)
        assertEquals(Validation.NOT_VIDEO, garbage.status)
        assertFalse(truncated.status.usable)
        assertFalse(garbage.status.usable)
    }

    @Test fun validationCodesRoundTrip() {
        Validation.entries.forEach { assertEquals(it, Validation.of(it.code)) }
        assertEquals(Validation.UNVERIFIED, Validation.of(99))
        assertTrue(Validation.UNVERIFIED.usable)
    }
}
