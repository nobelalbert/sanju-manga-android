package com.sanju.manga.ui

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.sanju.manga.R
import android.widget.EditText
import android.text.InputType
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.sanju.manga.data.LibraryStore
import com.sanju.manga.engine.UrlPolicy
import com.sanju.manga.providers.*
import kotlinx.coroutines.isActive
import com.sanju.manga.data.SourceCatalog
import com.sanju.manga.databinding.FragmentSourcesBinding
import com.sanju.manga.model.SourceKind
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class SourcesFragment : Fragment() {

    private var _binding: FragmentSourcesBinding? = null
    private val binding get() = _binding!!

    private lateinit var adapter: SourceAdapter
    private var healthJob: Job? = null
    private lateinit var store: LibraryStore
    private val registry = ProviderRegistry.shared
    private val discovery = DiscoveryOrchestrator.shared

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentSourcesBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        store = LibraryStore(requireContext())
        discovery.ensureDefaultProvidersRegistered(store.getOpdsCatalogUrl())
        binding.opdsButton.setOnClickListener { showServerDialog() }
        adapter = SourceAdapter(::onSourceClicked) { id, enabled ->
            registry.setProviderEnabled(id, enabled)
            runHealthCheck()
        }
        binding.sourcesRecyclerView.layoutManager = LinearLayoutManager(requireContext())
        binding.sourcesRecyclerView.adapter = adapter
        binding.checkHealthButton.setOnClickListener { runHealthCheck() }
        runHealthCheck()
    }

    private fun showServerDialog() {
        val input = EditText(requireContext()).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            hint = "https://example.org/opds"
            setSingleLine()
            setText(store.getOpdsCatalogUrl())
        }
        fun applyUrl(url: String) {
            store.setOpdsCatalogUrl(url)
            discovery.configureOpdsCatalogUrl(url)
            runHealthCheck()
        }
        val dialog = MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.opds_server)
            .setMessage("Enter an HTTPS OPDS 1.2 feed from Komga, Kavita or Suwayomi.")
            .setView(input).setPositiveButton("Save", null)
            .setNeutralButton(R.string.action_clear) { _, _ -> applyUrl("") }
            .setNegativeButton(R.string.action_cancel, null).show()
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            val url = input.text.toString().trim()
            if (url.isNotEmpty() && !UrlPolicy.isSafeHttpsUrl(url)) {
                input.error = "Enter a valid HTTPS URL"
            } else {
                applyUrl(url)
                dialog.dismiss()
            }
        }
    }

    private fun runHealthCheck() {
        healthJob?.cancel()
        binding.checkHealthButton.isEnabled = false
        binding.checkHealthButton.text = getString(R.string.source_status_checking)

        adapter.submit(registry.getAllAdapters(), null)
        healthJob = viewLifecycleOwner.lifecycleScope.launch {
            val checked = try {
                discovery.checkAllProvidersHealth()
            } catch (_: Exception) { emptyList() }
            if (!isActive || _binding == null) return@launch
            adapter.submit(registry.getAllAdapters(), checked)
            binding.checkHealthButton.isEnabled = true
            binding.checkHealthButton.text = getString(R.string.action_check_health)
        }
    }

    private fun onSourceClicked(provider: ProviderAdapter) {
        if (provider.id.contains("opds", true)) return showServerDialog()
        val source = SourceCatalog.defaultSources().find { it.id == provider.id }
        if (source == null) {
            (activity as? MainActivity)?.switchToExplore()
            return
        }
        when (source.kind) {
            SourceKind.NATIVE_API -> {
                (activity as? MainActivity)?.switchToExplore()
            }
            SourceKind.OFFICIAL_PORTAL -> {
                val intent = Intent(requireContext(), PortalWebViewActivity::class.java).apply {
                    putExtra(PortalWebViewActivity.EXTRA_URL, source.baseUrl)
                    putExtra(PortalWebViewActivity.EXTRA_TITLE, source.name)
                    putExtra(PortalWebViewActivity.EXTRA_SEARCH_TEMPLATE, source.searchUrlTemplate)
                }
                startActivity(intent)
            }
        }
    }

    override fun onDestroyView() {
        healthJob?.cancel()
        _binding = null
        super.onDestroyView()
    }
}
