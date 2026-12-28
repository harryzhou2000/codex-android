package io.github.harryzhou2000.codex

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import com.jcraft.jsch.ChannelSftp
import java.io.ByteArrayOutputStream
import java.io.IOException

// The decoder may seek to an MP4 index at the end of a file. Keep the
// number of requests and amount of data read while scrolling bounded.
internal class PreviewSource(
    private val channel: ChannelSftp,
    private val path: String,
    private val length: Long,
    private val checkActive: () -> Unit
) : MediaDataSource() {
    private val pages = mutableMapOf<Long, ByteArray>()
    private val pageSize = 128 * 1024
    override fun getSize() = length
    @Synchronized override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        if (position !in 0 until length) return -1
        val first = position / pageSize * pageSize
        val start = (position - first).toInt()
        val page = pages.getOrPut(first) {
            if (pages.size >= 32) throw IOException("Preview limit reached")
            val bytes = ByteArray(minOf(pageSize.toLong(), length - first).toInt())
            try {
                checkActive()
                channel.get(path, null, first).use { stream ->
                    var done = 0
                    while (done < bytes.size) {
                        checkActive()
                        val count = stream.read(bytes, done, bytes.size - done)
                        if (count <= 0) throw IOException("Short preview read")
                        done += count
                    }
                }
            } catch (e: Exception) { throw IOException(e) }
            bytes
        }
        val count = minOf(size, page.size - start)
        page.copyInto(buffer, offset, start, start + count)
        return count
    }
    @Synchronized override fun close() { pages.clear() }
}

data class MediaPreview(val poster: Bitmap?, val duration: Long) {
    companion object {
        fun extract(video: Boolean, setup: MediaMetadataRetriever.() -> Unit): MediaPreview {
            val reader = MediaMetadataRetriever()
            try {
                reader.setup()
                val duration = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                val frame = if (video) reader.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    640, 640) else null
                return MediaPreview(frame, duration)
            } finally { reader.release() }
        }

        fun cached(vault: Vault, key: String): MediaPreview? {
            val data = vault.read("preview/$key")?.let { Json(it) } ?: return null
            val image = if (data.has("poster")) {
                val file = vault.resolve(Asset.from(data.getJSONObject("poster"))) ?: return null
                BitmapFactory.decodeFile(file.path) ?: return null
            } else null
            return MediaPreview(image, data.optLong("duration"))
        }
    }

    fun cache(vault: Vault, key: String) {
        val image = poster?.let { frame ->
            val bytes = ByteArrayOutputStream()
            if (!frame.compress(Bitmap.CompressFormat.JPEG, 86, bytes)) return
            vault.ingest(bytes.toByteArray().inputStream(), "poster.jpg")
        }
        vault.save("preview/$key", obj("poster" to image?.json(), "duration" to duration).toString())
    }
}
