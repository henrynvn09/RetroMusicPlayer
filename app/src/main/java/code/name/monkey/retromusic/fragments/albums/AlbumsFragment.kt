package code.name.monkey.retromusic.fragments.albums

import android.net.Uri
import android.os.Bundle
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.SubMenu
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.FragmentNavigatorExtras
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.GridLayoutManager
import code.name.monkey.retromusic.EXTRA_ALBUM_ID
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.adapter.album.AlbumAdapter
import code.name.monkey.retromusic.dialogs.FolderSongPickerDialog
import code.name.monkey.retromusic.extensions.materialDialog
import code.name.monkey.retromusic.extensions.setUpMediaRouteButton
import code.name.monkey.retromusic.extensions.showToast
import code.name.monkey.retromusic.fragments.GridStyle
import code.name.monkey.retromusic.fragments.ReloadType
import code.name.monkey.retromusic.fragments.base.AbsRecyclerViewCustomGridSizeFragment
import code.name.monkey.retromusic.helper.FolderSafHelper
import code.name.monkey.retromusic.helper.SortOrder.AlbumSortOrder
import code.name.monkey.retromusic.interfaces.IAlbumClickListener
import code.name.monkey.retromusic.repository.RealSongRepository
import code.name.monkey.retromusic.util.PreferenceUtil
import code.name.monkey.retromusic.util.RetroUtil
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.android.ext.android.inject

class AlbumsFragment : AbsRecyclerViewCustomGridSizeFragment<AlbumAdapter, GridLayoutManager>(),
    IAlbumClickListener {

    private val songRepository: RealSongRepository by inject()

    private val openFolderLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { treeUri: Uri? ->
            if (treeUri != null) {
                handlePickedFolder(treeUri)
            }
        }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        shuffleButton.setImageResource(R.drawable.ic_add)
        shuffleButton.contentDescription = getString(R.string.import_album)

        emptyButton.isVisible = true
        emptyButton.setOnClickListener {
            launchFolderImport()
        }

        childFragmentManager.setFragmentResultListener(
            FolderSongPickerDialog.RESULT_KEY,
            viewLifecycleOwner
        ) { _, bundle ->
            val createdAlbumId = bundle.getLong(FolderSongPickerDialog.EXTRA_CREATED_ALBUM_ID, -1L)
            if (createdAlbumId > 0L) {
                libraryViewModel.reloadCuratedLibrary(syncDiskManifests = false)
                findNavController().navigate(
                    R.id.albumDetailsFragment,
                    bundleOf(
                        EXTRA_ALBUM_ID to createdAlbumId,
                        "extra_start_edit_mode" to true
                    )
                )
            }
        }

        libraryViewModel.getAlbums().observe(viewLifecycleOwner) {
            if (it.isNotEmpty()) {
                adapter?.swapDataSet(it)
            } else {
                adapter?.swapDataSet(listOf())
            }
        }
    }

    override val titleRes: Int
        get() = R.string.albums

    override val emptyMessage: Int
        get() = R.string.no_imported_albums

    override val isShuffleVisible: Boolean
        get() = true

    override fun onShuffleClicked() {
        launchFolderImport()
    }

    private fun launchFolderImport() {
        runCatching {
            openFolderLauncher.launch(null)
        }.onFailure {
            requireContext().showToast(R.string.empty)
        }
    }

    private fun handlePickedFolder(treeUri: Uri) {
        FolderSafHelper.persistTreePermission(requireContext(), treeUri)
        lifecycleScope.launch(Dispatchers.IO) {
            val snapshot = FolderSafHelper.scanFolder(
                context = requireContext(),
                treeUri = treeUri,
                songRepository = songRepository,
                includeSubfolders = true
            )
            withContext(Dispatchers.Main) {
                if (!isAdded) return@withContext
                if (snapshot.manifestFiles.isNotEmpty()) {
                    showExistingManifestChoiceDialog(treeUri, snapshot)
                } else {
                    openCreateNewAlbumPicker(treeUri)
                }
            }
        }
    }

    private fun showExistingManifestChoiceDialog(
        treeUri: Uri,
        snapshot: FolderSafHelper.FolderScanSnapshot,
    ) {
        val options = ArrayList<String>()
        for (manifest in snapshot.manifestFiles) {
            options.add("${manifest.albumName} (${manifest.fileName})")
        }
        options.add(getString(R.string.create_new_album_in_folder))

        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.existing_manifests_found_title)
            .setItems(options.toTypedArray()) { _, which ->
                if (which < snapshot.manifestFiles.size) {
                    val chosen = snapshot.manifestFiles[which]
                    lifecycleScope.launch(Dispatchers.IO) {
                        val res = libraryViewModel.importedAlbumRepository.importFromManifestFile(
                            treeUri = treeUri,
                            manifestInfo = chosen,
                            snapshot = snapshot
                        )
                        withContext(Dispatchers.Main) {
                            if (!isAdded) return@withContext
                            res.onSuccess { albumId ->
                                libraryViewModel.reloadCuratedLibrary(syncDiskManifests = false)
                                findNavController().navigate(
                                    R.id.albumDetailsFragment,
                                    bundleOf(EXTRA_ALBUM_ID to albumId)
                                )
                            }.onFailure { err ->
                                materialDialog().show {
                                    title(text = chosen.fileName)
                                    message(text = err.message ?: "Failed to parse manifest")
                                    positiveButton(android.R.string.ok)
                                }
                            }
                        }
                    }
                } else {
                    openCreateNewAlbumPicker(treeUri)
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun openCreateNewAlbumPicker(treeUri: Uri) {
        FolderSongPickerDialog.newInstance(
            treeUri = treeUri.toString(),
            mode = FolderSongPickerDialog.Mode.CREATE_ALBUM
        ).show(childFragmentManager, FolderSongPickerDialog.TAG)
    }

    override fun createLayoutManager(): GridLayoutManager {
        return GridLayoutManager(requireActivity(), getGridSize())
    }

    override fun createAdapter(): AlbumAdapter {
        val dataSet = if (adapter == null) ArrayList() else adapter!!.dataSet
        return AlbumAdapter(
            requireActivity(),
            dataSet,
            itemLayoutRes(),
            this
        )
    }

    override fun setGridSize(gridSize: Int) {
        layoutManager?.spanCount = gridSize
        adapter?.notifyDataSetChanged()
    }

    override fun loadSortOrder(): String = PreferenceUtil.albumSortOrder

    override fun saveSortOrder(sortOrder: String) {
        PreferenceUtil.albumSortOrder = sortOrder
    }

    override fun loadGridSize(): Int = PreferenceUtil.albumGridSize

    override fun saveGridSize(gridColumns: Int) {
        PreferenceUtil.albumGridSize = gridColumns
    }

    override fun loadGridSizeLand(): Int = PreferenceUtil.albumGridSizeLand

    override fun saveGridSizeLand(gridColumns: Int) {
        PreferenceUtil.albumGridSizeLand = gridColumns
    }

    override fun setSortOrder(sortOrder: String) {
        libraryViewModel.forceReload(ReloadType.Albums)
    }

    override fun loadLayoutRes(): Int = PreferenceUtil.albumGridStyle.layoutResId

    override fun saveLayoutRes(layoutRes: Int) {
        PreferenceUtil.albumGridStyle = GridStyle.values().first { gridStyle ->
            gridStyle.layoutResId == layoutRes
        }
    }

    override fun onAlbumClick(albumId: Long, view: View) {
        findNavController().navigate(
            R.id.albumDetailsFragment,
            bundleOf(EXTRA_ALBUM_ID to albumId),
            null,
            FragmentNavigatorExtras(view to albumId.toString())
        )
        reenterTransition = null
    }

    override fun onCreateMenu(menu: Menu, inflater: MenuInflater) {
        super.onCreateMenu(menu, inflater)
        val gridSizeItem: MenuItem = menu.findItem(R.id.action_grid_size)
        if (RetroUtil.isLandscape) {
            gridSizeItem.setTitle(R.string.action_grid_size_land)
        }
        setUpGridSizeMenu(gridSizeItem.subMenu!!)
        val layoutItem = menu.findItem(R.id.action_layout_type)
        setupLayoutMenu(layoutItem.subMenu!!)
        setUpSortOrderMenu(menu.findItem(R.id.action_sort_order).subMenu!!)
        requireContext().setUpMediaRouteButton(menu)
    }

    private fun setUpSortOrderMenu(sortOrderMenu: SubMenu) {
        val currentSortOrder: String? = getSortOrder()
        sortOrderMenu.clear()
        sortOrderMenu.add(
            0,
            R.id.action_album_sort_order_last_played,
            0,
            R.string.sort_order_last_played
        ).isChecked = currentSortOrder == AlbumSortOrder.ALBUM_LAST_PLAYED
        sortOrderMenu.add(
            0,
            R.id.action_album_sort_order_asc,
            1,
            R.string.sort_order_a_z
        ).isChecked = currentSortOrder == AlbumSortOrder.ALBUM_A_Z
        sortOrderMenu.add(
            0,
            R.id.action_album_sort_order_desc,
            2,
            R.string.sort_order_z_a
        ).isChecked = currentSortOrder == AlbumSortOrder.ALBUM_Z_A
        sortOrderMenu.add(
            0,
            R.id.action_album_sort_order_dateadded,
            3,
            R.string.sort_order_date_imported
        ).isChecked = currentSortOrder == AlbumSortOrder.ALBUM_DATE_ADDED
        sortOrderMenu.add(
            0,
            R.id.action_album_sort_order_num_songs,
            4,
            R.string.sort_order_num_songs
        ).isChecked = currentSortOrder == AlbumSortOrder.ALBUM_NUMBER_OF_SONGS

        sortOrderMenu.setGroupCheckable(0, true, true)
    }

    private fun setupLayoutMenu(subMenu: SubMenu) {
        when (itemLayoutRes()) {
            R.layout.item_card -> subMenu.findItem(R.id.action_layout_card).isChecked = true
            R.layout.item_grid -> subMenu.findItem(R.id.action_layout_normal).isChecked = true
            R.layout.item_card_color ->
                subMenu.findItem(R.id.action_layout_colored_card).isChecked = true
            R.layout.item_grid_circle ->
                subMenu.findItem(R.id.action_layout_circular).isChecked = true
            R.layout.image -> subMenu.findItem(R.id.action_layout_image).isChecked = true
            R.layout.item_image_gradient ->
                subMenu.findItem(R.id.action_layout_gradient_image).isChecked = true
        }
    }

    private fun setUpGridSizeMenu(gridSizeMenu: SubMenu) {
        when (getGridSize()) {
            1 -> gridSizeMenu.findItem(R.id.action_grid_size_1).isChecked = true
            2 -> gridSizeMenu.findItem(R.id.action_grid_size_2).isChecked = true
            3 -> gridSizeMenu.findItem(R.id.action_grid_size_3).isChecked = true
            4 -> gridSizeMenu.findItem(R.id.action_grid_size_4).isChecked = true
            5 -> gridSizeMenu.findItem(R.id.action_grid_size_5).isChecked = true
            6 -> gridSizeMenu.findItem(R.id.action_grid_size_6).isChecked = true
            7 -> gridSizeMenu.findItem(R.id.action_grid_size_7).isChecked = true
            8 -> gridSizeMenu.findItem(R.id.action_grid_size_8).isChecked = true
        }
        val gridSize: Int = maxGridSize
        if (gridSize < 8) gridSizeMenu.findItem(R.id.action_grid_size_8).isVisible = false
        if (gridSize < 7) gridSizeMenu.findItem(R.id.action_grid_size_7).isVisible = false
        if (gridSize < 6) gridSizeMenu.findItem(R.id.action_grid_size_6).isVisible = false
        if (gridSize < 5) gridSizeMenu.findItem(R.id.action_grid_size_5).isVisible = false
        if (gridSize < 4) gridSizeMenu.findItem(R.id.action_grid_size_4).isVisible = false
        if (gridSize < 3) gridSizeMenu.findItem(R.id.action_grid_size_3).isVisible = false
    }

    override fun onMenuItemSelected(item: MenuItem): Boolean {
        if (handleGridSizeMenuItem(item)) return true
        if (handleLayoutResType(item)) return true
        if (handleSortOrderMenuItem(item)) return true
        return super.onMenuItemSelected(item)
    }

    private fun handleSortOrderMenuItem(item: MenuItem): Boolean {
        val sortOrder: String = when (item.itemId) {
            R.id.action_album_sort_order_last_played -> AlbumSortOrder.ALBUM_LAST_PLAYED
            R.id.action_album_sort_order_asc -> AlbumSortOrder.ALBUM_A_Z
            R.id.action_album_sort_order_desc -> AlbumSortOrder.ALBUM_Z_A
            R.id.action_album_sort_order_dateadded -> AlbumSortOrder.ALBUM_DATE_ADDED
            R.id.action_album_sort_order_num_songs -> AlbumSortOrder.ALBUM_NUMBER_OF_SONGS
            else -> PreferenceUtil.albumSortOrder
        }
        if (sortOrder != PreferenceUtil.albumSortOrder) {
            item.isChecked = true
            setAndSaveSortOrder(sortOrder)
            return true
        }
        return false
    }

    private fun handleLayoutResType(item: MenuItem): Boolean {
        val layoutRes = when (item.itemId) {
            R.id.action_layout_normal -> R.layout.item_grid
            R.id.action_layout_card -> R.layout.item_card
            R.id.action_layout_colored_card -> R.layout.item_card_color
            R.id.action_layout_circular -> R.layout.item_grid_circle
            R.id.action_layout_image -> R.layout.image
            R.id.action_layout_gradient_image -> R.layout.item_image_gradient
            else -> PreferenceUtil.albumGridStyle.layoutResId
        }
        if (layoutRes != PreferenceUtil.albumGridStyle.layoutResId) {
            item.isChecked = true
            setAndSaveLayoutRes(layoutRes)
            return true
        }
        return false
    }

    private fun handleGridSizeMenuItem(item: MenuItem): Boolean {
        val gridSize = when (item.itemId) {
            R.id.action_grid_size_1 -> 1
            R.id.action_grid_size_2 -> 2
            R.id.action_grid_size_3 -> 3
            R.id.action_grid_size_4 -> 4
            R.id.action_grid_size_5 -> 5
            R.id.action_grid_size_6 -> 6
            R.id.action_grid_size_7 -> 7
            R.id.action_grid_size_8 -> 8
            else -> 0
        }
        if (gridSize > 0) {
            item.isChecked = true
            setAndSaveGridSize(gridSize)
            return true
        }
        return false
    }

    override fun onResume() {
        super.onResume()
        libraryViewModel.reloadCuratedLibrary(syncDiskManifests = true)
    }

    override fun onPause() {
        super.onPause()
        adapter?.actionMode?.finish()
    }

    companion object {
        fun newInstance(): AlbumsFragment = AlbumsFragment()
    }
}
