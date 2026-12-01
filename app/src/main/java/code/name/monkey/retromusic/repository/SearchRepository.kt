package code.name.monkey.retromusic.repository

import android.content.Context
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.fragments.search.Filter
import code.name.monkey.retromusic.model.Album
import code.name.monkey.retromusic.model.Artist
import code.name.monkey.retromusic.model.Song

class RealSearchRepository(
    private val songRepository: SongRepository,
    private val albumRepository: AlbumRepository,
    private val artistRepository: ArtistRepository,
    private val roomRepository: RoomRepository,
    private val genreRepository: GenreRepository,
    private val importedAlbumRepository: ImportedAlbumRepository,
) {
    suspend fun searchAll(context: Context, query: String?, filter: Filter): MutableList<Any> {
        val results = mutableListOf<Any>()
        if (query.isNullOrBlank()) return results
        val searchString = query.trim()

        val albums: List<Album> = if (filter == Filter.ALBUMS || filter == Filter.NO_FILTER) {
            importedAlbumRepository.searchImportedAlbums(searchString)
        } else {
            emptyList()
        }
        if (albums.isNotEmpty()) {
            results.add(context.resources.getString(R.string.albums))
            results.addAll(albums)
        }

        val groups = if (filter == Filter.ALBUMS || filter == Filter.NO_FILTER) {
            importedAlbumRepository.searchTrackGroups(searchString)
        } else {
            emptyList()
        }
        if (groups.isNotEmpty()) {
            results.add(context.resources.getString(R.string.track_groups_header))
            results.addAll(groups)
        }

        val artists: List<Artist> = if (filter == Filter.ARTISTS || filter == Filter.NO_FILTER) {
            importedAlbumRepository.searchCuratedArtists(searchString)
        } else {
            emptyList()
        }
        if (artists.isNotEmpty()) {
            results.add(context.resources.getString(R.string.artists))
            results.addAll(artists)
        }

        val songs: List<Song> = if (filter == Filter.SONGS || filter == Filter.NO_FILTER) {
            importedAlbumRepository.searchCuratedSongs(searchString)
        } else {
            emptyList()
        }
        if (songs.isNotEmpty()) {
            results.add(context.resources.getString(R.string.songs))
            results.addAll(songs)
        }

        return results
    }
}
