package com.mazen.linky.ui.downloads

import android.app.Activity
import android.app.RecoverableSecurityException
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.View
import android.view.ViewGroup
import android.webkit.MimeTypeMap
import android.widget.ArrayAdapter
import android.widget.ListPopupWindow
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.doOnLayout
import androidx.core.view.doOnPreDraw
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import com.mazen.linky.R
import com.mazen.linky.model.DownloadedFile
import com.mazen.linky.service.DownloadService
import com.mazen.linky.util.TypeRole
import com.mazen.linky.util.applyType
import com.mazen.linky.util.dp
import com.mazen.linky.util.expressiveInput
import com.mazen.linky.util.hideSpring
import com.mazen.linky.util.showExpressiveDialog
import com.mazen.linky.util.showSpring
import com.mazen.linky.util.springIn
import com.mazen.linky.util.staggerIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class DownloadsFragment : Fragment(R.layout.fragment_downloads) {

    private lateinit var recyclerView: RecyclerView
    private lateinit var emptyState: View
    private lateinit var loading: View
    private var hasLoaded = false
    private val downloadedList = ArrayList<DownloadedFile>()
    private var adapter: DownloadsAdapter? = null

    private var pendingDelete: DownloadedFile? = null
    private var pendingDeleteUri: Uri? = null

    private var pendingRenameOldFile: DownloadedFile? = null
    private var pendingRenameUri: Uri? = null
    private var pendingRenameDisplayName: String? = null
    private var pendingRenameExtension: String? = null

    private val deleteLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            val file = pendingDelete
            val uri = pendingDeleteUri
            pendingDelete = null
            pendingDeleteUri = null
            if (file == null) return@registerForActivityResult

            if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult

            var ok = true
            if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q && uri != null) {
                ok = try {
                    requireContext().contentResolver.delete(uri, null, null) > 0
                } catch (_: Exception) {
                    false
                }
            }
            if (ok) onFileDeleted(file) else onDeleteFailed()
        }

    private val renameLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            val oldFile = pendingRenameOldFile
            val uri = pendingRenameUri
            val displayName = pendingRenameDisplayName
            val ext = pendingRenameExtension
            pendingRenameOldFile = null
            pendingRenameUri = null
            pendingRenameDisplayName = null
            pendingRenameExtension = null

            if (oldFile == null || uri == null || displayName == null || ext == null) {
                return@registerForActivityResult
            }
            if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult

            applyMediaStoreRename(oldFile, uri, displayName, ext)
        }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        recyclerView = view.findViewById(R.id.downloadsRecyclerView)
        emptyState = view.findViewById(R.id.emptyStateLayout)
        loading = view.findViewById(R.id.loadingIndicator)
        recyclerView.setHasFixedSize(true)
        recyclerView.recycledViewPool.setMaxRecycledViews(0, 10)
        val tvTitle = view.findViewById<View>(R.id.tvDownloadsTitle)
        tvTitle.doOnLayout {
            recyclerView.post {
                recyclerView.updatePadding(top = (it.height + it.dp(8f)).toInt())
            }
        }
        recyclerView.layoutManager = LinearLayoutManager(requireContext())

        adapter = DownloadsAdapter(
            downloadedList,
            onClick = { openFile(it) },
            onLongClick = { file, position, itemView -> showMaterialMenu(itemView, file, position) }
        )
        recyclerView.adapter = adapter

        (recyclerView.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false

        tvTitle.springIn(fromScale = 0.96f, fromTranslationY = tvTitle.dp(24f), delay = 40L)

        loadDownloads()   // first load starts here, while the transition is still running
    }

    override fun onResume() {
        super.onResume()
        if (hasLoaded) loadDownloads()
    }

    override fun onDestroyView() {
        downloadedList.clear()
        hasLoaded = false      // next visit = first load again (spinner + entrance, empty list during the transition)
        adapter = null
        super.onDestroyView()
    }

    private fun linkySelection(): Pair<String, Array<String>> {
        val col = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.MediaColumns.RELATIVE_PATH
        } else {
            MediaStore.MediaColumns.DATA
        }
        return "$col LIKE ?" to arrayOf("%/${DownloadService.SUBFOLDER}/%")
    }

    private fun queryDownloads(appContext: Context): List<DownloadedFile> {
        val sel = linkySelection()
        val rows = ArrayList<Pair<Long, DownloadedFile>>()

        fun collect(uri: Uri, isAudio: Boolean) {
            val projection = arrayOf(
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.DATA,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_MODIFIED
            )
            appContext.contentResolver.query(uri, projection, sel.first, sel.second, null)?.use { c ->
                val nameCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val dataCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATA)
                val sizeCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                val dateCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
                while (c.moveToNext()) {
                    val name = c.getString(nameCol) ?: continue
                    val path = c.getString(dataCol) ?: continue
                    if (!File(path).exists()) continue
                    rows.add(c.getLong(dateCol) to DownloadedFile(name, path, c.getLong(sizeCol), isAudio))
                }
            }
        }

        collect(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, isAudio = false)
        collect(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, isAudio = true)

        // sort by the DB column: zero disk access
        return rows.sortedByDescending { it.first }.map { it.second }
    }

    private fun loadDownloads() {
        val appContext = requireContext().applicationContext
        val firstLoad = !hasLoaded
        val t0 = android.os.SystemClock.uptimeMillis()

        // first load: hide the list, show the spinner only if loading is not instant (no flash)
        var spinnerJob: Job? = null
        if (firstLoad) {
            recyclerView.visibility = View.INVISIBLE
            spinnerJob = viewLifecycleOwner.lifecycleScope.launch {
                delay(120)
                loading.showSpring(fromScale = 0.8f)
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            val a = adapter ?: return@launch
            val rv = recyclerView

            val (result, holders) = withContext(Dispatchers.IO) {
                val list = queryDownloads(appContext)
                val h = if (firstLoad) {
                    List(minOf(list.size, 8)) { a.createViewHolder(rv, 0) }
                } else {
                    emptyList()
                }
                list to h
            }
            android.util.Log.d("DL", "query+warm = ${android.os.SystemClock.uptimeMillis() - t0}ms")

            if (view == null) return@launch

            holders.forEach { rv.recycledViewPool.putRecycledView(it) }  // main thread: just puts them in the pool

            spinnerJob?.cancel()
            loading.hideSpring()

            if (firstLoad) {
                hasLoaded = true
                downloadedList.addAll(result)
                updateUIState()
                adapter?.notifyDataSetChanged()
                recyclerView.doOnPreDraw {
                    android.util.Log.d("DL", "first draw after = ${android.os.SystemClock.uptimeMillis() - t0}ms")
                }
                if (downloadedList.isNotEmpty()) playEntrance()
            } else {
                applyDiff(result)
            }
        }
    }

    /** Cards of the first screen cascade in after the first layout, before the first draw (no flicker). */
    private fun playEntrance() {
        recyclerView.doOnPreDraw {
            val kids = (0 until recyclerView.childCount).map { recyclerView.getChildAt(it) }
            kids.take(10).staggerIn(baseDelay = 0L, step = 40L, fromScale = 0.94f)
        }
    }

    /** On resume: touch only what changed (usually nothing) instead of rebinding everything. */
    private fun applyDiff(new: List<DownloadedFile>) {
        val old = downloadedList.toList()
        val same = old.size == new.size && old.indices.all {
            old[it].path == new[it].path && old[it].name == new[it].name && old[it].sizeBytes == new[it].sizeBytes
        }
        if (same) return

        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = old.size
            override fun getNewListSize() = new.size
            override fun areItemsTheSame(o: Int, n: Int) = old[o].path == new[n].path
            override fun areContentsTheSame(o: Int, n: Int) =
                old[o].name == new[n].name && old[o].sizeBytes == new[n].sizeBytes
        })
        downloadedList.clear()
        downloadedList.addAll(new)
        updateUIState()
        adapter?.let {
            diff.dispatchUpdatesTo(it)
            it.notifyItemRangeChanged(0, downloadedList.size, "shape") // fix grouped corners
        }
    }

    private fun updateUIState() {
        if (downloadedList.isEmpty()) {
            recyclerView.visibility = View.GONE
            if (emptyState.visibility != View.VISIBLE) {
                emptyState.showSpring(fromScale = 0.88f, spatial = com.mazen.linky.util.Motion.SpatialSlow)
            }
        } else {
            emptyState.hideSpring()
            recyclerView.visibility = View.VISIBLE
        }
    }

    private fun showMaterialMenu(anchorView: View, file: DownloadedFile, position: Int) {
        val context = requireContext()
        val listPopupWindow = ListPopupWindow(context)

        val options = arrayOf(
            getString(R.string.rename),
            getString(R.string.delete)
        )

        val popupAdapter = object : ArrayAdapter<String>(
            context,
            android.R.layout.simple_list_item_1,
            options
        ) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val tv = super.getView(position, convertView, parent) as TextView
                tv.textSize = 16f
                val padding = (16 * resources.displayMetrics.density).toInt()
                tv.setPadding(padding, padding, padding, padding)
                tv.setTextColor(ContextCompat.getColor(context, R.color.onSurface))
                tv.applyType(TypeRole.Title)
                return tv
            }
        }

        listPopupWindow.setAdapter(popupAdapter)
        listPopupWindow.anchorView = anchorView
        listPopupWindow.width = (240 * resources.displayMetrics.density).toInt()

        val backgroundDrawable = com.google.android.material.shape.MaterialShapeDrawable().apply {
            fillColor = android.content.res.ColorStateList.valueOf(
                ContextCompat.getColor(context, R.color.surfaceContainerLow)
            )
            setCornerSize(20f * resources.displayMetrics.density)
            setStroke(0f, android.graphics.Color.TRANSPARENT)
            elevation = 12f * resources.displayMetrics.density
        }
        listPopupWindow.setBackgroundDrawable(backgroundDrawable)

        listPopupWindow.setOnItemClickListener { _, _, itemPosition, _ ->
            when (itemPosition) {
                0 -> {
                    showMaterialRenameDialog(file, position)
                    listPopupWindow.dismiss()
                }
                1 -> {
                    showMaterialDeleteDialog(file, position)
                    listPopupWindow.dismiss()
                }
            }
        }

        listPopupWindow.show()
    }

    private fun findMediaUri(file: DownloadedFile): Uri? {
        val collection = if (file.isAudio) {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        }
        requireContext().contentResolver.query(
            collection,
            arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.DATA} = ?",
            arrayOf(file.path),
            null
        )?.use { c ->
            if (c.moveToFirst()) return ContentUris.withAppendedId(collection, c.getLong(0))
        }
        return null
    }

    private fun applyMediaStoreRename(
        oldFile: DownloadedFile,
        uri: Uri,
        newBaseName: String,
        ext: String
    ) {
        val context = requireContext()
        val displayName = if (ext.isNotEmpty()) "$newBaseName.$ext" else newBaseName
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
        }
        try {
            val updated = context.contentResolver.update(uri, values, null, null)
            if (updated > 0) {
                val parentPath = File(oldFile.path).parent.orEmpty()
                val newPath = File(parentPath, displayName).absolutePath
                MediaScannerConnection.scanFile(
                    context,
                    arrayOf(oldFile.path, newPath),
                    null,
                    null
                )
                val idx = downloadedList.indexOfFirst { it.path == oldFile.path }
                if (idx >= 0) {
                    val newSize = File(newPath).takeIf { it.exists() }?.length() ?: oldFile.sizeBytes
                    downloadedList[idx] = DownloadedFile(
                        name = displayName,
                        path = newPath,
                        sizeBytes = newSize,
                        isAudio = oldFile.isAudio
                    )
                    adapter?.notifyItemChanged(idx)
                }
                Toast.makeText(context, getString(R.string.rename_success), Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, getString(R.string.rename_failed), Toast.LENGTH_SHORT).show()
            }
        } catch (e: SecurityException) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                pendingRenameOldFile = oldFile
                pendingRenameUri = uri
                pendingRenameDisplayName = newBaseName
                pendingRenameExtension = ext
                val pi = MediaStore.createWriteRequest(context.contentResolver, listOf(uri))
                renameLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
            } else if (e is RecoverableSecurityException) {
                pendingRenameOldFile = oldFile
                pendingRenameUri = uri
                pendingRenameDisplayName = newBaseName
                pendingRenameExtension = ext
                renameLauncher.launch(
                    IntentSenderRequest.Builder(e.userAction.actionIntent.intentSender).build()
                )
            } else {
                Toast.makeText(context, getString(R.string.rename_failed), Toast.LENGTH_SHORT).show()
            }
        } catch (_: Exception) {
            Toast.makeText(context, getString(R.string.rename_failed), Toast.LENGTH_SHORT).show()
        }
    }

    private fun showMaterialRenameDialog(file: DownloadedFile, position: Int) {
        val context = requireContext()
        val (inputLayout, input) = context.expressiveInput(getString(R.string.rename_file))
        val oldName = file.name.substringBeforeLast(".")
        val ext = file.name.substringAfterLast(".", missingDelimiterValue = "")
        input.setText(oldName)
        input.setSelection(oldName.length)
        input.isSingleLine = true

        requireActivity().showExpressiveDialog(
            title = getString(R.string.rename_file),
            content = inputLayout,
            positiveText = getString(R.string.save),
            negativeText = getString(R.string.cancel),
            onPositive = save@{
                val newName = input.text.toString().trim().replace(Regex("[\\\\/:*?\"<>|]"), "_")
                if (newName.isEmpty()) return@save

                val uri = findMediaUri(file)
                if (uri != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    applyMediaStoreRename(file, uri, newName, ext)
                    return@save
                }

                val oldFile = File(file.path)
                val targetExt = oldFile.extension.ifEmpty { ext }
                val newFileName = if (targetExt.isNotEmpty()) "$newName.$targetExt" else newName
                val newFile = File(oldFile.parentFile, newFileName)
                if (newFile.exists() || !oldFile.renameTo(newFile)) {
                    Toast.makeText(context, getString(R.string.rename_failed), Toast.LENGTH_SHORT).show()
                    return@save
                }
                MediaScannerConnection.scanFile(
                    context,
                    arrayOf(file.path, newFile.absolutePath),
                    null,
                    null
                )
                val idx = downloadedList.indexOfFirst { it.path == file.path }.takeIf { it >= 0 } ?: position
                if (idx in downloadedList.indices) {
                    downloadedList[idx] = DownloadedFile(
                        name = newFile.name,
                        path = newFile.absolutePath,
                        sizeBytes = newFile.length(),
                        isAudio = file.isAudio
                    )
                    adapter?.notifyItemChanged(idx)
                }
                Toast.makeText(context, getString(R.string.rename_success), Toast.LENGTH_SHORT).show()
            }
        )
    }

    private fun deleteFile(file: DownloadedFile) {
        val resolver = requireContext().contentResolver
        val uri = findMediaUri(file)

        if (uri == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val target = File(file.path)
            if (!target.exists() || target.delete()) {
                MediaScannerConnection.scanFile(requireContext(), arrayOf(file.path), null, null)
                onFileDeleted(file)
            } else {
                onDeleteFailed()
            }
            return
        }

        try {
            if (resolver.delete(uri, null, null) > 0) {
                onFileDeleted(file)
            } else {
                onDeleteFailed()
            }
        } catch (e: SecurityException) {
            pendingDelete = file
            pendingDeleteUri = uri
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                    val pi = MediaStore.createDeleteRequest(resolver, listOf(uri))
                    deleteLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
                }
                e is RecoverableSecurityException -> {
                    deleteLauncher.launch(
                        IntentSenderRequest.Builder(e.userAction.actionIntent.intentSender).build()
                    )
                }
                else -> {
                    pendingDelete = null
                    pendingDeleteUri = null
                    onDeleteFailed()
                }
            }
        } catch (_: Exception) {
            onDeleteFailed()
        }
    }

    private fun onFileDeleted(file: DownloadedFile) {
        if (view == null) return
        val position = downloadedList.indexOfFirst { it.path == file.path }
        if (position >= 0) {
            downloadedList.removeAt(position)
            adapter?.notifyItemRemoved(position)
            val from = (position - 1).coerceAtLeast(0)
            adapter?.notifyItemRangeChanged(from, downloadedList.size - from, "shape")
            updateUIState()
        }
        Toast.makeText(requireContext(), getString(R.string.delete_success), Toast.LENGTH_SHORT).show()
    }

    private fun onDeleteFailed() {
        if (view == null) return
        Toast.makeText(requireContext(), getString(R.string.delete_failed), Toast.LENGTH_SHORT).show()
    }

    private fun showMaterialDeleteDialog(file: DownloadedFile, position: Int) {
        requireActivity().showExpressiveDialog(
            title = getString(R.string.delete_file),
            message = getString(R.string.delete_confirm_msg, file.name),
            positiveText = getString(R.string.delete),
            negativeText = getString(R.string.cancel),
            destructive = true,
            onPositive = { deleteFile(file) }
        )
    }

    private fun openFile(file: DownloadedFile) {
        val context = requireContext()
        val uri: Uri = findMediaUri(file) ?: run {
            val f = File(file.path)
            if (!f.exists()) {
                Toast.makeText(context, getString(R.string.file_not_found), Toast.LENGTH_SHORT).show()
                return
            }
            try {
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
            } catch (_: IllegalArgumentException) {
                Toast.makeText(context, getString(R.string.cant_open_file), Toast.LENGTH_SHORT).show()
                return
            }
        }
        val ext = file.name.substringAfterLast('.', "").lowercase()
        val mimeType = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            ?: if (file.isAudio) "audio/*" else "video/*"

        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(Intent.createChooser(intent, getString(R.string.open_with)))
        } catch (_: Exception) {
            Toast.makeText(context, R.string.cant_open_file, Toast.LENGTH_SHORT).show()
        }
    }
}
