package com.localcinema.app.data.backup

import android.content.Context
import android.net.Uri
import com.localcinema.app.data.db.AccessMode
import com.localcinema.app.data.db.AlbumDao
import com.localcinema.app.data.db.AlbumEntity
import com.localcinema.app.data.db.PlaybackStateDao
import com.localcinema.app.data.db.PlaybackStateEntity
import com.localcinema.app.data.db.SortMode
import com.localcinema.app.data.db.VideoDao
import com.localcinema.app.data.db.VideoEntity
import com.localcinema.app.data.prefs.AppSettings
import com.localcinema.app.data.prefs.JumpButtonConfig
import com.localcinema.app.data.prefs.PlaylistMode
import com.localcinema.app.data.prefs.SettingsStore
import com.localcinema.app.data.scanner.AlbumPath
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton

data class BackupStats(
    val albumCount: Int,
    val coverCount: Int,
    val progressCount: Int,
    val createdAt: Long
)

data class RestorePreview(
    val createdAt: Long,
    val albumCount: Int,
    val coverCount: Int,
    val progressCount: Int,
    val albumNames: List<String>
)

data class RestoreOutcome(
    val albumCount: Int,
    val coverCount: Int,
    /** 备份里包含的播放进度条数 */
    val progressCount: Int,
    /** 恢复时立刻匹配到本机视频的进度条数 */
    val restoredProgressCount: Int,
    /** 还在等待重新扫描 / 关联目录后再匹配的进度条数 */
    val pendingProgressCount: Int,
    /** 需要重新关联目录的专辑 id（换机后无法沿用原手机的授权） */
    val pendingIds: List<String>
) {
    val pendingCount: Int get() = pendingIds.size
}

/**
 * 备份与恢复。
 *
 * 备份包是一个 zip：
 *  - backup.json：全部设置 + 专辑列表（名称、排序、递归、存储相对路径、封面条目名）
 *                 + 播放进度（按专辑、视频相对路径、文件名、大小等设备无关信息记录）
 *  - covers/N.jpg：专辑封面原文件
 *
 * 不包含视频文件本身：换机后把视频拷到相同的相对目录，重新关联一次目录即可重新扫描出专辑。
 * 播放进度先暂存，扫描匹配到视频后写回；视频主键随 uri 变化，不能直接按 id 恢复。
 */
@Singleton
class BackupManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val albumDao: AlbumDao,
    private val videoDao: VideoDao,
    private val playbackDao: PlaybackStateDao,
    private val pendingProgress: PendingProgressStore,
    private val settingsStore: SettingsStore
) {

    /** 导出到用户通过 ACTION_CREATE_DOCUMENT 选定的位置 */
    suspend fun export(targetUri: Uri): BackupStats = withContext(Dispatchers.IO) {
        val settings = settingsStore.settings.first()
        val albums = albumDao.getAll()
        val states = playbackDao.listAll()
        val videosById = videoDao.getAll().associateBy { it.id }
        val progressArray = progressToJson(states, videosById)
        val now = System.currentTimeMillis()

        val root = JSONObject().apply {
            put("app", APP_TAG)
            put("format", FORMAT_VERSION)
            put("createdAt", now)
            put("settings", settingsToJson(settings))
            put("albums", albumsToJson(albums))
            put("progress", progressArray)
        }

        var coverCount = 0
        val raw = context.contentResolver.openOutputStream(targetUri)
            ?: error("无法写入所选位置，请换一个文件夹重试")
        raw.use { out ->
            ZipOutputStream(BufferedOutputStream(out)).use { zip ->
                zip.putNextEntry(ZipEntry(ENTRY_JSON))
                zip.write(root.toString(2).toByteArray(Charsets.UTF_8))
                zip.closeEntry()

                albums.forEachIndexed { index, album ->
                    val coverFile = album.coverPath?.let { File(it) }
                    if (coverFile != null && coverFile.isFile && coverFile.length() > 0) {
                        zip.putNextEntry(ZipEntry(coverEntryName(index)))
                        coverFile.inputStream().buffered().use { input -> input.copyTo(zip) }
                        zip.closeEntry()
                        coverCount++
                    }
                }
            }
        }
        BackupStats(
            albumCount = albums.size,
            coverCount = coverCount,
            progressCount = progressArray.length(),
            createdAt = now
        )
    }

    /** 只读取备份摘要，用于恢复前确认 */
    suspend fun peek(uri: Uri): RestorePreview = withContext(Dispatchers.IO) {
        val parsed = readBackup(uri, loadCovers = false)
        RestorePreview(
            createdAt = parsed.createdAt,
            albumCount = parsed.albums.size,
            coverCount = parsed.albums.count { it.coverEntry != null },
            progressCount = parsed.progress.size,
            albumNames = parsed.albums.map { it.name }
        )
    }

    /**
     * 应用备份：覆盖全部设置，按 id 合并专辑（保留本机已有的目录授权，便于同机恢复），
     * 还原封面到应用私有 covers 目录；播放进度暂存后，对本机已有视频立即匹配写回，
     * 其余等重新扫描 / 关联目录后再匹配。
     */
    suspend fun restore(uri: Uri): RestoreOutcome = withContext(Dispatchers.IO) {
        val parsed = readBackup(uri, loadCovers = true)
        val coversDir = File(context.filesDir, "covers").apply { mkdirs() }

        settingsStore.replaceAll(parsed.settings)
        pendingProgress.addAll(parsed.progress)

        var restoredCovers = 0
        var restoredProgress = 0
        val remaps = HashMap<String, String>()
        val pendingIds = ArrayList<String>()

        parsed.albums.forEach { backup ->
            val existing = albumDao.getById(backup.id)

            val coverBytes = backup.coverEntry?.let { parsed.covers[it] }
            val coverPath = if (coverBytes != null && coverBytes.isNotEmpty()) {
                val target = File(coversDir, "${backup.id}.jpg")
                val written = runCatching {
                    target.outputStream().use { it.write(coverBytes) }
                }.isSuccess
                if (written) {
                    restoredCovers++
                    target.absolutePath
                } else {
                    existing?.coverPath
                }
            } else {
                existing?.coverPath
            }

            val keepLocalAccess = !existing?.treeUri.isNullOrBlank()
            val relativePath = backup.relativePath ?: existing?.relativePath
            val restored = AlbumEntity(
                id = backup.id,
                name = backup.name,
                treeUri = if (keepLocalAccess) existing?.treeUri else null,
                rootPath = if (keepLocalAccess) {
                    existing?.rootPath ?: relativePath
                } else {
                    relativePath
                },
                coverPath = coverPath,
                sortMode = backup.sortMode,
                recursive = backup.recursive,
                accessMode = existing?.accessMode ?: AccessMode.SAF,
                createdAt = backup.createdAt,
                lastAccessedAt = backup.lastAccessedAt,
                docId = if (keepLocalAccess) existing?.docId else null,
                relativePath = relativePath
            )
            albumDao.upsert(restored)
            if (restored.treeUri.isNullOrBlank()) {
                pendingIds += restored.id
            } else {
                // 同机恢复或本机已关联过该目录：已有视频可直接恢复进度
                val mapped = pendingProgress.applyTo(restored, videoDao.listByAlbum(restored.id))
                if (mapped.isNotEmpty()) {
                    remaps += mapped
                    restoredProgress += mapped.size
                }
            }
        }

        if (remaps.isNotEmpty()) settingsStore.remapLastVideoId(remaps)

        RestoreOutcome(
            albumCount = parsed.albums.size,
            coverCount = restoredCovers,
            progressCount = parsed.progress.size,
            restoredProgressCount = restoredProgress,
            pendingProgressCount = pendingProgress.count(),
            pendingIds = pendingIds
        )
    }

    // -----------------------------------------------------------------------
    // 导出：对象 → JSON
    // -----------------------------------------------------------------------

    private fun albumsToJson(albums: List<AlbumEntity>): JSONArray {
        val array = JSONArray()
        albums.forEachIndexed { index, album ->
            val relative = album.relativePath?.takeIf { it.isNotBlank() }
                ?: AlbumPath.relativePathFromTreeUri(album.treeUri)
            val coverFile = album.coverPath?.let { File(it) }
            val hasCover = coverFile != null && coverFile.isFile && coverFile.length() > 0

            val obj = JSONObject().apply {
                put("id", album.id)
                put("name", album.name)
                if (!relative.isNullOrBlank()) put("relativePath", AlbumPath.normalize(relative))
                put("sortMode", album.sortMode)
                put("recursive", album.recursive)
                put("createdAt", album.createdAt)
                put("lastAccessedAt", album.lastAccessedAt)
                if (hasCover) put("cover", coverEntryName(index))
            }
            array.put(obj)
        }
        return array
    }

    /** 导出播放进度：带上设备无关的视频信息，换机后按这些信息重新匹配 */
    private fun progressToJson(
        states: List<PlaybackStateEntity>,
        videosById: Map<String, VideoEntity>
    ): JSONArray {
        val array = JSONArray()
        states.sortedByDescending { it.updatedAt }.forEach { state ->
            val video = videosById[state.videoId] ?: return@forEach
            val videoPath = AlbumPath.relativePathFromDocumentUri(video.uri)
            val obj = JSONObject().apply {
                put("videoId", state.videoId)
                put("albumId", video.albumId)
                if (!videoPath.isNullOrBlank()) put("videoPath", videoPath)
                put("displayName", video.displayName)
                put("size", video.size)
                put("videoDurationMs", video.durationMs)
                put("positionMs", state.positionMs)
                put("durationMs", state.durationMs)
                put("finished", state.finished)
                put("playCount", state.playCount)
                put("updatedAt", state.updatedAt)
            }
            array.put(obj)
        }
        return array
    }

    private fun settingsToJson(s: AppSettings): JSONObject = JSONObject().apply {
        s.lastAlbumId?.let { put("lastAlbumId", it) }
        s.lastVideoId?.let { put("lastVideoId", it) }
        put("lastOpenedAt", s.lastOpenedAt)
        put("startIntoLastAlbum", s.startIntoLastAlbum)
        put("autoResumeLastVideo", s.autoResumeLastVideo)
        put("hardwareDecode", s.hardwareDecode)
        put("audioPitchCorrection", s.audioPitchCorrection)
        put("keepScreenOn", s.keepScreenOn)
        put("backgroundPlay", s.backgroundPlay)
        put("defaultLandscape", s.defaultLandscape)
        put("speedPercent", s.speedPercent)
        put("jumpLeft", JSONObject(s.jumpLeft.normalized().toJson()))
        put("jumpRight", JSONObject(s.jumpRight.normalized().toJson()))
        put("playlistMode", s.playlistMode)
        put("nextCountdown", s.nextCountdown)
        put("longPressSpeedPercent", s.longPressSpeedPercent)
        put("subtitleEnabled", s.subtitleEnabled)
        put("subtitleFontSize", s.subtitleFontSize.toDouble())
        put("subtitleColorArgb", s.subtitleColorArgb)
        put("subtitleDelayMs", s.subtitleDelayMs)
        put("subtitleBottomPadding", s.subtitleBottomPadding)
        put("themeMode", s.themeMode)
        put("jumpHintEnabled", s.jumpHintEnabled)
        put("boardPenWidthDp", s.boardPenWidthDp)
    }

    // -----------------------------------------------------------------------
    // 读取与解析
    // -----------------------------------------------------------------------

    private fun readBackup(uri: Uri, loadCovers: Boolean): ParsedBackup {
        var jsonText: String? = null
        val covers = HashMap<String, ByteArray>()

        val raw = context.contentResolver.openInputStream(uri)
            ?: error("无法读取备份文件")
        raw.use { input ->
            ZipInputStream(BufferedInputStream(input)).use { zip ->
                var entry: ZipEntry? = zip.nextEntry
                while (entry != null) {
                    val name = entry.name
                    if (!entry.isDirectory) {
                        when {
                            name == ENTRY_JSON || name.endsWith("/$ENTRY_JSON") -> {
                                jsonText = String(zip.readBytes(), Charsets.UTF_8)
                            }
                            loadCovers && name.startsWith(COVERS_DIR) && name.endsWith(".jpg") -> {
                                val bytes = zip.readBytes()
                                if (bytes.isNotEmpty() && bytes.size <= MAX_COVER_BYTES) {
                                    covers[name] = bytes
                                }
                            }
                        }
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }
        }

        val text = jsonText ?: error("不是有效的备份文件：缺少 $ENTRY_JSON")
        val root = runCatching { JSONObject(text) }.getOrElse {
            error("备份文件内容损坏：${it.message}")
        }
        if (root.optString("app") != APP_TAG) error("不是 LocalCinema 的备份文件")
        val format = root.optInt("format", 0)
        if (format <= 0) error("备份文件格式不正确")
        if (format > FORMAT_VERSION) error("备份文件来自更高版本的应用，请先升级后再恢复")

        val albums = parseAlbums(root.optJSONArray("albums"))
        return ParsedBackup(
            createdAt = root.optLong("createdAt", 0L),
            settings = parseSettings(root.optJSONObject("settings")),
            albums = albums,
            progress = parseProgress(root.optJSONArray("progress"), albums.mapTo(HashSet()) { it.id }),
            covers = covers
        )
    }

    private fun parseSettings(obj: JSONObject?): AppSettings {
        val d = AppSettings()
        if (obj == null) return d

        fun bool(key: String, fallback: Boolean): Boolean =
            if (obj.has(key)) obj.optBoolean(key, fallback) else fallback

        fun int(key: String, fallback: Int): Int =
            if (obj.has(key)) obj.optInt(key, fallback) else fallback

        fun long(key: String, fallback: Long): Long =
            if (obj.has(key)) obj.optLong(key, fallback) else fallback

        fun float(key: String, fallback: Float): Float =
            if (obj.has(key)) obj.optDouble(key, fallback.toDouble()).toFloat() else fallback

        fun string(key: String, fallback: String?): String? =
            if (obj.isNull(key)) fallback else obj.optString(key, fallback ?: "")

        val hardwareDecode = string("hardwareDecode", d.hardwareDecode)
            ?.takeIf { it == "auto" || it == "hw" || it == "sw" } ?: d.hardwareDecode
        val playlistMode = string("playlistMode", d.playlistMode)
            ?.takeIf { it in PlaylistMode.ALL } ?: d.playlistMode
        val themeMode = string("themeMode", d.themeMode)
            ?.takeIf { it == "dark" || it == "light" || it == "system" } ?: d.themeMode

        return AppSettings(
            lastAlbumId = string("lastAlbumId", null),
            lastVideoId = string("lastVideoId", null),
            lastOpenedAt = long("lastOpenedAt", d.lastOpenedAt),
            startIntoLastAlbum = bool("startIntoLastAlbum", d.startIntoLastAlbum),
            autoResumeLastVideo = bool("autoResumeLastVideo", d.autoResumeLastVideo),
            resumeBackMs = d.resumeBackMs,
            finishThresholdMs = d.finishThresholdMs,
            hardwareDecode = hardwareDecode,
            audioPitchCorrection = bool("audioPitchCorrection", d.audioPitchCorrection),
            keepScreenOn = bool("keepScreenOn", d.keepScreenOn),
            backgroundPlay = bool("backgroundPlay", d.backgroundPlay),
            defaultLandscape = bool("defaultLandscape", d.defaultLandscape),
            speedPercent = int("speedPercent", d.speedPercent).coerceIn(50, 500),
            jumpLeft = JumpButtonConfig.fromJson(
                obj.optJSONObject("jumpLeft")?.toString(),
                d.jumpLeft
            ),
            jumpRight = JumpButtonConfig.fromJson(
                obj.optJSONObject("jumpRight")?.toString(),
                d.jumpRight
            ),
            playlistMode = playlistMode,
            nextCountdown = bool("nextCountdown", d.nextCountdown),
            longPressSpeedPercent = int("longPressSpeedPercent", d.longPressSpeedPercent)
                .coerceIn(0, 500),
            subtitleEnabled = bool("subtitleEnabled", d.subtitleEnabled),
            subtitleFontSize = float("subtitleFontSize", d.subtitleFontSize).coerceIn(10f, 30f),
            subtitleColorArgb = long("subtitleColorArgb", d.subtitleColorArgb),
            subtitleDelayMs = long("subtitleDelayMs", d.subtitleDelayMs)
                .coerceIn(-60_000L, 60_000L),
            subtitleBottomPadding = int("subtitleBottomPadding", d.subtitleBottomPadding)
                .coerceIn(8, 160),
            themeMode = themeMode,
            jumpHintEnabled = bool("jumpHintEnabled", d.jumpHintEnabled),
            boardPenWidthDp = int("boardPenWidthDp", d.boardPenWidthDp).coerceIn(1, 24)
        )
    }

    /** 解析播放进度；格式 1 的旧备份没有 progress 字段，返回空列表 */
    private fun parseProgress(array: JSONArray?, albumIds: Set<String>): List<PendingProgress> {
        if (array == null || albumIds.isEmpty()) return emptyList()
        val out = ArrayList<PendingProgress>()
        val limit = minOf(array.length(), MAX_PROGRESS_ENTRIES)
        for (i in 0 until limit) {
            val obj = array.optJSONObject(i) ?: continue
            val videoId = obj.optString("videoId")
            val albumId = obj.optString("albumId")
            if (!SAFE_ID.matches(videoId) || !SAFE_ID.matches(albumId) || albumId !in albumIds) continue
            val videoPath = if (obj.isNull("videoPath")) {
                null
            } else {
                AlbumPath.normalize(obj.optString("videoPath")).takeIf { it.isNotEmpty() }
            }
            out += PendingProgress(
                videoId = videoId,
                albumId = albumId,
                videoPath = videoPath,
                displayName = obj.optString("displayName"),
                size = obj.optLong("size", 0L).coerceAtLeast(0L),
                videoDurationMs = obj.optLong("videoDurationMs", 0L).coerceAtLeast(0L),
                positionMs = obj.optLong("positionMs", 0L).coerceAtLeast(0L),
                durationMs = obj.optLong("durationMs", 0L).coerceAtLeast(0L),
                finished = obj.optBoolean("finished", false),
                playCount = obj.optInt("playCount", 0).coerceAtLeast(0),
                updatedAt = obj.optLong("updatedAt", 0L).coerceAtLeast(0L)
            )
        }
        return out
    }

    private fun parseAlbums(array: JSONArray?): List<BackupAlbum> {
        if (array == null) return emptyList()
        val now = System.currentTimeMillis()
        val out = ArrayList<BackupAlbum>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val id = obj.optString("id")
            if (!SAFE_ID.matches(id)) continue
            val name = obj.optString("name").takeIf { it.isNotBlank() } ?: "未命名专辑"
            val relativePath = if (obj.isNull("relativePath")) {
                null
            } else {
                AlbumPath.normalize(obj.optString("relativePath")).takeIf { it.isNotEmpty() }
            }
            val sortMode = obj.optString("sortMode").takeIf { it in SORT_MODES }
                ?: SortMode.NAME_NATURAL
            val coverEntry = if (obj.isNull("cover")) null else obj.optString("cover").takeIf { it.isNotBlank() }
            out += BackupAlbum(
                id = id,
                name = name,
                relativePath = relativePath,
                sortMode = sortMode,
                recursive = obj.optBoolean("recursive", true),
                createdAt = obj.optLong("createdAt", now),
                lastAccessedAt = obj.optLong("lastAccessedAt", now),
                coverEntry = coverEntry
            )
        }
        return out
    }

    private data class ParsedBackup(
        val createdAt: Long,
        val settings: AppSettings,
        val albums: List<BackupAlbum>,
        val progress: List<PendingProgress>,
        val covers: Map<String, ByteArray>
    )

    private data class BackupAlbum(
        val id: String,
        val name: String,
        val relativePath: String?,
        val sortMode: String,
        val recursive: Boolean,
        val createdAt: Long,
        val lastAccessedAt: Long,
        val coverEntry: String?
    )

    private companion object {
        const val APP_TAG = "LocalCinema"
        /** 2：新增播放进度与画板粗细设置；仍兼容读取格式 1 的旧备份 */
        const val FORMAT_VERSION = 2
        const val ENTRY_JSON = "backup.json"
        const val COVERS_DIR = "covers/"
        const val MAX_COVER_BYTES = 8 * 1024 * 1024
        const val MAX_PROGRESS_ENTRIES = 20_000

        val SORT_MODES = setOf(
            SortMode.NAME_NATURAL,
            SortMode.ADDED,
            SortMode.MODIFIED,
            SortMode.DURATION
        )

        /** 专辑 id 会拼进封面文件名，只接受 UUID 这类安全字符，防止路径穿越 */
        val SAFE_ID = Regex("[A-Za-z0-9_-]{1,64}")

        fun coverEntryName(index: Int): String = "$COVERS_DIR$index.jpg"
    }
}