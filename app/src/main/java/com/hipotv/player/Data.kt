package com.hipotv.player

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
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
)

@Dao
interface VideoDao {
    @Query("SELECT * FROM videos ORDER BY name COLLATE NOCASE")
    fun observe(): Flow<List<Video>>

    @Query("SELECT * FROM videos")
    suspend fun all(): List<Video>

    @Query("SELECT * FROM videos WHERE id = :id")
    suspend fun get(id: String): Video?

    @Upsert
    suspend fun upsert(videos: List<Video>)

    @Query("UPDATE videos SET available = 0")
    suspend fun markAllUnavailable()

    @Query("UPDATE videos SET favorite = NOT favorite WHERE id = :id")
    suspend fun toggleFavorite(id: String)

    @Query("UPDATE videos SET position = :position, watched = :watched, lastPlayed = :now WHERE id = :id")
    suspend fun saveProgress(id: String, position: Long, watched: Boolean, now: Long)

    /** Folder scans cannot read durations, so the player fills them in. */
    @Query("UPDATE videos SET duration = :duration WHERE id = :id AND duration = 0")
    suspend fun fillDuration(id: String, duration: Long)

    /** Merges a scan without losing history or favorites. Records are never deleted. */
    @Transaction
    suspend fun merge(found: List<Video>) {
        val old = all().associateBy { it.id }
        markAllUnavailable()
        upsert(found.map { v ->
            val o = old[v.id] ?: return@map v
            v.copy(
                duration = if (v.duration > 0) v.duration else o.duration,
                dateAdded = o.dateAdded,
                position = o.position,
                lastPlayed = o.lastPlayed,
                watched = o.watched,
                favorite = o.favorite,
            )
        })
    }
}

@Database(entities = [Video::class], version = 1, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    abstract fun videos(): VideoDao

    companion object {
        fun create(context: Context) =
            Room.databaseBuilder(context, AppDatabase::class.java, "hipotv.db").build()
    }
}
