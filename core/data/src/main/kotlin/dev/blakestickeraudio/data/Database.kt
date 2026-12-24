package dev.blakestickeraudio.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

enum class StickerType { IMAGE, ANIMATED, MULTIMEDIA }

@Entity(tableName = "stickers")
data class Sticker(
    @PrimaryKey val id: String,
    val name: String,
    val animated: Boolean,
    val sizeBytes: Long,
    val durationMs: Int,
    val frameCount: Int,
    /** Length of its WhatsApp sound, or 0 without one. */
    val soundMs: Int,
    val soundBytes: Long,
    /** Whether a video with sound was exported too. */
    val hasVideo: Boolean,
    /** Up to three, separated by commas, as WhatsApp expects them. */
    val emojis: String,
    val projectId: String?,
    val createdAt: Long,
    val updatedAt: Long,
) {
    val hasSound: Boolean get() = soundMs > 0
    val type: StickerType
        get() = when {
            hasSound || hasVideo -> StickerType.MULTIMEDIA
            animated -> StickerType.ANIMATED
            else -> StickerType.IMAGE
        }
}

@Entity(tableName = "packs")
data class Pack(
    @PrimaryKey val id: String,
    val name: String,
    val publisher: String,
    val coverId: String?,
    val createdAt: Long,
    val updatedAt: Long,
    /** Raised with every change, so WhatsApp knows it must read the pack again. */
    val version: Int,
)

@Entity(
    tableName = "pack_stickers",
    primaryKeys = ["packId", "stickerId"],
    indices = [Index("stickerId")],
    foreignKeys = [
        ForeignKey(entity = Pack::class, parentColumns = ["id"], childColumns = ["packId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = Sticker::class, parentColumns = ["id"], childColumns = ["stickerId"], onDelete = ForeignKey.CASCADE),
    ],
)
data class PackSticker(val packId: String, val stickerId: String, val position: Int)

/** What the project list shows. The project itself is a file: see [ProjectRepository]. */
@Entity(tableName = "projects")
data class ProjectSummary(
    @PrimaryKey val id: String,
    val name: String,
    val animated: Boolean,
    val durationMs: Long,
    val hasAudio: Boolean,
    val elementCount: Int,
    val stickerId: String?,
    val createdAt: Long,
    val updatedAt: Long,
)

data class PackRow(@Embedded val sticker: Sticker, val packId: String, val position: Int)

@Dao
interface LibraryDao {
    @Query("SELECT * FROM stickers ORDER BY createdAt DESC")
    fun stickers(): Flow<List<Sticker>>

    @Query("SELECT * FROM stickers WHERE id = :id")
    suspend fun sticker(id: String): Sticker?

    @Query("SELECT * FROM packs ORDER BY updatedAt DESC")
    fun packs(): Flow<List<Pack>>

    @Query("SELECT * FROM packs WHERE id = :id")
    suspend fun pack(id: String): Pack?

    @Query("SELECT s.*, p.packId, p.position FROM pack_stickers p JOIN stickers s ON s.id = p.stickerId ORDER BY p.position")
    fun packRows(): Flow<List<PackRow>>

    @Query("SELECT s.*, p.packId, p.position FROM pack_stickers p JOIN stickers s ON s.id = p.stickerId WHERE p.packId = :packId ORDER BY p.position")
    suspend fun rowsOf(packId: String): List<PackRow>

    @Query("SELECT packId FROM pack_stickers WHERE stickerId IN (:stickerIds)")
    suspend fun packsContaining(stickerIds: List<String>): List<String>

    @Upsert suspend fun save(sticker: Sticker)
    @Insert suspend fun insert(pack: Pack)
    @Update suspend fun update(pack: Pack)

    @Query("DELETE FROM stickers WHERE id IN (:ids)")
    suspend fun deleteStickers(ids: List<String>)

    @Query("DELETE FROM packs WHERE id = :id")
    suspend fun deletePack(id: String)

    @Query("SELECT COALESCE(MAX(position), -1) FROM pack_stickers WHERE packId = :packId")
    suspend fun lastPosition(packId: String): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertRows(rows: List<PackSticker>)

    @Query("DELETE FROM pack_stickers WHERE packId = :packId AND stickerId IN (:stickerIds)")
    suspend fun removeRows(packId: String, stickerIds: List<String>)

    @Query("UPDATE packs SET version = version + 1, updatedAt = :now WHERE id IN (:ids)")
    suspend fun touchPacks(ids: List<String>, now: Long)

    @Query("UPDATE packs SET coverId = NULL WHERE coverId IN (:stickerIds)")
    suspend fun clearCovers(stickerIds: List<String>)

    @Transaction
    suspend fun addToPack(packId: String, stickerIds: List<String>, now: Long) {
        val first = lastPosition(packId) + 1
        insertRows(stickerIds.mapIndexed { index, id -> PackSticker(packId, id, first + index) })
        touchPacks(listOf(packId), now)
    }

    @Transaction
    suspend fun removeFromPack(packId: String, stickerIds: List<String>, now: Long) {
        removeRows(packId, stickerIds)
        touchPacks(listOf(packId), now)
    }

    @Transaction
    suspend fun deleteEverywhere(ids: List<String>, now: Long) {
        val packs = packsContaining(ids).distinct()
        clearCovers(ids)
        deleteStickers(ids)
        touchPacks(packs, now)
    }
}

@Dao
interface ProjectDao {
    @Query("SELECT * FROM projects ORDER BY updatedAt DESC")
    fun projects(): Flow<List<ProjectSummary>>

    @Upsert suspend fun save(project: ProjectSummary)

    @Query("DELETE FROM projects WHERE id = :id")
    suspend fun delete(id: String)
}

@Database(entities = [Sticker::class, Pack::class, PackSticker::class, ProjectSummary::class], version = 1)
abstract class AppDatabase : RoomDatabase() {
    abstract fun library(): LibraryDao
    abstract fun projects(): ProjectDao

    companion object {
        fun open(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "blakestickeraudio.db").build()
    }
}
