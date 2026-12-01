package code.name.monkey.retromusic.dialogs

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.net.toUri
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.fragment.app.setFragmentResult
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import code.name.monkey.appthemehelper.ThemeStore
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.databinding.DialogFolderSongPickerBinding
import code.name.monkey.retromusic.databinding.ItemFolderPickerSongBinding
import code.name.monkey.retromusic.databinding.ItemFolderPickerSubfolderBinding
import code.name.monkey.retromusic.db.AlbumStructureDraftNode
import code.name.monkey.retromusic.db.ImportedTrackGroupEntity
import code.name.monkey.retromusic.extensions.showToast
import code.name.monkey.retromusic.helper.FolderSafHelper
import code.name.monkey.retromusic.repository.ImportedAlbumRepository
import code.name.monkey.retromusic.repository.RealSongRepository
import code.name.monkey.retromusic.util.MusicUtil
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.android.ext.android.inject

class FolderSongPickerDialog : BottomSheetDialogFragment() {

    enum class Mode {
        CREATE_ALBUM,
        ADD_TO_ALBUM,
        ADD_TO_GROUP,
    }

    private var _binding: DialogFolderSongPickerBinding? = null
    private val binding get() = _binding!!

    private val songRepository: RealSongRepository by inject()
    private val importedAlbumRepository: ImportedAlbumRepository by inject()

    private var snapshot: FolderSafHelper.FolderScanSnapshot? = null
    private val pickedRelativePaths = ArrayList<String>()
    private val pickedSubfolderPrefixes = LinkedHashSet<String>()
    private lateinit var pickerAdapter: PickerAdapter

    private val mode: Mode by lazy {
        Mode.valueOf(requireArguments().getString(ARG_MODE, Mode.CREATE_ALBUM.name))
    }
    private val treeUri: Uri by lazy {
        requireArguments().getString(ARG_TREE_URI, "").toUri()
    }
    private val targetGroupName: String? by lazy {
        requireArguments().getString(ARG_GROUP_NAME)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = DialogFolderSongPickerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onStart() {
        super.onStart()
        (dialog as? BottomSheetDialog)?.behavior?.apply {
            state = BottomSheetBehavior.STATE_EXPANDED
            skipCollapsed = true
        }
        dialog?.window?.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            ?.layoutParams?.height = (resources.displayMetrics.heightPixels * 0.88).toInt()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        pickerAdapter = PickerAdapter()
        binding.pickerRecyclerView.apply {
            layoutManager = LinearLayoutManager(requireContext())
            adapter = pickerAdapter
        }

        binding.albumNameInputLayout.isVisible = mode == Mode.CREATE_ALBUM
        binding.pickerTitle.text = when (mode) {
            Mode.CREATE_ALBUM -> getString(R.string.import_album)
            Mode.ADD_TO_ALBUM -> getString(R.string.add_songs)
            Mode.ADD_TO_GROUP -> "${getString(R.string.add_songs_to_group)}: ${targetGroupName.orEmpty()}"
        }

        binding.cancelPickerButton.setOnClickListener { dismiss() }
        binding.selectAllButton.setOnClickListener {
            val snap = snapshot ?: return@setOnClickListener
            val visibleSongs = visibleSongList(snap)
            if (pickedRelativePaths.isNotEmpty() || pickedSubfolderPrefixes.isNotEmpty()) {
                pickedRelativePaths.clear()
                pickedSubfolderPrefixes.clear()
            } else {
                pickedRelativePaths.clear()
                pickedRelativePaths.addAll(visibleSongs.map { it.relativePath })
            }
            updateSelectionUi()
        }

        binding.confirmPickerButton.setOnClickListener {
            onConfirmClicked()
        }

        loadFolderContents()
    }

    private fun visibleSongList(snap: FolderSafHelper.FolderScanSnapshot): List<FolderSafHelper.FolderAudioItem> {
        return if (snap.directAudioFiles.isNotEmpty()) snap.directAudioFiles else snap.allAudioFiles
    }

    private fun loadFolderContents() {
        binding.confirmPickerButton.isEnabled = false
        lifecycleScope.launch(Dispatchers.IO) {
            val scanned = FolderSafHelper.scanFolder(
                context = requireContext(),
                treeUri = treeUri,
                songRepository = songRepository,
                includeSubfolders = true
            )
            withContext(Dispatchers.Main) {
                if (_binding == null) return@withContext
                snapshot = scanned
                if (mode == Mode.CREATE_ALBUM && binding.albumNameEditText.text.isNullOrBlank()) {
                    binding.albumNameEditText.setText(scanned.folderName)
                }
                binding.confirmPickerButton.isEnabled = true
                pickerAdapter.rebuildRows(scanned)
                updateSelectionUi()
            }
        }
    }

    private fun updateSelectionUi() {
        val totalSelected = pickedRelativePaths.size + pickedSubfolderPrefixes.size
        binding.selectAllButton.text =
            if (totalSelected > 0) getString(R.string.clear_action) else getString(R.string.select_all)
        binding.confirmPickerButton.text = when (mode) {
            Mode.CREATE_ALBUM -> if (totalSelected > 0) {
                "${getString(R.string.import_album)} ($totalSelected)"
            } else {
                getString(R.string.import_album)
            }
            Mode.ADD_TO_ALBUM, Mode.ADD_TO_GROUP ->
                "${getString(R.string.add_songs)} ($totalSelected)"
        }
        pickerAdapter.notifyDataSetChanged()
    }

    private fun onConfirmClicked() {
        val snap = snapshot ?: return
        val audioByPath = snap.allAudioFiles.associateBy { it.relativePath }

        if (mode == Mode.CREATE_ALBUM) {
            val albumName = binding.albumNameEditText.text?.toString()?.trim()
                ?.takeIf { it.isNotEmpty() } ?: snap.folderName
            binding.confirmPickerButton.isEnabled = false
            lifecycleScope.launch(Dispatchers.IO) {
                val initialNodes = buildDraftNodes(0L, snap, audioByPath)
                val createdAlbumId = importedAlbumRepository.createEmptyOrInitialAlbum(
                    treeUri = treeUri,
                    albumName = albumName,
                    snapshot = snap,
                    initialNodes = initialNodes
                )
                withContext(Dispatchers.Main) {
                    setFragmentResult(
                        RESULT_KEY,
                        bundleOf(
                            EXTRA_RESULT_MODE to mode.name,
                            EXTRA_CREATED_ALBUM_ID to createdAlbumId
                        )
                    )
                    dismiss()
                }
            }
        } else {
            if (pickedRelativePaths.isEmpty() && pickedSubfolderPrefixes.isEmpty()) {
                requireContext().showToast(R.string.empty)
                return
            }
            setFragmentResult(
                RESULT_KEY,
                bundleOf(
                    EXTRA_RESULT_MODE to mode.name,
                    EXTRA_PICKED_PATHS to ArrayList(pickedRelativePaths),
                    EXTRA_PICKED_SUBFOLDERS to ArrayList(pickedSubfolderPrefixes),
                    EXTRA_TARGET_GROUP_ID to requireArguments().getLong(ARG_GROUP_ID, -1L)
                )
            )
            dismiss()
        }
    }

    private fun buildDraftNodes(
        albumId: Long,
        snap: FolderSafHelper.FolderScanSnapshot,
        audioByPath: Map<String, FolderSafHelper.FolderAudioItem>,
    ): List<AlbumStructureDraftNode> {
        val nodes = mutableListOf<AlbumStructureDraftNode>()
        for (prefix in pickedSubfolderPrefixes) {
            val subInfo = snap.subfolders.firstOrNull { it.relativePrefix == prefix } ?: continue
            val subAudio = snap.allAudioFiles.filter {
                it.relativePath.startsWith("$prefix/")
            }
            if (subAudio.isNotEmpty()) {
                nodes.add(
                    AlbumStructureDraftNode.Group(
                        group = ImportedTrackGroupEntity(
                            albumId = albumId,
                            name = subInfo.name,
                            repeatCount = 1
                        ),
                        children = subAudio.mapIndexed { index, item ->
                            FolderSafHelper.toTrackEntryEntity(albumId, item, 1, null, index)
                        }
                    )
                )
            }
        }
        for (path in pickedRelativePaths) {
            val item = audioByPath[path] ?: continue
            nodes.add(
                AlbumStructureDraftNode.Standalone(
                    FolderSafHelper.toTrackEntryEntity(albumId, item, 1)
                )
            )
        }
        return nodes
    }

    private sealed class Row {
        data class Subfolder(val item: FolderSafHelper.FolderSubfolderItem) : Row()
        data class SongRow(val item: FolderSafHelper.FolderAudioItem) : Row()
    }

    private inner class PickerAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private val rows = ArrayList<Row>()

        @SuppressLint("NotifyDataSetChanged")
        fun rebuildRows(snap: FolderSafHelper.FolderScanSnapshot) {
            rows.clear()
            if (mode != Mode.ADD_TO_GROUP) {
                for (sub in snap.subfolders) {
                    rows.add(Row.Subfolder(sub))
                }
            }
            val songsToShow = visibleSongList(snap)
            for (song in songsToShow) {
                rows.add(Row.SongRow(song))
            }
            notifyDataSetChanged()
        }

        override fun getItemViewType(position: Int): Int = when (rows[position]) {
            is Row.Subfolder -> 0
            is Row.SongRow -> 1
        }

        override fun getItemCount(): Int = rows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return if (viewType == 0) {
                SubfolderVH(ItemFolderPickerSubfolderBinding.inflate(inflater, parent, false))
            } else {
                SongVH(ItemFolderPickerSongBinding.inflate(inflater, parent, false))
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val row = rows[position]) {
                is Row.Subfolder -> (holder as SubfolderVH).bind(row.item)
                is Row.SongRow -> (holder as SongVH).bind(row.item)
            }
        }

        inner class SubfolderVH(
            private val itemBinding: ItemFolderPickerSubfolderBinding,
        ) : RecyclerView.ViewHolder(itemBinding.root) {
            fun bind(sub: FolderSafHelper.FolderSubfolderItem) {
                itemBinding.subfolderName.text = sub.name
                itemBinding.subfolderCount.text =
                    MusicUtil.getSongCountString(requireContext(), sub.audioCount)
                val selected = sub.relativePrefix in pickedSubfolderPrefixes
                itemBinding.importSubfolderGroupButton.text =
                    if (selected) "✓ ${getString(R.string.import_subfolder_as_group)}"
                    else getString(R.string.import_subfolder_as_group)
                itemBinding.importSubfolderGroupButton.setOnClickListener {
                    if (selected) {
                        pickedSubfolderPrefixes.remove(sub.relativePrefix)
                    } else {
                        pickedSubfolderPrefixes.add(sub.relativePrefix)
                    }
                    updateSelectionUi()
                }
            }
        }

        inner class SongVH(
            private val itemBinding: ItemFolderPickerSongBinding,
        ) : RecyclerView.ViewHolder(itemBinding.root) {
            fun bind(audio: FolderSafHelper.FolderAudioItem) {
                itemBinding.songTitle.text = audio.song.title
                itemBinding.songInfo.text = MusicUtil.buildInfoString(
                    audio.song.artistName,
                    MusicUtil.getReadableDurationString(audio.song.duration)
                )
                val indices = pickedRelativePaths.mapIndexedNotNull { idx, p ->
                    if (p == audio.relativePath) idx + 1 else null
                }
                val accent = ThemeStore.accentColor(requireContext())
                if (indices.isNotEmpty()) {
                    itemBinding.orderBadge.text = indices.joinToString(",")
                    itemBinding.orderBadge.setTextColor(accent)
                    itemBinding.orderBadge.alpha = 1f
                    itemBinding.addAnotherCopyButton.isVisible = true
                } else {
                    itemBinding.orderBadge.text = "+"
                    itemBinding.orderBadge.setTextColor(itemBinding.songInfo.currentTextColor)
                    itemBinding.orderBadge.alpha = 0.6f
                    itemBinding.addAnotherCopyButton.isVisible = false
                }

                itemBinding.root.setOnClickListener {
                    if (indices.isNotEmpty()) {
                        pickedRelativePaths.removeAll { it == audio.relativePath }
                    } else {
                        pickedRelativePaths.add(audio.relativePath)
                    }
                    updateSelectionUi()
                }
                itemBinding.addAnotherCopyButton.setOnClickListener {
                    pickedRelativePaths.add(audio.relativePath)
                    updateSelectionUi()
                }
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        const val TAG = "FolderSongPickerDialog"
        const val RESULT_KEY = "folder_song_picker_result"
        const val EXTRA_RESULT_MODE = "result_mode"
        const val EXTRA_CREATED_ALBUM_ID = "created_album_id"
        const val EXTRA_PICKED_PATHS = "picked_paths"
        const val EXTRA_PICKED_SUBFOLDERS = "picked_subfolders"
        const val EXTRA_TARGET_GROUP_ID = "target_group_id"

        private const val ARG_TREE_URI = "arg_tree_uri"
        private const val ARG_MODE = "arg_mode"
        private const val ARG_GROUP_ID = "arg_group_id"
        private const val ARG_GROUP_NAME = "arg_group_name"

        fun newInstance(
            treeUri: String,
            mode: Mode,
            groupId: Long = -1L,
            groupName: String? = null,
        ): FolderSongPickerDialog {
            return FolderSongPickerDialog().apply {
                arguments = bundleOf(
                    ARG_TREE_URI to treeUri,
                    ARG_MODE to mode.name,
                    ARG_GROUP_ID to groupId,
                    ARG_GROUP_NAME to groupName
                )
            }
        }
    }
}
