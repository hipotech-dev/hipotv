package com.hipotv.player

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color

/** The accent colors offered in Settings. Gold is the HipoTV signature. */
enum class AccentChoice(val title: String, val color: Color) {
    GOLD("Gold", Color(0xFFFFB020)),
    SKY("Sky", Color(0xFF5BB5FF)),
    MINT("Mint", Color(0xFF3DDBA8)),
    ROSE("Rose", Color(0xFFFF6B8B)),
}

/** A saved on/off setting. Reading [value] inside a composable makes it update when the setting changes. */
class BoolPref(private val key: String, private val default: Boolean) {
    var value by mutableStateOf(default)
        private set

    internal fun load(p: SharedPreferences) {
        value = p.getBoolean(key, default)
    }

    internal fun write(p: SharedPreferences?, v: Boolean) {
        value = v
        p?.edit()?.putBoolean(key, v)?.apply()
    }
}

/** A saved choice, stored as an index into a list of options kept next to the setting. */
class IntPref(private val key: String, private val default: Int) {
    var value by mutableIntStateOf(default)
        private set

    internal fun load(p: SharedPreferences) {
        value = p.getInt(key, default)
    }

    internal fun write(p: SharedPreferences?, v: Int) {
        value = v
        p?.edit()?.putInt(key, v)?.apply()
    }
}

/**
 * Every user setting in one place. Values are loaded once at startup by [init] and written to
 * SharedPreferences as soon as they change, so they survive restarts.
 */
object HipoSettings {
    private const val FILE = "hipotv_settings"
    private var prefs: SharedPreferences? = null

    // Appearance
    val accent = IntPref("accent", 0)
    val compactCards = BoolPref("compact_cards", false)
    val heroBanner = BoolPref("hero_banner", true)
    val sidebarAutoHide = BoolPref("sidebar_auto_hide", true)
    val sidebarPinned = BoolPref("sidebar_pinned", false)
    val sidebarDelay = IntPref("sidebar_delay", 1)
    val sidebarAnimation = BoolPref("sidebar_animation", true)

    // Playback
    val defaultStart = IntPref("default_start", 0)
    val previewAutoplay = BoolPref("preview_autoplay", true)
    val previewSound = BoolPref("preview_sound", false)
    /** How long focus must rest on a card before its preview starts. */
    val previewDelay = IntPref("preview_delay", 1)
    /** How long a preview clip is. It plays once and stops; it never loops. */
    val previewLength = IntPref("preview_length", 1)

    /** How much of a video must be played before it counts as watched (index into [watchedSteps]). */
    val watchedThreshold = IntPref("watched_threshold", 1)

    /** Ask before the Exit action in Settings closes the app and stops playback. */
    val confirmExit = BoolPref("confirm_exit", true)

    /** Prints full detail, including file names and paths, to logcat. Off by default; for troubleshooting on this device. */
    val debugLogging = BoolPref("debug_logging", false)

    // Sounds
    val startupSound = BoolPref("startup_sound", true)
    val volumeStep = IntPref("volume_step", 2)

    // Animations
    val startupAnimation = BoolPref("startup_animation", true)
    val interfaceTransitions = BoolPref("interface_transitions", true)
    val reducedMotion = BoolPref("reduced_motion", false)

    // Library
    val autoScan = BoolPref("auto_scan", true)
    /**
     * Draw the full-screen video on the TV's own video layer (SurfaceView, the default since 0.9.11: smooth for all
     * sizes on the TCL TV it was tested on) instead of through the app (TextureView, the fallback).
     */
    val directVideo = BoolPref("direct_video", true)

    // Updates
    /** Look for a new HipoTV release a few seconds after the app opens. Manual checks always work. */
    val updateAutoCheck = BoolPref("update_auto_check", true)
    /** Index into [UpdateRules.remindDays]: how long "Remind me later" stays quiet. */
    val updateRemind = IntPref("update_remind", 1)

    /** Volume levels for the startup sound, in percent. */
    val volumeSteps = listOf(20, 40, 60, 80, 100)

    /** Choices for the preview focus delay, in milliseconds. */
    val previewDelaySteps = listOf(250L, 500L, 800L, 1200L)

    /** Choices for the preview clip length, in milliseconds. */
    val previewLengthSteps = listOf(6_000L, 12_000L, 20_000L)

    /** Choices for the watched threshold, as a share of the video. Index 1 (90 %) is the long-standing behaviour. */
    val watchedSteps = listOf(0.8, 0.9, 0.95)

    /** Seconds the sidebar waits before folding away once focus leaves it. */
    val delaySteps = listOf(1, 2, 3, 5)

    /** What Play does for a video that was left part-way through. */
    val startModes = listOf(StartMode.RESUME, StartMode.ASK, StartMode.BEGINNING)
    val startModeTitles = listOf("Resume where I left off", "Ask me each time", "Start from the beginning")

    fun init(context: Context) {
        val p = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        prefs = p
        listOf(
            compactCards, heroBanner, sidebarAutoHide, sidebarPinned, sidebarAnimation, previewAutoplay,
            previewSound, confirmExit, debugLogging, startupSound, startupAnimation, interfaceTransitions, reducedMotion, autoScan, directVideo,
            updateAutoCheck,
        ).forEach { it.load(p) }
        listOf(
            accent, sidebarDelay, defaultStart, volumeStep, previewDelay, previewLength, watchedThreshold, updateRemind,
        ).forEach { it.load(p) }
    }

    fun toggle(pref: BoolPref) = pref.write(prefs, !pref.value)

    /** Moves to the next option, wrapping to the first. */
    fun cycle(pref: IntPref, optionCount: Int) = pref.write(prefs, Rules.nextIndex(pref.value, optionCount))

    val accentColor: Color
        get() = AccentChoice.entries[accent.value.coerceIn(0, AccentChoice.entries.lastIndex)].color

    val accentTitle: String
        get() = AccentChoice.entries[accent.value.coerceIn(0, AccentChoice.entries.lastIndex)].title

    val volume: Float get() = volumeSteps[volumeStep.value.coerceIn(0, volumeSteps.lastIndex)] / 100f

    val previewDelayMs: Long get() = previewDelaySteps[previewDelay.value.coerceIn(0, previewDelaySteps.lastIndex)]

    val watchedFraction: Double get() = watchedSteps[watchedThreshold.value.coerceIn(0, watchedSteps.lastIndex)]

    val previewLengthMs: Long get() = previewLengthSteps[previewLength.value.coerceIn(0, previewLengthSteps.lastIndex)]

    val collapseDelayMs: Long get() = delaySteps[sidebarDelay.value.coerceIn(0, delaySteps.lastIndex)] * 1000L

    val defaultStartMode: StartMode get() = startModes[defaultStart.value.coerceIn(0, startModes.lastIndex)]

    /** Animation length that honours Reduced motion: 0 means jump straight to the end. */
    fun animMs(base: Int): Int = if (reducedMotion.value) 0 else base

}

/** The last few searches, newest first. Stored as one line per search. */
class SearchHistory(context: Context) {
    private val prefs = context.getSharedPreferences("search_history", Context.MODE_PRIVATE)
    var items by mutableStateOf(prefs.getString("items", "").orEmpty().split('\n').filter { it.isNotBlank() })
        private set

    fun add(query: String) {
        items = added(items, query)
        save()
    }

    fun clear() {
        items = emptyList()
        save()
    }

    private fun save() {
        prefs.edit().putString("items", items.joinToString("\n")).apply()
    }

    companion object {
        fun added(history: List<String>, query: String): List<String> = Rules.historyAdded(history, query)
    }
}
