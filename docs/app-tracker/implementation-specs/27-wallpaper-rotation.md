# 27 — Wallpaper Rotation

> **Status:** 🔶 In Progress: code and unit tests complete; the §10 manual device checklist and the migration upgrade test are still open.

**Prerequisites:** `00-conventions.md`, `02-navigation-hub.md`, `07-unlock-tracker.md`,
`22-boot-persistence.md`, `25-design-system.md`. Also read the repo-root `AGENTS.md`.

All product decisions are settled (§2). If something in this spec is unclear or
seems wrong while implementing, **stop and ask the user**. Do not guess.

---

## 1. Goal

The user picks up to **24 photos** and crops each one to the screen. The app keeps an
**unchanged private copy** of each original, and changes the device wallpaper
automatically using one of four modes:

| Mode (enum) | Behaviour | Shuffle allowed |
|---|---|---|
| `UNLOCK` | Next photo on every device unlock (`ACTION_USER_PRESENT`), at most once every 15 minutes. | Yes |
| `HOURLY` | Next photo at the top of every hour. | Yes |
| `EQUAL_SPLIT` | The day is split into N equal slots from 00:00 (N = number of photos). 4 photos → change at 00:00, 06:00, 12:00, 18:00. | Yes |
| `CUSTOM` | Each list position has its own start time. Times are **prefilled from `EQUAL_SPLIT`** the first time and the user can edit them. | No |

The user can:
- add photos all at once or later, up to 24 in total;
- remove photos (the private copy is deleted at the same time);
- reorder photos, in every mode;
- re-crop any photo later;
- see in the list when each photo shows.

**Non-goals:** live wallpapers (`WallpaperService`), downloading images from the
internet, editing images beyond cropping, cloud sync, backup of anything in this feature.

---

## 2. Decisions (settled with the user)

| # | Topic | Decision |
|---|---|---|
| D1 | Target screen | User setting `HOME` / `LOCK` / `BOTH`; default `BOTH`; same photo and crop on both. |
| D2 | Unlock mode needs a running process | Start `FileMonitorService` when `wallpaper enabled AND mode == UNLOCK`, even if File Cleanup is off. The user accepts that block enforcement and the ongoing notification also start. |
| D3 | Backup | **Nothing in this feature is backed up:** not the photos, the Room table or the settings. Room is already excluded. Settings go in a **separate DataStore file** that is excluded (§4.5). |
| D4 | Storage | App private storage `filesDir/wallpapers/`. Removing a photo from the list **deletes its file and thumbnail immediately**. An orphan sweep cleans up after crashes. |
| D5 | Copies | Store the **original bytes unchanged** (plain stream copy, same format). Thumbnails and the bitmap that becomes the wallpaper are generated from the original. |
| D6 | CUSTOM + add/remove | All times reset to an equal split; a snackbar says so. |
| D7 | Order in CUSTOM | **Order matters.** Times belong to list *positions* (slots), photos are reordered into slots. Moving a photo moves it to another slot; the slot times stay the same. Slot times must strictly increase from position 0 down the list. |
| D8 | Unlock gap | Fixed **15 minutes**, not user-editable: a constant in code. |
| D9 | Equal split start | 00:00. |
| D10 | Reorder UI | Up/down buttons. No new dependency. |
| X1 | Shuffle | Toggle shown for `UNLOCK`, `HOURLY`, `EQUAL_SPLIT`; hidden and ignored in `CUSTOM`. |
| X2 | Crop | Every newly picked photo goes through a crop journey; any photo can be re-cropped later. |
| X3 | Schedule visibility | Each list row shows when that photo shows (§8.2). No separate timeline screen. |

Rejected extras (do **not** build): Quick Settings tile, "day starts at" setting,
pause rotation, dark-mode set, day-of-week sets, separate timeline view.

---

## 3. Architecture overview

```
ui/screens/WallpaperScreen.kt ─────► ui/screens/WallpaperViewModel.kt
ui/screens/WallpaperCropScreen.kt ─► ui/screens/WallpaperCropViewModel.kt
                                            │
       ┌────────────────────────────────────┼───────────────────────────────┐
       ▼                                    ▼                               ▼
wallpaper/WallpaperImporter.kt     data/WallpaperRepository.kt    data/WallpaperSettingsRepository.kt
 (copy originals, thumbnails,        (Room: wallpaper_items)        (own DataStore file, excluded
  delete files, orphan sweep)                                         from backup)
                                            │
                                            ▼
                               wallpaper/WallpaperRotator.kt ◄── FileMonitorService (unlock)
                                 (decides + applies)          ◄── WallpaperRotationWorker (time modes)
                                            │
        ┌──────────────────────┬────────────┴───────────┬──────────────────────────┐
        ▼                      ▼                        ▼                          ▼
WallpaperSlotCalculator  WallpaperRenderer        WallpaperApplier           CropMath
 (pure: which photo when) (original → cropped,    (WallpaperManager          (pure: crop-UI
                           rotated, scaled bitmap) .setBitmap)                transform ↔ rect)

wallpaper/WallpaperScheduler.kt: enqueues WorkManager jobs. Called on settings or list
change, boot, and time/timezone change.
```

**Core design rule: the photo to show depends only on the time.** For `HOURLY`,
`EQUAL_SPLIT` and `CUSTOM`, including shuffle, the photo that *should* be showing is a
pure function of (mode, shuffle, list, current time). The worker asks "what should be
showing now?", applies it if it differs from the last applied photo, then schedules
itself for the next boundary. A delayed or missed run (Doze, reboot, process death)
therefore corrects itself on the next run or unlock. No exact alarms or extra
permissions are needed.

New package: `com.msahil432.multitool.wallpaper`.

---

## 4. Task 1 — Data layer

### 4.1 Entity — `data/WallpaperEntities.kt`

```kotlin
/** One user-selected wallpaper photo, stored as an unchanged private copy of the original. */
@Entity(tableName = "wallpaper_items", indices = [Index("position")])
data class WallpaperItem(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** File name (not path) inside filesDir/wallpapers/, e.g. "3f2a….jpg". Original bytes, untouched. */
    val fileName: String,
    /** File name inside filesDir/wallpapers/thumbs/. Rendered with the current crop. */
    val thumbFileName: String,
    /** 0-based, contiguous list order (the slot). Used by every mode. */
    val position: Int,
    /** CUSTOM mode: minute of day (0..1439) this SLOT starts. Stays with the slot on reorder (D7). */
    val customStartMinute: Int? = null,
    /** Size of the encoded image as stored in the file, BEFORE EXIF rotation. */
    val rawWidthPx: Int,
    val rawHeightPx: Int,
    /** android.media.ExifInterface orientation constant (1 = normal). */
    val exifOrientation: Int,
    /** Crop rectangle, normalised 0..1, in ORIENTED (upright, as the user sees it) image space. */
    val cropLeft: Float,
    val cropTop: Float,
    val cropRight: Float,
    val cropBottom: Float,
    val sizeBytes: Long,
    val addedAt: Long
)

/** How the wallpaper is rotated. Stored by name in DataStore. */
enum class WallpaperMode { UNLOCK, HOURLY, EQUAL_SPLIT, CUSTOM }

/** Which system wallpaper(s) to set (D1). */
enum class WallpaperTarget { HOME, LOCK, BOTH }
```

Add KDoc to every class and property group, matching existing `*Entities.kt` files.

### 4.2 DAO — `data/WallpaperDao.kt`

```kotlin
@Dao
interface WallpaperDao {
    @Query("SELECT * FROM wallpaper_items ORDER BY position ASC")
    fun observeAll(): Flow<List<WallpaperItem>>

    @Query("SELECT * FROM wallpaper_items ORDER BY position ASC")
    suspend fun getAll(): List<WallpaperItem>

    @Query("SELECT * FROM wallpaper_items WHERE id = :id")
    suspend fun getById(id: Long): WallpaperItem?

    @Query("SELECT COUNT(*) FROM wallpaper_items")
    suspend fun count(): Int

    @Query("SELECT COALESCE(MAX(position), -1) FROM wallpaper_items")
    suspend fun maxPosition(): Int

    @Insert suspend fun insert(item: WallpaperItem): Long
    @Update suspend fun update(item: WallpaperItem)
    @Update suspend fun updateAll(items: List<WallpaperItem>)
    @Delete suspend fun delete(item: WallpaperItem)
}
```

### 4.3 Database — `data/AppDatabase.kt`

1. Add `WallpaperItem::class` to `entities`; bump `version = 3` → `4`.
2. Add `abstract fun wallpaperDao(): WallpaperDao` with KDoc.
3. Add `MIGRATION_3_4` with KDoc like the existing migrations:
   ```sql
   CREATE TABLE IF NOT EXISTS `wallpaper_items` (
     `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
     `fileName` TEXT NOT NULL,
     `thumbFileName` TEXT NOT NULL,
     `position` INTEGER NOT NULL,
     `customStartMinute` INTEGER,
     `rawWidthPx` INTEGER NOT NULL,
     `rawHeightPx` INTEGER NOT NULL,
     `exifOrientation` INTEGER NOT NULL,
     `cropLeft` REAL NOT NULL,
     `cropTop` REAL NOT NULL,
     `cropRight` REAL NOT NULL,
     `cropBottom` REAL NOT NULL,
     `sizeBytes` INTEGER NOT NULL,
     `addedAt` INTEGER NOT NULL
   );
   CREATE INDEX IF NOT EXISTS `index_wallpaper_items_position` ON `wallpaper_items` (`position`);
   ```
4. ⚠️ **Critical:** in `MultiToolApp.database`, add `AppDatabase.MIGRATION_3_4` to
   `.addMigrations(...)`. The builder also calls
   `fallbackToDestructiveMigration(dropAllTables = true)`, so a version bump without a
   registered migration **silently deletes every table**: all usage, blocking and
   download data. Add a test (§4.8) that proves a version-3 database upgrades and keeps
   its rows.

### 4.4 Repository — `data/WallpaperRepository.kt`

```kotlin
class WallpaperRepository(
    private val db: AppDatabase,
    private val clock: () -> Long = System::currentTimeMillis
) {
    companion object { const val MAX_ITEMS = 24 }

    val items: Flow<List<WallpaperItem>>              // ordered by position
    suspend fun getAll(): List<WallpaperItem>
    suspend fun getById(id: Long): WallpaperItem?
    suspend fun remainingSlots(): Int                 // MAX_ITEMS - count, never < 0
    suspend fun add(item: WallpaperItem): Long        // sets position = maxPosition()+1, addedAt = clock();
                                                      // throws IllegalStateException if already at MAX_ITEMS
    suspend fun remove(item: WallpaperItem)           // delete row, then renumber positions 0..n-1
    suspend fun moveUp(id: Long)                      // swap with previous; no-op at top
    suspend fun moveDown(id: Long)                    // swap with next; no-op at bottom
    suspend fun setCrop(id: Long, l: Float, t: Float, r: Float, b: Float, thumbFileName: String)
    suspend fun setCustomStart(id: Long, minuteOfDay: Int): Boolean  // false if not strictly between neighbours
    suspend fun resetCustomToEqualSplit()             // slot i gets WallpaperSlotCalculator.equalSplitStarts(n)[i]
    suspend fun customTimesValid(): Boolean           // all non-null and strictly increasing by position
}
```

- **Swap rule (D7):** `moveUp` / `moveDown` swap the two items' `position` values **and**
  swap their `customStartMinute` values, so start times stay with the slot while the
  photo moves.
- Wrap every multi-row write (`remove` renumbering, swaps, reset) in `db.withTransaction {}`.
- `remove` does **not** delete files. The ViewModel calls `WallpaperImporter.deleteFiles(item)`
  right after a successful `remove` (D4).

### 4.5 Settings — `data/WallpaperSettingsRepository.kt` (separate DataStore)

> **Deviation from AGENTS.md §1/§5, on purpose:** AGENTS.md says settings live in
> `SettingsRepository`. That DataStore file (`settings`) is backed up, and DataStore can't
> exclude single keys. D3 says nothing in this feature is backed up, so wallpaper
> settings get their **own** DataStore file, and that file is excluded from backup.
> Mention this in the PR description.

In `MultiToolApp.kt`, next to the existing `Context.dataStore`:

```kotlin
/** Wallpaper-rotation settings. A separate file so it can be excluded from backup (spec 27, D3). */
val Context.wallpaperDataStore: DataStore<Preferences> by preferencesDataStore(name = "wallpaper_settings")
```

`WallpaperSettingsRepository(dataStore)`: keys in its `companion object`, same
getter/setter style as `SettingsRepository`:

| Key | Type | Default | Notes |
|---|---|---|---|
| `ENABLED` | Boolean | `false` | |
| `MODE` | String (`WallpaperMode.name`) | `EQUAL_SPLIT` | Safe `valueOf` with fallback + `Log.w`, like `strictModeState`. |
| `TARGET` | String (`WallpaperTarget.name`) | `BOTH` | Same safe parse. |
| `SHUFFLE` | Boolean | `false` | Ignored in CUSTOM. |
| `LAST_APPLIED_ID` | Long | `-1` | |
| `LAST_APPLIED_AT` | Long | `0` | Epoch millis. Used by the 15-minute unlock gap. |
| `UNLOCK_COUNT` | Long | `-1` | Index in the unlock sequence of the last unlock-applied photo. |
| `SCREEN_WIDTH_PX` | Int | `0` | Portrait width (the smaller side) of the full display. |
| `SCREEN_HEIGHT_PX` | Int | `0` | Portrait height (the larger side). |

Expose `val settings: Flow<WallpaperSettings>`, a data class holding all of the above,
plus one setter per key.

**Screen size:** a `Worker` has no visual context and cannot reliably read the display
size. So the Activity measures it and stores it here:
- On every open of `WallpaperScreen`, take `LocalActivity.current` (or the Activity from
  `LocalContext`), read `windowManager.maximumWindowMetrics.bounds`, and store
  `min(w, h)` → `SCREEN_WIDTH_PX` and `max(w, h)` → `SCREEN_HEIGHT_PX`.
- Everything that needs a screen size (default crop, crop frame, renderer) reads these.
  If they're `0` (never opened, which shouldn't happen because the feature can only be
  enabled from that screen), the rotator skips the change and records a breadcrumb.

### 4.6 Slot maths — `wallpaper/WallpaperSlotCalculator.kt`

A pure `object` with no Android imports, so plain JUnit tests can cover it.

```kotlin
object WallpaperSlotCalculator {
    const val MINUTES_PER_DAY = 1440

    /** Start minutes of n equal slots from 00:00: i * 1440 / n (integer division). */
    fun equalSplitStarts(count: Int): List<Int>

    /**
     * Position (0-based list index) that should be showing at [now] for time-based modes.
     * Null for UNLOCK, for an empty list, or for CUSTOM with invalid times.
     */
    fun positionAt(mode: WallpaperMode, shuffle: Boolean, items: List<WallpaperItem>, now: ZonedDateTime): Int?

    /** Position for the [sequenceIndex]-th unlock (0, 1, 2, …). */
    fun positionForUnlock(sequenceIndex: Long, count: Int, shuffle: Boolean): Int

    /** Epoch millis of the next change strictly after [now]; null for UNLOCK or an empty list. */
    fun nextChangeAt(mode: WallpaperMode, items: List<WallpaperItem>, now: ZonedDateTime): Long?

    /** Shuffled order for one cycle (see Shuffle below). */
    fun permutation(count: Int, cycle: Long): List<Int>
}
```

Every mode boils down to a **cycle** number and a **slot** inside the cycle (`0 until n`).
The position shown is `slot` when shuffle is off, and `permutation(n, cycle)[slot]` when
it's on.

| Mode | cycle | slot |
|---|---|---|
| HOURLY | `floorDiv(localHour, n)` | `floorMod(localHour, n)` where `localHour = (now.toEpochSecond() + now.offset.totalSeconds) / 3600`. Do **not** use `hourOfDay % n`: that jumps back to the start at midnight whenever 24 isn't divisible by n. |
| EQUAL_SPLIT | `now.toLocalDate().toEpochDay()` | Last start in `equalSplitStarts(n)` that is ≤ minute-of-day. |
| CUSTOM | (not used, no shuffle) | Last slot whose `customStartMinute` ≤ minute-of-day. If none (before the first start), **wrap to the last slot** (it started yesterday). |
| UNLOCK | `floorDiv(sequenceIndex, n)` | `floorMod(sequenceIndex, n)` |

**Next change:**
- HOURLY: `now.truncatedTo(HOURS).plusHours(1)`.
- EQUAL_SPLIT / CUSTOM: the next start minute strictly after now today, otherwise the
  first start tomorrow. Build it as `date.atTime(h, m).atZone(now.zone)`, so DST is
  handled by `java.time`.

**Shuffle:**
- `permutation(n, cycle)`: if `n < 3`, return `0 until n` (shuffle is pointless with
  1–2 photos, and this keeps the fix below safe).
- Otherwise: `(0 until n).shuffled(kotlin.random.Random(cycle * 31 + n))`. Including n
  in the seed means adding or removing a photo reshuffles.
- **No repeat across a cycle boundary:** let `prevLast = rawPermutation(n, cycle - 1).last()`.
  If `perm[0] == prevLast`, swap `perm[0]` and `perm[1]`. The swap never touches the
  last element (index n−1 ≥ 2), so using the *raw* previous permutation is consistent.
- Result: every photo shows exactly once per cycle, the order changes every cycle, and
  it's still a pure function of time, so it self-corrects.

### 4.7 Crop maths — `wallpaper/CropMath.kt`

A pure `object` with no Android imports. Rectangles are `data class NormRect(l, t, r, b)`
with values in 0..1.

```kotlin
object CropMath {
    /** Oriented size: swap raw w/h when exifOrientation is 5, 6, 7 or 8. */
    fun orientedSize(rawW: Int, rawH: Int, exifOrientation: Int): Pair<Int, Int>

    /** Largest rect with aspect screenW:screenH, centred in an oriented image of imgW x imgH. Default crop. */
    fun defaultCrop(imgW: Int, imgH: Int, screenW: Int, screenH: Int): NormRect

    /** Map an oriented-space rect to raw (as-stored) space for BitmapRegionDecoder. */
    fun orientedToRaw(rect: NormRect, exifOrientation: Int): NormRect

    /** Clockwise rotation in degrees to apply to a raw-space bitmap: 0, 90, 180, 270. */
    fun rotationDegrees(exifOrientation: Int): Int

    /** Largest power-of-two sample such that regionLongEdgePx / sample >= targetLongEdgePx (min 1). */
    fun sampleSize(regionLongEdgePx: Int, targetLongEdgePx: Int): Int

    // Crop-UI transform helpers, see §7.3
    fun minScale(frameW: Float, frameH: Float, previewW: Int, previewH: Int): Float
    fun clampOffset(offset: Float, frame: Float, scaledImage: Float): Float   // into [frame - scaledImage, 0]
    fun rectFromTransform(scale: Float, offsetX: Float, offsetY: Float,
                          frameW: Float, frameH: Float, previewW: Int, previewH: Int): NormRect
    fun transformFromRect(rect: NormRect, frameW: Float, frameH: Float,
                          previewW: Int, previewH: Int): Triple<Float, Float, Float> // scale, offsetX, offsetY
}
```

`orientedToRaw` formulas (oriented rect `l,t,r,b` → raw rect):

| EXIF orientation | Meaning | Raw rect |
|---|---|---|
| 1 (and 2*) | normal | `l, t, r, b` |
| 3 (and 4*) | 180° | `1-r, 1-b, 1-l, 1-t` |
| 6 (and 5*) | 90° clockwise | `t, 1-r, b, 1-l` |
| 8 (and 7*) | 270° clockwise | `1-b, l, 1-t, r` |

\*Mirrored orientations (2, 4, 5, 7) are rare. Treat them as their rotation-only
partner and ignore the mirror. Record one breadcrumb at import if one is seen.

`rotationDegrees`: 1→0, 3→180, 6→90, 8→270, with the same partners for 2/4/5/7.

Crop-UI formulas (preview bitmap `Pw × Ph`, upright; frame `Fw × Fh` px; image drawn at
`scale` with top-left at `(offsetX, offsetY)` relative to the frame, offsets ≤ 0):
- `minScale = max(Fw / Pw, Fh / Ph)`. Max scale = `minScale * 5`.
- `l = -offsetX / (scale * Pw)`, `t = -offsetY / (scale * Ph)`,
  `r = l + Fw / (scale * Pw)`, `b = t + Fh / (scale * Ph)`.
- Inverse: `scale = Fw / ((r - l) * Pw)`, `offsetX = -l * scale * Pw`, `offsetY = -t * scale * Ph`.

### 4.8 Tests for Task 1

- `WallpaperSlotCalculatorTest` (plain JUnit):
  - `equalSplitStarts(4)` = `[0, 360, 720, 1080]`; `(7)` = `[0, 205, 411, 617, 822, 1028, 1234]`;
    `(24)` = every 60; `(1)` = `[0]`.
  - EQUAL_SPLIT n = 4: 05:59 → 0, 06:00 → 1, 23:59 → 3.
  - CUSTOM slots `[480, 1200]`: 03:00 → position 1 (wrap), 08:00 → position 0.
  - HOURLY n = 5: going from 23:00 to 00:00 continues the sequence (+1 mod 5).
  - `nextChangeAt` across midnight, and across DST (`Europe/London`, 2026-03-29).
  - Shuffle: for n = 6 and 50 consecutive cycles, each permutation contains every position
    once, and `perm(c)[0] != perm(c-1).last()`. n = 2 → identity. Same input → same output.
  - UNLOCK and empty list → `positionAt` is null.
- `CropMathTest` (plain JUnit): `defaultCrop` for landscape and portrait images; an
  `orientedToRaw` round-trip for 1/3/6/8 using the four corner points; `sampleSize`
  boundaries; `rectFromTransform` ∘ `transformFromRect` = identity.
- `WallpaperRepositoryTest` (Robolectric, in-memory Room, `@Config(sdk = [36])` to match
  other tests): add up to 24, the 25th throws; remove renumbers to 0..n-1; moveUp at the top
  is a no-op; moveDown swaps photos **but not** `customStartMinute`; `setCustomStart` rejects
  a time equal to or outside its neighbours; reset writes the equal split.
- `WallpaperSettingsRepositoryTest`: use `PreferenceDataStoreFactory.create` with
  `TemporaryFolder` (AGENTS.md §7). Cover defaults, round-trips, and an invalid enum string
  falling back.
- `AppDatabaseMigrationTest` (Robolectric): create a version-3 database by hand with
  `SupportSQLiteOpenHelper`. Run the existing v3 schema SQL, which you can take from
  `MIGRATION_1_2` + `MIGRATION_2_3` plus the v1 tables Room generates; if that's
  impractical, ask the user. Insert a `downloads` row, open it with Room
  `.addMigrations(1_2, 2_3, 3_4)`, and assert the row survives and `wallpaper_items` exists.
  `exportSchema = false`, so `MigrationTestHelper` isn't available. Don't switch schema
  export on in this PR.

---

## 5. Task 2 — Importing, storing and deleting photos

### 5.1 `wallpaper/WallpaperImporter.kt`

```kotlin
class WallpaperImporter(
    private val context: Context,
    private val repo: WallpaperRepository,
    private val settings: WallpaperSettingsRepository,
    private val renderer: WallpaperRenderer,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    data class ImportResult(val addedIds: List<Long>, val failed: Int, val skippedOverLimit: Int)

    suspend fun import(uris: List<Uri>): ImportResult
    fun fileFor(item: WallpaperItem): File      // filesDir/wallpapers/<fileName>
    fun thumbFor(item: WallpaperItem): File     // filesDir/wallpapers/thumbs/<thumbFileName>
    suspend fun regenerateThumb(item: WallpaperItem): String   // returns the new thumb file name
    suspend fun deleteFiles(item: WallpaperItem)
    suspend fun sweepOrphans()                  // delete files in wallpapers/ and thumbs/ not referenced by any row
}
```

`import`: run on `ioDispatcher`, one URI at a time (never in parallel):
1. If `repo.remainingSlots() == 0`, count it in `skippedOverLimit` and continue.
2. Extension from `contentResolver.getType(uri)` via `MimeTypeMap`, falling back to `jpg`.
   Name = `UUID.randomUUID()`.
3. **Copy the original bytes unchanged (D5):** `contentResolver.openInputStream(uri)` →
   `copyTo` → `wallpapers/<uuid>.<ext>.tmp`, then `renameTo` `<uuid>.<ext>`. Never
   re-encode the original.
4. Raw size: `BitmapFactory.Options().apply { inJustDecodeBounds = true }` on the copied
   file. If width or height ≤ 0 → not an image → fail.
5. Orientation: `android.media.ExifInterface(file).getAttributeInt(TAG_ORIENTATION, ORIENTATION_NORMAL)`.
   Use the framework class; `androidx.exifinterface` is not in the catalog.
6. Default crop: `CropMath.defaultCrop(orientedW, orientedH, screenW, screenH)` using the
   stored screen size.
7. Thumbnail: `renderer.render(file, item, targetW = screenW / 4, targetH = screenH / 4)`
   → JPEG quality 85 → `thumbs/<uuid>.jpg` (tmp + rename).
8. `repo.add(...)` with `sizeBytes = file.length()`, and record the id in `addedIds`.
9. On any failure in steps 3–8: delete both partial files, `Sentry.captureException(e)`,
   `failed++`.

`deleteFiles`: delete the original and the thumbnail; log, but don't throw, if already gone.

`sweepOrphans`: list both folders and delete any file (including stray `.tmp`) whose name
isn't in `repo.getAll()`. Call it from `WallpaperViewModel.init`.

**Storage note for the PR:** originals are kept as-is, so 24 phone photos can use roughly
100–400 MB. The images section header shows the total (§8.2).

### 5.2 `wallpaper/WallpaperRenderer.kt`

Turns an original + crop into an upright bitmap of exactly `targetW × targetH`, using
bounded memory. The crop has the screen's aspect ratio, so no distortion. The importer
(thumbnails), the crop screen (preview) and the rotator (wallpaper) all use it.

```kotlin
class WallpaperRenderer {
    /** Renders [item]'s crop of [file] to exactly targetW x targetH. Caller must recycle the result. */
    fun render(file: File, item: WallpaperItem, targetW: Int, targetH: Int): Bitmap

    /** Upright preview of the WHOLE image, long edge <= maxLongEdge (for the crop screen). */
    fun renderFull(file: File, item: WallpaperItem, maxLongEdge: Int): Bitmap
}
```

`render` steps:
1. `raw = CropMath.orientedToRaw(crop, exifOrientation)`, converted to a pixel `Rect`
   using `rawWidthPx` / `rawHeightPx`. Clamp to bounds; width and height ≥ 1.
2. `sample = CropMath.sampleSize(max(rect.w, rect.h), max(targetW, targetH))`.
3. `BitmapRegionDecoder.newInstance(file.inputStream())!!.decodeRegion(rect, Options().apply { inSampleSize = sample })`.
   Recycle the decoder in `finally`. This decodes **only the crop region**, so memory stays
   under about 4× the screen area even for 50 MP photos.
4. Rotate with `Matrix().postRotate(rotationDegrees)` via `Bitmap.createBitmap(...)` if
   the rotation isn't 0. Recycle the un-rotated bitmap.
5. `Bitmap.createScaledBitmap(rotated, targetW, targetH, true)`. Recycle intermediates.

`renderFull` = `render` with crop `(0, 0, 1, 1)` and a target that keeps the oriented
aspect ratio, long edge = `maxLongEdge`.

Callers catch `Exception` **and** `OutOfMemoryError` around `render` → Sentry → skip.
Formats: JPEG, PNG, WebP and HEIF are supported by `BitmapRegionDecoder`. Other formats
fail at import step 7 and are counted in `failed`.

### 5.3 Backup rules (D3)

Add to `res/xml/backup_rules.xml` **and** to both the `<cloud-backup>` and
`<device-transfer>` sections of `res/xml/data_extraction_rules.xml`:

```xml
<!-- Wallpaper rotation (spec 27): nothing in this feature is backed up -->
<exclude domain="file" path="wallpapers/" />
<exclude domain="file" path="datastore/wallpaper_settings.preferences_pb" />
```

(The `wallpaper_items` table is inside `multi_tool_db`, which is already excluded.)

### 5.4 Tests for Task 2

- `WallpaperImporterTest` (Robolectric):
  - Write a small JPEG to a temp file, import via `Uri.fromFile` → 1 row, the original file
    is **byte-identical** to the source, and the thumbnail exists.
  - Invalid / non-image URI → `failed = 1`, no row, no stray files (no `.tmp` left).
  - With 24 existing rows, importing 2 → `skippedOverLimit = 2`.
  - `deleteFiles` removes both files. `sweepOrphans` deletes an unreferenced file and
    keeps referenced ones.
- `WallpaperRendererTest` (Robolectric): render a known image (left half red, right half
  blue) with crop `(0, 0, 0.5, 1)` → the output is all red and exactly the target size.
  If Robolectric's `BitmapRegionDecoder` can't do this in plain mode, use
  `@GraphicsMode(GraphicsMode.Mode.NATIVE)`. If it still can't, ask the user. Don't skip
  the test silently.
- A test asserting both XML files contain the two new excludes (parse the XML from
  `src/main/res/xml`, like `PlayComplianceTest` reads `PRIVACY.md`).

---

## 6. Task 3 — Applying and scheduling

### 6.1 `wallpaper/WallpaperApplier.kt`

```kotlin
/** Sets the system wallpaper. An interface so the rotator can be tested without WallpaperManager. */
interface WallpaperApplier { fun apply(bitmap: Bitmap, target: WallpaperTarget) }

class SystemWallpaperApplier(private val context: Context) : WallpaperApplier {
    override fun apply(bitmap: Bitmap, target: WallpaperTarget) {
        val flags = when (target) {
            WallpaperTarget.HOME -> WallpaperManager.FLAG_SYSTEM
            WallpaperTarget.LOCK -> WallpaperManager.FLAG_LOCK
            WallpaperTarget.BOTH -> WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK
        }
        WallpaperManager.getInstance(context).setBitmap(bitmap, null, true, flags)
    }
}
```

We pass an already cropped, rotated, screen-sized bitmap from `WallpaperRenderer`, never
the original. The system would otherwise ignore EXIF rotation and the user's crop.

Manifest: add `<uses-permission android:name="android.permission.SET_WALLPAPER" />`.
This is a normal permission: no runtime prompt and no Play declaration.

### 6.2 `wallpaper/WallpaperRotator.kt`

```kotlin
class WallpaperRotator(
    private val repo: WallpaperRepository,
    private val settings: WallpaperSettingsRepository,
    private val renderer: WallpaperRenderer,
    private val applier: WallpaperApplier,
    private val fileFor: (WallpaperItem) -> File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault
) {
    companion object { const val UNLOCK_MIN_GAP_MS = 15 * 60_000L }   // D8: fixed, not user-editable

    enum class Reason { WORKER, UNLOCK, SETTINGS_CHANGED, LIST_CHANGED, CROP_CHANGED, APPLY_NOW, BOOT, TIME_CHANGED }

    /** Time modes: apply the photo that should be showing now. No-op in UNLOCK mode. */
    suspend fun applyForNow(reason: Reason, force: Boolean = false)

    /** On ACTION_USER_PRESENT. UNLOCK mode: maybe advance. Time modes: applyForNow (self-heal). */
    suspend fun onUnlock()

    /** "Apply now" button / crop or list change in UNLOCK mode: re-apply the current unlock photo. */
    suspend fun reapplyCurrent(reason: Reason)
}
```

`applyForNow(reason, force)`:
1. Read settings. If `!enabled`, the list is empty, or the screen size is 0 → return.
2. `pos = WallpaperSlotCalculator.positionAt(mode, shuffle, items, now)`. If null → return.
3. If `!force && items[pos].id == lastAppliedId` → return. This makes the call cheap and
   safe to repeat.
4. `applyItem(items[pos], reason)`.

`onUnlock()` in UNLOCK mode:
1. Disabled or empty → return.
2. If `now - lastAppliedAt < UNLOCK_MIN_GAP_MS` → return (D8).
3. `seq = unlockCount + 1`; `pos = positionForUnlock(seq, n, shuffle)`.
4. If `applyItem` succeeds → save `UNLOCK_COUNT = seq`.

`reapplyCurrent`: in UNLOCK mode, re-apply `positionForUnlock(max(unlockCount, 0), n, shuffle)`
with the gap ignored. In other modes, call `applyForNow(reason, force = true)`.

`applyItem(item, reason)`: returns `Boolean`.
- If `fileFor(item)` doesn't exist → warning breadcrumb + `Sentry.captureMessage` → return
  false. Don't delete the row; the UI shows it as broken.
- `bitmap = renderer.render(file, item, screenW, screenH)`, then `applier.apply(bitmap, target)`,
  then `bitmap.recycle()`.
  All inside `try { } catch (e: Exception) { Sentry.captureException(e) } catch (e: OutOfMemoryError) { Sentry.captureException(e) }`.
- On success: save `LAST_APPLIED_ID` and `LAST_APPLIED_AT`, and record a breadcrumb
  (`mode, shuffle, reason, position, count`). Return true.

Wrap every public function in one shared `Mutex`, so an unlock and a worker run never
apply at the same time.

### 6.3 `wallpaper/WallpaperRotationWorker.kt`

`CoroutineWorker`. `doWork()`:
1. Build the repos from `(applicationContext as MultiToolApp).database` and
   `applicationContext.wallpaperDataStore`.
2. `rotator.applyForNow(Reason.WORKER)`.
3. `WallpaperScheduler.scheduleNext(applicationContext)`.
4. Return `Result.success()`. Wrap everything in try/catch → Sentry → `Result.success()`.
   Never return retry: the next scheduled run corrects things anyway.

### 6.4 `wallpaper/WallpaperScheduler.kt`

```kotlin
object WallpaperScheduler {
    const val WORK_NAME = "wallpaper_rotation"

    /** After any settings, list or crop change, boot, or time/timezone change: cancel the chain and run now. */
    fun sync(context: Context)

    /** Called by the worker at the end of each run to enqueue the run at the next boundary. */
    suspend fun scheduleNext(context: Context)

    fun cancel(context: Context)
}
```

- `sync`: enqueue a `OneTimeWorkRequest<WallpaperRotationWorker>` with **no delay** using
  `ExistingWorkPolicy.REPLACE`.
- `scheduleNext`: if disabled, `UNLOCK` or empty → do nothing. Otherwise
  `delay = nextChangeAt - now + 5_000` (5 s grace so we land after the boundary) and
  enqueue with `ExistingWorkPolicy.APPEND_OR_REPLACE`.
  **Why not REPLACE here:** the worker calls this while it is itself the running
  `WORK_NAME` job, and REPLACE would cancel the running worker.
- `cancel`: `cancelUniqueWork(WORK_NAME)`.
- No constraints: the work is tiny and should run on time.

### 6.5 Triggers

| Trigger | Where | Action |
|---|---|---|
| Boot | `service/BootReceiver.kt` | `WallpaperScheduler.sync(context)` |
| Time / timezone change | New `wallpaper/WallpaperTimeChangeReceiver.kt`, manifest-registered, `exported=false`, actions `android.intent.action.TIME_SET`, `android.intent.action.TIMEZONE_CHANGED` (both are allowed in the manifest despite the implicit-broadcast limits) | `WallpaperScheduler.sync(context)` |
| Settings / list / crop change | ViewModels (Task 5) | Time modes: `WallpaperScheduler.sync(context)`. UNLOCK: `rotator.reapplyCurrent(...)` only for crop or list changes. |
| Unlock | `FileMonitorService.unlockReceiver` (Task 4) | `rotator.onUnlock()` |

### 6.6 Tests for Task 3

- `WallpaperRotatorTest` (Robolectric + `runTest`; a fake applier that records calls and
  can throw; a fake renderer returning a 1×1 bitmap):
  - Disabled → no apply. Empty list → no apply. Screen size 0 → no apply.
  - EQUAL_SPLIT at 07:00 with 4 items → applies position 1; a second call → no apply
    (same id); `force = true` → applies.
  - UNLOCK, 3 unlocks 20 minutes apart over 2 items → positions 0, 1, 0.
  - UNLOCK, a second unlock 1 minute later → no apply (15-minute gap).
  - The applier throws, or the renderer throws `OutOfMemoryError` → no crash, and
    `LAST_APPLIED_ID` / `UNLOCK_COUNT` are unchanged.
  - Missing file → no crash, no apply.
- `WallpaperSchedulerTest`: copy the WorkManager setup from `NotificationDigestSchedulerTest`.
  `sync` enqueues `WORK_NAME`. `scheduleNext` in UNLOCK or disabled → nothing enqueued.
  EQUAL_SPLIT → initial delay matches the calculator + 5 s.
- `BootReceiverTest`: extend it to assert the wallpaper work is enqueued.

---

## 7. Task 4 — Unlock hook and service start (D2)

1. New `service/MonitorServiceGate.kt`:
   ```kotlin
   /** Whether FileMonitorService must run: File Cleanup, or wallpaper rotation in UNLOCK mode (spec 27, D2). */
   fun shouldRunMonitorService(fileCleanup: Boolean, wallpaper: WallpaperSettings): Boolean =
       fileCleanup || (wallpaper.enabled && wallpaper.mode == WallpaperMode.UNLOCK)
   ```
   Plus `fun startMonitorService(context: Context)`, which moves the existing
   start-foreground-service code out of `MainActivity` unchanged (including its
   try/catch → Sentry).
2. Use it in `MainActivity` (which currently checks only `moduleFileCleanup`) and in
   `BootReceiver` (which currently always starts the service: keep that behaviour if
   File Cleanup is on, otherwise apply the gate).
3. `WallpaperViewModel`: when the user enables rotation or switches to UNLOCK mode, call
   `startMonitorService` if the gate is true.
4. In `FileMonitorService`:
   - Build a `WallpaperRotator` in `onCreate()`.
   - In `unlockReceiver`, when `type == UnlockType.USER_PRESENT`, also call
     `rotator.onUnlock()` inside the existing `coroutineScope.launch`, in its own
     try/catch → Sentry. Leave the existing unlock and timeline recording unchanged.
5. Don't stop the service when wallpaper UNLOCK mode is turned off. The current code
   never stops it either, so behaviour stays the same. Note this in the PR.
6. Tests: `MonitorServiceGateTest` covering the gate truth table.

---

## 8. Task 5 — UI

### 8.1 `ui/screens/WallpaperViewModel.kt`

`ViewModelProvider.Factory` pattern like `UsageViewModel`. Exposes, all with
`SharingStarted.WhileSubscribed(5000)`:
- `items: StateFlow<List<WallpaperItemUi>>`, list order always by position (D7), where
  ```kotlin
  data class WallpaperItemUi(
      val item: WallpaperItem,
      val thumbFile: File,
      val fileMissing: Boolean,
      val isShowingNow: Boolean,
      val scheduleLabel: String     // see §8.2 "Schedule label"
  )
  ```
- `settings: StateFlow<WallpaperSettings>`, `remainingSlots: StateFlow<Int>`,
  `totalSizeBytes: StateFlow<Long>`.
- `events: SharedFlow<UiEvent>` for snackbars and navigation, e.g.
  `NavigateToCrop(ids: List<Long>)`.

`isShowingNow` and `scheduleLabel` depend on the clock. Recompute them when items or
settings change, and with a ticker that fires **only at `nextChangeAt`**, never every
second. Use an injectable `clock`.

`init`: `importer.sweepOrphans()`.

Actions, each launched in `viewModelScope` and ending with the trigger from §6.5:
- `onImagesPicked(uris)` → `importer.import`, then a snackbar ("Added 3 · 1 failed · 2 over
  the 24 limit"), then in CUSTOM D6 + snackbar, then `NavigateToCrop(addedIds)` if any
  were added.
- `remove(item)` → `repo.remove` **then** `importer.deleteFiles(item)` (D4), then D6 in CUSTOM.
- `moveUp(id)`, `moveDown(id)`.
- `setEnabled(b)`, `setMode(m)`, `setTarget(t)`, `setShuffle(b)`; `setEnabled(false)`
  also calls `WallpaperScheduler.cancel`.
- `setMode(CUSTOM)`: if `!repo.customTimesValid()` → `resetCustomToEqualSplit()`.
  Otherwise keep the saved times, so a user returning to CUSTOM keeps their edits.
- `setCustomStart(id, minute)`: if it returns false → error snackbar "Must be after
  HH:MM and before HH:MM".
- `resetCustomToEqualSplit()`, `applyNow()` (→ `rotator.reapplyCurrent(APPLY_NOW)`),
  `editCrop(id)` (→ `NavigateToCrop(listOf(id))`).
- `onScreenSizeMeasured(w, h)` → store (§4.5).

### 8.2 `ui/screens/WallpaperScreen.kt`

Layout (M3, theme tokens only, no hard-coded colours, respect insets):

1. `TopAppBar` "Wallpaper rotation" with a back arrow.
2. An enable `Switch` row (use `SettingRow`). Disabled with the hint "Add at least one
   photo" while the list is empty.
3. **Mode** section: a radio list of the 4 modes, one line of explanation each, e.g.
   EQUAL_SPLIT "Every 6 h with 4 photos", UNLOCK "On unlock, at most every 15 min".
4. **Shuffle** `Switch` row: visible only for UNLOCK, HOURLY and EQUAL_SPLIT.
5. **Apply to** section: segmented button Home / Lock / Both.
6. **Photos (n/24 · 312 MB)** section:
   - An "Add photos" button, disabled when `remainingSlots == 0`.
   - A `LazyColumn` of rows, in position order in every mode:
     - Thumbnail (56 × 56 dp, rounded), loaded from `thumbFile` with
       `BitmapFactory.decodeFile` on `Dispatchers.IO` via `produceState`. Key it on
       `thumbFileName` so a re-crop refreshes it. **Don't add Coil or Glide.**
     - Line 1: "Photo #k". A "Now showing" `AssistChip` when `isShowingNow`.
     - Line 2: `scheduleLabel`.
     - Buttons: move up, move down, crop, remove. Remove asks for confirmation with the
       existing `ui/components/ConfirmDialog.kt` ("The photo copy will be deleted from
       the app").
     - CUSTOM only: line 2 is a clickable time chip that opens the M3 `TimePicker`
       inside an `AlertDialog`.
     - `fileMissing`: a broken-image icon, label "File missing, remove and re-add", and
       the crop button hidden.
   - CUSTOM only: a "Reset times to equal split" text button.
   - Empty state: the existing `ui/components/EmptyState.kt`.
7. An "Apply now" button.
8. Every icon button gets a meaningful `contentDescription`, e.g. "Move photo 3 up",
   "Crop photo 3", "Remove photo 3".
9. On first composition, measure the screen size and call `onScreenSizeMeasured` (§4.5).

**Schedule label (X3).** It shows when the photo is on, using the device's 12/24 h
format (`DateFormat.is24HourFormat`):

| Mode | Shuffle off | Shuffle on |
|---|---|---|
| UNLOCK | "Next on unlock" for the next photo in order, otherwise "#k in order" | "Shuffled on unlock" |
| HOURLY | "Next at 14:00" (the next hour at which this position shows) | "Next at 14:00" (computed through the permutation) |
| EQUAL_SPLIT | "06:00 – 12:00" | "Next at 18:00" |
| CUSTOM | "08:00 – 20:00" (its slot start to the next slot start; the last slot ends at the first slot's start) | — |

"Next at" = walk forward from now with `nextChangeAt` (at most `2 * n + 2` steps) until
`positionAt` equals this row's position. For UNLOCK with shuffle, use
`positionForUnlock(unlockCount + 1, n, true)` to mark the next photo as "Next on unlock".

**Picker:** `rememberLauncherForActivityResult` with:
- `ActivityResultContracts.PickMultipleVisualMedia(maxItems = remaining)` when
  `remaining >= 2`;
- `ActivityResultContracts.PickVisualMedia()` when `remaining == 1`.
  `PickMultipleVisualMedia` throws if `maxItems < 2`.
- Request `PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)`.
- The photo picker needs no storage permission. Don't request one.

**Previews:** light and dark `@Preview` (`uiMode = UI_MODE_NIGHT_YES`) for: the empty
state, a list in EQUAL_SPLIT with shuffle off, a list in CUSTOM, and a missing-file row.
Follow `StrictModeScreen.kt`. Previews take plain data, not ViewModels, so split the
screen into `WallpaperScreen(viewModel)` and a stateless `WallpaperContent(state, callbacks)`.

### 8.3 Crop journey — `ui/screens/WallpaperCropScreen.kt` + `WallpaperCropViewModel.kt`

Route: `wallpaper_crop/{ids}`, where `ids` is comma-separated photo ids. It's used both
after import (all new ids) and for "Crop" on a single row (one id).

**ViewModel:** holds `ids`, `index`, the current item, a preview bitmap from
`renderer.renderFull(file, item, maxLongEdge = 1600)` decoded on IO (recycle the previous
one when moving on and in `onCleared`), and the screen size from settings.

Actions:
- `save(rect)`: `repo.setCrop(...)` with a new thumbnail from `importer.regenerateThumb`
  (delete the old thumbnail file), then advance.
- `skip()`: keep the stored crop (the default centre crop from import), then advance.
- `back()`: previous photo.
- After the last photo, or when the user leaves the journey: run the §6.5 trigger once
  (`CROP_CHANGED`) and pop back.

**Screen:**
- `TopAppBar`: "Crop photo 2 of 5", close (X) = leave the journey. Photos not yet visited
  keep their default crop, which is valid, so nothing is lost.
- The crop area is a `Canvas` with `Modifier.aspectRatio(screenW / screenH.toFloat())`,
  `fillMaxHeight` or `fillMaxWidth` (whichever fits), `clipToBounds`. **The canvas is the
  wallpaper frame**: what it shows is exactly what will be set. Draw a thin outline with
  `MaterialTheme.colorScheme.outline`.
- Draw the preview with `drawImage(image, dstOffset = IntOffset(offsetX, offsetY), dstSize = IntSize(scale * Pw, scale * Ph))`.
- Gestures: `Modifier.pointerInput { detectTransformGestures { centroid, pan, zoom, _ -> ... } }`.
  - New scale = `(scale * zoom).coerceIn(minScale, minScale * 5)`. Zoom around the
    centroid: `offset = centroid - (centroid - offset) * (newScale / scale)`.
  - Then add `pan`, and clamp both offsets with `CropMath.clampOffset`.
- Initial transform: `CropMath.transformFromRect(storedCrop, …)`.
- Buttons: "Reset" (back to `defaultCrop`), "Skip", and "Next" (or "Done" on the last photo).
- Don't record a breadcrumb per gesture. Only record journey start (`count`) and finish
  (`saved, skipped`).
- Light and dark `@Preview` of a stateless `WallpaperCropContent`, using a solid-colour
  `ImageBitmap`.

### 8.4 Navigation

- `ui/navigation/BottomNavScaffold.kt`: add `composable("wallpaper")` and
  `composable("wallpaper_crop/{ids}")`.
- `ui/screens/AppSettingsScreen.kt`: add `onNavigateToWallpaper: (() -> Unit)? = null` to
  both composables that take `onNavigateToVideoDownloader`, and add a section next to
  "Video Downloader":
  `SectionHeader("Wallpaper")` + `SettingRow(title = "Wallpaper rotation", subtitle = "Rotate your own photos as wallpaper", leadingIcon = Icons.Default.Wallpaper, onClick = ...)`.
  If `Icons.Default.Wallpaper` isn't available from the icon artifacts already in the
  catalog, use `Icons.Default.Image`.
- Navigation breadcrumbs are already recorded centrally in `AppNavigation.kt`.

### 8.5 Tests for Task 5

- `WallpaperViewModelTest` (copy the structure of `UsageViewModelTest`):
  - Switching to CUSTOM prefills; switching again keeps the edits.
  - An invalid custom time is rejected with an error event.
  - Removing in CUSTOM triggers D6; removing deletes the files.
  - Import emits `NavigateToCrop` with the new ids.
  - `scheduleLabel` for EQUAL_SPLIT with 4 items at 07:00: row 1 = "06:00 – 12:00" and
    `isShowingNow`.
- `WallpaperCropViewModelTest`: `save` stores the rect and replaces the thumbnail; `skip`
  keeps the crop; finishing triggers a sync once.
- There are no Roborazzi tests in the repo yet. **Don't** introduce them in this feature
  unless the user asks.

---

## 9. Task 6 — Observability, docs, privacy

1. `util/Breadcrumbs.kt`: add `const val CAT_WALLPAPER = "wallpaper"`, and add it to the
   category list in `AGENTS.md` §2 with "(photo import/removal, crop journey, rotation
   apply, schedule changes)".
   - Record a breadcrumb only for: import start and end, removal, crop journey start and
     finish, mode/target/shuffle/enabled changes, each applied wallpaper, scheduler sync,
     missing file, render or apply failure, and a mirrored EXIF orientation seen.
   - **Never** record per gesture, per frame or per thumbnail.
   - **Never** record URIs, paths, original file names or EXIF data other than the
     orientation number.
2. `docs/PRIVACY.md`: add that selected wallpaper photos are copied unchanged into the
   app's private storage, never uploaded, deleted when removed from the list or on
   uninstall, and excluded from backups. Keep the strings `PlayComplianceTest` looks for.
3. Update this file's `> **Status:**` and its row in `implementation-specs/README.md` as
   work progresses.

---

## 10. Acceptance criteria

- [ ] Picking 1–24 photos in one go works; adding later respects the 24 cap; the picker
      never allows more than the remaining slots.
- [ ] Each stored original is byte-identical to the picked file.
- [ ] Deleting or editing the source photo in Gallery doesn't affect rotation.
- [ ] Removing a photo deletes its original and thumbnail from `filesDir/wallpapers`.
- [ ] Newly picked photos go through the crop journey; "Crop" on a row re-opens it;
      the wallpaper matches the crop on both home and lock screens.
- [ ] Portrait phone photos with EXIF rotation appear upright.
- [ ] Reorder changes the rotation order in every mode; in CUSTOM, slot times stay put.
- [ ] EQUAL_SPLIT with 4 photos changes at about 00:00 / 06:00 / 12:00 / 18:00. Delays
      from Doze are acceptable; the correct photo shows by the next run or unlock.
- [ ] CUSTOM is prefilled from EQUAL_SPLIT the first time; edits persist; reset works.
- [ ] UNLOCK cycles 0 → 1 → … → n−1 → 0, never faster than once per 15 minutes.
- [ ] Shuffle: every photo appears once per cycle, no immediate repeat across cycles; the
      toggle is hidden in CUSTOM.
- [ ] Each row shows its schedule label and the "Now showing" chip is correct.
- [ ] Rotation survives reboot and a timezone change.
- [ ] Upgrading from DB version 3 keeps all existing data.
- [ ] No crash with a missing file, an empty list with rotation enabled, or a huge (50 MP) photo.
- [ ] Nothing from this feature appears in a backup (§5.3).
- [ ] Light and dark previews exist; all icon buttons have content descriptions.
- [ ] `./gradlew testDebugUnitTest` passes; `./gradlew lint` has no new errors.
- [ ] No new dependencies; `app/gradle.lockfile` unchanged.

### Manual test checklist (real device)

1. Add 4 photos, including one portrait camera photo and one HEIC → crop each → EQUAL_SPLIT
   → "Apply now" → the wallpaper matches the crop and the current slot, upright.
2. Move the device clock forward 6 h → the wallpaper advances; the "Now showing" chip moves.
3. UNLOCK mode with File Cleanup **off** → the service starts → unlock → change; unlock again
   within 15 min → no change.
4. Delete the source photos in Gallery → rotation still works.
5. Remove a photo → check with `adb shell run-as com.msahil432.multitool ls files/wallpapers`
   that its file is gone.
6. Reboot → the schedule continues.
7. Check the home and lock screens for each target setting.
8. `adb shell bmgr backupnow com.msahil432.multitool`, then confirm no `wallpapers/` files are
   in the backup (or inspect with `adb shell bmgr list sets`).

---

## 11. Suggested PR split

| PR | Tasks | Notes |
|---|---|---|
| 1 | Task 1 | DB migration + pure maths: the riskiest change, reviewed alone. |
| 2 | Task 2 | Import, renderer, storage, deletion, backup rules. |
| 3 | Task 3 | Applier, rotator, worker, scheduler, receivers, manifest permission. |
| 4 | Task 4 | Unlock hook + service start gate (D2). |
| 5 | Task 5 (§8.1, 8.2, 8.4) + Task 6 | Main screen, navigation, docs. |
| 6 | Task 5 (§8.3) | Crop journey. Until this PR lands, photos use the default centre crop, which works. |

Each PR must include its tests and end with a proposed commit message (AGENTS.md rule 10).
