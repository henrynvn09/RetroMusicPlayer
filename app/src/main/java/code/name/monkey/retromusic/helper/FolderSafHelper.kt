package code.name.monkey.retromusic.helper

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.webkit.MimeTypeMap
import androidx.core.net.toUri
import code.name.monkey.retromusic.db.ImportedTrackEntryEntity
import code.name.monkey.retromusic.model.Song
import code.name.monkey.retromusic.repository.RealSongRepository
import java.io.File
import java.util.Locale

object FolderSafHelper {

    private val AUDIO_EXTENSIONS = setOf(
        "mp3", "flac", "m4a", "aac", "wav", "ogg", "opus", "wma", "alac", "aiff", "ape", "mid", "ota"
    )
    private val COVER_FILE_NAMES = setOf(
        "cover.jpg", "cover.jpeg", "cover.png", "cover.webp",
        "folder.jpg", "folder.jpeg", "folder.png", "folder.webp",
        "album.jpg", "album.jpeg", "album.png", "front.jpg", "front.png"
    )

    data class FolderAudioItem(
        val relativePath: String,
        val displayName: String,
        val documentUri: Uri,
        val song: Song,
    )

    data class FolderSubfolderItem(
        val name: String,
        val relativePrefix: String,
        val documentId: String,
        val audioCount: Int,
    )

    data class ManifestFileInfo(
        val fileName: String,
        val albumName: String,
        val documentUri: Uri,
        val lastModified: Long,
    )

    data class FolderScanSnapshot(
        val folderName: String,
        val coverUri: String?,
        val directAudioFiles: List<FolderAudioItem>,
        val allAudioFiles: List<FolderAudioItem>,
        val subfolders: List<FolderSubfolderItem>,
        val manifestFiles: List<ManifestFileInfo>,
        val collidingStemsLower: Set<String>,
    ) {
        fun findMatchingAudio(token: String): FolderAudioItem? {
            val normalized = AlbumManifestCodec.normalizeToken(token).lowercase(Locale.ROOT)
            allAudioFiles.firstOrNull {
                it.relativePath.lowercase(Locale.ROOT) == normalized
            }?.let { return it }

            allAudioFiles.firstOrNull {
                AlbumManifestCodec.stripAudioExtension(it.relativePath).lowercase(Locale.ROOT) == normalized
            }?.let { return it }

            // Fallback match by basename if moved or referenced without subfolder
            if (!normalized.contains('/')) {
                allAudioFiles.firstOrNull {
                    it.displayName.lowercase(Locale.ROOT) == normalized ||
                        AlbumManifestCodec.stripAudioExtension(it.displayName).lowercase(Locale.ROOT) == normalized
                }?.let { return it }
            }
            return null
        }

        fun knownLookupTokens(): Set<String> {
            val tokens = HashSet<String>(allAudioFiles.size * 2)
            for (item in allAudioFiles) {
                tokens.add(item.relativePath.lowercase(Locale.ROOT))
                tokens.add(AlbumManifestCodec.stripAudioExtension(item.relativePath).lowercase(Locale.ROOT))
            }
            return tokens
        }
    }

    fun persistTreePermission(context: Context, treeUri: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching {
            context.contentResolver.takePersistableUriPermission(treeUri, flags)
        }.onFailure {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
        }
    }

    fun scanFolder(
        context: Context,
        treeUri: Uri,
        songRepository: RealSongRepository,
        includeSubfolders: Boolean = true,
    ): FolderScanSnapshot {
        val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val folderName = resolveFolderDisplayName(context, treeUri, treeDocId)
        val fsRootPath = resolveFilesystemPath(treeUri, treeDocId)
        val mediaStoreMap = loadMediaStoreSongsUnderPath(fsRootPath, songRepository)

        var coverUri: String? = null
        val directAudio = mutableListOf<RawAudioDoc>()
        val allAudio = mutableListOf<RawAudioDoc>()
        val manifests = mutableListOf<ManifestFileInfo>()
        val subfolders = mutableListOf<FolderSubfolderItem>()

        scanDirectoryChildren(
            context = context,
            treeUri = treeUri,
            parentDocId = treeDocId,
            relativePrefix = "",
            isRoot = true,
            includeSubfolders = includeSubfolders,
            onCoverFound = { uri -> if (coverUri == null) coverUri = uri.toString() },
            onManifestFound = { manifests.add(it) },
            onAudioFound = { raw, isDirect ->
                if (isDirect) directAudio.add(raw)
                allAudio.add(raw)
            },
            onSubfolderScanned = { subfolders.add(it) }
        )

        val resolvedAll = allAudio.map { raw ->
            resolveToFolderAudioItem(context, raw, fsRootPath, mediaStoreMap, folderName)
        }.sortedWith(
            compareBy<FolderAudioItem>(
                { it.relativePath.contains('/') },
                { it.song.trackNumber.let { t -> if (t <= 0) Int.MAX_VALUE else t } },
                { it.relativePath.lowercase(Locale.ROOT) }
            )
        )

        val resolvedByPath = resolvedAll.associateBy { it.relativePath }
        val resolvedDirect = directAudio.mapNotNull { resolvedByPath[it.relativePath] }
            .sortedWith(
                compareBy<FolderAudioItem>(
                    { it.song.trackNumber.let { t -> if (t <= 0) Int.MAX_VALUE else t } },
                    { it.displayName.lowercase(Locale.ROOT) }
                )
            )

        val stemCounts = HashMap<String, Int>()
        for (item in resolvedAll) {
            val stem = AlbumManifestCodec.stripAudioExtension(item.relativePath).lowercase(Locale.ROOT)
            stemCounts[stem] = (stemCounts[stem] ?: 0) + 1
        }
        val collidingStems = stemCounts.filterValues { it > 1 }.keys

        return FolderScanSnapshot(
            folderName = folderName,
            coverUri = coverUri,
            directAudioFiles = resolvedDirect,
            allAudioFiles = resolvedAll,
            subfolders = subfolders.sortedBy { it.name.lowercase(Locale.ROOT) },
            manifestFiles = manifests.sortedBy { it.albumName.lowercase(Locale.ROOT) },
            collidingStemsLower = collidingStems
        )
    }

    private data class RawAudioDoc(
        val relativePath: String,
        val displayName: String,
        val docUri: Uri,
        val lastModified: Long,
    )

    private fun scanDirectoryChildren(
        context: Context,
        treeUri: Uri,
        parentDocId: String,
        relativePrefix: String,
        isRoot: Boolean,
        includeSubfolders: Boolean,
        depth: Int = 0,
        onCoverFound: (Uri) -> Unit,
        onManifestFound: (ManifestFileInfo) -> Unit,
        onAudioFound: (RawAudioDoc, Boolean) -> Unit,
        onSubfolderScanned: (FolderSubfolderItem) -> Unit,
    ) {
        if (depth > 4) return
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )

        val childDirs = mutableListOf<Triple<String, String, String>>()
        runCatching {
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idIdx = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIdx = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val modIdx = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_LAST_MODIFIED)

                while (cursor.moveToNext()) {
                    val docId = cursor.getString(idIdx) ?: continue
                    val name = cursor.getString(nameIdx) ?: continue
                    if (name.startsWith(".")) continue
                    val mime = cursor.getString(mimeIdx) ?: ""
                    val lastMod = if (cursor.isNull(modIdx)) 0L else cursor.getLong(modIdx)
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    val relPath = if (relativePrefix.isEmpty()) name else "$relativePrefix/$name"

                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        if (includeSubfolders) {
                            childDirs.add(Triple(docId, name, relPath))
                        }
                    } else if (isRoot && name.lowercase(Locale.ROOT) in COVER_FILE_NAMES) {
                        onCoverFound(docUri)
                    } else if (isRoot && name.lowercase(Locale.ROOT).endsWith(".txt")) {
                        val albumName = name.substringBeforeLast('.')
                        if (albumName.isNotBlank()) {
                            onManifestFound(
                                ManifestFileInfo(
                                    fileName = name,
                                    albumName = albumName,
                                    documentUri = docUri,
                                    lastModified = lastMod
                                )
                            )
                        }
                    } else if (isAudioFile(name, mime)) {
                        onAudioFound(RawAudioDoc(relPath, name, docUri, lastMod), isRoot)
                    }
                }
            }
        }

        for ((subDocId, subName, subRelPrefix) in childDirs) {
            var countBefore = 0
            scanDirectoryChildren(
                context = context,
                treeUri = treeUri,
                parentDocId = subDocId,
                relativePrefix = subRelPrefix,
                isRoot = false,
                includeSubfolders = includeSubfolders,
                depth = depth + 1,
                onCoverFound = {},
                onManifestFound = {},
                onAudioFound = { raw, _ ->
                    countBefore++
                    onAudioFound(raw, false)
                },
                onSubfolderScanned = onSubfolderScanned
            )
            if (isRoot && countBefore > 0) {
                onSubfolderScanned(
                    FolderSubfolderItem(
                        name = subName,
                        relativePrefix = subRelPrefix,
                        documentId = subDocId,
                        audioCount = countBefore
                    )
                )
            }
        }
    }

    private fun isAudioFile(name: String, mime: String): Boolean {
        if (mime.startsWith("audio/") || mime == "application/ogg" || mime == "application/x-ogg") {
            return true
        }
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext in AUDIO_EXTENSIONS) return true
        val guessed = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
        return guessed?.startsWith("audio/") == true
    }

    private fun resolveToFolderAudioItem(
        context: Context,
        raw: RawAudioDoc,
        fsRootPath: String?,
        mediaStoreMap: Map<String, Song>,
        fallbackAlbumName: String,
    ): FolderAudioItem {
        val candidateFsPath = fsRootPath?.let { "${it.trimEnd('/')}/${raw.relativePath}" }
        val matchedMediaSong = candidateFsPath?.let { mediaStoreMap[it.lowercase(Locale.ROOT)] }
        if (matchedMediaSong != null) {
            return FolderAudioItem(
                relativePath = raw.relativePath,
                displayName = raw.displayName,
                documentUri = raw.docUri,
                song = matchedMediaSong
            )
        }

        val retriever = MediaMetadataRetriever()
        var title: String? = null
        var artist: String? = null
        var album: String? = null
        var albumArtist: String? = null
        var composer: String? = null
        var duration = 0L
        var trackNum = 0
        var year = 0
        try {
            retriever.setDataSource(context, raw.docUri)
            title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
            artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
            album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
            albumArtist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)
            composer = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_COMPOSER)
            duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            trackNum = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)
                ?.substringBefore('/')?.trim()?.toIntOrNull() ?: 0
            year = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR)
                ?.take(4)?.toIntOrNull() ?: 0
        } catch (_: Exception) {
        } finally {
            runCatching { retriever.release() }
        }

        val cleanArtist = artist?.takeIf { it.isNotBlank() } ?: "Unknown Artist"
        val syntheticSongId = -((raw.docUri.toString().hashCode().toLong() and 0x7FFFFFFFL) + 1000L)
        val syntheticArtistId = -((cleanArtist.lowercase(Locale.ROOT).hashCode().toLong() and 0x7FFFFFFFL) + 1000L)
        val resolvedData = if (candidateFsPath != null && File(candidateFsPath).exists()) {
            candidateFsPath
        } else {
            raw.docUri.toString()
        }

        val fallbackSong = Song(
            id = syntheticSongId,
            title = title?.takeIf { it.isNotBlank() } ?: raw.displayName.substringBeforeLast('.'),
            trackNumber = trackNum,
            year = year,
            duration = duration,
            data = resolvedData,
            dateModified = raw.lastModified / 1000L,
            albumId = -1L,
            albumName = album?.takeIf { it.isNotBlank() } ?: fallbackAlbumName,
            artistId = syntheticArtistId,
            artistName = cleanArtist,
            composer = composer ?: "",
            albumArtist = albumArtist ?: cleanArtist
        )
        return FolderAudioItem(
            relativePath = raw.relativePath,
            displayName = raw.displayName,
            documentUri = raw.docUri,
            song = fallbackSong
        )
    }

    fun toTrackEntryEntity(
        albumId: Long,
        item: FolderAudioItem,
        repeatCount: Int = 1,
        groupId: Long? = null,
        orderIndex: Int = 0,
    ): ImportedTrackEntryEntity {
        val s = item.song
        return ImportedTrackEntryEntity(
            albumId = albumId,
            groupId = groupId,
            orderIndex = orderIndex,
            relativePath = item.relativePath,
            repeatCount = repeatCount.coerceIn(AlbumManifestCodec.MIN_REPEAT, AlbumManifestCodec.MAX_REPEAT),
            mediaStoreId = s.id,
            songUri = item.documentUri.toString(),
            filePath = s.data,
            title = s.title,
            artistId = s.artistId,
            artistName = s.artistName,
            albumName = s.albumName,
            mediaAlbumId = s.albumId,
            duration = s.duration,
            trackNumber = s.trackNumber,
            year = s.year,
            dateModified = s.dateModified,
            composer = s.composer ?: "",
            albumArtist = s.albumArtist ?: "",
            isMissing = false
        )
    }

    fun missingTrackEntryEntity(
        albumId: Long,
        token: String,
        repeatCount: Int = 1,
        groupId: Long? = null,
        orderIndex: Int = 0,
    ): ImportedTrackEntryEntity {
        val displayTitle = token.substringAfterLast('/').substringBeforeLast('.')
        return ImportedTrackEntryEntity(
            albumId = albumId,
            groupId = groupId,
            orderIndex = orderIndex,
            relativePath = token,
            repeatCount = repeatCount.coerceIn(AlbumManifestCodec.MIN_REPEAT, AlbumManifestCodec.MAX_REPEAT),
            mediaStoreId = -1L,
            songUri = "",
            filePath = "",
            title = displayTitle.ifBlank { token },
            artistId = -1L,
            artistName = "",
            isMissing = true
        )
    }

    fun getDocumentLastModified(context: Context, docUri: Uri): Long? {
        return runCatching {
            context.contentResolver.query(
                docUri,
                arrayOf(DocumentsContract.Document.COLUMN_LAST_MODIFIED),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
            }
        }.getOrNull()
    }

    fun readTextDocument(context: Context, docUri: Uri): String? {
        return runCatching {
            context.contentResolver.openInputStream(docUri)?.bufferedReader(Charsets.UTF_8)?.use {
                it.readText()
            }
        }.getOrNull()
    }

    fun writeManifestFile(
        context: Context,
        treeUri: Uri,
        existingManifestUri: String,
        albumName: String,
        content: String,
    ): Pair<Uri, Long>? {
        val targetFileName = sanitizeManifestFileName(albumName)
        val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)

        var docUri: Uri? = existingManifestUri.takeIf { it.isNotEmpty() }?.toUri()
        if (docUri != null) {
            val currentName = getDocumentDisplayName(context, docUri)
            if (currentName == null) {
                docUri = null
            } else if (currentName != targetFileName) {
                docUri = runCatching {
                    DocumentsContract.renameDocument(context.contentResolver, docUri!!, targetFileName)
                }.getOrNull() ?: docUri
            }
        }

        if (docUri == null) {
            docUri = findChildDocumentByName(context, treeUri, treeDocId, targetFileName)
                ?: runCatching {
                    DocumentsContract.createDocument(
                        context.contentResolver,
                        parentDocUri,
                        "text/plain",
                        targetFileName
                    )
                }.getOrNull()
        }

        val finalUri = docUri ?: return null
        val ok = runCatching {
            context.contentResolver.openOutputStream(finalUri, "wt")?.bufferedWriter(Charsets.UTF_8)?.use {
                it.write(content)
            } ?: context.contentResolver.openOutputStream(finalUri)?.bufferedWriter(Charsets.UTF_8)?.use {
                it.write(content)
            }
            true
        }.getOrDefault(false)
        if (!ok) return null

        val lastMod = getDocumentLastModified(context, finalUri) ?: System.currentTimeMillis()
        return finalUri to lastMod
    }

    fun deleteManifestDocument(context: Context, manifestDocUri: String) {
        if (manifestDocUri.isBlank()) return
        runCatching {
            DocumentsContract.deleteDocument(context.contentResolver, manifestDocUri.toUri())
        }
    }

    fun sanitizeManifestFileName(albumName: String): String {
        val cleaned = albumName.trim()
            .replace(Regex("[\\\\/:*?\"<>|]"), "_")
            .ifBlank { "album" }
        return if (cleaned.lowercase(Locale.ROOT).endsWith(".txt")) cleaned else "$cleaned.txt"
    }

    private fun getDocumentDisplayName(context: Context, docUri: Uri): String? {
        return runCatching {
            context.contentResolver.query(
                docUri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
    }

    private fun findChildDocumentByName(
        context: Context,
        treeUri: Uri,
        parentDocId: String,
        targetName: String,
    ): Uri? {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME
        )
        return runCatching {
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val docId = cursor.getString(0) ?: continue
                    val name = cursor.getString(1) ?: continue
                    if (name.equals(targetName, ignoreCase = true)) {
                        return@use DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    }
                }
                null
            }
        }.getOrNull()
    }

    private fun resolveFolderDisplayName(context: Context, treeUri: Uri, treeDocId: String): String {
        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)
        getDocumentDisplayName(context, docUri)?.takeIf { it.isNotBlank() }?.let { return it }
        return treeDocId.substringAfterLast(':').substringAfterLast('/').ifBlank { "Imported Album" }
    }

    private fun resolveFilesystemPath(treeUri: Uri, treeDocId: String): String? {
        if ("com.android.externalstorage.documents" != treeUri.authority) return null
        val parts = treeDocId.split(':', limit = 2)
        val volume = parts.getOrNull(0) ?: return null
        val rel = parts.getOrNull(1)?.trim('/') ?: ""
        val base = if (volume.equals("primary", ignoreCase = true)) {
            Environment.getExternalStorageDirectory().absolutePath
        } else {
            "/storage/$volume"
        }
        val path = if (rel.isEmpty()) base else "$base/$rel"
        return path.takeIf { File(it).exists() }
    }

    private fun loadMediaStoreSongsUnderPath(
        fsRootPath: String?,
        songRepository: RealSongRepository,
    ): Map<String, Song> {
        if (fsRootPath.isNullOrEmpty()) return emptyMap()
        val prefix = fsRootPath.trimEnd('/') + "/%"
        val cursor = songRepository.makeSongCursor(
            "_data LIKE ?",
            arrayOf(prefix),
            ignoreBlacklist = true
        )
        return songRepository.songs(cursor).associateBy { it.data.lowercase(Locale.ROOT) }
    }
}
