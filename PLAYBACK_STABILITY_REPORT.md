# HipoTV 0.9.2: playback stability and media lifecycle

## Verification status (read first)
- **Compiled with Gradle: no.** There is no Android SDK or network here. GitHub Actions is the first real compile of the Android files.
- **Run on a device: no.** Nothing about black screen, decoders or surfaces has been confirmed on hardware.
- **Run here:** the pure-Kotlin logic, compiled with Kotlin 2.0.21 against small stubs of Media3 and Room, with JUnit.
  249 tests, 0 failures (see "Tests").
- Instrumented tests are written but not run (`PlaybackStoreTest`; the existing `PlaybackRegressionTest`, `PlaybackServiceTest`, `LibraryDatabaseTest`).

## Root causes: proven versus hypothesis
| # | Finding | Status |
|---|---|---|
| 1 | Rapid selection had no cancellation. `PlayerActivity.load` suspends (database read, thumbnail wait up to 2.5 s, resume question); a slower earlier request could finish after a later one and replace it with `setMediaItems`. A resume dialog for the old video stayed answerable. Test E. | Proven from code. Fixed (`LoadGate`, job cancel, dialog cleared). |
| 2 | A missing picture was detected (5 s) but only shown as a message that needed the user to press Play. No automatic, classified recovery. | Proven. Fixed (`VideoPipeline` classifier, `RenderRecoveryPolicy`). |
| 3 | The picture surface was handed to the player through `MediaController`, an asynchronous IPC message. Direct use of the in-process ExoPlayer hands it over synchronously, and ExoPlayer waits for its renderers to release a surface before the view's surface is destroyed. | **Hypothesis, high confidence, unverified.** Plausible cause of "sound but black after returning". Fixed structurally (view binds to the session's own player; commands still use the controller). Confirm on the TV. |
| 4 | Decoder state after a surface loss may wait for the next key frame (long-GOP files), which looks like a black picture with sound. | Hypothesis. The ladder answers it with a seek to the same position (`RESYNC_DECODER`), only after a surface-attached no-frame timeout, not blindly. |
| 5 | Recovery `reopen()` called `play()`, so an IO-error recovery could start a video the user had paused. | Proven. Fixed (playWhenReady left as it was). |
| 6 | The saved queue (every id of the library) lived in the `player` SharedPreferences file, which Android reads on the main thread when first opened. | Proven. Moved to Room. |
| 7 | Thumbnails lived in `cacheDir`, which Android and the user can clear; two cards for one video decoded it twice; up to two extra decoders ran beside a playing video. | Proven. Fixed. |
| 8 | After a drive was plugged back in, per-file read-method choices and failed-thumbnail memory were never reset, and a failed load was not retried. A pulled drive was only noticed after the session had been replaced. | Proven (`resetChoices()` had no caller). Fixed. |
| 9 | The previous report's "Automatic pause" and surface hand-over rules were already sound (stale detach ignored, one owner). Audited and left alone. | Verified by reading. |

"Do not assume previous reports were right": items 1, 3 and 5 were not in earlier reports.
This library holds video only (audio files are rejected as NOT_VIDEO), so there is no music subsystem; audio-only handling exists
only as a classifier case so intended audio is never reported as a video fault.

## What changed and why
- `PlaybackPolicies.kt`: `LoadGate` (newest request wins); `VideoPipelineState`/`VideoPipeline.classify` (the seven cases: intended audio,
  no video track, track not selected, track unsupported, decoder init failed, decoder failed after start, surface absent, no frame with
  surface); `RenderRecoveryPolicy` (ladder per cause: reattach surface, resync decoder, reset video renderer, reopen source, give up;
  4 s settle per step; 8 steps per media at most; quiet after give-up).
- `PlaybackManager.kt`: view binds to `HipoPlaybackService.rendererPlayer()` (same single ExoPlayer) and survives controller
  reconnects; runs the ladder from `refresh()`; always switches the video renderer back on; structured `render ...` log lines
  (media, index, position, state, playWhenReady, selected track, decoder, surface id, binding, connection, step);
  `onStorageReconnected()`; view lets go of the player before the service releases it.
- `HipoPlaybackService.kt`: codec-error flow (before/after first frame), last decoder name, `rendererPlayer()`, release hook;
  queue and position saved to Room on the existing single writer thread (no main-thread blocking, no lock; Exit sets `exiting` and queues
  the forget behind any write in flight); restore reads Room first, then the old preferences; `reopen()` keeps playWhenReady;
  media items carry "has picture" metadata.
- `PlayerActivity.kt`: ticketed loads with cancellation; resume dialog cleared on a new request; commands use the live controller;
  availability check before the session is touched (a missing file leaves the playing queue as it was).
- `Data.kt`: Room version 5.
- `Thumbnails.kt`, `HipoApp.kt`: `filesDir/thumbnails` with one-time move from the cache, in-flight deduplication, single lane while a picture plays.
- `PlaybackSources.kt` (`MediaAvailability`), `MainActivity.kt` (storage mounted), `PlaybackState.kt`, `PlaybackRecovery.kt` (video-playing flag), `QueueStore.kt` (`QueueAssembly`).

## Database migration 4 to 5
Two new tables, `playback_state` (one row: media id, queue index, position, time) and `queue_entries` (slot, video id). Additive only; no
existing table or row is touched; no defaults, matching the entities so Room's schema check passes. `MigrationSqlTest` checks this.
Existing 1-2, 2-3, 3-4 migrations are unchanged. Legacy queue in preferences is still read until Room has one, then removed.
Not tested against a real 4-to-5 upgrade (needs a device).

## Decisions that differ from the brief
- Speed, repeat and shuffle stay in preferences: the service needs them synchronously in `onCreate`, before Room could answer, and they are three scalars.
  Writing them to Room as well would be two sources of truth.
- Not done: durable "resolved location" and thumbnail-path columns in `videos`, play-history rows, SAF permission re-validation on mount.
  The library already stores uri, size, modified time and availability, and thumbnails are found by a stable key (id + size).
- One extra ExoPlayer still exists for card previews (not authoritative, never takes audio focus, only runs when no picture is playing).
  The brief's "one authoritative player" holds; this was deliberately left.
- Preview-while-main-starts (scenario L) was not changed: a preview already running when playback starts from a media button is not stopped.

## Tests
- JVM, run here: 249 passed. New: `VideoPipelineClassifyTest` (8), `RenderRecoveryPolicyTest` (10), `LoadGateTest` (3), `QueueAssemblyTest` (4),
  three 4-to-5 migration tests. Existing playback, preview, queue, scan, library and rules tests still pass.
- Brief scenarios: E (rapid selection, last wins), K (audio not a fault), part of H (recovery bounded, never loops) and I (queue realigned
  after a cut-short write) are covered by logic tests. A, B, C, D, F, G, J, L need a device; F/I/J also need the instrumented tests.
- Not written: Compose/Activity tests for navigation, a real decoder/surface test. Not run: Gradle build, lint, APK, `androidTest`.

## Build and APK
No build was possible here. Version 0.9.2 (code 13), release notes in `release-notes/v0.9.2.md`. Push to run the workflow;
a compile error in the Android files is possible and would be the first thing to check.

## Remaining unresolved
1. Whether the black screen is fixed. Run section F of `DEVICE_TEST_PLAN.md` and send `adb logcat -s HipoPlayback`.
2. If it still occurs, the `render pipeline` and `render recovery` lines say which cause it is (surface, decoder, track, source).
3. The 4 s step settle may be too short or long for some drives; it is one constant (`RenderRecoveryPolicy.SETTLE_MS`).
