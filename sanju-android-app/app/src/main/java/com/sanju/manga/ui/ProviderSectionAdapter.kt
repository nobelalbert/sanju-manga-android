package com.sanju.manga.ui

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.sanju.manga.R
import com.sanju.manga.data.ImageLoader
import com.sanju.manga.databinding.ItemProviderResultCardBinding
import com.sanju.manga.databinding.ItemProviderSectionBinding
import com.sanju.manga.model.MangaSeries
import com.sanju.manga.providers.ProviderSearchSection
import com.sanju.manga.providers.ProviderStatus

class ProviderSectionAdapter(
    private val open: (MangaSeries) -> Unit,
    private val onViewAll: (ProviderSearchSection) -> Unit
) : RecyclerView.Adapter<ProviderSectionAdapter.Section>() {
    private var sections = emptyList<ProviderSearchSection>()

    fun submit(items: List<ProviderSearchSection>) {
        sections = items
        notifyDataSetChanged()
    }

    class Section(val views: ItemProviderSectionBinding) : RecyclerView.ViewHolder(views.root)
    override fun getItemCount() = sections.size
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        Section(ItemProviderSectionBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Section, position: Int) {
        val section = sections[position]
        with(holder.views) {
            val ctx = root.context
            val healthy = section.status.isHealthy
            providerName.text = section.providerName
            providerStatus.text = when (section.status) {
                ProviderStatus.SERVER_ERROR -> Regex("\\b5\\d{2}\\b").find(section.statusMessage)
                    ?.let { "Server error (${it.value})" } ?: section.status.label
                else -> section.status.label + section.latencyMs?.let { " · ${it}ms" }.orEmpty()
            }
            providerStatus.setTextColor(ctx.getColor(if (healthy) R.color.status_online else R.color.status_warning))
            providerStatus.backgroundTintList = ColorStateList.valueOf(
                ctx.getColor(if (healthy) R.color.status_online_bg else R.color.status_warning_bg))
            resultCount.text = "${maxOf(section.totalResults, section.results.size)} titles" +
                section.availableChaptersHint?.let { " · $it ch" }.orEmpty()
            providerError.isVisible = !healthy
            providerError.text = section.statusMessage
            posters.isVisible = section.results.isNotEmpty()
            viewAll.isVisible = posters.isVisible
            viewAll.setOnClickListener { onViewAll(section) }
            posters.layoutManager = LinearLayoutManager(ctx, RecyclerView.HORIZONTAL, false)
            posters.adapter = Posters(section.results, open)
        }
    }

    private class Poster(val views: ItemProviderResultCardBinding) : RecyclerView.ViewHolder(views.root)
    private class Posters(val items: List<MangaSeries>, val open: (MangaSeries) -> Unit) :
        RecyclerView.Adapter<Poster>() {
        override fun getItemCount() = items.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Poster(ItemProviderResultCardBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Poster, position: Int) {
            val series = items[position]
            with(holder.views) {
                title.text = series.title
                ImageLoader.load(root.context, series.coverUrl, cover, R.drawable.ic_placeholder_cover, maxWidthPx = 360)
                root.setOnClickListener { open(series) }
            }
        }
    }
}
