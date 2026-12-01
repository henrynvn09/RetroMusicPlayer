package code.name.monkey.retromusic.helper

import androidx.core.content.edit
import androidx.preference.PreferenceManager
import code.name.monkey.retromusic.App
import code.name.monkey.retromusic.db.ImportedAlbumWithDetails
import code.name.monkey.retromusic.model.Song
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

object ImportedQueueTracker {

    const val MAX_UNROLLED_QUEUE_SIZE = 5000
    private const val PREF_KEY_UNROLLED_ITEMS = "imported_unrolled_queue_items_v1"

    @androidx.annotation.Keep
    data class UnrolledPlayItem(
        val albumId: Long,
        val entryId: Long,
        val groupId: Long?,
        val groupName: String?,
        val groupPass: Int,
        val groupTotalPasses: Int,
        val entryPass: Int,
        val entryTotalPasses: Int,
        val songId: Long,
    ) {
        fun progressBadge(): String? {
            val hasGroup = groupId != null && !groupName.isNullOrBlank()
            val hasSongRep = entryTotalPasses > 1
            return when {
                hasGroup && hasSongRep ->
                    "$groupName ($groupPass/$groupTotalPasses) • Rep $entryPass/$entryTotalPasses"
                hasGroup ->
                    "$groupName ($groupPass/$groupTotalPasses)"
                hasSongRep ->
                    "Rep $entryPass/$entryTotalPasses"
                else -> null
            }
        }
    }

    @Volatile
    private var cachedItems: List<UnrolledPlayItem>? = null

    private fun loadItems(): List<UnrolledPlayItem> {
        cachedItems?.let { return it }
        val prefs = PreferenceManager.getDefaultSharedPreferences(App.getContext())
        val raw = prefs.getString(PREF_KEY_UNROLLED_ITEMS, null)
        if (raw.isNullOrBlank()) {
            cachedItems = emptyList()
            return emptyList()
        }
        val parsed: List<UnrolledPlayItem> = runCatching {
            val type = object : TypeToken<List<UnrolledPlayItem>>() {}.type
            Gson().fromJson<List<UnrolledPlayItem>>(raw, type)
        }.getOrNull().orEmpty()
        cachedItems = parsed
        return parsed
    }

    fun setActiveUnrolledQueue(items: List<UnrolledPlayItem>) {
        cachedItems = items
        val prefs = PreferenceManager.getDefaultSharedPreferences(App.getContext())
        prefs.edit {
            if (items.isEmpty()) {
                remove(PREF_KEY_UNROLLED_ITEMS)
            } else {
                putString(PREF_KEY_UNROLLED_ITEMS, Gson().toJson(items))
            }
        }
    }

    fun clear() {
        setActiveUnrolledQueue(emptyList())
    }

    fun itemAt(position: Int, song: Song?): UnrolledPlayItem? {
        if (song == null || position < 0) return null
        val list = loadItems()
        val item = list.getOrNull(position) ?: return null
        return if (item.songId == song.id) item else null
    }

    fun activeItem(): UnrolledPlayItem? {
        val pos = MusicPlayerRemote.position
        val song = MusicPlayerRemote.currentSong
        return itemAt(pos, song)
    }

    fun unroll(
        details: ImportedAlbumWithDetails,
        startFromEntryId: Long? = null,
        startFromGroupId: Long? = null,
        onlyGroupId: Long? = null,
    ): Pair<List<Song>, List<UnrolledPlayItem>> {
        val songs = ArrayList<Song>()
        val items = ArrayList<UnrolledPlayItem>()
        var started = startFromEntryId == null && startFromGroupId == null

        for (node in details.orderedSequence()) {
            if (songs.size >= MAX_UNROLLED_QUEUE_SIZE) break

            when (node) {
                is ImportedAlbumWithDetails.SequenceNode.Standalone -> {
                    if (onlyGroupId != null) continue
                    val entry = node.entry
                    if (!started && startFromEntryId == entry.entryId) {
                        started = true
                    }
                    if (!started || entry.isMissing || entry.repeatCount <= 0) continue

                    val song = entry.toSong()
                    val reps = entry.repeatCount
                    for (ePass in 1..reps) {
                        if (songs.size >= MAX_UNROLLED_QUEUE_SIZE) break
                        songs.add(song)
                        items.add(
                            UnrolledPlayItem(
                                albumId = details.album.id,
                                entryId = entry.entryId,
                                groupId = null,
                                groupName = null,
                                groupPass = 1,
                                groupTotalPasses = 1,
                                entryPass = ePass,
                                entryTotalPasses = reps,
                                songId = song.id
                            )
                        )
                    }
                }

                is ImportedAlbumWithDetails.SequenceNode.Group -> {
                    val group = node.group
                    if (onlyGroupId != null && group.groupId != onlyGroupId) continue
                    if (!started && startFromGroupId == group.groupId) {
                        started = true
                    }

                    val hasTargetChild = !started && startFromEntryId != null &&
                        node.children.any { it.entryId == startFromEntryId }

                    if (!started && !hasTargetChild) continue
                    if (group.repeatCount <= 0) {
                        if (hasTargetChild) started = true
                        continue
                    }

                    val playableChildren = node.children.filter { !it.isMissing && it.repeatCount > 0 }
                    if (playableChildren.isEmpty()) {
                        if (hasTargetChild) started = true
                        continue
                    }

                    val gReps = group.repeatCount
                    for (gPass in 1..gReps) {
                        if (songs.size >= MAX_UNROLLED_QUEUE_SIZE) break
                        for (child in node.children) {
                            if (songs.size >= MAX_UNROLLED_QUEUE_SIZE) break
                            if (!started && startFromEntryId == child.entryId) {
                                started = true
                            }
                            if (!started || child.isMissing || child.repeatCount <= 0) continue

                            val song = child.toSong()
                            val cReps = child.repeatCount
                            for (ePass in 1..cReps) {
                                if (songs.size >= MAX_UNROLLED_QUEUE_SIZE) break
                                songs.add(song)
                                items.add(
                                    UnrolledPlayItem(
                                        albumId = details.album.id,
                                        entryId = child.entryId,
                                        groupId = group.groupId,
                                        groupName = group.name,
                                        groupPass = gPass,
                                        groupTotalPasses = gReps,
                                        entryPass = ePass,
                                        entryTotalPasses = cReps,
                                        songId = song.id
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }
        return songs to items
    }

    fun countTotalUnrolledPlays(details: ImportedAlbumWithDetails): Int {
        var total = 0
        for (node in details.orderedSequence()) {
            when (node) {
                is ImportedAlbumWithDetails.SequenceNode.Standalone -> {
                    if (!node.entry.isMissing && node.entry.repeatCount > 0) {
                        total += node.entry.repeatCount
                    }
                }
                is ImportedAlbumWithDetails.SequenceNode.Group -> {
                    if (node.group.repeatCount > 0) {
                        val singlePass = node.children
                            .filter { !it.isMissing && it.repeatCount > 0 }
                            .sumOf { it.repeatCount }
                        total += singlePass * node.group.repeatCount
                    }
                }
            }
        }
        return total
    }
}
