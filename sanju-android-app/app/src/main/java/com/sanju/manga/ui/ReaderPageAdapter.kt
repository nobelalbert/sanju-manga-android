package com.sanju.manga.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.recyclerview.widget.RecyclerView
import com.sanju.manga.R
import com.sanju.manga.data.ImageLoader
import com.sanju.manga.databinding.ItemReaderFooterBinding
import com.sanju.manga.databinding.ItemReaderPageBinding
import com.sanju.manga.model.ReadingMode

class ReaderPageAdapter(
    private val onTapPage: () -> Unit,
    private val onNextChapterClick: () -> Unit,
    private val onBackToSeriesClick: () -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private val pageUrls = mutableListOf<String>()
    private var readingMode: ReadingMode = ReadingMode.WEBTOON
    private var currentChapterLabel: String = ""
    private var nextChapterLabel: String? = null
    private var maxWidthPx: Int = 1080

    fun submitPages(
        urls: List<String>,
        mode: ReadingMode,
        chapterLabel: String,
        nextLabel: String?,
        targetMaxWidthPx: Int
    ) {
        pageUrls.clear()
        pageUrls.addAll(urls)
        readingMode = mode
        currentChapterLabel = chapterLabel
        nextChapterLabel = nextLabel
        maxWidthPx = targetMaxWidthPx
        notifyDataSetChanged()
    }

    fun updateReadingMode(mode: ReadingMode) {
        if (readingMode == mode) return
        readingMode = mode
        notifyDataSetChanged()
    }

    fun getPageCount(): Int = pageUrls.size

    fun getPageUrl(index: Int): String? = pageUrls.getOrNull(index)

    override fun getItemViewType(position: Int): Int {
        return if (position < pageUrls.size) VIEW_TYPE_PAGE else VIEW_TYPE_FOOTER
    }

    override fun getItemCount(): Int {
        return if (pageUrls.isEmpty()) 0 else pageUrls.size + 1
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == VIEW_TYPE_PAGE) {
            val binding = ItemReaderPageBinding.inflate(inflater, parent, false)
            PageViewHolder(binding)
        } else {
            val binding = ItemReaderFooterBinding.inflate(inflater, parent, false)
            FooterViewHolder(binding)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (holder) {
            is PageViewHolder -> holder.bind(pageUrls[position], position)
            is FooterViewHolder -> holder.bind()
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        super.onViewRecycled(holder)
        if (holder is PageViewHolder) {
            holder.recycle()
        }
    }

    inner class PageViewHolder(
        private val binding: ItemReaderPageBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(url: String, position: Int) {
            val isWebtoon = readingMode == ReadingMode.WEBTOON
            val rootParams = binding.pageContainer.layoutParams
                ?: ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            rootParams.width = ViewGroup.LayoutParams.MATCH_PARENT
            rootParams.height = if (isWebtoon) {
                ViewGroup.LayoutParams.WRAP_CONTENT
            } else {
                ViewGroup.LayoutParams.MATCH_PARENT
            }
            binding.pageContainer.layoutParams = rootParams

            val imgParams = binding.pageImageView.layoutParams
            imgParams.width = ViewGroup.LayoutParams.MATCH_PARENT
            imgParams.height = if (isWebtoon) {
                ViewGroup.LayoutParams.WRAP_CONTENT
            } else {
                ViewGroup.LayoutParams.MATCH_PARENT
            }
            binding.pageImageView.layoutParams = imgParams
            binding.pageImageView.adjustViewBounds = isWebtoon
            binding.pageImageView.scaleType = ImageView.ScaleType.FIT_CENTER

            loadPageImage(url, position, isWebtoon)

            binding.pageContainer.setOnClickListener {
                onTapPage()
            }
            binding.pageRetryText.setOnClickListener {
                loadPageImage(url, position, readingMode == ReadingMode.WEBTOON)
            }
        }

        fun recycle() {
            binding.tileContainer.tag = null
            binding.tileContainer.removeAllViews()
            binding.pageImageView.tag = null
            binding.pageImageView.setImageDrawable(null)
        }

        private fun loadPageImage(url: String, position: Int, isWebtoon: Boolean) {
            val ctx = binding.root.context
            binding.pageProgressBar.visibility = View.VISIBLE
            binding.pageRetryText.visibility = View.GONE

            if (isWebtoon) {
                binding.pageImageView.visibility = View.GONE
                binding.pageImageView.setImageDrawable(null)
                binding.pageImageView.tag = null

                binding.tileContainer.visibility = View.VISIBLE
                binding.tileContainer.removeAllViews()
                binding.pageContainer.minimumHeight =
                    (220 * ctx.resources.displayMetrics.density).toInt()

                val targetWidth = if (maxWidthPx >= 1200) {
                    maxOf(maxWidthPx, 2160)
                } else {
                    maxWidthPx
                }

                ImageLoader.loadWebtoonTiles(
                    context = ctx,
                    url = url,
                    tagHost = binding.tileContainer,
                    maxWidthPx = targetWidth
                ) { tiles ->
                    binding.pageProgressBar.visibility = View.GONE
                    if (!tiles.isNullOrEmpty()) {
                        binding.pageContainer.minimumHeight = 0
                        binding.pageRetryText.visibility = View.GONE
                        binding.tileContainer.removeAllViews()
                        for (tile in tiles) {
                            val tileView = ImageView(ctx).apply {
                                layoutParams = LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.WRAP_CONTENT
                                )
                                adjustViewBounds = true
                                scaleType = ImageView.ScaleType.FIT_CENTER
                                contentDescription = null
                                setImageBitmap(tile)
                                setOnClickListener { onTapPage() }
                            }
                            binding.tileContainer.addView(tileView)
                        }
                    } else {
                        binding.tileContainer.removeAllViews()
                        binding.pageRetryText.visibility = View.VISIBLE
                        binding.pageRetryText.text =
                            ctx.getString(R.string.reader_page_retry, position + 1)
                    }
                }
            } else {
                binding.tileContainer.visibility = View.GONE
                binding.tileContainer.removeAllViews()
                binding.tileContainer.tag = null

                binding.pageImageView.visibility = View.VISIBLE
                binding.pageContainer.minimumHeight = 0

                val targetWidth = if (maxWidthPx >= 1200) {
                    maxOf(maxWidthPx, 1600)
                } else {
                    maxWidthPx
                }

                ImageLoader.load(
                    context = ctx,
                    url = url,
                    target = binding.pageImageView,
                    placeholderRes = 0,
                    maxWidthPx = targetWidth
                ) { loaded ->
                    binding.pageProgressBar.visibility = View.GONE
                    if (loaded) {
                        binding.pageRetryText.visibility = View.GONE
                    } else {
                        binding.pageRetryText.visibility = View.VISIBLE
                        binding.pageRetryText.text =
                            ctx.getString(R.string.reader_page_retry, position + 1)
                    }
                }
            }
        }
    }

    inner class FooterViewHolder(
        private val binding: ItemReaderFooterBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind() {
            val ctx = binding.root.context
            val isWebtoon = readingMode == ReadingMode.WEBTOON
            val params = binding.footerContainer.layoutParams
                ?: ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            params.width = ViewGroup.LayoutParams.MATCH_PARENT
            params.height = if (isWebtoon) {
                ViewGroup.LayoutParams.WRAP_CONTENT
            } else {
                ViewGroup.LayoutParams.MATCH_PARENT
            }
            binding.footerContainer.layoutParams = params

            binding.footerFinishedText.text = ctx.getString(R.string.reader_finished_chapter, currentChapterLabel)

            val next = nextChapterLabel
            if (!next.isNullOrBlank()) {
                binding.footerSubtitleText.text = "Up next: $next"
                binding.footerNextChapterButton.visibility = View.VISIBLE
                binding.footerNextChapterButton.text = "${ctx.getString(R.string.reader_next_chapter_cta)} ($next)"
                binding.footerNextChapterButton.setOnClickListener { onNextChapterClick() }
            } else {
                binding.footerSubtitleText.setText(R.string.reader_no_more_chapters)
                binding.footerNextChapterButton.visibility = View.GONE
            }

            binding.footerBackButton.setOnClickListener { onBackToSeriesClick() }
            binding.footerContainer.setOnClickListener { onTapPage() }
        }
    }

    companion object {
        private const val VIEW_TYPE_PAGE = 0
        private const val VIEW_TYPE_FOOTER = 1
    }
}
