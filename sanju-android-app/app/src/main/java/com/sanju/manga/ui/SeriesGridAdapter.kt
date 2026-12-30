package com.sanju.manga.ui

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.sanju.manga.R
import com.sanju.manga.data.ImageLoader
import com.sanju.manga.databinding.ItemSeriesCardBinding
import com.sanju.manga.model.MangaSeries
import java.util.Locale

data class SeriesCardItem(
    val series: MangaSeries,
    val progressLabel: String? = null
)

class SeriesGridAdapter(
    private val onSeriesClick: (MangaSeries) -> Unit,
    private val onSeriesLongClick: ((MangaSeries) -> Unit)? = null
) : RecyclerView.Adapter<SeriesGridAdapter.SeriesViewHolder>() {

    private val items = mutableListOf<SeriesCardItem>()

    fun submitSeries(seriesList: List<MangaSeries>) {
        items.clear()
        items.addAll(seriesList.map { SeriesCardItem(series = it) })
        notifyDataSetChanged()
    }

    fun appendSeries(moreSeries: List<MangaSeries>) {
        if (moreSeries.isEmpty()) return
        val existingIds = items.map { it.series.id }.toHashSet()
        val uniqueNew = moreSeries.filter { it.id !in existingIds }
        if (uniqueNew.isEmpty()) return
        val start = items.size
        items.addAll(uniqueNew.map { SeriesCardItem(series = it) })
        notifyItemRangeInserted(start, uniqueNew.size)
    }

    fun submitCardItems(cardItems: List<SeriesCardItem>) {
        items.clear()
        items.addAll(cardItems)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SeriesViewHolder {
        val binding = ItemSeriesCardBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return SeriesViewHolder(binding)
    }

    override fun onBindViewHolder(holder: SeriesViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    inner class SeriesViewHolder(
        private val binding: ItemSeriesCardBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: SeriesCardItem) {
            val series = item.series
            binding.titleText.text = series.title
            binding.formatBadge.text = series.format.label
            binding.formatBadge.backgroundTintList = ColorStateList.valueOf(series.format.badgeColorHex)

            val rating = series.rating
            if (rating != null && rating > 0.0) {
                binding.ratingBadge.visibility = View.VISIBLE
                binding.ratingBadge.text = String.format(Locale.US, "★ %.1f", rating)
            } else {
                binding.ratingBadge.visibility = View.GONE
            }

            if (!item.progressLabel.isNullOrBlank()) {
                binding.progressBadge.visibility = View.VISIBLE
                binding.progressBadge.text = item.progressLabel
            } else {
                binding.progressBadge.visibility = View.GONE
            }

            ImageLoader.load(
                context = binding.root.context,
                url = series.coverUrl,
                target = binding.coverImage,
                placeholderRes = R.drawable.ic_placeholder_cover,
                maxWidthPx = 420
            )

            binding.root.setOnClickListener {
                onSeriesClick(series)
            }
            binding.root.setOnLongClickListener {
                if (onSeriesLongClick != null) {
                    onSeriesLongClick.invoke(series)
                    true
                } else {
                    false
                }
            }
        }
    }
}
