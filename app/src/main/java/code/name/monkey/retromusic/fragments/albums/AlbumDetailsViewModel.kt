package code.name.monkey.retromusic.fragments.albums

import android.content.Context
import androidx.core.net.toUri
import androidx.lifecycle.LiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import code.name.monkey.retromusic.db.AlbumStructureDraftNode
import code.name.monkey.retromusic.db.ImportedAlbumWithDetails
import code.name.monkey.retromusic.db.ImportedTrackEntryEntity
import code.name.monkey.retromusic.helper.FolderSafHelper
import code.name.monkey.retromusic.interfaces.IMusicServiceEventListener
import code.name.monkey.retromusic.repository.RealRepository
import code.name.monkey.retromusic.repository.RealSongRepository
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

class AlbumDetailsViewModel(
    private val repository: RealRepository,
    private val albumId: Long,
) : ViewModel(), IMusicServiceEventListener, KoinComponent {

    private val songRepository: RealSongRepository by inject()
    private val importedRepo get() = repository.importedAlbumRepository

    val albumDetails: LiveData<ImportedAlbumWithDetails?> =
        importedRepo.observeAlbumWithDetails(albumId)

    init {
        syncFromManifest(force = false)
    }

    fun syncFromManifest(force: Boolean) {
        viewModelScope.launch(IO) {
            importedRepo.syncExternalManifestIfChanged(albumId, force = force)
        }
    }

    suspend fun saveStructure(
        newName: String,
        nodes: List<AlbumStructureDraftNode>,
        forceOverwriteBrokenManifest: Boolean = false,
    ): Boolean = withContext(IO) {
        importedRepo.saveAlbumEdits(
            albumId = albumId,
            newName = newName,
            nodes = nodes,
            forceOverwriteBrokenManifest = forceOverwriteBrokenManifest
        )
    }

    fun toggleGroupCollapsed(groupId: Long, collapsed: Boolean) {
        viewModelScope.launch(IO) {
            importedRepo.toggleGroupCollapsed(groupId, collapsed)
        }
    }

    fun recordPlayed() {
        viewModelScope.launch(IO) {
            importedRepo.recordAlbumPlayed(albumId)
        }
    }

    suspend fun resolvePickedFolderItems(
        context: Context,
        folderUri: String,
        pickedPaths: List<String>,
        pickedSubfolders: List<String>,
    ): Pair<List<ImportedTrackEntryEntity>, List<Pair<String, List<ImportedTrackEntryEntity>>>> =
        withContext(IO) {
            val snap = FolderSafHelper.scanFolder(
                context = context,
                treeUri = folderUri.toUri(),
                songRepository = songRepository,
                includeSubfolders = true
            )
            val audioByPath = snap.allAudioFiles.associateBy { it.relativePath }
            val resolvedTracks = pickedPaths.mapNotNull { path ->
                audioByPath[path]?.let { FolderSafHelper.toTrackEntryEntity(albumId, it, 1) }
            }
            val resolvedSubfolderGroups = pickedSubfolders.mapNotNull { prefix ->
                val sub = snap.subfolders.firstOrNull { it.relativePrefix == prefix } ?: return@mapNotNull null
                val tracks = snap.allAudioFiles
                    .filter { it.relativePath.startsWith("$prefix/") }
                    .map { FolderSafHelper.toTrackEntryEntity(albumId, it, 1) }
                if (tracks.isEmpty()) null else sub.name to tracks
            }
            resolvedTracks to resolvedSubfolderGroups
        }

    suspend fun removeAlbum(deleteManifestOnDisk: Boolean) = withContext(IO) {
        importedRepo.removeImportedAlbum(albumId, deleteManifestOnDisk)
    }

    override fun onMediaStoreChanged() {
        syncFromManifest(force = false)
    }

    override fun onServiceConnected() {}
    override fun onServiceDisconnected() {}
    override fun onQueueChanged() {}
    override fun onPlayingMetaChanged() {}
    override fun onPlayStateChanged() {}
    override fun onRepeatModeChanged() {}
    override fun onShuffleModeChanged() {}
    override fun onFavoriteStateChanged() {}
}
