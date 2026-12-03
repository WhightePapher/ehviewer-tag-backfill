package com.whightepapher.ehlocal.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.security.MessageDigest

/**
 * 封面缩略图：解码到内存 / App 私有目录（`filesDir/thumbs`）缓存。
 * **绝不写下载目录** —— 缓存路径跟原图路径没有任何交集。
 */
class CoverStore(
    private val context: Context,
    private val targetPx: Int = 420,
) {

    private val memory = object : LruCache<String, Bitmap>(memoryBudgetKb()) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    private val gate = Semaphore(3)

    private val cacheDir: File by lazy {
        File(context.filesDir, "thumbs").apply { if (!isDirectory) mkdirs() }
    }

    suspend fun load(key: String, ref: String): Bitmap? = withContext(Dispatchers.IO) {
        memory.get(key)?.let { return@withContext it }
        gate.withPermit {
            memory.get(key)?.let { return@withPermit it }
            val file = File(cacheDir, fileName(key))
            var bitmap: Bitmap? = null
            if (file.isFile) {
                bitmap = BitmapFactory.decodeFile(file.absolutePath)
            }
            if (bitmap == null) {
                bitmap = decodeSampled(ref)
                if (bitmap != null) {
                    runCatching {
                        file.outputStream().use { out ->
                            bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
                        }
                    }
                }
            }
            bitmap?.also { memory.put(key, it) }
        }
    }

    fun clear() {
        memory.evictAll()
        cacheDir.listFiles()?.forEach { runCatching { it.delete() } }
    }

    fun cacheSizeBytes(): Long = cacheDir.listFiles()?.sumOf { it.length() } ?: 0L

    private fun decodeSampled(ref: String): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        openStream(ref)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (bounds.outWidth / (sample * 2) >= targetPx) sample *= 2

        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        return openStream(ref)?.use { BitmapFactory.decodeStream(it, null, options) }
    }

    private fun openStream(ref: String): InputStream? = try {
        if (ref.startsWith("content://")) {
            context.contentResolver.openInputStream(Uri.parse(ref))
        } else {
            FileInputStream(ref)
        }
    } catch (e: Exception) {
        null
    }

    private fun fileName(key: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(key.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) } + ".jpg"
    }

    private fun memoryBudgetKb(): Int =
        (Runtime.getRuntime().maxMemory() / 1024 / 8).toInt().coerceIn(8 * 1024, 64 * 1024)
}
