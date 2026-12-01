package code.name.monkey.retromusic.repository

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import androidx.lifecycle.LiveData
import code.name.monkey.retromusic.db.AlbumStructureDraftNode
import code.name.monkey.retromusic.db.ImportedAlbumDao
import code.name.monkey.retromusic.db.ImportedAlbumEntity
import code.name.monkey.retromusic.db.ImportedAlbumWithDetails
import code.name.monkey.retromusic.db.ImportedTrackEntryEntity
import code.name.monkey.retromusic.db.ImportedTrackGroupEntity
import code.name.monkey.retromusic.helper.AlbumManifestCodec
import code.name.monkey.retromusic.helper.FolderSafHelper
import code.name.monkey.retromusic.helper.SortOrder.AlbumSortOrder
import code.name.monkey.retromusic.model.Album
import code.name.monkey.retromusic.model.Artist
import code.name.monkey.retromusic.model.Song
import code.name.monkey.retromusic.util.PreferenceUtil
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.text.Collator
import java.util.Locale

class ImportedAlbumRepository(
    private val context: Context,
    private val dao: ImportedAlbumDao,
    private val songRepository: RealSongRepository,
) {

    fun observeAllAlbumsWithDetails(): LiveData<List<ImportedAlbumWithDetails>> =
        dao.observeAllWithDetails()

    fun observeAlbumWithDetails(albumId: Long): LiveData<ImportedAlbumWithDetails?> =
        dao.observeAlbumWithDetails(albumId)

    fun getAlbumWithDetailsSync(albumId: Long): ImportedAlbumWithDetails? =
        dao.getAlbumWithDetailsSync(albumId)

    fun fetchSortedAlbums(): List<Album> {
        val all = dao.getAllWithDetailsSync().map { it.toAlbumModel() }
        val collator = Collator.getInstance()
        return when (PreferenceUtil.albumSortOrder) {
            AlbumSortOrder.ALBUM_LAST_PLAYED -> {
                all.sortedWith(
                    compareByDescending<Album> { it.lastPlayed }
                        .thenByDescending { it.dateImported }
                        .thenComparator { a, b -> collator.compare(a.title, b.title) }
                )
            }
            AlbumSortOrder.ALBUM_A_Z -> {
                all.sortedWith { a, b -> collator.compare(a.title, b.title) }
            }
            AlbumSortOrder.ALBUM_Z_A -> {
                all.sortedWith { a, b -> collator.compare(b.title, a.title) }
            }
            AlbumSortOrder.ALBUM_DATE_ADDED -> {
                all.sortedByDescending { it.dateImported }
            }
            AlbumSortOrder.ALBUM_NUMBER_OF_SONGS -> {
                all.sortedByDescending { it.songCount }
            }
            else -> {
                all.sortedWith(
                    compareByDescending<Album> { it.lastPlayed }
                        .thenByDescending { it.dateImported }
                        .thenComparator { a, b -> collator.compare(a.title, b.title) }
                )
            }
        }
    }

    fun albumById(albumId: Long): Album {
        return dao.getAlbumWithDetailsSync(albumId)?.toAlbumModel() ?: Album.empty
    }

    fun searchImportedAlbums(query: String): List<Album> {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return emptyList()
        return dao.getAllWithDetailsSync()
            .filter { details ->
                details.album.name.lowercase(Locale.ROOT).contains(q) ||
                    details.groups.any { it.name.lowercase(Locale.ROOT).contains(q) }
            }
            .map { it.toAlbumModel() }
    }

    data class MatchedGroupResult(
        val albumId: Long,
        val albumName: String,
        val groupId: Long,
        val groupName: String,
        val trackCount: Int,
        val repeatCount: Int,
    )

    fun searchTrackGroups(query: String): List<MatchedGroupResult> {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return emptyList()
        val results = mutableListOf<MatchedGroupResult>()
        for (details in dao.getAllWithDetailsSync()) {
            val countByGroup = details.entries.groupingBy { it.groupId }.eachCount()
            for (group in details.groups) {
                if (group.name.lowercase(Locale.ROOT).contains(q)) {
                    results.add(
                        MatchedGroupResult(
                            albumId = details.album.id,
                            albumName = details.album.name,
                            groupId = group.groupId,
                            groupName = group.name,
                            trackCount = countByGroup[group.groupId] ?: 0,
                            repeatCount = group.repeatCount
                        )
                    )
                }
            }
        }
        return results
    }

    fun allCuratedSongs(): List<Song> {
        val seenKeys = LinkedHashMap<String, Song>()
        for (details in dao.getAllWithDetailsSync()) {
            for (entry in details.orderedPlayableEntries()) {
                val song = entry.toSong()
                val dedupKey = if (song.id > 0) "id:${song.id}" else "uri:${song.data}"
                seenKeys.putIfAbsent(dedupKey, song)
            }
        }
        val collator = Collator.getInstance()
        val songs = seenKeys.values.toList()
        return when (PreferenceUtil.songSortOrder) {
            code.name.monkey.retromusic.helper.SortOrder.SongSortOrder.SONG_A_Z ->
                songs.sortedWith { s1, s2 -> collator.compare(s1.title, s2.title) }
            code.name.monkey.retromusic.helper.SortOrder.SongSortOrder.SONG_Z_A ->
                songs.sortedWith { s1, s2 -> collator.compare(s2.title, s1.title) }
            code.name.monkey.retromusic.helper.SortOrder.SongSortOrder.SONG_ARTIST ->
                songs.sortedWith { s1, s2 -> collator.compare(s1.artistName, s2.artistName) }
            code.name.monkey.retromusic.helper.SortOrder.SongSortOrder.SONG_ALBUM ->
                songs.sortedWith { s1, s2 -> collator.compare(s1.albumName, s2.albumName) }
            code.name.monkey.retromusic.helper.SortOrder.SongSortOrder.SONG_DURATION ->
                songs.sortedByDescending { it.duration }
            code.name.monkey.retromusic.helper.SortOrder.SongSortOrder.SONG_YEAR ->
                songs.sortedByDescending { it.year }
            else ->
                songs.sortedWith { s1, s2 -> collator.compare(s1.title, s2.title) }
        }
    }

    fun searchCuratedSongs(query: String): List<Song> {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return emptyList()
        return allCuratedSongs().filter {
            it.title.lowercase(Locale.ROOT).contains(q) ||
                it.artistName.lowercase(Locale.ROOT).contains(q)
        }
    }

    fun fetchCuratedArtists(): List<Artist> {
        val allDetails = dao.getAllWithDetailsSync()
        val songsByArtistId = LinkedHashMap<Long, LinkedHashMap<String, Song>>()
        val albumsByArtistId = LinkedHashMap<Long, LinkedHashMap<Long, Album>>()

        for (details in allDetails) {
            val albumModel = details.toAlbumModel()
            for (entry in details.orderedPlayableEntries()) {
                val song = entry.toSong()
                val artistKey = song.artistId
                val dedupKey = if (song.id > 0) "id:${song.id}" else "uri:${song.data}"
                songsByArtistId.getOrPut(artistKey) { LinkedHashMap() }.putIfAbsent(dedupKey, song)
                albumsByArtistId.getOrPut(artistKey) { LinkedHashMap() }
                    .putIfAbsent(albumModel.id, albumModel)
            }
        }

        val artists = songsByArtistId.map { (artistId, songMap) ->
            val artistSongs = songMap.values.toList()
            val matchingImportedAlbums = albumsByArtistId[artistId]?.values?.toList().orEmpty()
            Artist(
                id = artistId,
                albums = matchingImportedAlbums,
                isAlbumArtist = false,
                explicitSongs = artistSongs,
                explicitName = artistSongs.firstOrNull()?.artistName
            )
        }

        val collator = Collator.getInstance()
        return when (PreferenceUtil.artistSortOrder) {
            code.name.monkey.retromusic.helper.SortOrder.ArtistSortOrder.ARTIST_Z_A ->
                artists.sortedWith { a1, a2 -> collator.compare(a2.name, a1.name) }
            else ->
                artists.sortedWith { a1, a2 -> collator.compare(a1.name, a2.name) }
        }
    }

    fun curatedArtistById(artistId: Long): Artist {
        return fetchCuratedArtists().firstOrNull { it.id == artistId } ?: Artist.empty
    }

    fun curatedArtistByName(name: String): Artist {
        return fetchCuratedArtists().firstOrNull {
            it.name.equals(name, ignoreCase = true)
        } ?: Artist.empty
    }

    fun searchCuratedArtists(query: String): List<Artist> {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return emptyList()
        return fetchCuratedArtists().filter { it.name.lowercase(Locale.ROOT).contains(q) }
    }

    fun importedAlbumsContainingSong(song: Song): List<Album> {
        return dao.getAllWithDetailsSync()
            .filter { details ->
                details.entries.any { entry ->
                    !entry.isMissing && (
                        (song.id > 0 && entry.mediaStoreId == song.id) ||
                            (song.data.isNotEmpty() && (entry.filePath == song.data || entry.songUri == song.data))
                        )
                }
            }
            .map { it.toAlbumModel() }
    }

    suspend fun recordAlbumPlayed(albumId: Long) {
        dao.updateLastPlayed(albumId, System.currentTimeMillis())
    }

    suspend fun createEmptyOrInitialAlbum(
        treeUri: Uri,
        albumName: String,
        snapshot: FolderSafHelper.FolderScanSnapshot,
        initialNodes: List<AlbumStructureDraftNode> = emptyList(),
    ): Long {
        FolderSafHelper.persistTreePermission(context, treeUri)
        val albumId = dao.insertAlbum(
            ImportedAlbumEntity(
                name = albumName.trim().ifBlank { snapshot.folderName },
                folderUri = treeUri.toString(),
                coverUri = snapshot.coverUri,
                dateImported = System.currentTimeMillis(),
                lastPlayed = 0L
            )
        )
        if (initialNodes.isNotEmpty()) {
            dao.replaceAlbumStructure(albumId, initialNodes)
        }
        writeManifestFromDb(albumId, snapshot.collidingStemsLower)
        return albumId
    }

    suspend fun importFromManifestFile(
        treeUri: Uri,
        manifestInfo: FolderSafHelper.ManifestFileInfo,
        snapshot: FolderSafHelper.FolderScanSnapshot,
    ): Result<Long> {
        FolderSafHelper.persistTreePermission(context, treeUri)
        val rawText = FolderSafHelper.readTextDocument(context, manifestInfo.documentUri)
            ?: return Result.failure(IllegalStateException("Could not read ${manifestInfo.fileName}"))

        val parsed = AlbumManifestCodec.parse(rawText, snapshot.knownLookupTokens())
        if (parsed is AlbumManifestCodec.ParseResult.SyntaxError) {
            return Result.failure(IllegalArgumentException(parsed.message))
        }

        val nodes = (parsed as AlbumManifestCodec.ParseResult.Success).nodes
        val albumId = dao.insertAlbum(
            ImportedAlbumEntity(
                name = manifestInfo.albumName,
                folderUri = treeUri.toString(),
                manifestDocUri = manifestInfo.documentUri.toString(),
                manifestLastModified = manifestInfo.lastModified,
                coverUri = snapshot.coverUri,
                dateImported = System.currentTimeMillis(),
                lastPlayed = 0L
            )
        )
        val draftNodes = manifestNodesToDraftNodes(albumId, nodes, snapshot)
        dao.replaceAlbumStructure(albumId, draftNodes)
        return Result.success(albumId)
    }

    suspend fun saveAlbumEdits(
        albumId: Long,
        newName: String,
        nodes: List<AlbumStructureDraftNode>,
        forceOverwriteBrokenManifest: Boolean = false,
    ): Boolean {
        val current = dao.getAlbumById(albumId) ?: return false
        if (current.syncError != null && !forceOverwriteBrokenManifest) {
            return false
        }
        val cleanName = newName.trim().ifBlank { current.name }
        val updated = current.copy(name = cleanName, syncError = null)
        dao.updateAlbum(updated)
        dao.replaceAlbumStructure(albumId, nodes)

        val snapshot = runCatching {
            FolderSafHelper.scanFolder(context, updated.folderUri.toUri(), songRepository)
        }.getOrNull()
        writeManifestFromDb(albumId, snapshot?.collidingStemsLower.orEmpty())
        return true
    }

    suspend fun syncAllExternalManifests() {
        for (details in dao.getAllWithDetailsSync()) {
            syncExternalManifestIfChanged(details.album.id, force = false)
        }
    }

    suspend fun syncExternalManifestIfChanged(albumId: Long, force: Boolean = false): String? {
        val current = dao.getAlbumById(albumId) ?: return null
        val treeUri = runCatching { current.folderUri.toUri() }.getOrNull() ?: return null

        val manifestUri = current.manifestDocUri.takeIf { it.isNotBlank() }?.toUri()
            ?: return null

        val diskLastMod = FolderSafHelper.getDocumentLastModified(context, manifestUri)
            ?: return null

        if (!force && diskLastMod == current.manifestLastModified && current.syncError == null) {
            return null
        }

        val text = FolderSafHelper.readTextDocument(context, manifestUri) ?: return null
        val snapshot = FolderSafHelper.scanFolder(context, treeUri, songRepository)
        return when (val parsed = AlbumManifestCodec.parse(text, snapshot.knownLookupTokens())) {
            is AlbumManifestCodec.ParseResult.SyntaxError -> {
                dao.updateSyncError(albumId, parsed.message)
                parsed.message
            }
            is AlbumManifestCodec.ParseResult.Success -> {
                val existingGroupCollapse = dao.getAlbumWithDetailsSync(albumId)
                    ?.groups
                    ?.associate { it.name.lowercase(Locale.ROOT) to it.collapsed }
                    .orEmpty()
                val draftNodes = manifestNodesToDraftNodes(
                    albumId = albumId,
                    nodes = parsed.nodes,
                    snapshot = snapshot,
                    collapsedByGroupName = existingGroupCollapse
                )
                dao.replaceAlbumStructure(albumId, draftNodes)
                dao.updateAlbum(
                    current.copy(
                        manifestLastModified = diskLastMod,
                        coverUri = snapshot.coverUri ?: current.coverUri,
                        syncError = null
                    )
                )
                null
            }
        }
    }

    suspend fun updateQuickRepeatAndSync(
        albumId: Long,
        entryId: Long? = null,
        groupId: Long? = null,
        repeatCount: Int,
    ) {
        val clamped = repeatCount.coerceIn(AlbumManifestCodec.MIN_REPEAT, AlbumManifestCodec.MAX_REPEAT)
        if (entryId != null) {
            dao.updateEntryRepeat(entryId, clamped)
        } else if (groupId != null) {
            dao.updateGroupRepeat(groupId, clamped)
        }
        val album = dao.getAlbumById(albumId) ?: return
        if (album.syncError == null) {
            writeManifestFromDb(albumId, emptySet())
        }
    }

    suspend fun toggleGroupCollapsed(groupId: Long, collapsed: Boolean) {
        dao.updateGroupCollapsed(groupId, collapsed)
    }

    suspend fun removeImportedAlbum(albumId: Long, deleteManifestOnDisk: Boolean) {
        val album = dao.getAlbumById(albumId)
        dao.deleteAlbumById(albumId)
        if (deleteManifestOnDisk && album != null) {
            FolderSafHelper.deleteManifestDocument(context, album.manifestDocUri)
        }
    }

    private suspend fun writeManifestFromDb(albumId: Long, collidingStemsLower: Set<String>) {
        val details = dao.getAlbumWithDetailsSync(albumId) ?: return
        val manifestNodes = details.orderedSequence().map { node ->
            when (node) {
                is ImportedAlbumWithDetails.SequenceNode.Standalone ->
                    AlbumManifestCodec.ManifestNode.Track(
                        token = node.entry.relativePath,
                        repeatCount = node.entry.repeatCount
                    )
                is ImportedAlbumWithDetails.SequenceNode.Group ->
                    AlbumManifestCodec.ManifestNode.Group(
                        name = node.group.name,
                        repeatCount = node.group.repeatCount,
                        tracks = node.children.map { child ->
                            AlbumManifestCodec.ManifestNode.Track(
                                token = child.relativePath,
                                repeatCount = child.repeatCount
                            )
                        }
                    )
            }
        }
        val content = AlbumManifestCodec.serialize(manifestNodes, collidingStemsLower)
        val treeUri = runCatching { details.album.folderUri.toUri() }.getOrNull() ?: return
        val written = FolderSafHelper.writeManifestFile(
            context = context,
            treeUri = treeUri,
            existingManifestUri = details.album.manifestDocUri,
            albumName = details.album.name,
            content = content
        )
        if (written != null) {
            dao.updateAlbum(
                details.album.copy(
                    manifestDocUri = written.first.toString(),
                    manifestLastModified = written.second,
                    syncError = null
                )
            )
        }
    }

    private fun manifestNodesToDraftNodes(
        albumId: Long,
        nodes: List<AlbumManifestCodec.ManifestNode>,
        snapshot: FolderSafHelper.FolderScanSnapshot,
        collapsedByGroupName: Map<String, Boolean> = emptyMap(),
    ): List<AlbumStructureDraftNode> {
        return nodes.mapIndexed { topIdx, node ->
            when (node) {
                is AlbumManifestCodec.ManifestNode.Track -> {
                    val matched = snapshot.findMatchingAudio(node.token)
                    val entry = if (matched != null) {
                        FolderSafHelper.toTrackEntryEntity(
                            albumId = albumId,
                            item = matched,
                            repeatCount = node.repeatCount,
                            orderIndex = topIdx
                        )
                    } else {
                        FolderSafHelper.missingTrackEntryEntity(
                            albumId = albumId,
                            token = node.token,
                            repeatCount = node.repeatCount,
                            orderIndex = topIdx
                        )
                    }
                    AlbumStructureDraftNode.Standalone(entry)
                }
                is AlbumManifestCodec.ManifestNode.Group -> {
                    val groupEntity = ImportedTrackGroupEntity(
                        albumId = albumId,
                        name = node.name,
                        repeatCount = node.repeatCount,
                        orderIndex = topIdx,
                        collapsed = collapsedByGroupName[node.name.lowercase(Locale.ROOT)] ?: false
                    )
                    val children = node.tracks.mapIndexed { childIdx, track ->
                        val matched = snapshot.findMatchingAudio(track.token)
                        if (matched != null) {
                            FolderSafHelper.toTrackEntryEntity(
                                albumId = albumId,
                                item = matched,
                                repeatCount = track.repeatCount,
                                orderIndex = childIdx
                            )
                        } else {
                            FolderSafHelper.missingTrackEntryEntity(
                                albumId = albumId,
                                token = track.token,
                                repeatCount = track.repeatCount,
                                orderIndex = childIdx
                            )
                        }
                    }
                    AlbumStructureDraftNode.Group(groupEntity, children)
                }
            }
        }
    }

    // Backup & Restore serialization
    @androidx.annotation.Keep
    data class BackupImportedAlbumPayload(
        val album: ImportedAlbumEntity,
        val groups: List<ImportedTrackGroupEntity>,
        val entries: List<ImportedTrackEntryEntity>,
    )

    fun exportBackupJson(): String {
        val payloads = dao.getAllWithDetailsSync().map {
            BackupImportedAlbumPayload(it.album, it.groups, it.entries)
        }
        return Gson().toJson(payloads)
    }

    suspend fun restoreBackupJson(json: String) {
        val type = object : TypeToken<List<BackupImportedAlbumPayload>>() {}.type
        val payloads: List<BackupImportedAlbumPayload> = runCatching {
            Gson().fromJson<List<BackupImportedAlbumPayload>>(json, type)
        }.getOrNull().orEmpty()

        val existing = dao.getAllWithDetailsSync()
        for (payload in payloads) {
            val alreadyExists = existing.any {
                it.album.name == payload.album.name && it.album.folderUri == payload.album.folderUri
            }
            if (alreadyExists) continue

            val newAlbumId = dao.insertAlbum(payload.album.copy(id = 0L))
            val entriesByOldGroup = payload.entries.filter { it.groupId != null }.groupBy { it.groupId }
            val oldGroupIds = payload.groups.map { it.groupId }.toSet()

            val combinedNodes = mutableListOf<Pair<Int, AlbumStructureDraftNode>>()
            for (group in payload.groups) {
                val children = entriesByOldGroup[group.groupId].orEmpty()
                    .sortedBy { it.orderIndex }
                    .map { it.copy(entryId = 0L, albumId = newAlbumId, groupId = null) }
                combinedNodes.add(
                    group.orderIndex to AlbumStructureDraftNode.Group(
                        group = group.copy(groupId = 0L, albumId = newAlbumId),
                        children = children
                    )
                )
            }
            for (entry in payload.entries) {
                if (entry.groupId == null || entry.groupId !in oldGroupIds) {
                    combinedNodes.add(
                        entry.orderIndex to AlbumStructureDraftNode.Standalone(
                            entry.copy(entryId = 0L, albumId = newAlbumId, groupId = null)
                        )
                    )
                }
            }
            dao.replaceAlbumStructure(
                newAlbumId,
                combinedNodes.sortedBy { it.first }.map { it.second }
            )
        }
    }
}
