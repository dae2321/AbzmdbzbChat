package com.abzmdbzb.chat.ui

import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.abzmdbzb.chat.core.store.ImageBlobs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 进程级缩略图内存缓存（按图像内容 hash + 目标尺寸做 key，上限 48MB，绝不缓存超大原尺寸位图）。 */
internal object ThumbBitmapCache {
    private const val MAX_BYTES = 48 * 1024 * 1024
    private val map = LinkedHashMap<String, Pair<ImageBitmap, Int>>(16, 0.75f, true)
    private var totalBytes = 0

    @Synchronized
    fun get(key: String): ImageBitmap? = map[key]?.first

    @Synchronized
    fun put(key: String, bitmap: ImageBitmap) {
        val size = bitmap.width * bitmap.height * 4
        if (size > MAX_BYTES / 2) return
        val prev = map.put(key, bitmap to size)
        if (prev != null) totalBytes -= prev.second
        totalBytes += size
        val it = map.entries.iterator()
        while (totalBytes > MAX_BYTES && it.hasNext()) {
            val e = it.next()
            totalBytes -= e.value.second
            it.remove()
        }
    }
}

/** 异步按目标尺寸解码缩略图：支持普通 base64 或 `blob:` 外置引用，主线程零解码。 */
@Composable
fun rememberThumbBitmap(imageOrRef: String, maxDimPx: Int = 720): ImageBitmap? {
    val key = "${imageOrRef.hashCode()}_${imageOrRef.length}_$maxDimPx"
    val bitmap by produceState<ImageBitmap?>(initialValue = ThumbBitmapCache.get(key), key, maxDimPx) {
        val cached = ThumbBitmapCache.get(key)
        if (cached != null) {
            value = cached
            return@produceState
        }
        value = withContext(Dispatchers.Default) {
            val bytes = ImageBlobs.resolveBytes(imageOrRef) ?: return@withContext null
            val decoded = decodeImageThumb(bytes, maxDimPx) ?: return@withContext null
            ThumbBitmapCache.put(key, decoded)
            decoded
        }
    }
    return bitmap
}

@Composable
fun AsyncThumbImage(
    imageOrRef: String,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    maxDimPx: Int = 720,
) {
    val bitmap = rememberThumbBitmap(imageOrRef, maxDimPx)
    if (bitmap != null) {
        Image(bitmap = bitmap, contentDescription = contentDescription, contentScale = contentScale, modifier = modifier)
    }
}
