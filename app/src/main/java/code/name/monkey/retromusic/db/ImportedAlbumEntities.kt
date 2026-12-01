package code.name.monkey.retromusic.db

import android.os.Parcelable
import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation
import code.name.monkey.retromusic.model.Album
import code.name.monkey.retromusic.model.Song
import kotlinx.parcelize.Parcelize

@Entity(tableName = "imported_albums")
@Parcelize
data class ImportedAlbumEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0L,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "folder_uri")
    val folderUri: String,
    @ColumnInfo(name = "manifest_doc_uri")
    val manifestDocUri: String = "",
    @ColumnInfo(name = "manifest_last_modified")
    val manifestLastModified: Long = 0L,
    @ColumnInfo(name = "cover_uri")
    val coverUri: String? = null,
    @ColumnInfo(name = "date_imported")
    val dateImported: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "last_played")
    val lastPlayed: Long = 0L,
    @ColumnInfo(name = "sync_error")
    val syncError: String? = null,
) : Parcelable

@Entity(
    tableName = "imported_track_groups",
    foreignKeys = [
        ForeignKey(
            entity = ImportedAlbumEntity::class,
            parentColumns = ["id"],
            childColumns = ["album_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["album_id"], name = "index_imported_track_groups_album_id")
    ]
)
@Parcelize
data class ImportedTrackGroupEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "group_id")
    val groupId: Long = 0L,
    @ColumnInfo(name = "album_id")
    val albumId: Long,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "repeat_count")
    val repeatCount: Int = 1,
    @ColumnInfo(name = "order_index")
    val orderIndex: Int = 0,
    @ColumnInfo(name = "collapsed")
    val collapsed: Boolean = false,
) : Parcelable

@Entity(
    tableName = "imported_track_entries",
    foreignKeys = [
        ForeignKey(
            entity = ImportedAlbumEntity::class,
            parentColumns = ["id"],
            childColumns = ["album_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["album_id"], name = "index_imported_track_entries_album_id"),
        Index(value = ["group_id"], name = "index_imported_track_entries_group_id")
    ]
)
@Parcelize
data class ImportedTrackEntryEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "entry_id")
    val entryId: Long = 0L,
    @ColumnInfo(name = "album_id")
    val albumId: Long,
    @ColumnInfo(name = "group_id")
    val groupId: Long? = null,
    @ColumnInfo(name = "order_index")
    val orderIndex: Int = 0,
    @ColumnInfo(name = "relative_path")
    val relativePath: String,
    @ColumnInfo(name = "repeat_count")
    val repeatCount: Int = 1,
    @ColumnInfo(name = "media_store_id")
    val mediaStoreId: Long = -1L,
    @ColumnInfo(name = "song_uri")
    val songUri: String = "",
    @ColumnInfo(name = "file_path")
    val filePath: String = "",
    @ColumnInfo(name = "title")
    val title: String,
    @ColumnInfo(name = "artist_id")
    val artistId: Long = -1L,
    @ColumnInfo(name = "artist_name")
    val artistName: String = "",
    @ColumnInfo(name = "album_name")
    val albumName: String = "",
    @ColumnInfo(name = "media_album_id")
    val mediaAlbumId: Long = -1L,
    @ColumnInfo(name = "duration")
    val duration: Long = 0L,
    @ColumnInfo(name = "track_number")
    val trackNumber: Int = 0,
    @ColumnInfo(name = "year")
    val year: Int = 0,
    @ColumnInfo(name = "date_modified")
    val dateModified: Long = 0L,
    @ColumnInfo(name = "composer")
    val composer: String = "",
    @ColumnInfo(name = "album_artist")
    val albumArtist: String = "",
    @ColumnInfo(name = "is_missing")
    val isMissing: Boolean = false,
) : Parcelable {

    fun toSong(): Song {
        val dataValue = when {
            filePath.isNotEmpty() && !filePath.startsWith("content://") -> filePath
            songUri.isNotEmpty() -> songUri
            else -> filePath
        }
        return Song(
            id = mediaStoreId,
            title = title,
            trackNumber = trackNumber,
            year = year,
            duration = duration,
            data = dataValue,
            dateModified = dateModified,
            albumId = mediaAlbumId,
            albumName = albumName,
            artistId = artistId,
            artistName = artistName,
            composer = composer,
            albumArtist = albumArtist
        )
    }
}

data class ImportedAlbumWithDetails(
    @Embedded
    val album: ImportedAlbumEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "album_id"
    )
    val groups: List<ImportedTrackGroupEntity>,
    @Relation(
        parentColumn = "id",
        entityColumn = "album_id"
    )
    val entries: List<ImportedTrackEntryEntity>,
) {
    sealed class SequenceNode {
        abstract val orderIndex: Int

        data class Standalone(val entry: ImportedTrackEntryEntity) : SequenceNode() {
            override val orderIndex: Int get() = entry.orderIndex
        }

        data class Group(
            val group: ImportedTrackGroupEntity,
            val children: List<ImportedTrackEntryEntity>,
        ) : SequenceNode() {
            override val orderIndex: Int get() = group.orderIndex
        }
    }

    fun orderedSequence(): List<SequenceNode> {
        val groupedEntries = entries.filter { it.groupId != null }
            .groupBy { it.groupId }
            .mapValues { (_, list) -> list.sortedBy { it.orderIndex } }
        val validGroupIds = groups.map { it.groupId }.toSet()

        val nodes = mutableListOf<SequenceNode>()
        for (group in groups) {
            nodes.add(
                SequenceNode.Group(
                    group = group,
                    children = groupedEntries[group.groupId].orEmpty()
                )
            )
        }
        for (entry in entries) {
            if (entry.groupId == null || entry.groupId !in validGroupIds) {
                nodes.add(SequenceNode.Standalone(entry))
            }
        }
        return nodes.sortedWith(
            compareBy<SequenceNode> { it.orderIndex }.thenBy {
                when (it) {
                    is SequenceNode.Group -> 0
                    is SequenceNode.Standalone -> 1
                }
            }
        )
    }

    fun orderedPlayableEntries(): List<ImportedTrackEntryEntity> {
        val result = mutableListOf<ImportedTrackEntryEntity>()
        for (node in orderedSequence()) {
            when (node) {
                is SequenceNode.Standalone -> if (!node.entry.isMissing) result.add(node.entry)
                is SequenceNode.Group -> node.children.filterTo(result) { !it.isMissing }
            }
        }
        return result
    }

    fun toAlbumModel(): Album {
        val playableSongs = orderedPlayableEntries().map { it.toSong() }
        return Album(
            id = album.id,
            songs = playableSongs,
            customTitle = album.name,
            lastPlayed = album.lastPlayed,
            dateImported = album.dateImported,
            coverUri = album.coverUri,
            folderUri = album.folderUri,
            groupCount = groups.size,
            totalEntryCount = entries.size
        )
    }
}
