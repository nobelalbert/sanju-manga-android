package com.sanju.manga.ui

import android.content.res.ColorStateList
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.sanju.manga.R
import com.sanju.manga.data.ImageLoader
import com.sanju.manga.databinding.ItemHistoryBinding
import com.sanju.manga.model.HistoryEntry

class HistoryAdapter(
    private val onItemClick: (HistoryEntry) -> Unit,
    private val onResumeClick: (HistoryEntry) -> Unit
) : RecyclerView.Adapter<HistoryAdapter.HistoryViewHolder>() {

    private val items = mutableListOf<HistoryEntry>()

    fun submitList(entries: List<HistoryEntry>) {
        items.clear()
        items.addAll(entries)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): HistoryViewHolder {
        val binding = ItemHistoryBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return HistoryViewHolder(binding)
    }

    override fun onBindViewHolder(holder: HistoryViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    inner class HistoryViewHolder(
        private val binding: ItemHistoryBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(entry: HistoryEntry) {
            val series = entry.series
            binding.historyTitleText.text = series.title
            binding.historyFormatPill.text = series.format.label
            binding.historyFormatPill.backgroundTintList =
                ColorStateList.valueOf(series.format.badgeColorHex)

            val relativeTime = if (entry.readAtMs > 0L) {
                DateUtils.getRelativeTimeSpanString(
                    entry.readAtMs,
                    System.currentTimeMillis(),
                    DateUtils.MINUTE_IN_MILLIS,
                    DateUtils.FORMAT_ABBREV_RELATIVE
                ).toString()
            } else {
                ""
            }
            binding.historyTimeText.text = relativeTime

            val pagePart = if (entry.totalPages > 0) {
                " • Page ${entry.pageIndex + 1}/${entry.totalPages}"
            } else {
                ""
            }
            val titleSuffix = entry.chapterTitle.takeIf { it.isNotBlank() }?.let { " — $it" }.orEmpty()
            binding.historyProgressText.text = "${entry.chapterLabel}$titleSuffix$pagePart"

            ImageLoader.load(
                context = binding.root.context,
                url = series.coverUrl,
                target = binding.historyCoverImage,
                placeholderRes = R.drawable.ic_placeholder_cover,
                maxWidthPx = 240
            )

            binding.root.setOnClickListener { onItemClick(entry) }
            binding.resumeButton.setOnClickListener { onResumeClick(entry) }
        }
    }
}
