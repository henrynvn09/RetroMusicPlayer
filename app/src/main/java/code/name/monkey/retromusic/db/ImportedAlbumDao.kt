package code.name.monkey.retromusic.db

import androidx.lifecycle.LiveData
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update

@Dao
interface ImportedAlbumDao {

    @Transaction
    @Query("SELECT * FROM imported_albums")
    fun observeAllWithDetails(): LiveData<List<ImportedAlbumWithDetails>>

    @Transaction
    @Query("SELECT * FROM imported_albums WHERE id = :albumId")
    fun observeAlbumWithDetails(albumId: Long): LiveData<ImportedAlbumWithDetails?>

    @Transaction
    @Query("SELECT * FROM imported_albums")
    fun getAllWithDetailsSync(): List<ImportedAlbumWithDetails>

    @Transaction
    @Query("SELECT * FROM imported_albums WHERE id = :albumId")
    fun getAlbumWithDetailsSync(albumId: Long): ImportedAlbumWithDetails?

    @Query("SELECT * FROM imported_albums WHERE id = :albumId")
    suspend fun getAlbumById(albumId: Long): ImportedAlbumEntity?

    @Query("SELECT * FROM imported_albums WHERE folder_uri = :folderUri")
    suspend fun getAlbumsByFolder(folderUri: String): List<ImportedAlbumEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAlbum(album: ImportedAlbumEntity): Long

    @Update
    suspend fun updateAlbum(album: ImportedAlbumEntity)

    @Query("UPDATE imported_albums SET last_played = :timestamp WHERE id = :albumId")
    suspend fun updateLastPlayed(albumId: Long, timestamp: Long)

    @Query("UPDATE imported_albums SET sync_error = :error WHERE id = :albumId")
    suspend fun updateSyncError(albumId: Long, error: String?)

    @Query("UPDATE imported_track_groups SET collapsed = :collapsed WHERE group_id = :groupId")
    suspend fun updateGroupCollapsed(groupId: Long, collapsed: Boolean)

    @Query("UPDATE imported_track_groups SET repeat_count = :repeatCount WHERE group_id = :groupId")
    suspend fun updateGroupRepeat(groupId: Long, repeatCount: Int)

    @Query("UPDATE imported_track_entries SET repeat_count = :repeatCount WHERE entry_id = :entryId")
    suspend fun updateEntryRepeat(entryId: Long, repeatCount: Int)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertGroup(group: ImportedTrackGroupEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEntries(entries: List<ImportedTrackEntryEntity>): List<Long>

    @Query("DELETE FROM imported_track_groups WHERE album_id = :albumId")
    suspend fun deleteGroupsForAlbum(albumId: Long)

    @Query("DELETE FROM imported_track_entries WHERE album_id = :albumId")
    suspend fun deleteEntriesForAlbum(albumId: Long)

    @Query("DELETE FROM imported_albums WHERE id = :albumId")
    suspend fun deleteAlbumById(albumId: Long)

    @Transaction
    suspend fun replaceAlbumStructure(
        albumId: Long,
        nodes: List< AlbumStructureDraftNode >,
    ) {
        deleteEntriesForAlbum(albumId)
        deleteGroupsForAlbum(albumId)
        nodes.forEachIndexed { topIndex, node ->
            when (node) {
                is AlbumStructureDraftNode.Standalone -> {
                    insertEntries(
                        listOf(
                            node.entry.copy(
                                entryId = if (node.entry.entryId > 0) node.entry.entryId else 0L,
                                albumId = albumId,
                                groupId = null,
                                orderIndex = topIndex
                            )
                        )
                    )
                }
                is AlbumStructureDraftNode.Group -> {
                    val savedGroupId = insertGroup(
                        node.group.copy(
                            groupId = if (node.group.groupId > 0) node.group.groupId else 0L,
                            albumId = albumId,
                            orderIndex = topIndex
                        )
                    )
                    if (node.children.isNotEmpty()) {
                        insertEntries(
                            node.children.mapIndexed { childIndex, child ->
                                child.copy(
                                    entryId = if (child.entryId > 0) child.entryId else 0L,
                                    albumId = albumId,
                                    groupId = savedGroupId,
                                    orderIndex = childIndex
                                )
                            }
                        )
                    }
                }
            }
        }
    }
}

sealed class AlbumStructureDraftNode {
    data class Standalone(val entry: ImportedTrackEntryEntity) : AlbumStructureDraftNode()
    data class Group(
        val group: ImportedTrackGroupEntity,
        val children: List<ImportedTrackEntryEntity>,
    ) : AlbumStructureDraftNode()
}
