package com.sanju.manga.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.sanju.manga.R
import com.sanju.manga.databinding.ItemChapterBinding
import com.sanju.manga.model.CuratedChapter
import com.sanju.manga.model.AccessRequirement
import com.sanju.manga.engine.ChapterFlowEngine
import androidx.core.view.isVisible

class ChapterAdapter(
    private val onChapterClick: (CuratedChapter) -> Unit
) : RecyclerView.Adapter<ChapterAdapter.ChapterViewHolder>() {

    private val items = mutableListOf<CuratedChapter>()
    private var readIds: Set<String> = emptySet()

    private var readNumbers = emptySet<String>()
    private var languages = emptyMap<Pair<String, String>, String>()

    fun submitChapters(chapters: List<CuratedChapter>, readChapterIds: Set<String>,
                       readChapterNumbers: Set<String>, chapterLanguages: Map<Pair<String, String>, String>) {
        items.clear()
        items.addAll(chapters)
        languages = chapterLanguages
        readIds = readChapterIds
        readNumbers = readChapterNumbers
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ChapterViewHolder {
        val binding = ItemChapterBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ChapterViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ChapterViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    inner class ChapterViewHolder(
        private val binding: ItemChapterBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(chapter: CuratedChapter) {
            val ctx = binding.root.context
            val isRead = chapter.id in readIds || (chapter.chapterNumber != null &&
                ChapterFlowEngine.formatChapterNumber(chapter.chapterNumber, null) in readNumbers)

            val numberLabel = if (chapter.displayNumber.equals("Oneshot", ignoreCase = true)) {
                "Oneshot"
            } else {
                "Ch. ${chapter.displayNumber}"
            }
            binding.chapterNumberText.text = numberLabel
            binding.chapterNumberText.setTextColor(
                ContextCompat.getColor(
                    ctx,
                    if (isRead) R.color.text_secondary else R.color.text_primary
                )
            )

            if (chapter.title.isNotBlank()) {
                binding.chapterTitleText.visibility = View.VISIBLE
                binding.chapterTitleText.text = chapter.title
            } else {
                binding.chapterTitleText.visibility = View.GONE
            }

            val metaParts = mutableListOf<String>()
            metaParts.add(languages[chapter.providerId to chapter.id].orEmpty().uppercase())
            if (chapter.groupName.isNotBlank()) metaParts.add(chapter.groupName)
            if (chapter.publishedAt.isNotBlank()) metaParts.add(chapter.publishedAt.take(10))
            if (chapter.pageCount > 0) {
                metaParts.add("${chapter.pageCount}p")
            }
            if (chapter.alternateCount > 0) {
                metaParts.add("+${chapter.alternateCount} merged")
            }
            binding.chapterMetaText.text = metaParts.filter { it.isNotBlank() }.joinToString(" • ")

            val isExternal = chapter.isOfficialExternal || (!chapter.externalUrl.isNullOrBlank() && chapter.pageCount == 0)
            binding.chapterProviderBadge.text = chapter.sourceName
            binding.chapterAccessBadge.text = chapter.accessRequirement.shortLabel()
            val count = chapter.availableProviderIds.size - 1
            binding.chapterAlternativesBadge.isVisible = count > 0
            binding.chapterAlternativesBadge.text = if (count == 1) "+1 alt source" else "+$count alt sources"
            binding.chapterActionIcon.setImageResource(
                if (isExternal) R.drawable.ic_open_external else R.drawable.ic_chevron_right
            )
            binding.chapterReadIcon.visibility = if (isRead) View.VISIBLE else View.GONE
            binding.root.alpha = if (isRead) 0.78f else 1.0f

            binding.root.setOnClickListener { onChapterClick(chapter) }
        }
    }
}

internal fun AccessRequirement.shortLabel() = when (this) {
    AccessRequirement.WAIT_UNTIL_FREE -> "WUF"
    AccessRequirement.SUBSCRIPTION_OR_PAYWALL -> "Sub"
    AccessRequirement.API_UNAVAILABLE -> "No API"
    else -> label
}
