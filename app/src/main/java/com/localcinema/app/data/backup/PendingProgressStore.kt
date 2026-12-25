package com.localcinema.app.data.backup

import android.content.Context
import com.localcinema.app.data.db.AlbumEntity
import com.localcinema.app.data.db.PlaybackStateDao
import com.localcinema.app.data.db.PlaybackStateEntity
import com.localcinema.app.data.db.VideoEntity
import com.localcinema.app.data.scanner.AlbumPath
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * 从备份恢复出来、但还没有匹配到本机视频的播放进度。
 *
 * 视频主键是 sha1(uri + size + mtime)，换机重新扫描后 id 会变，
 * 所以进度先按「专辑 id + 视频相对路径 / 文件名 + 大小」存起来，
 * 每次专辑扫描完成后再按这些设备无关信息匹配到新视频上。
 */
data class PendingProgress(
    /** 备份里旧手机的视频 id，用于把「上次播放」设置映射到新 id */
    val videoId: String,
    val albumId: String,
    /** 存储相对路径，如 "Movies/权力的游戏/S01E01.mp4" */
    val videoPath: String?,
    val displayName: String,
    val size: Long,
    val videoDurationMs: Long,
    val positionMs: Long,
    val durationMs: Long,
    val finished: Boolean,
    val playCount: Int,
    val updatedAt: Long
)

@Singleton
class PendingProgressStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val playbackDao: PlaybackStateDao
) {

    private val file: File get() = File(context.filesDir, PENDING_FILE)
    private val mutex = Mutex()

    suspend fun addAll(entries: List<PendingProgress>) = withContext(Dispatchers.IO) {
        if (entries.isEmpty()) return@withContext
        mutex.withLock {
            val merged = (readFile() + entries)
                .distinctBy { it.videoId + "|" + it.updatedAt + "|" + it.albumId }
            writeFile(merged)
        }
    }

    suspend fun count(): Int = withContext(Dispatchers.IO) {
        mutex.withLock { readFile().size }
    }

    /**
     * 把待恢复进度应用到一组本机视频上，返回 旧视频 id → 新视频 id 的映射。
     * 本机已有更新的进度时不覆盖；匹配上的条目从待应用文件里移除。
     */
    suspend fun applyTo(album: AlbumEntity, videos: List<VideoEntity>): Map<String, String> =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val pending = readFile()
                if (pending.isEmpty() || videos.isEmpty()) return@withLock emptyMap()
                val remaining = pending.filter { it.albumId == album.id }.toMutableList()
                if (remaining.isEmpty()) return@withLock emptyMap()

                val remaps = LinkedHashMap<String, String>()

                videos.forEach { video ->
                    val localPath = AlbumPath.relativePathFromDocumentUri(video.uri)
                    // 优先按相对路径精确匹配；路径对不上（比如专辑整体搬家）再退回 文件名 + 大小
                    val byPath = if (localPath != null) {
                        remaining.indexOfFirst { !it.videoPath.isNullOrBlank() && it.videoPath == localPath }
                    } else -1
                    val index = if (byPath >= 0) byPath else remaining.indexOfFirst { fallbackMatch(it, video) }
                    if (index >= 0) {
                        val entry = remaining.removeAt(index)
                        val existing = playbackDao.get(video.id)
                        if (existing == null || existing.updatedAt < entry.updatedAt) {
                            playbackDao.upsert(
                                PlaybackStateEntity(
                                    videoId = video.id,
                                    positionMs = entry.positionMs.coerceAtLeast(0L),
                                    durationMs = entry.durationMs.coerceAtLeast(0L),
                                    finished = entry.finished,
                                    playCount = entry.playCount.coerceAtLeast(0),
                                    updatedAt = entry.updatedAt
                                )
                            )
                        }
                        remaps[entry.videoId] = video.id
                    }
                }

                if (remaps.isNotEmpty()) {
                    val untouched = pending.filter { it.albumId != album.id }
                    writeFile(untouched + remaining)
                }
                remaps
            }
        }

    private fun fallbackMatch(entry: PendingProgress, video: VideoEntity): Boolean {
        if (entry.displayName != video.displayName) return false
        if (entry.size > 0L && entry.size == video.size) return true
        return entry.size == 0L && video.size == 0L &&
            abs(entry.videoDurationMs - video.durationMs) <= 2_000L
    }

    private fun readFile(): List<PendingProgress> {
        val f = file
        if (!f.exists() || f.length() == 0L) return emptyList()
        return runCatching {
            val array = JSONArray(f.readText(Charsets.UTF_8))
            (0 until array.length()).mapNotNull { i ->
                val obj = array.optJSONObject(i) ?: return@mapNotNull null
                val videoId = obj.optString("videoId").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val albumId = obj.optString("albumId").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                PendingProgress(
                    videoId = videoId,
                    albumId = albumId,
                    videoPath = if (obj.isNull("videoPath")) {
                        null
                    } else {
                        obj.optString("videoPath").takeIf { it.isNotBlank() }
                    },
                    displayName = obj.optString("displayName"),
                    size = obj.optLong("size", 0L),
                    videoDurationMs = obj.optLong("videoDurationMs", 0L),
                    positionMs = obj.optLong("positionMs", 0L),
                    durationMs = obj.optLong("durationMs", 0L),
                    finished = obj.optBoolean("finished", false),
                    playCount = obj.optInt("playCount", 0),
                    updatedAt = obj.optLong("updatedAt", 0L)
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun writeFile(entries: List<PendingProgress>) {
        runCatching {
            if (entries.isEmpty()) {
                file.delete()
            } else {
                val array = JSONArray()
                entries.forEach { e ->
                    array.put(JSONObject().apply {
                        put("videoId", e.videoId)
                        put("albumId", e.albumId)
                        if (!e.videoPath.isNullOrBlank()) put("videoPath", e.videoPath)
                        put("displayName", e.displayName)
                        put("size", e.size)
                        put("videoDurationMs", e.videoDurationMs)
                        put("positionMs", e.positionMs)
                        put("durationMs", e.durationMs)
                        put("finished", e.finished)
                        put("playCount", e.playCount)
                        put("updatedAt", e.updatedAt)
                    })
                }
                file.writeText(array.toString(), Charsets.UTF_8)
            }
        }
    }

    private companion object {
        const val PENDING_FILE = "pending_progress.json"
    }
}