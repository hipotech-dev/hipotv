package com.hipotv.player

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "videos")
data class Video(
    @PrimaryKey val id: String,
    val name: String,
    val uri: String,
    val volume: String,
    val folder: String,
    val size: Long,
    val duration: Long,
    val dateAdded: Long,
    val position: Long = 0,
    val lastPlayed: Long = 0,
    val watched: Boolean = false,
    val favorite: Boolean = false,
    val available: Boolean = true,
    /** See [Validation]. Defaults make rows from before 0.6.0 read as UNVERIFIED. */
    @ColumnInfo(defaultValue = "0") val validation: Int = 0,
    @ColumnInfo(defaultValue = "''") val mime: String = "",
    @ColumnInfo(defaultValue = "''") val container: String = "",
    @ColumnInfo(defaultValue = "''") val videoCodec: String = "",
    @ColumnInfo(defaultValue = "0") val width: Int = 0,
    @ColumnInfo(defaultValue = "0") val height: Int = 0,
    @ColumnInfo(defaultValue = "0") val verifiedAt: Long = 0,
    /** File modification time seen when last verified; a change triggers reverification. */
    @ColumnInfo(defaultValue = "0") val modifiedAt: Long = 0,
) {
    fun status() = Validation.of(validation)

    /** False only when the library knows the file is audio. This app's library holds video, so anything unknown counts as having a picture. */
    val hasPicture: Boolean get() = !mime.startsWith("audio")
}

@Entity(tableName = "playlists")
data class Playlist(@PrimaryKey(autoGenerate = true) val id: Long = 0, val name: String)

/** A video can be in many playlists; the file itself is never duplicated. */
@Entity(
    tableName = "playlist_videos",
    primaryKeys = ["playlistId", "videoId"],
    // The primary key starts with playlistId, so lookups by video alone (rename, delete, relink) scanned the table.
    indices = [Index("videoId")],
)
data class PlaylistVideo(val playlistId: Long, val videoId: String, val position: Int)

/**
 * The one saved playback position: which video, where in it, and which slot of the saved queue it was.
 * Always id 1. Written every few seconds, so it is tiny; the queue itself is in [QueueEntry] and is rewritten
 * only when the queue changes.
 */
@Entity(tableName = "playback_state")
data class PlaybackStateRow(
    @PrimaryKey val id: Int = 1,
    val mediaId: String,
    val queueIndex: Int,
    val positionMs: Long,
    val updatedAt: Long,
)

/** One slot of the saved queue, in play order. */
@Entity(tableName = "queue_entries")
data class QueueEntry(@PrimaryKey val slot: Int, val videoId: String)

/** Rows per `IN (...)` query. Older SQLite builds allow only 999 variables in one statement. */
internal const val SQL_CHUNK = 500

@Dao
interface VideoDao {
    @Query("SELECT * FROM playlists ORDER BY name COLLATE NOCASE")
    fun observePlaylists(): Flow<List<Playlist>>

    @Query("SELECT * FROM playlist_videos ORDER BY playlistId, position")
    fun observeEntries(): Flow<List<PlaylistVideo>>

    @Insert
    suspend fun insertPlaylist(playlist: Playlist): Long

    @Query("UPDATE playlists SET name = :name WHERE id = :id")
    suspend fun renamePlaylist(id: Long, name: String)

    @Query("DELETE FROM playlists WHERE id = :id")
    suspend fun deletePlaylistRow(id: Long)

    @Query("DELETE FROM playlist_videos WHERE playlistId = :id")
    suspend fun clearPlaylist(id: Long)

    @Transaction
    suspend fun deletePlaylist(id: Long) {
        clearPlaylist(id)
        deletePlaylistRow(id)
    }

    @Query("SELECT COALESCE(MAX(position), -1) + 1 FROM playlist_videos WHERE playlistId = :id")
    suspend fun nextPosition(id: Long): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertEntry(entry: PlaylistVideo)

    @Transaction
    suspend fun addToPlaylist(playlistId: Long, videoId: String) {
        insertEntry(PlaylistVideo(playlistId, videoId, nextPosition(playlistId)))
    }

    @Query("DELETE FROM playlist_videos WHERE playlistId = :playlistId AND videoId = :videoId")
    suspend fun removeFromPlaylist(playlistId: Long, videoId: String)

    @Upsert
    suspend fun upsertEntries(entries: List<PlaylistVideo>)

    @Query("DELETE FROM videos WHERE id = :id")
    suspend fun deleteVideoRow(id: String)

    @Query("DELETE FROM playlist_videos WHERE videoId = :id")
    suspend fun deleteEntriesFor(id: String)

    /** Used only after the user has deleted the file itself. */
    @Transaction
    suspend fun removeVideo(id: String) {
        deleteEntriesFor(id)
        deleteVideoRow(id)
    }

    @Query("UPDATE OR REPLACE playlist_videos SET videoId = :newId WHERE videoId = :oldId")
    suspend fun moveEntries(oldId: String, newId: String)

    /** After a rename: history, favorite and playlist membership follow the file. */
    @Transaction
    suspend fun replaceVideo(oldId: String, renamed: Video) {
        upsert(listOf(renamed))
        if (renamed.id != oldId) {
            moveEntries(oldId, renamed.id)
            deleteVideoRow(oldId)
        }
    }

    @Query("SELECT * FROM videos ORDER BY name COLLATE NOCASE")
    fun observe(): Flow<List<Video>>

    @Query("SELECT * FROM videos")
    suspend fun all(): List<Video>

    @Query("SELECT * FROM videos WHERE id = :id")
    suspend fun get(id: String): Video?

    @Upsert
    suspend fun upsert(videos: List<Video>)

    @Query("UPDATE videos SET available = 0 WHERE id IN (:ids)")
    suspend fun markUnavailable(ids: List<String>)

    @Query("UPDATE videos SET favorite = NOT favorite WHERE id = :id")
    suspend fun toggleFavorite(id: String)

    @Query("UPDATE videos SET position = :position, watched = :watched, lastPlayed = :now WHERE id = :id")
    suspend fun saveProgress(id: String, position: Long, watched: Boolean, now: Long)

    /** Folder scans cannot read durations, so the player fills them in. */
    @Query("UPDATE videos SET duration = :duration WHERE id = :id AND duration = 0")
    suspend fun fillDuration(id: String, duration: Long)

    @Query("SELECT * FROM videos WHERE id IN (:ids)")
    suspend fun getAll(ids: List<String>): List<Video>

    /**
     * The video at [exactId] and everything below it, for file operations on one file or folder. LIKE ignores
     * case for ASCII, so this can return a few extra rows; callers check the exact path themselves.
     * [likePattern] must come from [Rules.likeEscape] plus a trailing `/%`.
     */
    @Query("SELECT * FROM videos WHERE id = :exactId OR id LIKE :likePattern ESCAPE '\\'")
    suspend fun underPath(exactId: String, likePattern: String): List<Video>

    /** Like [getAll] for any number of ids: a play queue can hold the whole library. Read in one transaction. */
    @Transaction
    suspend fun getMany(ids: List<String>): List<Video> = ids.chunked(SQL_CHUNK).flatMap { getAll(it) }

    /**
     * A file that was renamed or moved has a new id. This carries the user's data over from the old row to the
     * new one, moves its playlist entries and removes the old row, all in one transaction. Nothing happens if
     * either row is missing, so a stale call cannot lose data.
     */
    @Transaction
    suspend fun relinkVideo(oldId: String, newId: String) {
        if (oldId == newId) return
        val old = get(oldId) ?: return
        val new = get(newId) ?: return
        val duration = if (new.duration > 0) new.duration else old.duration
        upsert(
            listOf(
                new.copy(
                    dateAdded = old.dateAdded,
                    // Same rule as a rescan: a position at or past the end starts from the beginning.
                    position = if (duration > 0 && old.position >= duration) 0 else old.position,
                    lastPlayed = old.lastPlayed,
                    watched = old.watched,
                    favorite = old.favorite,
                    duration = duration,
                ),
            ),
        )
        moveEntries(oldId, newId)
        deleteVideoRow(oldId)
    }

    /**
     * Writes scan results. User data (history, favorites) is re-read inside the transaction so a
     * favorite toggled during a long scan is not overwritten. Records are never deleted.
     */
    @Transaction
    suspend fun applyScanned(found: List<Video>) {
        val fresh = getMany(found.map { it.id }).associateBy { it.id }
        upsert(found.map { v ->
            val o = fresh[v.id] ?: return@map v
            v.copy(
                duration = if (v.duration > 0) v.duration else o.duration,
                dateAdded = o.dateAdded,
                position = if (v.duration > 0 && o.position >= v.duration) 0 else o.position,
                lastPlayed = o.lastPlayed,
                watched = o.watched,
                favorite = o.favorite,
            )
        })
    }
}

@Dao
interface PlaybackDao {
    @Query("SELECT * FROM playback_state WHERE id = 1")
    suspend fun state(): PlaybackStateRow?

    @Upsert
    suspend fun upsertState(row: PlaybackStateRow)

    @Query("SELECT videoId FROM queue_entries ORDER BY slot")
    suspend fun queueIds(): List<String>

    @Query("DELETE FROM queue_entries")
    suspend fun clearQueue()

    @Query("DELETE FROM playback_state")
    suspend fun clearState()

    @Insert
    suspend fun insertQueue(entries: List<QueueEntry>)

    /** All or nothing: a crash in the middle leaves the previous queue, never half of a new one. */
    @Transaction
    suspend fun replaceQueue(ids: List<String>) {
        clearQueue()
        insertQueue(ids.mapIndexed { slot, id -> QueueEntry(slot, id) })
    }

    /** Explicit Exit: nothing about the last session may survive. */
    @Transaction
    suspend fun forget() {
        clearQueue()
        clearState()
    }

    /** The saved queue, or null when nothing consistent is saved. */
    @Transaction
    suspend fun savedQueue(): SavedQueue? {
        val row = state() ?: return null
        return QueueAssembly.assemble(queueIds(), row.mediaId, row.queueIndex, row.positionMs)
    }
}

/** Connects the scan engine to the database. */
class RoomLibrarySink(private val dao: VideoDao) : LibrarySink {
    override suspend fun apply(batch: List<Video>) = dao.applyScanned(batch)
    override suspend fun relink(oldId: String, newId: String) = dao.relinkVideo(oldId, newId)
    override suspend fun markMissing(ids: List<String>) {
        ids.chunked(500).forEach { dao.markUnavailable(it) }
    }
}

/** Version 2 adds custom playlists. Existing videos, history and favorites are untouched. */
internal val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `playlists` " +
                "(`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL)",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `playlist_videos` (`playlistId` INTEGER NOT NULL, " +
                "`videoId` TEXT NOT NULL, `position` INTEGER NOT NULL, PRIMARY KEY(`playlistId`, `videoId`))",
        )
    }
}

/**
 * Version 3 adds media verification columns. Additive only: no table is rebuilt and no row is
 * touched, so history, favorites, playlists and resume positions survive. Old rows read as
 * UNVERIFIED and are verified by the next scan.
 */
internal val MIGRATION_2_3_SQL = listOf(
    "ALTER TABLE `videos` ADD COLUMN `validation` INTEGER NOT NULL DEFAULT 0",
    "ALTER TABLE `videos` ADD COLUMN `mime` TEXT NOT NULL DEFAULT ''",
    "ALTER TABLE `videos` ADD COLUMN `container` TEXT NOT NULL DEFAULT ''",
    "ALTER TABLE `videos` ADD COLUMN `videoCodec` TEXT NOT NULL DEFAULT ''",
    "ALTER TABLE `videos` ADD COLUMN `width` INTEGER NOT NULL DEFAULT 0",
    "ALTER TABLE `videos` ADD COLUMN `height` INTEGER NOT NULL DEFAULT 0",
    "ALTER TABLE `videos` ADD COLUMN `verifiedAt` INTEGER NOT NULL DEFAULT 0",
    "ALTER TABLE `videos` ADD COLUMN `modifiedAt` INTEGER NOT NULL DEFAULT 0",
)

internal val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        MIGRATION_2_3_SQL.forEach { db.execSQL(it) }
    }
}

/**
 * Version 4 adds an index on playlist_videos.videoId. Additive only: no table is rebuilt, no row is read
 * or changed. The name is the one Room derives from the entity, so schema validation matches a fresh install.
 */
internal val MIGRATION_3_4_SQL = listOf(
    "CREATE INDEX IF NOT EXISTS `index_playlist_videos_videoId` ON `playlist_videos` (`videoId`)",
)

internal val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        MIGRATION_3_4_SQL.forEach { db.execSQL(it) }
    }
}

/**
 * Version 5 adds the saved playback queue and position (they used to live in a SharedPreferences file that is read
 * on the main thread at start-up). Additive only: two new tables, no existing table or row is touched. The column
 * types and the lack of defaults match the entities, which is what Room checks after migrating.
 */
internal val MIGRATION_4_5_SQL = listOf(
    "CREATE TABLE IF NOT EXISTS `playback_state` (`id` INTEGER NOT NULL, `mediaId` TEXT NOT NULL, " +
        "`queueIndex` INTEGER NOT NULL, `positionMs` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))",
    "CREATE TABLE IF NOT EXISTS `queue_entries` (`slot` INTEGER NOT NULL, `videoId` TEXT NOT NULL, PRIMARY KEY(`slot`))",
)

internal val MIGRATION_4_5 = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        MIGRATION_4_5_SQL.forEach { db.execSQL(it) }
    }
}

/** Every supported upgrade step, in one place so the app and the migration tests use the same list. */
internal val ALL_MIGRATIONS = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)

/** The schema of every version is exported to app/schemas (see the ksp block in app/build.gradle.kts). */
@Database(
    entities = [Video::class, Playlist::class, PlaylistVideo::class, PlaybackStateRow::class, QueueEntry::class],
    version = 5,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun videos(): VideoDao
    abstract fun playback(): PlaybackDao

    companion object {
        fun create(context: Context) =
            Room.databaseBuilder(context, AppDatabase::class.java, "hipotv.db")
                .addMigrations(*ALL_MIGRATIONS)
                .build()
    }
}
