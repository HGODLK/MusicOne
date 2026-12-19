package com.musicone.stats

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** 一张回顾图片在上层看到的状态。 */
internal sealed interface RecapImage {
    /** 已解码好，可以直接画。 */
    data class Available(val bitmap: ImageBitmap, val file: String) : RecapImage
    /** 还在后台补，稍后再取。 */
    data object Loading : RecapImage
    /** 多次尝试仍拿不到，上层用占位或换下一张。 */
    data object Missing : RecapImage
}

/**
 * 预加载时各类图片的解码尺寸（最长边像素）：排行前几名和关键时刻用大图，其余用中图，封面墙用小图。
 * 年度回顾按默认档位全部解码约占 150MB 以内；动画需要更大或更小时由调用方调整。
 */
internal data class RecapPrepareSpec(val hero: Int = 1080, val heroCount: Int = 3, val regular: Int = 480, val wall: Int = 256) {
    fun sides(data: ListeningRecapData): Map<String, Int> {
        val sides = LinkedHashMap<String, Int>()
        fun add(keys: List<String>, side: Int) = keys.forEach { sides.merge(it, side, ::maxOf) }
        add(data.wall, wall)
        data.contentKeys.forEach { sides.merge(it, regular, ::maxOf) }
        data.topTracks.take(heroCount).forEach { add(it.images, hero) }
        data.topArtists.take(heroCount).forEach { add(it.images, hero) }
        data.topAlbums.take(heroCount).forEach { add(it.images, hero) }
        listOfNotNull(data.first, data.last, data.lateNight, data.peakDay?.track).forEach { add(it.images, hero) }
        return sides
    }
}

/** 进入回顾前准备好的全部资源：数据和已解码的图片，播放期间只读内存。 */
internal class PreparedRecap(val data: ListeningRecapData, images: Map<String, RecapImage>) {
    @Volatile internal var images = images
        private set

    internal fun includeReady(newImages: Map<String, RecapImage>) {
        images = images + newImages.filterValues { it is RecapImage.Available }
    }

    /** 按优先级取第一张可用的图；都不可用时，有还在补的返回 Loading，否则 Missing。 */
    fun image(keys: List<String>): RecapImage {
        val states = keys.map { images[it] ?: RecapImage.Missing }
        return states.firstOrNull { it is RecapImage.Available }
            ?: if (states.any { it is RecapImage.Loading }) RecapImage.Loading else RecapImage.Missing
    }

    /** 封面墙：只留可用的图，并按文件去重（不同 key 指向同一张图时只出现一次）。 */
    val wall: List<RecapImage.Available>
        get() = data.wall.mapNotNull { images[it] as? RecapImage.Available }.distinctBy { it.file }
}

/**
 * 回顾的统一读取入口：列出回顾、取数据模型、预加载图片。
 * 方法都在后台线程执行；动画播放期间只用 prepare 返回的 PreparedRecap，不再读盘或联网。
 */
internal class RecapRepository(context: Context) {
    private val app = context.applicationContext
    private val store = ListeningStore.get(app)
    private val images = RecapImageStore.get(app)

    suspend fun list(): List<ListeningRecapData> = withContext(Dispatchers.IO) { store.recaps().map(ListeningRecapData::from) }

    suspend fun load(id: String): ListeningRecapData? = withContext(Dispatchers.IO) {
        store.recaps().firstOrNull { it.id == id }?.let(ListeningRecapData::from)
    }

    /** 只查状态不解码，给列表或调试用。 */
    suspend fun states(keys: Collection<String>): Map<String, RecapImageState> = withContext(Dispatchers.IO) {
        images.rows(keys).mapValues { it.value.state }
    }

    /**
     * 进入回顾前调用：把这期用到的图片读盘解码进内存，还缺的顺手排队补。
     * 解码尺寸按用途分档（见 RecapPrepareSpec），同一文件只按最大的那档解码一次；并发受限，避免集中占满内存和 CPU。
     */
    suspend fun prepare(data: ListeningRecapData, spec: RecapPrepareSpec = RecapPrepareSpec()): PreparedRecap = withContext(Dispatchers.IO) {
        val sides = spec.sides(data)
        val rows = images.rows(sides.keys)
        if (rows.values.any { it.state != RecapImageState.READY }) RecapImageWorker.kick(app)
        val fileSides = HashMap<String, Int>()
        rows.values.filter { it.state == RecapImageState.READY && it.file != null }.forEach { row ->
            fileSides.merge(row.file!!, sides.getValue(row.key), ::maxOf)
        }
        val permits = Semaphore(3)
        val decoded = coroutineScope {
            fileSides.map { (file, side) -> async { file to permits.withPermit { decode(file, side) } } }.awaitAll()
        }.toMap()
        val result = sides.keys.associateWith { key ->
            val row = rows[key]
            when {
                row == null -> RecapImage.Missing
                row.state == RecapImageState.READY -> row.file?.let { file -> decoded[file]?.let { RecapImage.Available(it, file) } } ?: RecapImage.Missing
                row.state == RecapImageState.PENDING -> RecapImage.Loading
                else -> RecapImage.Missing
            }
        }
        PreparedRecap(data, result)
    }

    suspend fun prepare(record: ListeningRecapRecord, spec: RecapPrepareSpec = RecapPrepareSpec()): PreparedRecap =
        prepare(ListeningRecapData.from(record), spec)

    /** 首次生成时图片可能还在下载。仅补缺图，已绘制的画面继续使用原位图。 */
    suspend fun supplement(prepared: PreparedRecap, spec: RecapPrepareSpec) = withContext(Dispatchers.IO) {
        val loaded = prepared.images.values.filterIsInstance<RecapImage.Available>().associateBy { it.file }.toMutableMap()
        val sides = spec.sides(prepared.data)
        val pending = sides.keys.filter { prepared.images[it] !is RecapImage.Available }
        val extra = mutableMapOf<String, RecapImage>()
        for (row in images.rows(pending).values.sortedByDescending { sides[it.key] }) {
            val file = row.file ?: continue
            if (row.state != RecapImageState.READY) continue
            val available = loaded[file] ?: decode(file,sides.getValue(row.key))?.let { RecapImage.Available(it,file) } ?: continue
            loaded[file] = available
            extra[row.key] = available
        }
        if (extra.isNotEmpty()) prepared.includeReady(extra)
    }

    /** 删除一期回顾，同时清掉不再被引用的图片。 */
    suspend fun delete(id: String) = withContext(Dispatchers.IO) { ListeningRecaps.delete(store, images, id) }

    /** 回顾图片库占用字节数。 */
    suspend fun storageBytes(): Long = withContext(Dispatchers.IO) { images.bytes() }

    private fun decode(file: String, maxSide: Int): ImageBitmap? = runCatching {
        val path = images.file(file).path
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxSide * 1.25f) sample *= 2
        BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 })
            ?.also { it.prepareToDraw() }?.asImageBitmap()
    }.getOrNull()
}
