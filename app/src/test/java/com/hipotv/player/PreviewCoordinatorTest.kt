package com.hipotv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** A clock the test moves by hand, so debounce and timeout behaviour is exact. */
private class FakeScheduler : PreviewScheduler {
    private class Task(val at: Long, val block: () -> Unit) { var cancelled = false }
    private val tasks = ArrayList<Task>()
    var now = 0L

    override fun postDelayed(delayMs: Long, block: () -> Unit): () -> Unit {
        val t = Task(now + delayMs, block)
        tasks += t
        return { t.cancelled = true }
    }

    fun advance(ms: Long) {
        val end = now + ms
        while (true) {
            val next = tasks.filter { !it.cancelled && it.at <= end }.minByOrNull { it.at } ?: break
            now = next.at
            tasks.remove(next)
            next.block()
        }
        now = end
    }

    val pending get() = tasks.count { !it.cancelled }
}

/** Records what the coordinator asked of the one preview player. */
private class FakeEngine : PreviewEngine {
    val calls = ArrayList<String>()
    var playing: String? = null
    var currentSound = false
    var playCount = 0
    var audioStreams = 0

    override fun play(videoId: String, token: Long, withSound: Boolean) {
        // A second clip may only start after the first one was stopped.
        check(playing == null) { "preview $playing still playing when $videoId started" }
        calls += "play $videoId"
        playing = videoId
        currentSound = withSound
        playCount++
        if (withSound) audioStreams++
    }

    override fun stopPlayback() {
        calls += "stop"
        if (playing != null && currentSound) audioStreams--
        playing = null
    }

    override fun setSound(withSound: Boolean) {
        calls += "sound $withSound"
        if (playing != null) {
            if (currentSound && !withSound) audioStreams-- else if (!currentSound && withSound) audioStreams++
            currentSound = withSound
        }
    }
}

class PreviewCoordinatorTest {
    private lateinit var clock: FakeScheduler
    private lateinit var engine: FakeEngine
    private var delay = 500L
    private var sound = false
    private var enabled = true
    private var allowed = true
    private lateinit var c: PreviewCoordinator

    @Before fun setUp() {
        PlaybackLog.sink = {}
        clock = FakeScheduler()
        engine = FakeEngine()
        delay = 500L
        sound = false
        enabled = true
        allowed = true
        c = PreviewCoordinator(clock, engine, { delay }, { sound }, { enabled }, { allowed })
    }

    private fun firstFrame() = c.onFirstFrame(c.generation)

    // 1. Focus video A: A previews.
    @Test fun focusingAStartsAPreviewAfterTheDelay() {
        c.onFocus("A")
        assertEquals(PreviewPhase.PENDING, c.phase)
        assertNull(engine.playing)
        clock.advance(499)
        assertNull("nothing may start before the delay", engine.playing)
        clock.advance(1)
        assertEquals("A", engine.playing)
        assertEquals(PreviewPhase.LOADING, c.phase)
        firstFrame()
        assertEquals(PreviewPhase.READY, c.phase)
        assertEquals("A", c.activeId)
    }

    // 2. Move to B: A stops, B previews.
    @Test fun movingToBStopsAThenStartsB() {
        c.onFocus("A"); clock.advance(500); firstFrame()
        c.onBlur("A")
        c.onFocus("B")
        assertNull("A must stop at once, not after B's delay", engine.playing)
        clock.advance(500)
        assertEquals("B", engine.playing)
        assertEquals(listOf("play A", "stop", "play B"), engine.calls)
    }

    // 3. Move quickly A -> B -> C: only C becomes active.
    @Test fun fastNavigationOnlyActivatesTheLastCard() {
        c.onFocus("A"); clock.advance(100)
        c.onFocus("B"); clock.advance(100)
        c.onFocus("C"); clock.advance(100)
        assertEquals(0, engine.playCount)
        clock.advance(400)
        assertEquals("C", engine.playing)
        assertEquals(1, engine.playCount)
        assertEquals("C", c.activeId)
    }

    @Test fun aStaleFirstFrameFromAnEarlierCardIsIgnored() {
        c.onFocus("A"); clock.advance(500)
        val staleToken = c.generation
        c.onFocus("B"); clock.advance(500)
        c.onFirstFrame(staleToken)
        assertEquals("B is still loading; A's frame must not mark it ready", PreviewPhase.LOADING, c.phase)
        firstFrame()
        assertEquals(PreviewPhase.READY, c.phase)
    }

    @Test fun aStaleErrorFromAnEarlierCardIsIgnored() {
        c.onFocus("A"); clock.advance(500)
        val staleToken = c.generation
        c.onFocus("B"); clock.advance(500)
        c.onError(staleToken, "decoder")
        assertEquals("B", engine.playing)
        assertEquals(PreviewPhase.LOADING, c.phase)
    }

    // 4. Move focus away before the debounce finishes: no stale preview starts.
    @Test fun leavingBeforeTheDelayStartsNothing() {
        c.onFocus("A"); clock.advance(300)
        c.onBlur("A")
        clock.advance(2000)
        assertEquals(0, engine.playCount)
        assertEquals(PreviewPhase.IDLE, c.phase)
        assertEquals(0, clock.pending)
    }

    @Test fun aLateBlurOfAnOldCardDoesNotCancelTheNewOne() {
        c.onFocus("A")
        c.onFocus("B")
        c.onBlur("A")
        clock.advance(500)
        assertEquals("B", engine.playing)
    }

    // 5. Preview audio off: video stays, no sound.
    @Test fun withSoundOffThePreviewIsSilent() {
        sound = false
        c.onFocus("A"); clock.advance(500)
        assertEquals("A", engine.playing)
        assertFalse(engine.currentSound)
        assertEquals(0, engine.audioStreams)
    }

    // 6. Preview audio on: only one stream plays.
    @Test fun withSoundOnOnlyOneStreamEverPlays() {
        sound = true
        c.onFocus("A"); clock.advance(500)
        assertEquals(1, engine.audioStreams)
        c.onFocus("B")
        assertEquals("A's audio is gone as soon as focus moves", 0, engine.audioStreams)
        clock.advance(500)
        assertEquals(1, engine.audioStreams)
        c.onFocus("C"); clock.advance(500)
        assertEquals(1, engine.audioStreams)
    }

    @Test fun changingTheSoundSettingReachesARunningPreview() {
        c.onFocus("A"); clock.advance(500)
        sound = true
        c.onSettingsChanged()
        assertTrue(engine.currentSound)
        assertEquals(1, engine.audioStreams)
        sound = false
        c.onSettingsChanged()
        assertEquals(0, engine.audioStreams)
        assertEquals("A", engine.playing)
    }

    // 7. Press OK: timers cancelled, audio stopped, so the player can open.
    @Test fun openingTheVideoStopsThePreviewAndItsTimers() {
        sound = true
        c.onFocus("A"); clock.advance(500); firstFrame()
        c.onOpen("A")
        assertNull(engine.playing)
        assertEquals(0, engine.audioStreams)
        assertEquals(0, clock.pending)
        assertEquals(PreviewPhase.IDLE, c.phase)
    }

    @Test fun openingBeforeTheDelayCancelsThePendingStart() {
        c.onFocus("A"); clock.advance(200)
        c.onOpen("A")
        clock.advance(5000)
        assertEquals(0, engine.playCount)
    }

    // 8. Preview while music is playing: the preview engine is the only thing touched.
    @Test fun aPreviewNeverTouchesAnythingButItsOwnEngine() {
        // The coordinator only knows its engine; the main session is not reachable from here.
        c.onFocus("A"); clock.advance(500); firstFrame(); c.onOpen("A")
        assertEquals(listOf("play A", "stop"), engine.calls)
    }

    @Test fun thePolicyCanHoldBackAPreviewWithoutBreakingFocus() {
        allowed = false
        c.onFocus("A"); clock.advance(500)
        assertEquals(0, engine.playCount)
        assertEquals(PreviewPhase.IDLE, c.phase)
        allowed = true
        c.onFocus("B"); clock.advance(500)
        assertEquals("B", engine.playing)
    }

    // 9 and 10. Leave the page: preview ends. Re-enter: it works again.
    @Test fun leavingThePageStopsAndReEnteringWorksAgain() {
        c.onFocus("A"); clock.advance(500); firstFrame()
        c.stop("page left")
        assertNull(engine.playing)
        assertNull(c.focusedId)
        c.onFocus("A"); clock.advance(500)
        assertEquals("A", engine.playing)
        assertEquals(2, engine.playCount)
    }

    @Test fun stoppingTwiceIsHarmless() {
        c.onFocus("A"); clock.advance(500)
        c.stop("one"); c.stop("two")
        assertEquals(listOf("play A", "stop"), engine.calls)
    }

    @Test fun turningPreviewsOffStopsTheRunningOne() {
        c.onFocus("A"); clock.advance(500)
        enabled = false
        c.onSettingsChanged()
        assertNull(engine.playing)
        c.onFocus("B"); clock.advance(5000)
        assertEquals(1, engine.playCount)
    }

    @Test fun anInvalidFocusedItemStopsItsPreview() {
        c.onFocus("A"); clock.advance(500)
        c.onItemInvalid("other")
        assertEquals("A", engine.playing)
        c.onItemInvalid("A")
        assertNull(engine.playing)
    }

    @Test fun aClipThatNeverShowsAFrameTimesOutAndIsNotRetried() {
        c.onFocus("A"); clock.advance(500)
        clock.advance(PreviewCoordinator.LOAD_TIMEOUT_MS)
        assertEquals(PreviewPhase.ERROR, c.phase)
        assertNull(engine.playing)
        c.onFocus("B"); c.onFocus("A"); clock.advance(500)
        assertEquals("A failed once and stays quiet", 1, engine.playCount)
        c.clearFailures()
        c.onFocus("A"); clock.advance(500)
        assertEquals(2, engine.playCount)
    }

    @Test fun theFocusDelayIsReadWhenFocusArrives() {
        delay = 1000
        c.onFocus("A"); clock.advance(999)
        assertEquals(0, engine.playCount)
        clock.advance(1)
        assertEquals(1, engine.playCount)
    }

    @Test fun repeatedRapidFocusNeverRunsTwoPreviewsAtOnce() {
        // FakeEngine throws if a second clip starts while one is playing.
        repeat(50) { i ->
            c.onFocus("v$i")
            clock.advance(if (i % 3 == 0) 600 else 120)
        }
        clock.advance(600)
        assertTrue(engine.playCount >= 1)
        assertEquals(c.activeId, engine.playing)
    }
}
