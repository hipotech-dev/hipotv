package com.hipotv.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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
    val relinked = mutableListOf<Pair<String, String>>()
    var failRelink = false
    override suspend fun apply(batch: List<Video>) { batch.forEach { written[it.id] = it } }
    override suspend fun markMissing(ids: List<String>) { missing = ids }
    override suspend fun relink(oldId: String, newId: String) {
        if (failRelink) throw IOException("database busy")
        relinked += oldId to newId
    }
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

    // ---- rename and move detection ----

    @Test fun renamedFileIsRelinkedNotDeleted() {
        val first = FakeSink()
        run(FakeVerifier(), emptyMap(), first, source("primary", entry("a.mp4")))
        val sink = FakeSink()
        val stats = run(FakeVerifier(), first.written, sink, source("primary", entry("b.mp4")))
        assertEquals(listOf(entry("a.mp4").id to entry("b.mp4").id), sink.relinked)
        assertTrue("a relinked file is not also marked missing", sink.missing.isEmpty())
        assertEquals(1, stats.moved)
        assertEquals(0, stats.removed)
        assertTrue(stats.summary().contains("1 moved or renamed"))
    }

    @Test fun movedToAnotherFolderIsRelinked() {
        val first = FakeSink()
        run(FakeVerifier(), emptyMap(), first, source("primary", entry("a.mp4")))
        val moved = entry("a.mp4").copy(id = Rules.videoId("primary", "Archive/a.mp4"), folder = "Archive")
        val sink = FakeSink()
        run(FakeVerifier(), first.written, sink, source("primary", moved))
        assertEquals(listOf(entry("a.mp4").id to moved.id), sink.relinked)
    }

    @Test fun differentFileWithSameSizeButOtherTimestampIsNotRelinked() {
        val first = FakeSink()
        run(FakeVerifier(), emptyMap(), first, source("primary", entry("a.mp4")))
        val sink = FakeSink()
        run(FakeVerifier(), first.written, sink, source("primary", entry("b.mp4", modified = 9_000_000)))
        assertTrue(sink.relinked.isEmpty())
        assertEquals(listOf(entry("a.mp4").id), sink.missing)
    }

    @Test fun ambiguousMatchesAreNeverRelinked() {
        val first = FakeSink()
        run(FakeVerifier(), emptyMap(), first, source("primary", entry("a.mp4"), entry("c.mp4")))
        val sink = FakeSink()
        run(FakeVerifier(), first.written, sink, source("primary", entry("b.mp4"), entry("d.mp4")))
        assertTrue("two candidates share one fingerprint: guessing could attach the wrong history", sink.relinked.isEmpty())
        assertEquals(setOf(entry("a.mp4").id, entry("c.mp4").id), sink.missing.toSet())
    }

    @Test fun filesWithoutTimestampAreNeverMatched() {
        val first = FakeSink()
        run(FakeVerifier(), emptyMap(), first, source("primary", entry("a.mp4", modified = 0)))
        val sink = FakeSink()
        run(FakeVerifier(), first.written, sink, source("primary", entry("b.mp4", modified = 0)))
        assertTrue(sink.relinked.isEmpty())
    }

    @Test fun failedRelinkFallsBackToMissingAndKeepsTheOldRow() {
        val first = FakeSink()
        run(FakeVerifier(), emptyMap(), first, source("primary", entry("a.mp4")))
        val sink = FakeSink().apply { failRelink = true }
        val stats = run(FakeVerifier(), first.written, sink, source("primary", entry("b.mp4")))
        assertEquals(listOf(entry("a.mp4").id), sink.missing)
        assertEquals(0, stats.moved)
    }

    @Test fun nothingIsRelinkedFromAVolumeThatDidNotFinish() {
        val first = FakeSink()
        run(FakeVerifier(), emptyMap(), first, source("usb", entry("a.mp4", "usb")))
        val dying = ScanSource("USB", setOf("usb")) { sequence { yield(entry("b.mp4", "usb")); throw IOException("gone") } }
        val sink = FakeSink()
        run(FakeVerifier(), first.written, sink, dying)
        assertTrue(sink.relinked.isEmpty())
        assertTrue(sink.missing.isEmpty())
    }

    @Test fun matcherUsesSecondsSoMediaStoreAndFolderTimesAgree() {
        val old = Video("p|a.mp4", "a.mp4", "u", "p", "f", 100, 0, 0, validation = 1, modifiedAt = 5_000)
        val new = Video("p|b.mp4", "b.mp4", "u", "p", "f", 100, 0, 0, validation = 1, modifiedAt = 5_432)
        assertEquals(1, RenameMatcher.match(listOf(old), listOf(new)).size)
    }

    @Test fun matcherRejectsAContradictoryDuration() {
        val old = Video("p|a.mp4", "a.mp4", "u", "p", "f", 100, 60_000, 0, validation = 1, modifiedAt = 5_000)
        val new = Video("p|b.mp4", "b.mp4", "u", "p", "f", 100, 90_000, 0, validation = 1, modifiedAt = 5_000)
        assertTrue(RenameMatcher.match(listOf(old), listOf(new)).isEmpty())
    }

    // ---- bounded verification ----

    private class SlowVerifier(val delays: (String) -> Long = { 5L }) : MediaVerifier {
        var active = 0
        var maxActive = 0
        override suspend fun verify(entry: ScanEntry): Verdict {
            active++
            maxActive = maxOf(maxActive, active)
            try {
                delay(delays(entry.name))
            } finally {
                active--
            }
            return Verdict(Validation.VALID, "video/mp4", "mp4", "video/avc", 1280, 720, 60_000)
        }
    }

    @Test fun verificationRunsInParallelButNeverAboveTheWorkerLimit() {
        val verifier = SlowVerifier()
        val entries = (1..30).map { entry("n$it.mp4", size = 100L + it) }
        val sink = FakeSink()
        val stats = runBlocking { ScanEngine(verifier, batchSize = 100, workers = 3).run(listOf(source("primary", *entries.toTypedArray())), emptyMap(), sink) }
        assertEquals(30, stats.valid)
        assertTrue("expected overlap, saw ${verifier.maxActive}", verifier.maxActive > 1)
        assertTrue("limit is 3, saw ${verifier.maxActive}", verifier.maxActive <= 3)
    }

    @Test fun oneWorkerNeverOverlaps() {
        val verifier = SlowVerifier()
        val entries = (1..10).map { entry("n$it.mp4", size = 100L + it) }
        runBlocking { ScanEngine(verifier, workers = 1).run(listOf(source("primary", *entries.toTypedArray())), emptyMap(), FakeSink()) }
        assertEquals(1, verifier.maxActive)
    }

    @Test fun resultsAreWrittenInDiscoveryOrderWhateverFinishesFirst() {
        // The first files are the slowest, so they finish last.
        val verifier = SlowVerifier { name -> if (name == "n1.mp4") 40L else if (name == "n2.mp4") 20L else 1L }
        val entries = (1..8).map { entry("n$it.mp4", size = 100L + it) }
        val sink = FakeSink()
        runBlocking { ScanEngine(verifier, batchSize = 100, workers = 4).run(listOf(source("primary", *entries.toTypedArray())), emptyMap(), sink) }
        assertEquals(entries.map { it.id }, sink.written.keys.toList())
    }

    @Test fun sameResultsWhateverTheWorkerCount() {
        val entries = (1..25).map { entry("n$it.mp4", size = 100L + it) }
        fun scan(workers: Int): Map<String, Int> {
            val sink = FakeSink()
            runBlocking { ScanEngine(FakeVerifier(), batchSize = 7, workers = workers).run(listOf(source("primary", *entries.toTypedArray())), emptyMap(), sink) }
            return sink.written.mapValues { it.value.validation }
        }
        assertEquals(scan(1), scan(6))
    }

    @Test fun progressIsThrottledNotPerFile() {
        val calls = mutableListOf<ScanProgress>()
        val entries = (1..200).map { entry("n$it.mp4", size = 100L + it) }
        runBlocking {
            ScanEngine(FakeVerifier(), clock = { 0L }).run(listOf(source("primary", *entries.toTypedArray())), emptyMap(), FakeSink()) { calls += it }
        }
        assertTrue("saw ${calls.size} progress updates for 200 files", calls.size <= 6)
        assertEquals(ScanPhase.DONE, calls.last().phase)
    }

    @Test fun largeLibraryOfUnchangedFilesNeverCallsTheVerifier() {
        val entries = (1..5_000).map { entry("n$it.mp4", size = 100L + it) }
        val first = FakeSink()
        runBlocking { ScanEngine(FakeVerifier(), batchSize = 500).run(listOf(source("primary", *entries.toTypedArray())), emptyMap(), first) }
        val verifier = FakeVerifier()
        val stats = runBlocking { ScanEngine(verifier, batchSize = 500).run(listOf(source("primary", *entries.toTypedArray())), first.written, FakeSink()) }
        assertTrue(verifier.calls.isEmpty())
        assertEquals(5_000, stats.unchanged)
    }
}

class ScanCoalescerTest {
    @Test fun firstRequestStartsAScan() {
        assertTrue(ScanCoalescer().request())
    }

    @Test fun requestsDuringAScanDoNotStartAnother() {
        val c = ScanCoalescer()
        assertTrue(c.request())
        repeat(5) { assertFalse(c.request()) }
        assertTrue(c.isRunning)
    }

    @Test fun manyQueuedRequestsBecomeExactlyOneFollowUp() {
        val c = ScanCoalescer()
        c.request()
        repeat(5) { c.request() }
        assertTrue("one follow-up scan", c.finished(cancelled = false))
        assertFalse("and no more after that", c.finished(cancelled = false))
        assertFalse(c.isRunning)
    }

    @Test fun noRequestMeansNoFollowUp() {
        val c = ScanCoalescer()
        c.request()
        assertFalse(c.finished(cancelled = false))
        assertTrue("idle again, so the next request starts normally", c.request())
    }

    @Test fun cancellingDropsTheQueueAndNeverChains() {
        val c = ScanCoalescer()
        c.request()
        c.request()
        c.cancel()
        assertFalse(c.finished(cancelled = true))
        assertTrue(c.request())
    }

    @Test fun aCancelledScanDoesNotChainEvenIfSomethingWasQueued() {
        val c = ScanCoalescer()
        c.request()
        c.request()
        assertFalse(c.finished(cancelled = true))
        assertFalse(c.isRunning)
    }
}
