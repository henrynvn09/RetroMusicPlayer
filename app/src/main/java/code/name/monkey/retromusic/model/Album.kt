/*
 * Copyright (c) 2019 Hemanth Savarala.
 *
 * Licensed under the GNU General Public License v3
 *
 * This is free software: you can redistribute it and/or modify it under
 * the terms of the GNU General Public License as published by
 *  the Free Software Foundation either version 3 of the License, or (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 */

package code.name.monkey.retromusic.model

data class Album(
    val id: Long,
    val songs: List<Song>,
    val customTitle: String? = null,
    val lastPlayed: Long = 0L,
    val dateImported: Long = 0L,
    val coverUri: String? = null,
    val folderUri: String? = null,
    val groupCount: Int = 0,
    val totalEntryCount: Int = 0,
) {

    val title: String
        get() = customTitle ?: safeGetFirstSong().albumName

    val artistId: Long
        get() = safeGetFirstSong().artistId

    val artistName: String
        get() {
            if (customTitle != null) {
                val distinctArtists = songs.map { it.artistName }.filter { it.isNotBlank() }.distinct()
                return when {
                    distinctArtists.isEmpty() -> ""
                    distinctArtists.size == 1 -> distinctArtists.first()
                    else -> distinctArtists.take(2).joinToString(", ")
                }
            }
            return safeGetFirstSong().artistName
        }

    val year: Int
        get() = safeGetFirstSong().year

    val dateModified: Long
        get() = if (dateImported > 0L) dateImported / 1000L else safeGetFirstSong().dateModified

    val songCount: Int
        get() = if (totalEntryCount > 0) totalEntryCount else songs.size

    val albumArtist: String?
        get() = if (customTitle != null) artistName else safeGetFirstSong().albumArtist

    fun safeGetFirstSong(): Song {
        return songs.firstOrNull() ?: Song.emptySong
    }

    companion object {
        val empty = Album(-1, emptyList())
    }

}
