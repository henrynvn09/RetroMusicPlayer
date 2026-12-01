package code.name.monkey.retromusic.adapter.album

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.isVisible
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import code.name.monkey.appthemehelper.ThemeStore
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.databinding.ItemImportedGroupFooterBinding
import code.name.monkey.retromusic.databinding.ItemImportedGroupHeaderBinding
import code.name.monkey.retromusic.databinding.ItemImportedTrackEntryBinding
import code.name.monkey.retromusic.db.AlbumStructureDraftNode
import code.name.monkey.retromusic.db.ImportedAlbumWithDetails
import code.name.monkey.retromusic.db.ImportedTrackEntryEntity
import code.name.monkey.retromusic.db.ImportedTrackGroupEntity
import code.name.monkey.retromusic.helper.AlbumManifestCodec
import code.name.monkey.retromusic.util.MusicUtil
import java.util.concurrent.atomic.AtomicLong

class ImportedAlbumSequenceAdapter(
    private val listener: Listener,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    interface Listener {
        fun onPlayTrackEntry(entryId: Long)
        fun onPlayFromGroup(groupId: Long)
        fun onPlayOnlyGroup(groupId: Long)
        fun onAddSongsToGroup(groupId: Long, groupName: String)
        fun onRenameGroupRequested(groupId: Long, currentName: String)
        fun onDeleteGroupRequested(groupId: Long, groupName: String, hasSongs: Boolean)
        fun onPromptExactRepeat(currentRepeat: Int, onNewValue: (Int) -> Unit)
        fun onToggleGroupCollapsedInNormalMode(groupId: Long, collapsed: Boolean)
        fun onSelectionChanged(selectedCount: Int, hasGroupedSelection: Boolean)
        fun onDraftMutated()
    }

    data class DraftTrack(
        val tempId: Long,
        var entity: ImportedTrackEntryEntity,
    )

    data class DraftGroup(
        val tempId: Long,
        var entity: ImportedTrackGroupEntity,
        val children: MutableList<DraftTrack>,
    )

    sealed class DraftNode {
        data class Standalone(val track: DraftTrack) : DraftNode()
        data class Group(val group: DraftGroup) : DraftNode()
    }

    private sealed class FlatRow {
        abstract val stableId: Long

        data class GroupHeader(
            val group: DraftGroup,
        ) : FlatRow() {
            override val stableId: Long get() = 1_000_000_000L + group.tempId
        }

        data class TrackRow(
            val track: DraftTrack,
            val parentGroup: DraftGroup?,
            val displayIndex: Int,
        ) : FlatRow() {
            override val stableId: Long get() = 2_000_000_000L + track.tempId
        }

        data class GroupFooter(
            val group: DraftGroup,
        ) : FlatRow() {
            override val stableId: Long get() = 3_000_000_000L + group.tempId
        }
    }

    private val idGen = AtomicLong(1L)
    private val draftNodes = ArrayList<DraftNode>()
    private val flatRows = ArrayList<FlatRow>()
    private val selectedTrackIds = LinkedHashSet<Long>()

    var isEditMode: Boolean = false
        private set

    private var activePlayingEntryId: Long? = null
    private var activePlayingGroupId: Long? = null
    private var draggingGroupTempId: Long? = null
    var itemTouchHelper: ItemTouchHelper? = null

    init {
        setHasStableIds(true)
    }

    fun loadFromDetails(details: ImportedAlbumWithDetails) {
        draftNodes.clear()
        for (node in details.orderedSequence()) {
            when (node) {
                is ImportedAlbumWithDetails.SequenceNode.Standalone -> {
                    draftNodes.add(
                        DraftNode.Standalone(
                            DraftTrack(nextTempId(node.entry.entryId), node.entry)
                        )
                    )
                }
                is ImportedAlbumWithDetails.SequenceNode.Group -> {
                    val children = node.children.mapTo(ArrayList()) {
                        DraftTrack(nextTempId(it.entryId), it)
                    }
                    draftNodes.add(
                        DraftNode.Group(
                            DraftGroup(
                                tempId = nextTempId(node.group.groupId),
                                entity = node.group,
                                children = children
                            )
                        )
                    )
                }
            }
        }
        rebuildFlatRows()
    }

    private fun nextTempId(dbId: Long): Long {
        return if (dbId > 0L) dbId + idGen.incrementAndGet() * 100_000L else idGen.incrementAndGet()
    }

    fun setEditMode(enabled: Boolean) {
        if (isEditMode == enabled) return
        isEditMode = enabled
        if (!enabled) {
            selectedTrackIds.clear()
            notifySelectionState()
        }
        rebuildFlatRows()
    }

    fun setActivePlaybackIds(entryId: Long?, groupId: Long?) {
        if (activePlayingEntryId == entryId && activePlayingGroupId == groupId) return
        activePlayingEntryId = entryId
        activePlayingGroupId = groupId
        notifyDataSetChanged()
    }

    fun exportDraftNodes(albumId: Long): List<AlbumStructureDraftNode> {
        return draftNodes.mapIndexed { topIndex, node ->
            when (node) {
                is DraftNode.Standalone -> AlbumStructureDraftNode.Standalone(
                    node.track.entity.copy(
                        albumId = albumId,
                        groupId = null,
                        orderIndex = topIndex
                    )
                )
                is DraftNode.Group -> AlbumStructureDraftNode.Group(
                    group = node.group.entity.copy(
                        albumId = albumId,
                        orderIndex = topIndex
                    ),
                    children = node.group.children.mapIndexed { childIndex, child ->
                        child.entity.copy(
                            albumId = albumId,
                            orderIndex = childIndex
                        )
                    }
                )
            }
        }
    }

    fun existingGroups(): List<Pair<Long, String>> {
        return draftNodes.filterIsInstance<DraftNode.Group>().map {
            it.group.tempId to it.group.entity.name
        }
    }

    fun findGroupTempIdByDbId(groupDbId: Long): Long? {
        return draftNodes.filterIsInstance<DraftNode.Group>()
            .firstOrNull { it.group.entity.groupId == groupDbId || it.group.tempId == groupDbId }
            ?.group?.tempId
    }

    fun appendEntries(entries: List<ImportedTrackEntryEntity>, targetGroupTempId: Long? = null) {
        if (entries.isEmpty()) return
        if (targetGroupTempId != null) {
            val groupNode = draftNodes.filterIsInstance<DraftNode.Group>()
                .firstOrNull { it.group.tempId == targetGroupTempId }
            if (groupNode != null) {
                groupNode.group.entity = groupNode.group.entity.copy(collapsed = false)
                for (e in entries) {
                    groupNode.group.children.add(DraftTrack(idGen.incrementAndGet(), e))
                }
                rebuildFlatRows()
                listener.onDraftMutated()
                return
            }
        }
        for (e in entries) {
            draftNodes.add(DraftNode.Standalone(DraftTrack(idGen.incrementAndGet(), e)))
        }
        rebuildFlatRows()
        listener.onDraftMutated()
    }

    fun appendGroupWithEntries(groupName: String, entries: List<ImportedTrackEntryEntity>) {
        val groupTempId = idGen.incrementAndGet()
        val group = DraftGroup(
            tempId = groupTempId,
            entity = ImportedTrackGroupEntity(albumId = 0L, name = groupName, repeatCount = 1),
            children = entries.mapTo(ArrayList()) { DraftTrack(idGen.incrementAndGet(), it) }
        )
        draftNodes.add(DraftNode.Group(group))
        rebuildFlatRows()
        listener.onDraftMutated()
    }

    fun createNewGroup(name: String, wrapSelectedIfAny: Boolean = true) {
        if (wrapSelectedIfAny && selectedTrackIds.isNotEmpty()) {
            createGroupFromSelected(name)
            return
        }
        val group = DraftGroup(
            tempId = idGen.incrementAndGet(),
            entity = ImportedTrackGroupEntity(albumId = 0L, name = name, repeatCount = 1),
            children = ArrayList()
        )
        draftNodes.add(0, DraftNode.Group(group))
        rebuildFlatRows()
        listener.onDraftMutated()
    }

    fun renameGroup(groupTempId: Long, newName: String) {
        val groupNode = draftNodes.filterIsInstance<DraftNode.Group>()
            .firstOrNull { it.group.tempId == groupTempId } ?: return
        groupNode.group.entity = groupNode.group.entity.copy(name = newName)
        rebuildFlatRows()
        listener.onDraftMutated()
    }

    fun removeGroup(groupTempId: Long, keepSongs: Boolean) {
        val idx = draftNodes.indexOfFirst {
            it is DraftNode.Group && it.group.tempId == groupTempId
        }
        if (idx < 0) return
        val groupNode = draftNodes.removeAt(idx) as DraftNode.Group
        if (keepSongs) {
            val ungrouped = groupNode.group.children.map {
                DraftNode.Standalone(DraftTrack(it.tempId, it.entity.copy(groupId = null)))
            }
            draftNodes.addAll(idx, ungrouped)
        } else {
            groupNode.group.children.forEach { selectedTrackIds.remove(it.tempId) }
            notifySelectionState()
        }
        rebuildFlatRows()
        listener.onDraftMutated()
    }

    fun createGroupFromSelected(groupName: String) {
        if (selectedTrackIds.isEmpty()) return
        val extracted = ArrayList<DraftTrack>()
        var insertAtTopIndex = -1

        val iterator = draftNodes.listIterator()
        var currentTopIdx = 0
        while (iterator.hasNext()) {
            when (val node = iterator.next()) {
                is DraftNode.Standalone -> {
                    if (node.track.tempId in selectedTrackIds) {
                        if (insertAtTopIndex < 0) insertAtTopIndex = currentTopIdx
                        extracted.add(node.track)
                        iterator.remove()
                        continue
                    }
                }
                is DraftNode.Group -> {
                    val childIt = node.group.children.iterator()
                    while (childIt.hasNext()) {
                        val c = childIt.next()
                        if (c.tempId in selectedTrackIds) {
                            if (insertAtTopIndex < 0) insertAtTopIndex = currentTopIdx + 1
                            extracted.add(c)
                            childIt.remove()
                        }
                    }
                }
            }
            currentTopIdx++
        }

        if (extracted.isNotEmpty()) {
            val safeIdx = insertAtTopIndex.coerceIn(0, draftNodes.size)
            draftNodes.add(
                safeIdx,
                DraftNode.Group(
                    DraftGroup(
                        tempId = idGen.incrementAndGet(),
                        entity = ImportedTrackGroupEntity(
                            albumId = 0L,
                            name = groupName,
                            repeatCount = 1
                        ),
                        children = extracted
                    )
                )
            )
        }
        clearSelection()
        rebuildFlatRows()
        listener.onDraftMutated()
    }

    fun moveSelectedToGroup(targetGroupTempId: Long) {
        val targetGroup = draftNodes.filterIsInstance<DraftNode.Group>()
            .firstOrNull { it.group.tempId == targetGroupTempId }?.group ?: return
        val extracted = ArrayList<DraftTrack>()

        val iterator = draftNodes.iterator()
        while (iterator.hasNext()) {
            when (val node = iterator.next()) {
                is DraftNode.Standalone -> {
                    if (node.track.tempId in selectedTrackIds) {
                        extracted.add(node.track)
                        iterator.remove()
                    }
                }
                is DraftNode.Group -> {
                    if (node.group.tempId != targetGroupTempId) {
                        val childIt = node.group.children.iterator()
                        while (childIt.hasNext()) {
                            val c = childIt.next()
                            if (c.tempId in selectedTrackIds) {
                                extracted.add(c)
                                childIt.remove()
                            }
                        }
                    }
                }
            }
        }
        targetGroup.entity = targetGroup.entity.copy(collapsed = false)
        targetGroup.children.addAll(extracted)
        clearSelection()
        rebuildFlatRows()
        listener.onDraftMutated()
    }

    fun ungroupSelected() {
        if (selectedTrackIds.isEmpty()) return
        val updated = ArrayList<DraftNode>()
        for (node in draftNodes) {
            when (node) {
                is DraftNode.Standalone -> updated.add(node)
                is DraftNode.Group -> {
                    val popped = ArrayList<DraftTrack>()
                    val childIt = node.group.children.iterator()
                    while (childIt.hasNext()) {
                        val c = childIt.next()
                        if (c.tempId in selectedTrackIds) {
                            popped.add(DraftTrack(c.tempId, c.entity.copy(groupId = null)))
                            childIt.remove()
                        }
                    }
                    updated.add(node)
                    popped.forEach { updated.add(DraftNode.Standalone(it)) }
                }
            }
        }
        draftNodes.clear()
        draftNodes.addAll(updated)
        clearSelection()
        rebuildFlatRows()
        listener.onDraftMutated()
    }

    fun duplicateSelected() {
        if (selectedTrackIds.isEmpty()) return
        val updated = ArrayList<DraftNode>()
        for (node in draftNodes) {
            when (node) {
                is DraftNode.Standalone -> {
                    updated.add(node)
                    if (node.track.tempId in selectedTrackIds) {
                        updated.add(
                            DraftNode.Standalone(
                                DraftTrack(
                                    idGen.incrementAndGet(),
                                    node.track.entity.copy(entryId = 0L)
                                )
                            )
                        )
                    }
                }
                is DraftNode.Group -> {
                    val newChildren = ArrayList<DraftTrack>()
                    for (c in node.group.children) {
                        newChildren.add(c)
                        if (c.tempId in selectedTrackIds) {
                            newChildren.add(
                                DraftTrack(idGen.incrementAndGet(), c.entity.copy(entryId = 0L))
                            )
                        }
                    }
                    node.group.children.clear()
                    node.group.children.addAll(newChildren)
                    updated.add(node)
                }
            }
        }
        draftNodes.clear()
        draftNodes.addAll(updated)
        clearSelection()
        rebuildFlatRows()
        listener.onDraftMutated()
    }

    fun setRepeatForSelected(repeatCount: Int) {
        val clamped = repeatCount.coerceIn(AlbumManifestCodec.MIN_REPEAT, AlbumManifestCodec.MAX_REPEAT)
        for (node in draftNodes) {
            when (node) {
                is DraftNode.Standalone -> {
                    if (node.track.tempId in selectedTrackIds) {
                        node.track.entity = node.track.entity.copy(repeatCount = clamped)
                    }
                }
                is DraftNode.Group -> {
                    for (c in node.group.children) {
                        if (c.tempId in selectedTrackIds) {
                            c.entity = c.entity.copy(repeatCount = clamped)
                        }
                    }
                }
            }
        }
        clearSelection()
        rebuildFlatRows()
        listener.onDraftMutated()
    }

    fun removeSelected() {
        if (selectedTrackIds.isEmpty()) return
        val it = draftNodes.iterator()
        while (it.hasNext()) {
            when (val node = it.next()) {
                is DraftNode.Standalone -> {
                    if (node.track.tempId in selectedTrackIds) it.remove()
                }
                is DraftNode.Group -> {
                    node.group.children.removeAll { c -> c.tempId in selectedTrackIds }
                }
            }
        }
        clearSelection()
        rebuildFlatRows()
        listener.onDraftMutated()
    }

    fun clearSelection() {
        selectedTrackIds.clear()
        notifySelectionState()
        notifyDataSetChanged()
    }

    private fun notifySelectionState() {
        val hasGrouped = draftNodes.filterIsInstance<DraftNode.Group>().any { g ->
            g.group.children.any { it.tempId in selectedTrackIds }
        }
        listener.onSelectionChanged(selectedTrackIds.size, hasGrouped)
    }

    @SuppressLint("NotifyDataSetChanged")
    private fun rebuildFlatRows() {
        flatRows.clear()
        var trackIndex = 1
        for (node in draftNodes) {
            when (node) {
                is DraftNode.Standalone -> {
                    flatRows.add(FlatRow.TrackRow(node.track, null, trackIndex++))
                }
                is DraftNode.Group -> {
                    val g = node.group
                    flatRows.add(FlatRow.GroupHeader(g))
                    val effectivelyCollapsed = g.entity.collapsed || draggingGroupTempId == g.tempId
                    if (!effectivelyCollapsed) {
                        for (child in g.children) {
                            flatRows.add(FlatRow.TrackRow(child, g, trackIndex++))
                        }
                        if (isEditMode) {
                            flatRows.add(FlatRow.GroupFooter(g))
                        }
                    } else {
                        trackIndex += g.children.size
                    }
                }
            }
        }
        notifyDataSetChanged()
    }

    fun onItemMove(fromPosition: Int, toPosition: Int): Boolean {
        if (!isEditMode || fromPosition !in flatRows.indices || toPosition !in flatRows.indices) {
            return false
        }
        val moving = flatRows[fromPosition]
        val target = flatRows[toPosition]

        when (moving) {
            is FlatRow.GroupFooter -> return false
            is FlatRow.GroupHeader -> {
                if (draggingGroupTempId != moving.group.tempId) {
                    draggingGroupTempId = moving.group.tempId
                    rebuildFlatRows()
                    return false
                }
                // Only swap at top-level boundaries
                if (target is FlatRow.TrackRow && target.parentGroup != null) return false
                if (target is FlatRow.GroupFooter) return false

                val fromNodeIdx = draftNodes.indexOfFirst {
                    it is DraftNode.Group && it.group.tempId == moving.group.tempId
                }
                val toNodeIdx = when (target) {
                    is FlatRow.GroupHeader -> draftNodes.indexOfFirst {
                        it is DraftNode.Group && it.group.tempId == target.group.tempId
                    }
                    is FlatRow.TrackRow -> draftNodes.indexOfFirst {
                        it is DraftNode.Standalone && it.track.tempId == target.track.tempId
                    }
                    is FlatRow.GroupFooter -> -1
                }
                if (fromNodeIdx < 0 || toNodeIdx < 0 || fromNodeIdx == toNodeIdx) return false
                val removed = draftNodes.removeAt(fromNodeIdx)
                draftNodes.add(toNodeIdx, removed)
                flatRows.removeAt(fromPosition)
                flatRows.add(toPosition, moving)
                notifyItemMoved(fromPosition, toPosition)
                listener.onDraftMutated()
                return true
            }

            is FlatRow.TrackRow -> {
                flatRows.removeAt(fromPosition)
                flatRows.add(toPosition, moving)
                reconstructDraftFromFlatRows()
                notifyItemMoved(fromPosition, toPosition)
                // Refresh moved item's visual group indentation
                notifyItemChanged(toPosition)
                listener.onDraftMutated()
                return true
            }
        }
    }

    fun onDragReleased() {
        if (draggingGroupTempId != null) {
            draggingGroupTempId = null
        }
        rebuildFlatRows()
    }

    private fun reconstructDraftFromFlatRows() {
        val collapsedChildrenByGroup = draftNodes.filterIsInstance<DraftNode.Group>()
            .filter { it.group.entity.collapsed || draggingGroupTempId == it.group.tempId }
            .associate { it.group.tempId to ArrayList(it.group.children) }

        val rebuilt = ArrayList<DraftNode>()
        var openGroup: DraftGroup? = null

        for (row in flatRows) {
            when (row) {
                is FlatRow.GroupHeader -> {
                    val g = row.group
                    val preserved = collapsedChildrenByGroup[g.tempId]
                    if (preserved != null) {
                        g.children.clear()
                        g.children.addAll(preserved)
                        rebuilt.add(DraftNode.Group(g))
                        openGroup = null
                    } else {
                        g.children.clear()
                        rebuilt.add(DraftNode.Group(g))
                        openGroup = g
                    }
                }
                is FlatRow.GroupFooter -> {
                    if (openGroup?.tempId == row.group.tempId) {
                        openGroup = null
                    }
                }
                is FlatRow.TrackRow -> {
                    if (openGroup != null) {
                        openGroup.children.add(row.track)
                        flatRows[flatRows.indexOf(row)] = row.copy(parentGroup = openGroup)
                    } else {
                        rebuilt.add(DraftNode.Standalone(row.track))
                        flatRows[flatRows.indexOf(row)] = row.copy(parentGroup = null)
                    }
                }
            }
        }
        draftNodes.clear()
        draftNodes.addAll(rebuilt)
    }

    override fun getItemCount(): Int = flatRows.size

    override fun getItemId(position: Int): Long = flatRows[position].stableId

    override fun getItemViewType(position: Int): Int = when (flatRows[position]) {
        is FlatRow.GroupHeader -> VIEW_GROUP_HEADER
        is FlatRow.TrackRow -> VIEW_TRACK
        is FlatRow.GroupFooter -> VIEW_GROUP_FOOTER
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            VIEW_GROUP_HEADER -> GroupHeaderVH(
                ItemImportedGroupHeaderBinding.inflate(inflater, parent, false)
            )
            VIEW_GROUP_FOOTER -> GroupFooterVH(
                ItemImportedGroupFooterBinding.inflate(inflater, parent, false)
            )
            else -> TrackEntryVH(
                ItemImportedTrackEntryBinding.inflate(inflater, parent, false)
            )
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = flatRows[position]) {
            is FlatRow.GroupHeader -> (holder as GroupHeaderVH).bind(row)
            is FlatRow.GroupFooter -> (holder as GroupFooterVH).bind(row)
            is FlatRow.TrackRow -> (holder as TrackEntryVH).bind(row)
        }
    }

    private inner class GroupHeaderVH(
        private val binding: ItemImportedGroupHeaderBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        @SuppressLint("ClickableViewAccessibility")
        fun bind(row: FlatRow.GroupHeader) {
            val ctx = binding.root.context
            val g = row.group
            val entity = g.entity
            val isActiveGroup = entity.groupId > 0L && entity.groupId == activePlayingGroupId
            val accent = ThemeStore.accentColor(ctx)

            binding.dragHandle.isVisible = isEditMode
            binding.editControls.isVisible = isEditMode
            binding.repeatBadge.isVisible = !isEditMode
            binding.groupMenuButton.isVisible = !isEditMode

            binding.collapseIcon.setImageResource(
                if (entity.collapsed) R.drawable.ic_keyboard_arrow_right
                else R.drawable.ic_keyboard_arrow_down
            )
            binding.groupTitle.text = entity.name
            binding.groupTitle.setTextColor(
                if (isActiveGroup) accent else binding.groupSubtitle.currentTextColor.let {
                    ctx.obtainStyledAttributes(intArrayOf(android.R.attr.textColorPrimary))
                        .run { val c = getColor(0, accent); recycle(); c }
                }
            )
            binding.groupSubtitle.text = MusicUtil.getSongCountString(ctx, g.children.size)
            binding.repeatBadge.text = "×${entity.repeatCount}"
            binding.repeatValueText.text = entity.repeatCount.toString()
            binding.root.alpha = if (entity.repeatCount == 0) 0.55f else 1.0f

            binding.collapseIcon.setOnClickListener {
                val nextCollapsed = !g.entity.collapsed
                g.entity = g.entity.copy(collapsed = nextCollapsed)
                if (!isEditMode && g.entity.groupId > 0L) {
                    listener.onToggleGroupCollapsedInNormalMode(g.entity.groupId, nextCollapsed)
                }
                rebuildFlatRows()
            }

            binding.groupTitleContainer.setOnClickListener {
                if (isEditMode) {
                    listener.onRenameGroupRequested(g.tempId, g.entity.name)
                } else if (g.entity.groupId > 0L) {
                    listener.onPlayFromGroup(g.entity.groupId)
                }
            }

            binding.repeatBadge.setOnClickListener {
                listener.onPromptExactRepeat(g.entity.repeatCount) { newVal ->
                    g.entity = g.entity.copy(repeatCount = newVal)
                    rebuildFlatRows()
                    listener.onDraftMutated()
                }
            }

            binding.groupMenuButton.setOnClickListener { anchor ->
                val popup = PopupMenu(ctx, anchor)
                popup.menu.add(0, 1, 0, R.string.play_from_group)
                popup.menu.add(0, 2, 1, R.string.play_only_group)
                popup.menu.add(0, 3, 2, R.string.add_songs_to_group)
                popup.setOnMenuItemClickListener { item ->
                    when (item.itemId) {
                        1 -> if (g.entity.groupId > 0L) listener.onPlayFromGroup(g.entity.groupId)
                        2 -> if (g.entity.groupId > 0L) listener.onPlayOnlyGroup(g.entity.groupId)
                        3 -> listener.onAddSongsToGroup(g.tempId, g.entity.name)
                    }
                    true
                }
                popup.show()
            }

            binding.addToGroupButton.setOnClickListener {
                listener.onAddSongsToGroup(g.tempId, g.entity.name)
            }
            binding.minusButton.setOnClickListener {
                val next = (g.entity.repeatCount - 1).coerceAtLeast(AlbumManifestCodec.MIN_REPEAT)
                g.entity = g.entity.copy(repeatCount = next)
                binding.repeatValueText.text = next.toString()
                binding.root.alpha = if (next == 0) 0.55f else 1.0f
                listener.onDraftMutated()
            }
            binding.plusButton.setOnClickListener {
                val next = (g.entity.repeatCount + 1).coerceAtMost(AlbumManifestCodec.MAX_REPEAT)
                g.entity = g.entity.copy(repeatCount = next)
                binding.repeatValueText.text = next.toString()
                binding.root.alpha = 1.0f
                listener.onDraftMutated()
            }
            binding.repeatValueText.setOnClickListener {
                listener.onPromptExactRepeat(g.entity.repeatCount) { newVal ->
                    g.entity = g.entity.copy(repeatCount = newVal)
                    rebuildFlatRows()
                    listener.onDraftMutated()
                }
            }
            binding.deleteGroupButton.setOnClickListener {
                listener.onDeleteGroupRequested(g.tempId, g.entity.name, g.children.isNotEmpty())
            }

            binding.dragHandle.setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN && isEditMode) {
                    draggingGroupTempId = g.tempId
                    itemTouchHelper?.startDrag(this)
                    true
                } else {
                    false
                }
            }
        }
    }

    private inner class GroupFooterVH(
        private val binding: ItemImportedGroupFooterBinding,
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(row: FlatRow.GroupFooter) {
            binding.footerHintText.text =
                "${binding.root.context.getString(R.string.drag_songs_here_to_group)} (${row.group.entity.name})"
            binding.root.setOnClickListener {
                listener.onAddSongsToGroup(row.group.tempId, row.group.entity.name)
            }
        }
    }

    private inner class TrackEntryVH(
        private val binding: ItemImportedTrackEntryBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        @SuppressLint("ClickableViewAccessibility")
        fun bind(row: FlatRow.TrackRow) {
            val ctx = binding.root.context
            val track = row.track
            val entry = track.entity
            val isGrouped = row.parentGroup != null
            val isSelected = track.tempId in selectedTrackIds
            val isPlaying = entry.entryId > 0L && entry.entryId == activePlayingEntryId
            val accent = ThemeStore.accentColor(ctx)

            binding.groupIndentBar.isVisible = isGrouped
            binding.dragHandle.isVisible = isEditMode
            binding.selectCheckBox.isVisible = isEditMode
            binding.selectCheckBox.isChecked = isSelected
            binding.indexText.isVisible = !isEditMode
            binding.indexText.text = row.displayIndex.toString()

            binding.editControls.isVisible = isEditMode
            binding.repeatBadge.isVisible = !isEditMode

            binding.songTitle.text = entry.title
            binding.songSubtitle.text = if (entry.isMissing) {
                "Missing: ${entry.relativePath}"
            } else {
                MusicUtil.buildInfoString(
                    entry.artistName,
                    MusicUtil.getReadableDurationString(entry.duration)
                )
            }

            val defaultTitleColor = ctx.obtainStyledAttributes(intArrayOf(android.R.attr.textColorPrimary))
                .run { val c = getColor(0, accent); recycle(); c }
            binding.songTitle.setTextColor(if (isPlaying) accent else defaultTitleColor)
            binding.indexText.setTextColor(if (isPlaying) accent else binding.songSubtitle.currentTextColor)

            binding.repeatBadge.text = "×${entry.repeatCount}"
            binding.repeatValueText.text = entry.repeatCount.toString()

            val muted = entry.isMissing || entry.repeatCount == 0 ||
                (row.parentGroup?.entity?.repeatCount == 0)
            binding.root.alpha = if (muted) 0.5f else 1.0f
            binding.root.isActivated = isSelected

            binding.root.setOnClickListener {
                if (isEditMode) {
                    toggleTrackSelected(track.tempId)
                } else if (!entry.isMissing && entry.entryId > 0L) {
                    listener.onPlayTrackEntry(entry.entryId)
                }
            }

            binding.root.setOnLongClickListener {
                if (!isEditMode) {
                    setEditMode(true)
                }
                toggleTrackSelected(track.tempId)
                true
            }

            binding.repeatBadge.setOnClickListener {
                listener.onPromptExactRepeat(entry.repeatCount) { newVal ->
                    track.entity = track.entity.copy(repeatCount = newVal)
                    rebuildFlatRows()
                    listener.onDraftMutated()
                }
            }

            binding.minusButton.setOnClickListener {
                val next = (track.entity.repeatCount - 1).coerceAtLeast(AlbumManifestCodec.MIN_REPEAT)
                track.entity = track.entity.copy(repeatCount = next)
                binding.repeatValueText.text = next.toString()
                binding.root.alpha = if (next == 0 || track.entity.isMissing) 0.5f else 1.0f
                listener.onDraftMutated()
            }
            binding.plusButton.setOnClickListener {
                val next = (track.entity.repeatCount + 1).coerceAtMost(AlbumManifestCodec.MAX_REPEAT)
                track.entity = track.entity.copy(repeatCount = next)
                binding.repeatValueText.text = next.toString()
                binding.root.alpha = if (track.entity.isMissing) 0.5f else 1.0f
                listener.onDraftMutated()
            }
            binding.repeatValueText.setOnClickListener {
                listener.onPromptExactRepeat(track.entity.repeatCount) { newVal ->
                    track.entity = track.entity.copy(repeatCount = newVal)
                    rebuildFlatRows()
                    listener.onDraftMutated()
                }
            }
            binding.deleteEntryButton.setOnClickListener {
                selectedTrackIds.remove(track.tempId)
                draftNodes.removeAll { it is DraftNode.Standalone && it.track.tempId == track.tempId }
                draftNodes.filterIsInstance<DraftNode.Group>().forEach { g ->
                    g.group.children.removeAll { c -> c.tempId == track.tempId }
                }
                notifySelectionState()
                rebuildFlatRows()
                listener.onDraftMutated()
            }

            binding.dragHandle.setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN && isEditMode) {
                    draggingGroupTempId = null
                    itemTouchHelper?.startDrag(this)
                    true
                } else {
                    false
                }
            }
        }

        private fun toggleTrackSelected(tempId: Long) {
            if (!selectedTrackIds.add(tempId)) {
                selectedTrackIds.remove(tempId)
            }
            notifySelectionState()
            notifyDataSetChanged()
        }
    }

    companion object {
        private const val VIEW_GROUP_HEADER = 1
        private const val VIEW_TRACK = 2
        private const val VIEW_GROUP_FOOTER = 3
    }
}
