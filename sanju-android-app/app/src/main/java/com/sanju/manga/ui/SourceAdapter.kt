package com.sanju.manga.ui

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.sanju.manga.R
import com.sanju.manga.databinding.ItemSourceBinding
import com.sanju.manga.model.MangaSource
import com.sanju.manga.model.SourceHealthState
import com.sanju.manga.model.SourceKind

class SourceAdapter(
    private val onSourceClick: (MangaSource) -> Unit
) : RecyclerView.Adapter<SourceAdapter.SourceViewHolder>() {

    private val items = mutableListOf<MangaSource>()

    fun submitList(sources: List<MangaSource>) {
        items.clear()
        items.addAll(sources)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SourceViewHolder {
        val binding = ItemSourceBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return SourceViewHolder(binding)
    }

    override fun onBindViewHolder(holder: SourceViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    inner class SourceViewHolder(
        private val binding: ItemSourceBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(source: MangaSource) {
            val ctx = binding.root.context
            binding.sourceNameText.text = source.name
            binding.sourceKindBadge.text = source.kind.label
            binding.sourceSubtitleText.text = source.subtitle
            binding.sourceSpecialtyPill.text = source.specialty
            binding.sourceTranslationBadge.text = source.translationBadge

            val iconRes = if (source.kind == SourceKind.OFFICIAL_PORTAL) {
                R.drawable.ic_open_external
            } else {
                R.drawable.ic_chevron_right
            }
            binding.sourceOpenIcon.setImageResource(iconRes)

            when (source.healthState) {
                SourceHealthState.ONLINE -> {
                    val latency = source.latencyMs ?: 1L
                    binding.sourceHealthText.text = ctx.getString(R.string.source_status_online, latency)
                    binding.sourceHealthText.setTextColor(ContextCompat.getColor(ctx, R.color.status_online))
                    binding.sourceHealthDot.backgroundTintList =
                        ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.status_online))
                    binding.sourceHealthPill.backgroundTintList =
                        ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.status_online_bg))
                }
                SourceHealthState.OFFLINE -> {
                    binding.sourceHealthText.text = ctx.getString(R.string.source_status_offline)
                    binding.sourceHealthText.setTextColor(ContextCompat.getColor(ctx, R.color.status_error))
                    binding.sourceHealthDot.backgroundTintList =
                        ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.status_error))
                    binding.sourceHealthPill.backgroundTintList =
                        ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.status_error_bg))
                }
                SourceHealthState.CHECKING -> {
                    binding.sourceHealthText.text = ctx.getString(R.string.source_status_checking)
                    binding.sourceHealthText.setTextColor(ContextCompat.getColor(ctx, R.color.status_warning))
                    binding.sourceHealthDot.backgroundTintList =
                        ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.status_warning))
                    binding.sourceHealthPill.backgroundTintList =
                        ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.status_warning_bg))
                }
                SourceHealthState.UNKNOWN -> {
                    binding.sourceHealthText.text = ctx.getString(R.string.source_status_unknown)
                    binding.sourceHealthText.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
                    binding.sourceHealthDot.backgroundTintList =
                        ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.text_secondary))
                    binding.sourceHealthPill.backgroundTintList =
                        ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.bg_surface))
                }
            }

            binding.root.setOnClickListener { onSourceClick(source) }
        }
    }
}
