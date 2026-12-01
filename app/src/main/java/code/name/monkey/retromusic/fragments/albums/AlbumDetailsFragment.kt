package code.name.monkey.retromusic.fragments.albums

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.navigation.fragment.navArgs
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import code.name.monkey.appthemehelper.common.ATHToolbarActivity.getToolbarBackgroundColor
import code.name.monkey.appthemehelper.util.ToolbarContentTintHelper
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.adapter.album.ImportedAlbumSequenceAdapter
import code.name.monkey.retromusic.databinding.FragmentAlbumDetailsBinding
import code.name.monkey.retromusic.db.ImportedAlbumWithDetails
import code.name.monkey.retromusic.dialogs.FolderSongPickerDialog
import code.name.monkey.retromusic.extensions.applyColor
import code.name.monkey.retromusic.extensions.materialDialog
import code.name.monkey.retromusic.extensions.showToast
import code.name.monkey.retromusic.extensions.surfaceColor
import code.name.monkey.retromusic.fragments.base.AbsMainActivityFragment
import code.name.monkey.retromusic.glide.RetroGlideExtension
import code.name.monkey.retromusic.glide.RetroGlideExtension.albumCoverOptions
import code.name.monkey.retromusic.glide.RetroGlideExtension.asBitmapPalette
import code.name.monkey.retromusic.glide.SingleColorTarget
import code.name.monkey.retromusic.helper.AlbumManifestCodec
import code.name.monkey.retromusic.helper.ImportedQueueTracker
import code.name.monkey.retromusic.helper.MusicPlayerRemote
import code.name.monkey.retromusic.util.MusicUtil
import com.afollestad.materialdialogs.input.input
import com.bumptech.glide.Glide
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.shape.MaterialShapeDrawable
import com.google.android.material.transition.MaterialArcMotion
import com.google.android.material.transition.MaterialContainerTransform
import kotlinx.coroutines.launch
import org.koin.androidx.viewmodel.ext.android.viewModel
import org.koin.core.parameter.parametersOf

class AlbumDetailsFragment : AbsMainActivityFragment(R.layout.fragment_album_details),
    ImportedAlbumSequenceAdapter.Listener {

    private var _binding: FragmentAlbumDetailsBinding? = null
    private val binding get() = _binding!!

    private val arguments by navArgs<AlbumDetailsFragmentArgs>()
    private val detailsViewModel by viewModel<AlbumDetailsViewModel> {
        parametersOf(arguments.extraAlbumId)
    }

    private lateinit var sequenceAdapter: ImportedAlbumSequenceAdapter
    private var latestDetails: ImportedAlbumWithDetails? = null
    private var workingAlbumName: String = ""
    private var isDirtyInEditMode: Boolean = false
    private var pendingGroupTargetTempId: Long? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sharedElementEnterTransition = MaterialContainerTransform().apply {
            drawingViewId = R.id.fragment_container
            scrimColor = Color.TRANSPARENT
            setAllContainerColors(surfaceColor())
            setPathMotion(MaterialArcMotion())
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        _binding = FragmentAlbumDetailsBinding.bind(view)
        mainActivity.addMusicServiceEventListener(this)
        mainActivity.setSupportActionBar(binding.toolbar)
        binding.toolbar.title = " "
        binding.artistImage.isVisible = false
        binding.albumCoverContainer.transitionName = arguments.extraAlbumId.toString()
        postponeEnterTransition()

        setupSequenceRecyclerView()
        setupControls()
        setupPickerResultListener()

        if (savedInstanceState == null && arguments.extraStartEditMode) {
            setEditMode(true)
        }

        requireActivity().onBackPressedDispatcher.addCallback(
            viewLifecycleOwner,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (sequenceAdapter.isEditMode) {
                        finishEditModeAndSave()
                    } else {
                        isEnabled = false
                        requireActivity().onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        )

        detailsViewModel.albumDetails.observe(viewLifecycleOwner) { details ->
            view.doOnPreDraw { startPostponedEnterTransition() }
            if (details == null) {
                findNavController().navigateUp()
                return@observe
            }
            latestDetails = details
            if (!sequenceAdapter.isEditMode || !isDirtyInEditMode) {
                workingAlbumName = details.album.name
                sequenceAdapter.loadFromDetails(details)
            }
            renderHeaderAndSyncBanner(details)
            refreshActivePlaybackHighlight()
        }

        binding.appBarLayout?.statusBarForeground =
            MaterialShapeDrawable.createWithElevationOverlay(requireContext())
    }

    private fun setupSequenceRecyclerView() {
        sequenceAdapter = ImportedAlbumSequenceAdapter(this)
        val touchHelper = ItemTouchHelper(object : ItemTouchHelper.Callback() {
            override fun isLongPressDragEnabled(): Boolean = false
            override fun isItemViewSwipeEnabled(): Boolean = false

            override fun getMovementFlags(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
            ): Int {
                if (!sequenceAdapter.isEditMode) return 0
                return makeMovementFlags(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0)
            }

            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder,
            ): Boolean {
                val from = viewHolder.bindingAdapterPosition
                val to = target.bindingAdapterPosition
                if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) return false
                return sequenceAdapter.onItemMove(from, to)
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {}

            override fun clearView(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
            ) {
                super.clearView(recyclerView, viewHolder)
                sequenceAdapter.onDragReleased()
            }
        })
        sequenceAdapter.itemTouchHelper = touchHelper

        binding.fragmentAlbumContent.recyclerView.apply {
            layoutManager = LinearLayoutManager(requireContext())
            itemAnimator = DefaultItemAnimator()
            isNestedScrollingEnabled = false
            adapter = sequenceAdapter
            touchHelper.attachToRecyclerView(this)
        }
    }

    private fun setupControls() {
        binding.albumTitle.setOnClickListener {
            if (sequenceAdapter.isEditMode) {
                showRenameAlbumDialog()
            }
        }

        binding.fragmentAlbumContent.playAction.setOnClickListener {
            playUnrolledAlbum()
        }

        binding.fragmentAlbumContent.reloadManifestButton.setOnClickListener {
            detailsViewModel.syncFromManifest(force = true)
        }

        binding.fragmentAlbumContent.overwriteManifestButton.setOnClickListener {
            persistCurrentDraft(forceOverwriteBrokenManifest = true)
        }

        binding.fragmentAlbumContent.newGroupButton.setOnClickListener {
            promptGroupName(prefill = "") { groupName ->
                sequenceAdapter.createNewGroup(groupName, wrapSelectedIfAny = true)
            }
        }

        binding.fragmentAlbumContent.addSongsButton.setOnClickListener {
            openFolderPickerForAlbum(groupTempId = null, groupName = null)
        }

        binding.fragmentAlbumContent.bulkGroupButton.setOnClickListener {
            promptGroupName(prefill = "") { name ->
                sequenceAdapter.createGroupFromSelected(name)
            }
        }

        binding.fragmentAlbumContent.bulkMoveToGroupButton.setOnClickListener {
            val groups = sequenceAdapter.existingGroups()
            if (groups.isEmpty()) {
                promptGroupName(prefill = "") { name ->
                    sequenceAdapter.createGroupFromSelected(name)
                }
                return@setOnClickListener
            }
            val names = groups.map { it.second }.toTypedArray()
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.move_to_group)
                .setItems(names) { _, which ->
                    sequenceAdapter.moveSelectedToGroup(groups[which].first)
                }
                .show()
        }

        binding.fragmentAlbumContent.bulkUngroupButton.setOnClickListener {
            sequenceAdapter.ungroupSelected()
        }

        binding.fragmentAlbumContent.bulkDuplicateButton.setOnClickListener {
            sequenceAdapter.duplicateSelected()
        }

        binding.fragmentAlbumContent.bulkRepeatButton.setOnClickListener {
            onPromptExactRepeat(1) { repeatVal ->
                sequenceAdapter.setRepeatForSelected(repeatVal)
            }
        }

        binding.fragmentAlbumContent.bulkRemoveButton.setOnClickListener {
            sequenceAdapter.removeSelected()
        }

        binding.fragmentAlbumContent.bulkClearSelectionButton.setOnClickListener {
            sequenceAdapter.clearSelection()
        }
    }

    private fun setupPickerResultListener() {
        childFragmentManager.setFragmentResultListener(
            FolderSongPickerDialog.RESULT_KEY,
            viewLifecycleOwner
        ) { _, bundle ->
            val details = latestDetails ?: return@setFragmentResultListener
            val pickedPaths =
                bundle.getStringArrayList(FolderSongPickerDialog.EXTRA_PICKED_PATHS).orEmpty()
            val pickedSubfolders =
                bundle.getStringArrayList(FolderSongPickerDialog.EXTRA_PICKED_SUBFOLDERS).orEmpty()
            val targetGroupArg =
                bundle.getLong(FolderSongPickerDialog.EXTRA_TARGET_GROUP_ID, -1L)
            val resolvedGroupTempId = pendingGroupTargetTempId
                ?: targetGroupArg.takeIf { it > 0L }?.let { sequenceAdapter.findGroupTempIdByDbId(it) }
            pendingGroupTargetTempId = null

            lifecycleScope.launch {
                val (tracks, subGroups) = detailsViewModel.resolvePickedFolderItems(
                    context = requireContext(),
                    folderUri = details.album.folderUri,
                    pickedPaths = pickedPaths,
                    pickedSubfolders = pickedSubfolders
                )
                if (tracks.isNotEmpty()) {
                    sequenceAdapter.appendEntries(tracks, resolvedGroupTempId)
                }
                for ((groupName, groupTracks) in subGroups) {
                    sequenceAdapter.appendGroupWithEntries(groupName, groupTracks)
                }
                if (!sequenceAdapter.isEditMode) {
                    persistCurrentDraft(forceOverwriteBrokenManifest = false)
                }
            }
        }
    }

    private fun renderHeaderAndSyncBanner(details: ImportedAlbumWithDetails) {
        val albumModel = details.toAlbumModel()
        binding.albumTitle.text = workingAlbumName.ifBlank { details.album.name }

        val totalPlays = ImportedQueueTracker.countTotalUnrolledPlays(details)
        val groupSummary = if (details.groups.isNotEmpty()) " • ${details.groups.size} groups" else ""
        binding.albumText.text =
            "${details.entries.size} entries$groupSummary • $totalPlays total plays"
        binding.fragmentAlbumContent.songTitle.text = getString(R.string.songs)
        binding.fragmentAlbumContent.emptySequenceText.isVisible = sequenceAdapter.itemCount == 0

        val syncErr = details.album.syncError
        binding.fragmentAlbumContent.syncErrorCard.isVisible = !syncErr.isNullOrBlank()
        binding.fragmentAlbumContent.syncErrorText.text = syncErr.orEmpty()

        Glide.with(requireContext())
            .asBitmapPalette()
            .albumCoverOptions(albumModel.safeGetFirstSong())
            .load(RetroGlideExtension.getAlbumCoverModel(albumModel))
            .into(object : SingleColorTarget(binding.image) {
                override fun onColorReady(color: Int) {
                    _binding?.fragmentAlbumContent?.playAction?.applyColor(color)
                }
            })
    }

    private fun setEditMode(enabled: Boolean) {
        sequenceAdapter.setEditMode(enabled)
        binding.fragmentAlbumContent.editToolbar.isVisible = enabled
        binding.fragmentAlbumContent.playAction.isVisible = !enabled
        if (!enabled) {
            binding.fragmentAlbumContent.selectionBarScroll.isVisible = false
        }
        requireActivity().invalidateOptionsMenu()
    }

    private fun finishEditModeAndSave() {
        lifecycleScope.launch {
            persistCurrentDraft(forceOverwriteBrokenManifest = false)
            isDirtyInEditMode = false
            setEditMode(false)
        }
    }

    private fun persistCurrentDraft(forceOverwriteBrokenManifest: Boolean) {
        val details = latestDetails ?: return
        val draft = sequenceAdapter.exportDraftNodes(details.album.id)
        lifecycleScope.launch {
            val saved = detailsViewModel.saveStructure(
                newName = workingAlbumName.ifBlank { details.album.name },
                nodes = draft,
                forceOverwriteBrokenManifest = forceOverwriteBrokenManifest
            )
            if (saved) {
                isDirtyInEditMode = false
                libraryViewModel.reloadCuratedLibrary(syncDiskManifests = false)
            }
        }
    }

    private fun playUnrolledAlbum(
        startFromEntryId: Long? = null,
        startFromGroupId: Long? = null,
        onlyGroupId: Long? = null,
    ) {
        val details = latestDetails ?: return
        val (songs, unrolledItems) = ImportedQueueTracker.unroll(
            details = details,
            startFromEntryId = startFromEntryId,
            startFromGroupId = startFromGroupId,
            onlyGroupId = onlyGroupId
        )
        if (songs.isEmpty()) {
            requireContext().showToast(R.string.empty)
            return
        }
        ImportedQueueTracker.setActiveUnrolledQueue(unrolledItems)
        MusicPlayerRemote.openImportedAlbumQueue(songs)
        detailsViewModel.recordPlayed()
        libraryViewModel.reloadCuratedLibrary(syncDiskManifests = false)
        refreshActivePlaybackHighlight()
    }

    override fun onPlayTrackEntry(entryId: Long) {
        playUnrolledAlbum(startFromEntryId = entryId)
    }

    override fun onPlayFromGroup(groupId: Long) {
        playUnrolledAlbum(startFromGroupId = groupId)
    }

    override fun onPlayOnlyGroup(groupId: Long) {
        playUnrolledAlbum(onlyGroupId = groupId)
    }

    override fun onAddSongsToGroup(groupId: Long, groupName: String) {
        openFolderPickerForAlbum(groupTempId = groupId, groupName = groupName)
    }

    private fun openFolderPickerForAlbum(groupTempId: Long?, groupName: String?) {
        val details = latestDetails ?: return
        pendingGroupTargetTempId = groupTempId
        val mode = if (groupTempId != null) {
            FolderSongPickerDialog.Mode.ADD_TO_GROUP
        } else {
            FolderSongPickerDialog.Mode.ADD_TO_ALBUM
        }
        FolderSongPickerDialog.newInstance(
            treeUri = details.album.folderUri,
            mode = mode,
            groupId = groupTempId ?: -1L,
            groupName = groupName
        ).show(childFragmentManager, FolderSongPickerDialog.TAG)
    }

    override fun onRenameGroupRequested(groupId: Long, currentName: String) {
        promptGroupName(prefill = currentName) { newName ->
            sequenceAdapter.renameGroup(groupId, newName)
        }
    }

    override fun onDeleteGroupRequested(groupId: Long, groupName: String, hasSongs: Boolean) {
        if (!hasSongs) {
            sequenceAdapter.removeGroup(groupId, keepSongs = true)
            return
        }
        val choices = arrayOf(
            getString(R.string.remove_group_keep_songs),
            getString(R.string.remove_group_and_songs)
        )
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("${getString(R.string.remove_group_title)}: $groupName")
            .setItems(choices) { _, which ->
                sequenceAdapter.removeGroup(groupId, keepSongs = (which == 0))
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    @SuppressLint("CheckResult")
    override fun onPromptExactRepeat(currentRepeat: Int, onNewValue: (Int) -> Unit) {
        materialDialog().show {
            title(res = R.string.set_repeat_count)
            input(
                hintRes = R.string.repeat_count_hint,
                prefill = currentRepeat.toString(),
                inputType = InputType.TYPE_CLASS_NUMBER
            ) { _, text ->
                val parsed = text.toString().trim().toIntOrNull()
                if (parsed != null) {
                    onNewValue(
                        parsed.coerceIn(
                            AlbumManifestCodec.MIN_REPEAT,
                            AlbumManifestCodec.MAX_REPEAT
                        )
                    )
                    if (!sequenceAdapter.isEditMode) {
                        persistCurrentDraft(forceOverwriteBrokenManifest = false)
                    }
                }
            }
            positiveButton(android.R.string.ok)
            negativeButton(R.string.action_cancel)
        }
    }

    override fun onToggleGroupCollapsedInNormalMode(groupId: Long, collapsed: Boolean) {
        detailsViewModel.toggleGroupCollapsed(groupId, collapsed)
    }

    override fun onSelectionChanged(selectedCount: Int, hasGroupedSelection: Boolean) {
        binding.fragmentAlbumContent.selectionBarScroll.isVisible =
            sequenceAdapter.isEditMode && selectedCount > 0
        binding.fragmentAlbumContent.selectionCountText.text =
            getString(R.string.x_selected, selectedCount)
        binding.fragmentAlbumContent.bulkUngroupButton.isVisible = hasGroupedSelection
    }

    override fun onDraftMutated() {
        isDirtyInEditMode = true
        binding.fragmentAlbumContent.emptySequenceText.isVisible = sequenceAdapter.itemCount == 0
    }

    @SuppressLint("CheckResult")
    private fun promptGroupName(prefill: String, onConfirmed: (String) -> Unit) {
        materialDialog().show {
            title(res = R.string.new_group)
            input(
                hintRes = R.string.group_name_hint,
                prefill = prefill
            ) { _, text ->
                val clean = text.toString().trim().ifEmpty { "Group" }
                onConfirmed(clean)
            }
            positiveButton(android.R.string.ok)
            negativeButton(R.string.action_cancel)
        }
    }

    @SuppressLint("CheckResult")
    private fun showRenameAlbumDialog() {
        val current = workingAlbumName.ifBlank { latestDetails?.album?.name.orEmpty() }
        materialDialog().show {
            title(res = R.string.rename_album)
            input(
                hintRes = R.string.album_name_hint,
                prefill = current
            ) { _, text ->
                val updated = text.toString().trim()
                if (updated.isNotEmpty()) {
                    workingAlbumName = updated
                    binding.albumTitle.text = updated
                    isDirtyInEditMode = true
                    if (!sequenceAdapter.isEditMode) {
                        persistCurrentDraft(forceOverwriteBrokenManifest = false)
                    }
                }
            }
            positiveButton(android.R.string.ok)
            negativeButton(R.string.action_cancel)
        }
    }

    private fun showRemoveAlbumDialog() {
        val details = latestDetails ?: return
        val choices = arrayOf(
            getString(R.string.remove_album_keep_txt),
            getString(R.string.remove_album_delete_txt)
        )
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("${getString(R.string.remove_album)}: ${details.album.name}")
            .setItems(choices) { _, which ->
                lifecycleScope.launch {
                    detailsViewModel.removeAlbum(deleteManifestOnDisk = (which == 1))
                    libraryViewModel.reloadCuratedLibrary(syncDiskManifests = false)
                    if (isAdded) {
                        findNavController().navigateUp()
                    }
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    override fun onCreateMenu(menu: Menu, inflater: MenuInflater) {
        inflater.inflate(R.menu.menu_album_detail, menu)
        val editItem = menu.findItem(R.id.action_toggle_edit_album)
        if (sequenceAdapter.isEditMode) {
            editItem.setIcon(R.drawable.ic_save)
            editItem.setTitle(R.string.done_editing)
        } else {
            editItem.setIcon(R.drawable.ic_edit)
            editItem.setTitle(R.string.edit_album)
        }
        ToolbarContentTintHelper.handleOnCreateOptionsMenu(
            requireContext(),
            binding.toolbar,
            menu,
            getToolbarBackgroundColor(binding.toolbar)
        )
    }

    override fun onMenuItemSelected(item: MenuItem): Boolean {
        val details = latestDetails
        when (item.itemId) {
            android.R.id.home -> {
                if (sequenceAdapter.isEditMode) {
                    finishEditModeAndSave()
                } else {
                    findNavController().navigateUp()
                }
                return true
            }
            R.id.action_toggle_edit_album -> {
                if (sequenceAdapter.isEditMode) {
                    finishEditModeAndSave()
                } else {
                    setEditMode(true)
                }
                return true
            }
            R.id.action_add_songs_to_album -> {
                openFolderPickerForAlbum(groupTempId = null, groupName = null)
                return true
            }
            R.id.action_rename_album -> {
                showRenameAlbumDialog()
                return true
            }
            R.id.action_reload_manifest -> {
                detailsViewModel.syncFromManifest(force = true)
                return true
            }
            R.id.action_play_next -> {
                if (details != null) {
                    val (songs, _) = ImportedQueueTracker.unroll(details)
                    if (songs.isNotEmpty()) MusicPlayerRemote.playNext(songs)
                }
                return true
            }
            R.id.action_add_to_current_playing -> {
                if (details != null) {
                    val (songs, _) = ImportedQueueTracker.unroll(details)
                    if (songs.isNotEmpty()) MusicPlayerRemote.enqueue(songs)
                }
                return true
            }
            R.id.action_remove_imported_album -> {
                showRemoveAlbumDialog()
                return true
            }
        }
        return false
    }

    private fun refreshActivePlaybackHighlight() {
        val active = ImportedQueueTracker.activeItem()
        if (active != null && active.albumId == arguments.extraAlbumId) {
            sequenceAdapter.setActivePlaybackIds(active.entryId, active.groupId)
        } else {
            sequenceAdapter.setActivePlaybackIds(null, null)
        }
    }

    override fun onPlayingMetaChanged() {
        super.onPlayingMetaChanged()
        refreshActivePlaybackHighlight()
    }

    override fun onQueueChanged() {
        super.onQueueChanged()
        refreshActivePlaybackHighlight()
    }

    override fun onResume() {
        super.onResume()
        if (!sequenceAdapter.isEditMode) {
            detailsViewModel.syncFromManifest(force = false)
        }
        refreshActivePlaybackHighlight()
    }

    override fun onDestroyView() {
        mainActivity.removeMusicServiceEventListener(this)
        super.onDestroyView()
        _binding = null
    }
}
