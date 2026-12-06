# HipoTV 0.7.1 engineering report

Scope of this pass: a full read of the playback, navigation, focus, hero, card, scanner and
thumbnail code, then the smallest fixes for the defects that could be proven from the code.
**Nothing here has been compiled or run on a device.** The sandbox had no Android SDK and could not
reach Maven/Google repositories. The only code that was executed is the pure-Kotlin logic (see
"Verification"). GitHub Actions is the first real compile.

## Status legend
- **Tested**: a unit test that was actually run.
- **Implemented, not device-verified**: code changed, reasoning given, needs a TV to confirm.
- **Not implemented**: deliberately left out, with the reason.

## Confirmed defects and root causes

| # | Defect | Root cause | Status |
|---|--------|-----------|--------|
| 1 | Sidebar stays open after choosing a page | `railOpen` was driven only by "rail has focus". Pressing OK left focus on the pressed rail item, so the rail stayed open. Nothing moved focus to the page. | Rule **tested** (`SidebarPolicyTest`); focus move **not device-verified** |
| 2 | Hero Play / Favorite buttons cut off or hidden | `HeroContent` used a fixed `height` (40% of screen) smaller than its own content (label, 2-line title, meta, progress, buttons) on a 1080p TV. The Column overflowed the box downward, under the next row. Buttons also used 18% white fills. | Implemented, not device-verified |
| 3 | No way to favorite from a card (Continue Watching and all rows) | Favorite existed only in the details popup; no remote-friendly shortcut. | Gesture logic **tested**; wiring not device-verified |
| 4 | No Exit action; Back on Home just finished the activity | Not implemented. | Policy **tested** (`DoubleBackExitTest`); wiring not device-verified |
| 5 | Relaunch from launcher kept stale page, popup, sidebar | `MainActivity` was `standard`; a launcher tap resumed the old state. | Implemented, not device-verified |
| 6 | Activity recreation restarts the *original* video | `PlayerActivity.load` re-read `EXTRA_ID` from the original intent, so a recreated activity replaced the queue with the first video. | Implemented, not device-verified |
| 7 | Player screen waits forever if the service cannot be reached | `withController` cleared its waiters on failure without telling them. | Implemented, not device-verified |
| 8 | Listener leak / ghost toasts when the player is closed quickly | The connect callback attached a listener to the shared controller even if the activity was already destroyed. | Implemented, not device-verified |
| 9 | Video plays as sound only, with no error | Media3 silently drops a video track the device cannot decode; nothing detected or reported it. | Detection **tested** (`PlaybackPhaseTest`); decoder fallback not device-verified |
| 10 | Two overlapping scans could write at once | `scan()` cancelled the old job without waiting for it. | Implemented, not device-verified |
| 11 | Thumbnails never retried after a USB reconnect | Failures were remembered for the whole process lifetime. Bitmaps also were not recycled. | Implemented, not device-verified |
| 12 | Background polling | Mini-player and player polled every 500 ms even while the app was stopped. | Implemented, not device-verified |

## Probable defects that need a device
- **Black picture on surface handover (mini <-> full-screen).** The old attach/detach logic was
  already identity-safe in the common order, so I could not prove a single cause from the code. I
  moved ownership into a tested `SurfaceOwner`, and added a one-frame nudge (a seek to the current
  position) when a paused video lands on a new surface, a known cause of a black frame. Whether this
  fixes the reported black screens must be checked on the target boxes.
- **SurfaceView vs TextureView for the mini-player.** The mini picture is clipped with rounded
  corners; SurfaceView ignores that clipping. Not changed: benchmark first, as the brief says.
- **`FocusRequester.requestFocus()` on a focus group.** Used to move focus into the page. If a
  device ignores it, a fallback sends a Right key move out of the sidebar.

## Changes
- `UiPolicies.kt` (new): `SidebarPolicy`, `DoubleBackExit`, `OkHoldGesture`, `SurfaceOwner`. No Android types.
- `HipoScreen.kt`: sidebar closes on selection and focus moves to the page; Back closes the sidebar;
  double-Back on Home; clean reset on launcher relaunch; Exit wiring; hold-OK favorite in grids.
- `NavRail.kt`: Up/Down inside a closed rail reopens it.
- `Hero.kt`: height is now a minimum, solid button fills, 1.04 focus scale, more padding.
- `Components.kt` / `HomeScreen.kt`: hold OK on a focused card toggles favorite; the card says so.
- `SettingsScreen.kt`, `MainActivity.kt`, `AndroidManifest.xml`: Exit HipoTV action; `singleTask`;
  one exit path that follows the "keep playing" setting.
- `PlaybackManager.kt`, `PlaybackState.kt`: surface owner, connect failure callback, video-track
  info, `PlaybackPhase`, audio-only detection.
- `HipoPlaybackService.kt`: decoder fallback enabled.
- `PlayerActivity.kt`, `MiniPlayer.kt`: recreation fix, destroyed-screen guard, lifecycle-scoped polling,
  audio-only message.
- `MainViewModel.kt`, `Thumbnails.kt`: serialized scans, expiring thumbnail failures, bitmap recycling.
- Version 0.7.1 / versionCode 8 so it installs as an update. Application ID, signing, database and
  migrations are untouched.

## Verification actually performed
- Compiled with Kotlin 2.0.21 and ran with JUnit 4.13.2: `UiPoliciesTest` (20 tests) and
  `PlaybackStateTest` + `PlaybackPhaseTest` (16 tests, against stand-in Media3 constants). All passed.
- **Not run:** the Android build, the other existing tests (ScanEngine, validator, Room migration,
  file system), lint, any instrumentation test, anything on a device.
- Every edit to Compose/Android files was reviewed by reading only. A compile error is possible.

## Not implemented (and why)
- Full architecture re-layering, DI, a seven-state machine with CONNECTING/INITIALIZING/SWITCHING_MEDIA.
  Only `PlaybackPhase` (6 states) was added. A rewrite would be unverifiable without a compiler.
- Persistent compact **video** presentation: the mini-player already shows a live picture from the
  same session. A larger redesign needs hardware testing first.
- Preview coordinator rewrite: `HoverPreview` already keeps one player, never takes audio focus,
  and refuses to start while real playback is queued. Left as is.
- Per-screen focus memory across page changes (only dialog/player return is remembered).
- Database-paginated library, thumbnail cache limit setting, intro redesign, performance numbers.
  No measurements were possible, so no performance claim is made.
- Instrumentation tests and CI changes. The existing workflow is unchanged.
- Genuine MTS vs `config.mts`: the existing validator already rejects text-like files; not changed.

## Manual TV checklist
1. Cold start; press any key to skip the intro; no stale popup or open sidebar.
2. Press Menu: sidebar opens. Down to each destination, press OK: the page opens, the sidebar folds
   at once, focus lands on the page, and the chosen entry keeps its highlight bar.
3. Repeat for Home, Search, All Videos, Continue Watching, Recently Played, Recently Added,
   Favorites, Playlists, Internal, External, File Manager, Settings, About. Mash OK and Down quickly.
4. With the sidebar open press Back: it folds; Back again on Home shows "Press Back again to exit";
   a second Back within 2 s exits; one after 2 s only shows the hint again.
5. Hero: Play, Play from Beginning (when resumable) and Add to Favorites are fully visible at 720p,
   1080p and 4K, focused and unfocused. Check a long two-line title.
6. Continue Watching: focus a card; the hint reads "Hold OK to add favorite"; hold OK; the heart appears
   on the card and in Favorites. A short OK still opens the popup.
7. Play a video, press Back to the mini-player, move between pages, expand again. Picture and sound stay
   in sync; no black frame. Repeat paused. Repeat video to video, with next/previous.
8. Press Home and return. Rotate or change font size if the box allows (activity recreation): the same
   video keeps playing.
9. Play a 4K/HEVC 10-bit file on a weak box: expect the "cannot decode the picture" message, not silence.
10. Settings > Exit HipoTV with "keep playing" on (audio continues, notification stays) and off (stops).
11. Launch from the launcher while the app is running: lands on a clean Home.
12. Scan a large USB drive; pull it mid-scan; reinsert and rescan; thumbnails should load again within
    two minutes. Press Scan twice quickly.

## Production-readiness
Not ready to call production until GitHub Actions builds this, the full unit suite passes there, and the
checklist above is done on real TV hardware.
