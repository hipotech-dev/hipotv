package com.hipotv.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

private class FakeSink : LibrarySink {
    val written = LinkedHashMap<String, Video>()
    var missing: List<String> = emptyList()
    override suspend fun apply(batch: List<Video>) { batch.forEach { written[it.id] = it } }
    override suspend fun markMissing(ids: List<String>) { missing = ids }
}

private class FakeVerifier(val results: Map<String, Verdict> = emptyMap(), val onVerify: () -> Unit = {}) : MediaVerifier {
    val calls = mutableListOf<String>()
    override suspend fun verify(entry: ScanEntry): Verdict {
        calls += entry.id
        onVerify()
        return results[entry.name] ?: Verdict(Validation.VALID, "video/mp4", "mp4", "video/avc", 1280, 720, 60_000)
    }
}

class ScanEngineTest {
    private fun entry(name: String, volume: String = "primary", size: Long = 100, modified: Long = 1_000) = ScanEntry(
        id = Rules.videoId(volume, "Movies/$name"), name = name, uri = "content://x/$name", volume = volume,
        folder = "Movies", size = size, modified = modified, dateAdded = 5,
    )

    private fun source(volume: String, vararg e: ScanEntry) = ScanSource("test", setOf(volume)) { e.asSequence() }

    private fun run(
        verifier: FakeVerifier, cache: Map<String, Video>, sink: FakeSink, vararg sources: ScanSource,
    ) = runBlocking { ScanEngine(verifier, batchSize = 2).run(sources.toList(), cache, sink) }

    @Test fun newFilesAreVerifiedAndStored() {
        val verifier = FakeVerifier(mapOf("config.mts" to Verdict(Validation.NOT_VIDEO)))
        val sink = FakeSink()
        val stats = run(verifier, emptyMap(), sink, source("primary", entry("a.mp4"), entry("config.mts")))
        assertEquals(2, stats.examined)
        assertEquals(1, stats.valid)
        assertEquals(1, stats.invalid)
        assertEquals(Validation.VALID.code, sink.written.getValue(entry("a.mp4").id).validation)
        assertEquals(Validation.NOT_VIDEO.code, sink.written.getValue(entry("config.mts").id).validation)
        assertEquals(1280, sink.written.getValue(entry("a.mp4").id).width)
    }

    @Test fun unchangedFilesAreNotProbedAgain() {
        val first = FakeSink()
        run(FakeVerifier(), emptyMap(), first, source("primary", entry("a.mp4"), entry("b.mp4")))
        val verifier = FakeVerifier()
        val stats = run(verifier, first.written, FakeSink(), source("primary", entry("a.mp4"), entry("b.mp4")))
        assertTrue(verifier.calls.isEmpty())
        assertEquals(2, stats.unchanged)
        assertEquals(2, stats.valid)
    }

    @Test fun modifiedFileIsReverified() {
        val first = FakeSink()
        run(FakeVerifier(), emptyMap(), first, source("primary", entry("a.mp4"), entry("b.mp4")))
        val verifier = FakeVerifier()
        val stats = run(verifier, first.written, FakeSink(), source("primary", entry("a.mp4", size = 999), entry("b.mp4")))
        assertEquals(listOf(entry("a.mp4").id), verifier.calls)
        assertEquals(1, stats.modified)
        assertEquals(1, stats.unchanged)
    }

    @Test fun changedModificationTimeAlsoTriggersReverification() {
        val first = FakeSink()
        run(FakeVerifier(), emptyMap(), first, source("primary", entry("a.mp4")))
        val verifier = FakeVerifier()
        run(verifier, first.written, FakeSink(), source("primary", entry("a.mp4", modified = 2_000)))
        assertEquals(1, verifier.calls.size)
    }

    @Test fun reappearingFileIsReverified() {
        val first = FakeSink()
        run(FakeVerifier(), emptyMap(), first, source("usb"))
        val gone = FakeSink()
        run(FakeVerifier(), emptyMap(), gone, source("usb", entry("a.mp4", "usb")))
        val cache = gone.written.mapValues { it.value.copy(available = false) }
        val verifier = FakeVerifier()
        val stats = run(verifier, cache, FakeSink(), source("usb", entry("a.mp4", "usb")))
        assertEquals(1, verifier.calls.size)
        assertEquals(1, stats.returned)
    }

    @Test fun duplicatesAreCountedOnce() {
        val sink = FakeSink()
        val verifier = FakeVerifier()
        val stats = run(
            verifier, emptyMap(), sink,
            source("primary", entry("a.mp4")), source("primary", entry("a.mp4")),
        )
        assertEquals(1, verifier.calls.size)
        assertEquals(1, stats.duplicates)
        assertEquals(1, sink.written.size)
    }

    @Test fun removedFilesAreMarkedMissingButNeverDeleted() {
        val first = FakeSink()
        run(FakeVerifier(), emptyMap(), first, source("primary", entry("a.mp4"), entry("b.mp4")))
        val sink = FakeSink()
        val stats = run(FakeVerifier(), first.written, sink, source("primary", entry("a.mp4")))
        assertEquals(listOf(entry("b.mp4").id), sink.missing)
        assertEquals(1, stats.removed)
    }

    @Test fun usbDisconnectedMidScanKeepsItsLibrary() {
        val first = FakeSink()
        run(FakeVerifier(), emptyMap(), first, source("usb", entry("a.mp4", "usb"), entry("b.mp4", "usb")),
            source("primary", entry("c.mp4")))
        val dying = ScanSource("USB", setOf("usb")) {
            sequence {
                yield(entry("a.mp4", "usb"))
                throw IOException("drive removed")
            }
        }
        val sink = FakeSink()
        val stats = run(FakeVerifier(), first.written, sink, dying, source("primary", entry("c.mp4")))
        assertEquals(1, stats.failedSources)
        assertTrue("USB videos must not be marked missing", sink.missing.isEmpty())
        assertTrue(stats.summary().startsWith("Scan incomplete"))
    }

    @Test fun missingFilesOnOtherVolumesStillMarkedWhenOneVolumeFails() {
        val first = FakeSink()
        run(FakeVerifier(), emptyMap(), first, source("usb", entry("a.mp4", "usb")),
            source("primary", entry("c.mp4"), entry("d.mp4")))
        val dying = ScanSource("USB", setOf("usb")) { sequence { throw IOException("gone") } }
        val sink = FakeSink()
        run(FakeVerifier(), first.written, sink, dying, source("primary", entry("c.mp4")))
        assertEquals(listOf(entry("d.mp4").id), sink.missing)
    }

    @Test fun cancellationKeepsVerifiedWorkAndMarksNothingMissing() {
        val first = FakeSink()
        run(FakeVerifier(), emptyMap(), first, source("primary", entry("old.mp4")))
        val sink = FakeSink()
        var count = 0
        lateinit var job: Job
        val verifier = FakeVerifier { if (++count == 2) job.cancel() }
        val entries = (1..10).map { entry("n$it.mp4") }
        runBlocking {
            job = launch {
                ScanEngine(verifier, batchSize = 100).run(listOf(source("primary", *entries.toTypedArray())), first.written, sink)
            }
            job.join()
        }
        assertTrue(job.isCancelled)
        assertTrue(sink.missing.isEmpty())
        assertTrue("work done before cancelling is kept", sink.written.isNotEmpty())
        assertTrue(verifier.calls.size < 10)
    }

    @Test fun legacyRowsAreVerifiedAndFalsePositivesHidden() {
        val legacy = Video(
            id = entry("config.mts").id, name = "config.mts", uri = "content://x/config.mts", volume = "primary",
            folder = "Movies", size = 100, duration = 0, dateAdded = 5, favorite = true, position = 4_000, lastPlayed = 9,
        )
        val verifier = FakeVerifier(mapOf("config.mts" to Verdict(Validation.NOT_VIDEO)))
        val sink = FakeSink()
        run(verifier, mapOf(legacy.id to legacy), sink, source("primary", entry("config.mts")))
        val after = sink.written.getValue(legacy.id)
        assertEquals(Validation.NOT_VIDEO, after.status())
        assertFalse(Library.active(listOf(after)).isNotEmpty())
        assertTrue("favorite and history survive", after.favorite && after.lastPlayed == 9L)
    }

    @Test fun userDataSurvivesReverification() {
        val first = FakeSink()
        run(FakeVerifier(), emptyMap(), first, source("primary", entry("a.mp4")))
        val liked = first.written.mapValues { it.value.copy(favorite = true, position = 12_000, lastPlayed = 7) }
        val sink = FakeSink()
        run(FakeVerifier(), liked, sink, source("primary", entry("a.mp4", size = 5)))
        val v = sink.written.getValue(entry("a.mp4").id)
        assertTrue(v.favorite)
        assertEquals(12_000L, v.position)
        assertEquals(7L, v.lastPlayed)
    }

    @Test fun positionPastTheNewDurationRestarts() {
        val first = FakeSink()
        run(FakeVerifier(), emptyMap(), first, source("primary", entry("a.mp4")))
        val watched = first.written.mapValues { it.value.copy(position = 500_000) }
        val sink = FakeSink()
        run(FakeVerifier(), watched, sink, source("primary", entry("a.mp4", size = 5)))
        assertEquals(0L, sink.written.getValue(entry("a.mp4").id).position)
    }

    @Test fun unsupportedCodecIsKeptAndCounted() {
        val verifier = FakeVerifier(mapOf("x.mkv" to Verdict(Validation.UNSUPPORTED_CODEC, videoCodec = "video/av01")))
        val sink = FakeSink()
        val stats = run(verifier, emptyMap(), sink, source("primary", entry("x.mkv")))
        assertEquals(1, stats.incompatible)
        assertEquals(1, stats.videos)
        assertTrue(Library.active(sink.written.values.toList()).isNotEmpty())
    }

    @Test fun transientReadFailureDoesNotHideAKnownGoodVideo() {
        val first = FakeSink()
        run(FakeVerifier(), emptyMap(), first, source("usb", entry("a.mp4", "usb")))
        val gone = first.written.mapValues { it.value.copy(available = false) }
        val flaky = FakeVerifier(mapOf("a.mp4" to Verdict(Validation.UNREADABLE)))
        val sink = FakeSink()
        run(flaky, gone, sink, source("usb", entry("a.mp4", "usb")))
        assertEquals(Validation.VALID, sink.written.getValue(entry("a.mp4", "usb").id).status())
    }

    @Test fun verifierCrashIsContained() {
        val boom = object : MediaVerifier { override suspend fun verify(entry: ScanEntry): Verdict = throw IllegalStateException("x") }
        val sink = FakeSink()
        val stats = runBlocking { ScanEngine(boom).run(listOf(source("primary", entry("a.mp4"))), emptyMap(), sink) }
        assertEquals(1, stats.unreadable)
    }

    @Test fun planner() {
        val e = entry("a.mp4")
        val v = Video(e.id, "a.mp4", e.uri, "primary", "Movies", 100, 0, 5, validation = 1, modifiedAt = 1_000)
        assertEquals(Change.NEW, ScanPlanner.decide(null, e))
        assertEquals(Change.UNCHANGED, ScanPlanner.decide(v, e))
        assertEquals(Change.MODIFIED, ScanPlanner.decide(v, e.copy(size = 1)))
        assertEquals(Change.RETURNED, ScanPlanner.decide(v.copy(available = false), e))
        assertEquals(Change.LEGACY, ScanPlanner.decide(v.copy(validation = 0), e))
        assertEquals(Change.RETRY, ScanPlanner.decide(v.copy(validation = 4), e))
    }

    @Test fun progressMessagesAreFriendly() {
        assertEquals("Preparing storage...", ScanProgress(ScanPhase.PREPARING).message())
        assertEquals("Scanning USB storage...", ScanProgress(ScanPhase.SCANNING, "USB storage").message())
        assertEquals("Updating library...", ScanProgress(ScanPhase.UPDATING).message())
    }

    @Test fun summaryReportsSkippedAndDuration() {
        val s = ScanStats(examined = 10, valid = 6, incompatible = 1, invalid = 3, unreadable = 0, elapsedMs = 12_000).summary()
        assertTrue(s, s.contains("7 videos") && s.contains("3 files skipped") && s.contains("12 s"))
    }
}
