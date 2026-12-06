# HipoTV performance overhaul: status

Verification levels used below:
**I** implemented, **R** statically reviewed (read for types/imports/scopes; no compiler was available),
**U** unit test written (not executed: no Gradle here), **B** built, **D** verified on a device.
Nothing in this report has reached B or D. No test has been executed.

## Root causes found and what changed

| # | Root cause (verified in code) | Change | Level |
|---|---|---|---|
| 1 | Every Room write (progress every 10 s, each scan batch) re-emitted the whole library, and `HipoScreen`/`Home` re-derived active list, rows, playlists, byId and sorts on the main thread each time | `LibraryView` built on `Dispatchers.Default` via `mapLatest` in `MainViewModel.library`; screens read it. Sort comparators no longer allocate a lowercase string per comparison | I R U |
| 2 | Queue saved on the main thread, re-encoding the whole queue every 10 s and on every item change | Ids saved only when the timeline changes, position saved separately; encoding/writing on a single ordered writer thread; Exit and writer are mutually exclusive. Old single-string format is still read | I R U |
| 3 | `dao.all()` on every Play, and in the service resume path | `getMany(ids)`: chunked (500) so queues above SQLite's variable limit work; media items built off the main thread | I R U(instr.) |
| 4 | Verification strictly sequential, progress emitted per file | Bounded pool (3 workers, windows of 12), commit in discovery order from one coroutine, finished work kept on cancel, progress throttled to 150 ms | I R U |
| 5 | A rename or move produced a new id: favorites, history and playlists were left on a missing row | `RenameMatcher` (size + mtime second + duration; unique on both sides, otherwise no match) and `relink` (one transaction) | I R U |
| 6 | Repeated scan requests cancelled and restarted the running scan | `ScanCoalescer`: one scan at a time, any number of requests fold into one follow-up | I R U |
| 7 | `playlist_videos` lookups by video id scanned the table | Index `index_playlist_videos_videoId`, DB version 3 to 4, additive only | I R U |
| 8 | File operations read the whole library once per file | `underPath` query (escaped LIKE), exact path check kept | I R U(instr.) |
| 9 | Hero Favorite: Row gave the last child the leftover width, and the button set changed once a video had a position | Natural-width row kept; label shown or not decided only from available width (`HeroActions`), same width for both labels | I R U; layout D pending |
| 10 | Full-screen player read raw player state, mini-player read shared state: they could disagree | One `PlaybackState.showsPlaying` rule used by both | I R U |
| 11 | Sound without picture was undetectable when a track was selected but nothing drew | `FirstFrameWatchdog` (5 s READY+playing+surface held, no first frame) -> state, banner, Play restarts the player | I R U; behaviour D pending |
| 12 | Thumbnails: bitmaps leaked on failure, size limit only enforced at launch, orphan `.part` files | Release in `finally`, trim every 40 new thumbnails, stale `.part` cleanup | I R U |

## Database changes and migration safety
Version 3 to 4 adds one index with `CREATE INDEX IF NOT EXISTS`. No table rebuild, no data read or changed, no destructive step.
The index name is the one Room derives from the entity, so schema validation matches a fresh install. Still to verify on a device:
upgrade over a real v3 database (plan G).

## Files modified
Data.kt, ScanEngine.kt, Library.kt, MainViewModel.kt, HipoScreen.kt, HomeScreen.kt, Hero.kt, QueueStore.kt,
HipoPlaybackService.kt, PlaybackManager.kt, PlaybackPolicies.kt, PlaybackState.kt, PlayerActivity.kt, MiniPlayer.kt,
Thumbnails.kt, Rules.kt, FilesViewModel.kt.
Tests added/extended: ScanEngineTest (+ScanCoalescerTest), LibraryViewTest, QueueStoreTest, HeroActionsTest,
FirstFrameWatchdogTest, ThumbnailCacheTest, LikeEscapeTest, MigrationSqlTest, PlaybackStateTest;
androidTest LibraryDatabaseTest. Docs: this file, DEVICE_TEST_PLAN.md.

## Not done / remaining bottlenecks
- Nothing compiled or run. First step on your side: `./gradlew testDebugUnitTest assembleDebug`, then send me the errors.
- Not measured: no benchmarks exist (no baseline). Targets cannot be set honestly until you take the section H measurements.
- `dao.all()` remains in the scan cache load, `FilesViewModel.play`, and `MainViewModel.scan` (one read per scan, acceptable but O(library)).
- Hero `featured` row is still shuffled on the main thread when the library changes (O(n), small).
- The library list is still one in-memory list per screen (no paging). Lazy lists use stable keys already.
- Not reviewed in depth: HoverPreview, PreviewCoordinator, StorageAccess, FileSystem, Compose stability of `Video`.
- Thumbnail decode still decodes a full frame then scales; a scaled decode (API 27+) was not added because its
  behaviour with rotated video is unverified.
- Buffering and decoder configuration were not changed (no evidence to justify it).

## Risks
- First-frame watchdog false positives (see plan A3): worst case a spurious banner and a restart on Play.
- Rename matching is conservative but a coincidence (same size, same mtime second, unique) could merge two files.
- The ScanEngine and HipoScreen edits are the largest unverified Kotlin changes; compile errors are possible.
- Scan requests during a running scan now wait for it to end instead of restarting it.
