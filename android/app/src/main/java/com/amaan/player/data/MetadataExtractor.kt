package com.amaan.player.data

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

data class ImportedMetadata(
    val title: String,
    val artist: String,
    val album: String,
    val genre: String,
    val year: Int?,
    val durationMs: Long?,
    val mimeType: String,
    val sizeBytes: Long,
    val dedupeKey: String,
    val languageRaw: String?,
    val isVideo: Boolean,
    val coverBytes: ByteArray?,
)

/**
 * Reads local audio/video documents through their content:// URIs:
 * SHA-256 content hash + size, MediaMetadataRetriever tags, embedded artwork / video frame.
 */
object MetadataExtractor {
    private const val TAG = "MetadataExtractor"
    private const val MAX_COVER_DIM = 512

    suspend fun extract(context: Context, uri: Uri): ImportedMetadata? = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val hashAndSize = try {
            hashAndSize(resolver, uri)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to read $uri", e)
            null
        } ?: return@withContext null
        val (hash, size) = hashAndSize
        val displayName = queryDisplayName(resolver, uri)
        val fallbackTitle = displayName?.substringBeforeLast('.')?.trim().orEmpty().ifEmpty { "Untitled" }
        val resolverMime = resolver.getType(uri)

        var title: String? = null
        var artist: String? = null
        var album: String? = null
        var genre: String? = null
        var year: Int? = null
        var durationMs: Long? = null
        var retrieverMime: String? = null
        var hasVideoTag = false
        var coverBytes: ByteArray? = null

        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.trim()
            artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)?.trim()
                ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)?.trim()
            album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)?.trim()
            genre = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE)?.trim()
            year = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR)
                ?.trim()?.toIntOrNull()?.takeIf { it in 1000..3000 }
            durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.trim()?.toLongOrNull()?.takeIf { it > 0L }
            retrieverMime = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)?.trim()
            hasVideoTag = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes"
            // Platform MediaMetadataRetriever exposes no language tag key, so imported files start
            // as "unknown language" until the user sets it in the metadata editor.
            coverBytes = try {
                retriever.embeddedPicture
            } catch (_: Exception) {
                null
            }
            val resolvedMime = pickMimeType(resolverMime, retrieverMime, displayName ?: uri.lastPathSegment.orEmpty())
            val isVideoDocument = resolvedMime.startsWith("video/") || hasVideoTag
            val existingCover = coverBytes
            if ((existingCover == null || existingCover.isEmpty()) && isVideoDocument) {
                // Use a frame near the start as the video's poster artwork.
                coverBytes = try {
                    val frame = retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    frame?.let { bitmap ->
                        ByteArrayOutputStream().use { out ->
                            bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
                            bitmap.recycle()
                            out.toByteArray()
                        }
                    }
                } catch (_: Exception) {
                    null
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Metadata extraction failed for $uri", e)
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
                // ignore
            }
        }

        val mimeType = pickMimeType(resolverMime, retrieverMime, displayName ?: uri.lastPathSegment.orEmpty())
        val isVideo = mimeType.startsWith("video/") || hasVideoTag

        ImportedMetadata(
            title = title?.takeIf { it.isNotEmpty() } ?: fallbackTitle,
            artist = artist.orEmpty(),
            album = album.orEmpty(),
            genre = genre.orEmpty(),
            year = year,
            durationMs = durationMs,
            mimeType = mimeType,
            sizeBytes = size,
            dedupeKey = "sha256:$hash",
            languageRaw = null,
            isVideo = isVideo,
            coverBytes = coverBytes?.takeIf { it.isNotEmpty() },
        )
    }

    /**
     * Downscale the embedded art to at most 512px on its longest edge and persist it as a small
     * JPEG in filesDir/covers/<trackId>.jpg. Returns the absolute path or null.
     */
    fun saveCover(context: Context, trackId: String, bytes: ByteArray?): String? {
        if (bytes == null || bytes.isEmpty()) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sampleSize = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sampleSize > MAX_COVER_DIM * 2) sampleSize *= 2
            val decoded = BitmapFactory.decodeByteArray(
                bytes, 0, bytes.size,
                BitmapFactory.Options().apply { inSampleSize = sampleSize },
            ) ?: return null
            val longest = maxOf(decoded.width, decoded.height)
            val scaled = if (longest > MAX_COVER_DIM) {
                val scale = MAX_COVER_DIM.toFloat() / longest
                Bitmap.createScaledBitmap(
                    decoded,
                    (decoded.width * scale).toInt().coerceAtLeast(1),
                    (decoded.height * scale).toInt().coerceAtLeast(1),
                    true,
                )
            } else {
                decoded
            }
            val dir = File(context.filesDir, "covers").apply { mkdirs() }
            val outFile = File(dir, "$trackId.jpg")
            FileOutputStream(outFile).use { out ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 85, out)
            }
            if (scaled !== decoded) scaled.recycle()
            decoded.recycle()
            outFile.absolutePath
        } catch (e: Exception) {
            Log.w(TAG, "Cover save failed", e)
            null
        }
    }

    private fun hashAndSize(resolver: ContentResolver, uri: Uri): Pair<String, Long>? {
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        val input = resolver.openInputStream(uri) ?: return null
        input.use { stream ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
                size += read
            }
        }
        val hex = digest.digest().joinToString("") { "%02x".format(it) }
        return hex to size
    }

    private fun queryDisplayName(resolver: ContentResolver, uri: Uri): String? {
        return try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) cursor.getString(index) else null
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            null
        } ?: uri.lastPathSegment?.substringAfterLast('/')
    }

    /**
     * Picks the first usable audio or video MIME type (e.g. "audio/mpeg", "video/mp4"), ignoring
     * generic values such as "application/octet-stream" that some content providers return,
     * then falls back to the file extension.
     */
    private fun pickMimeType(resolverMime: String?, retrieverMime: String?, name: String): String {
        fun usable(mime: String?): String? {
            val normalized = mime?.trim()?.lowercase()?.substringBefore(';')?.trim() ?: return null
            return normalized.takeIf { it.startsWith("audio/") || it.startsWith("video/") }
        }
        return usable(resolverMime) ?: usable(retrieverMime) ?: guessMimeType(name)
    }

    private fun guessMimeType(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "mp3" -> "audio/mpeg"
            "m4a", "aac" -> "audio/mp4"
            "ogg", "oga", "opus" -> "audio/ogg"
            "flac" -> "audio/flac"
            "wav" -> "audio/wav"
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "3gp" -> "video/3gpp"
            "ts" -> "video/mp2t"
            else -> "audio/*"
        }
    }
}
