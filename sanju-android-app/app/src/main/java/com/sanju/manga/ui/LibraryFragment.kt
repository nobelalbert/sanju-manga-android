package com.sanju.manga.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.sanju.manga.R
import com.sanju.manga.data.LibraryStore
import com.sanju.manga.data.MangaRepository
import com.sanju.manga.databinding.FragmentLibraryBinding
import com.sanju.manga.engine.KotatsuBackupParser
import com.sanju.manga.model.ImportedTitle
import com.sanju.manga.model.LibraryCategory
import com.sanju.manga.model.MangaSeries
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.charset.StandardCharsets

class LibraryFragment : Fragment() {

    private var _binding: FragmentLibraryBinding? = null
    private val binding get() = _binding!!

    private lateinit var libraryStore: LibraryStore
    private lateinit var adapter: SeriesGridAdapter
    private var selectedCategory: LibraryCategory? = null

    private val importBackupLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            handleImportUri(uri)
        }
    }

    private val exportBackupLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        if (uri != null) {
            handleExportUri(uri)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentLibraryBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        libraryStore = LibraryStore(requireContext())

        adapter = SeriesGridAdapter(
            onSeriesClick = { series -> openSeriesDetail(series) },
            onSeriesLongClick = { series -> showCategoryDialog(series) }
        )

        binding.libraryRecyclerView.layoutManager = GridLayoutManager(requireContext(), 3)
        binding.libraryRecyclerView.adapter = adapter

        binding.categoryChipGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            selectedCategory = when (checkedIds.firstOrNull()) {
                R.id.chipLibReading -> LibraryCategory.READING
                R.id.chipLibPlan -> LibraryCategory.PLAN_TO_READ
                R.id.chipLibCompleted -> LibraryCategory.COMPLETED
                else -> null
            }
            refreshLibrary()
        }

        val launchImport: (View) -> Unit = {
            importBackupLauncher.launch(arrayOf("application/zip", "application/json", "*/*"))
        }
        binding.importKotatsuButton.setOnClickListener(launchImport)
        binding.emptyImportButton.setOnClickListener(launchImport)

        binding.exportBackupButton.setOnClickListener {
            val timestamp = System.currentTimeMillis() / 1000L
            exportBackupLauncher.launch("sanju-library-$timestamp.json")
        }

        refreshLibrary()
    }

    override fun onResume() {
        super.onResume()
        refreshLibrary()
    }

    fun refreshLibrary() {
        if (_binding == null || !::libraryStore.isInitialized) return
        val entries = libraryStore.getLibrary(selectedCategory)
        val cards = entries.map { entry ->
            SeriesCardItem(
                series = entry.series,
                progressLabel = entry.lastReadChapterLabel?.takeIf { it.isNotBlank() }
            )
        }
        adapter.submitCardItems(cards)
        binding.emptyLibraryLayout.visibility = if (cards.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun handleImportUri(uri: Uri) {
        val ctx = requireContext()
        val fileName = resolveFileName(uri)
        viewLifecycleOwner.lifecycleScope.launch {
            val imported: List<ImportedTitle>? = withContext(Dispatchers.IO) {
                try {
                    ctx.contentResolver.openInputStream(uri)?.use { stream ->
                        KotatsuBackupParser.parseBackupStream(stream, fileName)
                    }
                } catch (_: Exception) {
                    null
                }
            }

            if (_binding == null) return@launch

            if (imported == null) {
                Toast.makeText(
                    ctx,
                    getString(R.string.library_import_error, fileName ?: "backup"),
                    Toast.LENGTH_LONG
                ).show()
                return@launch
            }

            val added = withContext(Dispatchers.IO) {
                libraryStore.mergeImportedTitles(imported)
            }
            refreshLibrary()

            if (added > 0) {
                Toast.makeText(
                    ctx,
                    getString(R.string.library_import_success, added),
                    Toast.LENGTH_LONG
                ).show()
                resolveImportedCoversInBackground(imported)
            } else {
                Toast.makeText(ctx, getString(R.string.library_import_none), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun resolveImportedCoversInBackground(imported: List<ImportedTitle>) {
        if (imported.isEmpty()) return
        val toResolve = imported.take(25)
        binding.importStatusBanner.visibility = View.VISIBLE
        binding.importStatusBanner.text = "Fetching covers & metadata for ${toResolve.size} imported title(s)…"

        viewLifecycleOwner.lifecycleScope.launch {
            var resolvedCount = 0
            for (item in toResolve) {
                val resolved = try {
                    MangaRepository.shared.resolveImportedTitle(item)
                } catch (_: Exception) {
                    null
                }
                if (resolved != null) {
                    withContext(Dispatchers.IO) {
                        val existing = libraryStore.getLibrary(null).firstOrNull {
                            it.series.title.equals(item.title, ignoreCase = true) &&
                                it.series.id.startsWith("imported:")
                        }
                        if (existing != null && existing.series.id != resolved.id) {
                            libraryStore.removeFromLibrary(existing.series.id)
                        }
                        libraryStore.saveToLibrary(resolved, item.category)
                    }
                    resolvedCount++
                    if (_binding != null) {
                        binding.importStatusBanner.text =
                            "Matched $resolvedCount / ${toResolve.size} imported title(s)…"
                        refreshLibrary()
                    }
                }
            }
            if (_binding != null) {
                binding.importStatusBanner.visibility = View.GONE
                refreshLibrary()
            }
        }
    }

    private fun handleExportUri(uri: Uri) {
        val ctx = requireContext()
        viewLifecycleOwner.lifecycleScope.launch {
            val allEntries = withContext(Dispatchers.IO) { libraryStore.getLibrary(null) }
            val json = KotatsuBackupParser.exportSanjuBackupJson(allEntries)
            val ok = withContext(Dispatchers.IO) {
                try {
                    ctx.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(json.toByteArray(StandardCharsets.UTF_8))
                        out.flush()
                    }
                    true
                } catch (_: Exception) {
                    false
                }
            }
            if (_binding == null) return@launch
            if (ok) {
                Toast.makeText(
                    ctx,
                    getString(R.string.library_export_success, allEntries.size),
                    Toast.LENGTH_LONG
                ).show()
            } else {
                Toast.makeText(
                    ctx,
                    getString(R.string.library_export_error, "write failed"),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun showCategoryDialog(series: MangaSeries) {
        val categories = LibraryCategory.entries
        val labels = categories.map { it.label }.toTypedArray()
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(series.title)
            .setItems(labels) { _, index ->
                libraryStore.updateCategory(series.id, categories[index])
                refreshLibrary()
            }
            .setNegativeButton(R.string.action_remove_library) { _, _ ->
                libraryStore.removeFromLibrary(series.id)
                refreshLibrary()
            }
            .setNeutralButton(R.string.action_cancel, null)
            .show()
    }

    private fun openSeriesDetail(series: MangaSeries) {
        NavigationCache.putSeries(series)
        val intent = Intent(requireContext(), SeriesDetailActivity::class.java).apply {
            putExtra(SeriesDetailActivity.EXTRA_SERIES_ID, series.id)
        }
        startActivity(intent)
    }

    private fun resolveFileName(uri: Uri): String? {
        return try {
            requireContext().contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
            }
        } catch (_: Exception) {
            uri.lastPathSegment
        }
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }
}
