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
import com.sanju.manga.data.MangaRepository
import com.sanju.manga.data.SourceCatalog
import com.sanju.manga.databinding.FragmentSourcesBinding
import com.sanju.manga.model.MangaSource
import com.sanju.manga.model.SourceHealthState
import com.sanju.manga.model.SourceKind
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class SourcesFragment : Fragment() {

    private var _binding: FragmentSourcesBinding? = null
    private val binding get() = _binding!!

    private lateinit var adapter: SourceAdapter
    private var healthJob: Job? = null
    private var hasCheckedOnce: Boolean = false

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

        adapter = SourceAdapter { source -> onSourceClicked(source) }
        binding.sourcesRecyclerView.layoutManager = LinearLayoutManager(requireContext())
        binding.sourcesRecyclerView.adapter = adapter
        adapter.submitList(SourceCatalog.defaultSources())

        binding.checkHealthButton.setOnClickListener {
            runHealthCheck()
        }

        if (!hasCheckedOnce) {
            hasCheckedOnce = true
            runHealthCheck()
        }
    }

    private fun runHealthCheck() {
        healthJob?.cancel()
        binding.checkHealthButton.isEnabled = false
        binding.checkHealthButton.text = getString(R.string.source_status_checking)

        val checkingList = SourceCatalog.defaultSources().map {
            it.copy(healthState = SourceHealthState.CHECKING, latencyMs = null)
        }
        adapter.submitList(checkingList)

        healthJob = viewLifecycleOwner.lifecycleScope.launch {
            val checked = try {
                SourceCatalog.checkAllSourcesHealth(MangaRepository.shared.client)
            } catch (_: Exception) {
                SourceCatalog.defaultSources()
            }
            if (_binding == null) return@launch
            adapter.submitList(checked)
            binding.checkHealthButton.isEnabled = true
            binding.checkHealthButton.text = getString(R.string.action_check_health)
        }
    }

    private fun onSourceClicked(source: MangaSource) {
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
