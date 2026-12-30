package com.sanju.manga.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.util.LruCache
import android.view.View
import android.widget.ImageView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.lang.ref.WeakReference
import java.security.MessageDigest

object ImageLoader {

    private const val DISK_CACHE_DIR_NAME = "sanju_img_cache"
    private const val MAX_DISK_CACHE_BYTES = 80L * 1024L * 1024L // 80 MB
    private const val TRIM_TARGET_BYTES = 64L * 1024L * 1024L    // Trim down to 64 MB when exceeded
    private const val MAX_BITMAP_HEIGHT_PX = 4096
    private const val WEBTOON_SINGLE_MAX_HEIGHT_PX = 2200
    private const val WEBTOON_TILE_HEIGHT_PX = 1800
    private const val WEBTOON_TAIL_MERGE_PX = 200
    private const val WIDTH_SAMPLE_TOLERANCE = 1.4f

    private val diskLock = Any()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val memoryCache: LruCache<String, Bitmap> = run {
        val maxMemoryKb = (Runtime.getRuntime().maxMemory() / 1024L).toInt().coerceAtLeast(8 * 1024)
        val cacheSizeKb = (maxMemoryKb / 6).coerceAtLeast(4 * 1024)
        object : LruCache<String, Bitmap>(cacheSizeKb) {
            override fun sizeOf(key: String, value: Bitmap): Int {
                return (value.byteCount / 1024).coerceAtLeast(1)
            }
        }
    }

    private val tileCountCache: LruCache<String, Int> = LruCache(256)

    fun load(
        context: Context,
        url: String?,
        target: ImageView,
        placeholderRes: Int = 0,
        maxWidthPx: Int = 1080,
        onLoaded: ((Boolean) -> Unit)? = null
    ) {
        target.tag = url

        if (url.isNullOrBlank() || !url.startsWith("https://", ignoreCase = true)) {
            applyPlaceholder(target, placeholderRes)
            onLoaded?.invoke(false)
            return
        }

        val safeWidth = maxWidthPx.coerceIn(120, 2400)
        val memKey = memoryCacheKey(url, safeWidth)
        val cached = memoryCache.get(memKey)
        if (cached != null && !cached.isRecycled) {
            target.setImageBitmap(cached)
            onLoaded?.invoke(true)
            return
        }

        applyPlaceholder(target, placeholderRes)

        val appContext = context.applicationContext
        val targetRef = WeakReference(target)

        ioScope.launch {
            val bitmap = fetchOrDecode(appContext, url, safeWidth, memKey)
            withContext(Dispatchers.Main) {
                val imageView = targetRef.get()
                if (imageView != null && imageView.tag == url) {
                    if (bitmap != null && !bitmap.isRecycled) {
                        imageView.setImageBitmap(bitmap)
                        onLoaded?.invoke(true)
                    } else {
                        onLoaded?.invoke(false)
                    }
                }
            }
        }
    }

    fun loadWebtoonTiles(
        context: Context,
        url: String?,
        tagHost: View,
        maxWidthPx: Int = 2160,
        onTilesLoaded: (List<Bitmap>?) -> Unit
    ) {
        tagHost.tag = url

        if (url.isNullOrBlank() || !url.startsWith("https://", ignoreCase = true)) {
            onTilesLoaded(null)
            return
        }

        val safeWidth = maxWidthPx.coerceIn(120, 2400)
        val cachedTiles = getCachedTiles(url, safeWidth)
        if (cachedTiles != null) {
            onTilesLoaded(cachedTiles)
            return
        }

        val appContext = context.applicationContext
        val tagHostRef = WeakReference(tagHost)

        ioScope.launch {
            val tiles = fetchOrDecodeWebtoonTiles(appContext, url, safeWidth)
            withContext(Dispatchers.Main) {
                val host = tagHostRef.get()
                if (host != null && host.tag == url) {
                    val validTiles = tiles?.takeIf { list ->
                        list.isNotEmpty() && list.all { !it.isRecycled }
                    }
                    onTilesLoaded(validTiles)
                }
            }
        }
    }

    fun prefetch(
        context: Context,
        urls: List<String>,
        @Suppress("UNUSED_PARAMETER") maxWidthPx: Int = 1080
    ) {
        val validUrls = urls
            .asSequence()
            .map { it.trim() }
            .filter { it.startsWith("https://", ignoreCase = true) }
            .distinct()
            .toList()
        if (validUrls.isEmpty()) return

        val appContext = context.applicationContext

        ioScope.launch {
            for (url in validUrls) {
                getOrDownloadDiskFile(appContext, url)
            }
        }
    }

    fun clearMemoryCache() {
        memoryCache.evictAll()
        tileCountCache.evictAll()
    }

    // -------------------------------------------------------------------------
    // Internal Cache & Decode Pipeline
    // -------------------------------------------------------------------------

    private fun applyPlaceholder(target: ImageView, placeholderRes: Int) {
        if (placeholderRes != 0) {
            target.setImageResource(placeholderRes)
        } else {
            target.setImageDrawable(null)
        }
    }

    private fun fetchOrDecode(
        appContext: Context,
        url: String,
        maxWidthPx: Int,
        memKey: String
    ): Bitmap? {
        memoryCache.get(memKey)?.takeIf { !it.isRecycled }?.let { return it }

        val cacheFile = getOrDownloadDiskFile(appContext, url) ?: return null
        val decoded = decodeSampledBitmap(cacheFile, maxWidthPx, MAX_BITMAP_HEIGHT_PX) ?: return null
        memoryCache.put(memKey, decoded)
        return decoded
    }

    private fun getCachedTiles(url: String, safeWidth: Int): List<Bitmap>? {
        val baseKey = memoryCacheKey(url, safeWidth)
        val count = tileCountCache.get(baseKey) ?: return null
        if (count <= 0) return null

        val result = ArrayList<Bitmap>(count)
        for (idx in 0 until count) {
            val bmp = memoryCache.get(tileCacheKey(url, safeWidth, idx))
            if (bmp == null || bmp.isRecycled) return null
            result.add(bmp)
        }
        return result
    }

    private fun fetchOrDecodeWebtoonTiles(
        appContext: Context,
        url: String,
        safeWidth: Int
    ): List<Bitmap>? {
        getCachedTiles(url, safeWidth)?.let { return it }

        val cacheFile = getOrDownloadDiskFile(appContext, url) ?: return null
        return decodeWebtoonTiles(cacheFile, url, safeWidth)
    }

    private fun decodeWebtoonTiles(
        file: File,
        url: String,
        safeWidth: Int
    ): List<Bitmap>? {
        val boundsOptions = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        try {
            BitmapFactory.decodeFile(file.absolutePath, boundsOptions)
        } catch (_: Exception) {
            return null
        }

        val srcWidth = boundsOptions.outWidth
        val srcHeight = boundsOptions.outHeight
        if (srcWidth <= 0 || srcHeight <= 0) {
            // Corrupt or non-image payload in disk cache — remove so future retry can recover
            file.delete()
            return null
        }

        // Width-only sampling: never crush horizontal sharpness because of tall strip height
        val widthThreshold = (safeWidth * WIDTH_SAMPLE_TOLERANCE).toInt()
        var sampleSize = 1
        while ((srcWidth / sampleSize) > widthThreshold) {
            sampleSize *= 2
        }

        val baseKey = memoryCacheKey(url, safeWidth)

        // Normal-height page: decode as a single crisp full-resolution ARGB_8888 bitmap
        if ((srcHeight / sampleSize) <= WEBTOON_SINGLE_MAX_HEIGHT_PX) {
            val tileKey = tileCacheKey(url, safeWidth, 0)
            memoryCache.get(tileKey)?.takeIf { !it.isRecycled }?.let { cached ->
                tileCountCache.put(baseKey, 1)
                return listOf(cached)
            }

            val bitmap = decodeFileWithOomFallback(file, sampleSize) ?: return null
            memoryCache.put(tileKey, bitmap)
            tileCountCache.put(baseKey, 1)
            return listOf(bitmap)
        }

        // Tall Webtoon / Manhwa strip: slice seamlessly with BitmapRegionDecoder
        return try {
            @Suppress("DEPRECATION")
            val decoder = BitmapRegionDecoder.newInstance(file.absolutePath, false)
                ?: throw IllegalStateException("BitmapRegionDecoder returned null")

            val tiles = mutableListOf<Bitmap>()
            val tileSrcHeight = WEBTOON_TILE_HEIGHT_PX * sampleSize
            val tailMergeThreshold = WEBTOON_TAIL_MERGE_PX * sampleSize
            var top = 0
            var idx = 0

            try {
                while (top < srcHeight) {
                    val rawBottom = (top + tileSrcHeight).coerceAtMost(srcHeight)
                    val remaining = srcHeight - rawBottom
                    val bottom = if (remaining in 1..tailMergeThreshold) srcHeight else rawBottom
                    if (bottom <= top) break

                    val tileKey = tileCacheKey(url, safeWidth, idx)
                    val cachedTile = memoryCache.get(tileKey)?.takeIf { !it.isRecycled }
                    val tileBitmap = if (cachedTile != null) {
                        cachedTile
                    } else {
                        val rect = Rect(0, top, srcWidth, bottom)
                        val decodedTile = decodeRegionWithOomFallback(decoder, rect, sampleSize)
                            ?: throw IllegalStateException("Failed to decode tile $idx")
                        memoryCache.put(tileKey, decodedTile)
                        decodedTile
                    }

                    tiles.add(tileBitmap)
                    top = bottom
                    idx++
                }
            } finally {
                decoder.recycle()
            }

            if (tiles.isEmpty()) {
                null
            } else {
                tileCountCache.put(baseKey, tiles.size)
                tiles
            }
        } catch (_: Exception) {
            // Graceful fallback for formats unsupported by BitmapRegionDecoder (e.g. GIF / edge WebP)
            val fallback = decodeSampledBitmap(file, safeWidth, MAX_BITMAP_HEIGHT_PX) ?: return null
            val tileKey = tileCacheKey(url, safeWidth, 0)
            memoryCache.put(tileKey, fallback)
            tileCountCache.put(baseKey, 1)
            listOf(fallback)
        }
    }

    private fun decodeFileWithOomFallback(file: File, sampleSize: Int): Bitmap? {
        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return try {
            BitmapFactory.decodeFile(file.absolutePath, decodeOptions)
        } catch (_: OutOfMemoryError) {
            clearMemoryCache()
            val fallbackOptions = BitmapFactory.Options().apply {
                inSampleSize = (sampleSize * 2).coerceAtLeast(2)
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            try {
                BitmapFactory.decodeFile(file.absolutePath, fallbackOptions)
            } catch (_: OutOfMemoryError) {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun decodeRegionWithOomFallback(
        decoder: BitmapRegionDecoder,
        rect: Rect,
        sampleSize: Int
    ): Bitmap? {
        val tileOptions = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return try {
            decoder.decodeRegion(rect, tileOptions)
        } catch (_: OutOfMemoryError) {
            clearMemoryCache()
            val fallbackOptions = BitmapFactory.Options().apply {
                inSampleSize = (sampleSize * 2).coerceAtLeast(2)
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            try {
                decoder.decodeRegion(rect, fallbackOptions)
            } catch (_: OutOfMemoryError) {
                null
            }
        }
    }

    private fun getOrDownloadDiskFile(appContext: Context, url: String): File? {
        val cacheDir = File(appContext.cacheDir, DISK_CACHE_DIR_NAME)
        if (!cacheDir.exists()) {
            cacheDir.mkdirs()
        }

        val fileName = sha256Hex(url)
        val targetFile = File(cacheDir, fileName)
        if (targetFile.isFile && targetFile.length() > 0L) {
            targetFile.setLastModified(System.currentTimeMillis())
            return targetFile
        }

        val tempFile = File(cacheDir, "$fileName.${System.nanoTime()}.tmp")
        return try {
            val request = Request.Builder()
                .url(url)
                .get()
                .header("Accept", "image/webp,image/png,image/jpeg,image/*;q=0.8")
                .build()

            val downloaded = MangaRepository.shared.client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body ?: return null
                body.byteStream().use { input ->
                    FileOutputStream(tempFile).use { output ->
                        input.copyTo(output, bufferSize = 16 * 1024)
                    }
                }
                tempFile.length() > 0L
            }

            if (!downloaded) {
                tempFile.delete()
                return null
            }

            synchronized(diskLock) {
                if (targetFile.exists()) {
                    tempFile.delete()
                } else if (!tempFile.renameTo(targetFile)) {
                    tempFile.copyTo(targetFile, overwrite = true)
                    tempFile.delete()
                }
                evictDiskCacheIfNeeded(cacheDir)
            }
            targetFile.takeIf { it.isFile && it.length() > 0L }
        } catch (_: Exception) {
            tempFile.delete()
            null
        }
    }

    private fun evictDiskCacheIfNeeded(cacheDir: File) {
        val files = cacheDir.listFiles()?.filter { it.isFile && !it.name.endsWith(".tmp") } ?: return
        var totalBytes = files.sumOf { it.length() }
        if (totalBytes <= MAX_DISK_CACHE_BYTES) return

        val oldestFirst = files.sortedBy { it.lastModified() }
        for (file in oldestFirst) {
            if (totalBytes <= TRIM_TARGET_BYTES) break
            val size = file.length()
            if (file.delete()) {
                totalBytes -= size
            }
        }
    }

    private fun decodeSampledBitmap(file: File, maxWidthPx: Int, maxHeightPx: Int): Bitmap? {
        return try {
            val boundsOptions = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            BitmapFactory.decodeFile(file.absolutePath, boundsOptions)

            val srcWidth = boundsOptions.outWidth
            val srcHeight = boundsOptions.outHeight
            if (srcWidth <= 0 || srcHeight <= 0) {
                // Corrupt or non-image payload in disk cache — remove so future retry can recover
                file.delete()
                return null
            }

            val safeWidth = maxWidthPx.coerceIn(120, 2400)
            val widthThreshold = (safeWidth * WIDTH_SAMPLE_TOLERANCE).toInt()
            var sampleSize = 1
            while ((srcWidth / sampleSize) > widthThreshold || (srcHeight / sampleSize) > maxHeightPx) {
                sampleSize *= 2
            }

            decodeFileWithOomFallback(file, sampleSize)
        } catch (_: Exception) {
            null
        }
    }

    private fun memoryCacheKey(url: String, maxWidthPx: Int): String = "$url#w=$maxWidthPx"

    private fun tileCacheKey(url: String, maxWidthPx: Int, tileIndex: Int): String =
        "$url#w=$maxWidthPx#tile=$tileIndex"

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        val hexChars = CharArray(digest.size * 2)
        val digits = "0123456789abcdef"
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            hexChars[i * 2] = digits[v ushr 4]
            hexChars[i * 2 + 1] = digits[v and 0x0F]
        }
        return String(hexChars)
    }
}
