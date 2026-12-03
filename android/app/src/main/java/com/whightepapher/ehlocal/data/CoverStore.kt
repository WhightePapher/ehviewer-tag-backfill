package com.whightepapher.ehlocal.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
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
 *
 * 状态也是单例的：解码结果放在 [previews] 里，界面用 [state] 读、用 [ensure] 触发加载。
 * 卡片自己不再持有 bitmap 状态，同一张封面被反复进出时也不会重复解码。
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

    /** 组合期只读这里：dirname -> 已解码的缩略图。 */
    private val previews = mutableStateMapOf<String, Bitmap>()

    /** 保证同一个 dirname 每次拿到同一个 State 实例（dedupe 掉派生状态）。 */
    private val handles = HashMap<String, State<Bitmap?>>()

    /** 正在解码的 key，防止同一张封面并发解码。只从主线程（LaunchedEffect）访问。 */
    private val inFlight = HashSet<String>()

    /** 当前挂在组合里的 key：淘汰预览时绝不碰它们，否则会出现「空白→重载」抖动。 */
    private val visible = HashSet<String>()

    /** 预览的插入顺序，超过 [MAX_PREVIEWS] 时淘汰最老的。 */
    private val order = ArrayDeque<String>()

    private val generationState = mutableIntStateOf(0)

    /** 清空缩略图后 +1，可见卡片据此重新拉一次封面。 */
    val generation: Int get() = generationState.intValue

    /** 卡片读封面的唯一入口，不会有「每次重组都重新赋值一份本地状态」的问题。 */
    fun state(key: String): State<Bitmap?> =
        handles.getOrPut(key) { derivedStateOf { previews[key] } }

    fun markVisible(key: String) {
        visible.add(key)
    }

    fun markHidden(key: String) {
        visible.remove(key)
    }

    /**
     * 只由可见卡片的 LaunchedEffect 调用。
     * 内存里有就同步发布（当帧出图），否则走原来的 IO 解码路径。
     */
    suspend fun ensure(key: String, ref: String?) {
        if (previews.containsKey(key)) return
        memory.get(key)?.let { publish(key, it); return }
        if (ref == null || !inFlight.add(key)) return
        try {
            val bitmap = load(key, ref)
            if (bitmap != null) publish(key, bitmap)
        } finally {
            inFlight.remove(key)
        }
    }

    private fun publish(key: String, bitmap: Bitmap) {
        if (previews.put(key, bitmap) == null) order.addLast(key)
        while (order.size > MAX_PREVIEWS) {
            // 只淘汰已经离开屏幕的条目；屏幕上的一律保住。
            val victim = order.firstOrNull { it !in visible } ?: break
            order.remove(victim)
            previews.remove(victim)
        }
    }

    private suspend fun load(key: String, ref: String): Bitmap? = withContext(Dispatchers.IO) {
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
        // 可能从 IO 线程调用（设置页清缓存）：只动线程安全的快照集合，
        // handles / visible / order 留给主线程自己收敛（order 里的死键会被淘汰循环回收）。
        memory.evictAll()
        previews.clear()
        generationState.intValue += 1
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

    private companion object {
        /**
         * 预览上限：2 列网格同时可见的卡片只有个位数，32 够挡住「来回滚几屏」的重复解码，
         * 又不会把几百 MB 的 bitmap 一直攥在手里（内存缓存本身另有 8–64 MB 预算）。
         */
        const val MAX_PREVIEWS = 32
    }
}
