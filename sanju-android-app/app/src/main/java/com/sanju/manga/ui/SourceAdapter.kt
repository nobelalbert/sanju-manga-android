package com.sanju.manga.ui

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.sanju.manga.R
import com.sanju.manga.databinding.ItemSourceBinding
import com.sanju.manga.providers.*

class SourceAdapter(
    private val onClick: (ProviderAdapter) -> Unit,
    private val onToggle: (String, Boolean) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    private data class Row(val heading: String, val provider: ProviderAdapter? = null)
    private val items = mutableListOf<Row>()
    private var health = emptyMap<String, ProviderHealthReport>()
    private var checking = false

    fun submit(providers: List<ProviderAdapter>, reports: List<ProviderHealthReport>?) {
        items.clear()
        checking = reports == null
        health = reports.orEmpty().associateBy { it.providerId }
        fun group(title: String, matches: List<ProviderAdapter>) {
            if (matches.isEmpty()) return
            items.add(Row(title))
            matches.forEach { items.add(Row(title, it)) }
        }
        // Registry snapshots collapse duplicate IDs. Recover each registered role for multi-role sources.
        val ids = providers.map { it.id }.toSet()
        val registry = ProviderRegistry.shared
        group("Metadata Providers", registry.getMetadataProviders(false).filter { it.id in ids })
        group("Chapter Discovery Providers", registry.getChapterProviders(false).filter { it.id in ids })
        group("Reading & Official Portals", registry.getReadingProviders(false).filter { it.id in ids })
        notifyDataSetChanged()
    }

    private class Heading(val label: TextView) : RecyclerView.ViewHolder(label)
    private class Source(val views: ItemSourceBinding) : RecyclerView.ViewHolder(views.root)
    override fun getItemCount() = items.size
    override fun getItemViewType(position: Int) = if (items[position].provider == null) 0 else 1

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        if (viewType == 0) return Heading(TextView(parent.context).apply {
            setTextColor(context.getColor(R.color.accent_secondary))
            textSize = 16f
            val pad = (12 * resources.displayMetrics.density).toInt()
            setPadding(0, pad, 0, pad)
        })
        return Source(ItemSourceBinding.inflate(LayoutInflater.from(parent.context), parent, false))
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val row = items[position]
        if (holder is Heading) {
            holder.label.text = row.heading
            return
        }
        val provider = row.provider ?: return
        val enabled = ProviderRegistry.shared.isProviderEnabled(provider.id)
        val report = health[provider.id]?.takeIf { enabled }
        with((holder as Source).views) {
            sourceNameText.text = provider.name
            sourceKindBadge.text = provider.accessRequirement.label
            val capabilities = provider.capabilities.joinToString(" · ") {
                it.name.lowercase().replace('_', ' ').replaceFirstChar { ch -> ch.uppercase() }
            }
            sourceSubtitleText.text = listOfNotNull(provider.description, capabilities,
                provider.apiLimitationNote ?: report?.apiLimitationNote,
                report?.takeUnless { it.status.isHealthy }?.message)
                .filter { it.isNotBlank() }.distinct().joinToString("\n")
            sourceHealthText.text = when {
                !enabled -> "Disabled"
                checking -> "Checking…"
                report == null -> "No report"
                else -> report.status.label + report.latencyMs?.let { " · ${it}ms" }.orEmpty()
            }
            val color = root.context.getColor(when (report?.status?.isHealthy) {
                true -> R.color.status_online
                false -> R.color.status_warning
                null -> R.color.text_secondary
            })
            sourceHealthDot.backgroundTintList = ColorStateList.valueOf(color)
            sourceHealthText.setTextColor(color)
            sourceEnabled.contentDescription = "Enable ${provider.name}"
            sourceEnabled.setOnCheckedChangeListener(null)
            sourceEnabled.isChecked = enabled
            sourceEnabled.setOnCheckedChangeListener { _, checked -> onToggle(provider.id, checked) }
            root.setOnClickListener { if (enabled) onClick(provider) else sourceEnabled.toggle() }
        }
    }
}
