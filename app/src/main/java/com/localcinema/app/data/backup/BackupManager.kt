package com.localcinema.app.data.backup

import android.content.Context
import android.net.Uri
import com.localcinema.app.data.db.AccessMode
import com.localcinema.app.data.db.AlbumDao
import com.localcinema.app.data.db.AlbumEntity
import com.localcinema.app.data.db.SortMode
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
    val createdAt: Long
)

data class RestorePreview(
    val createdAt: Long,
    val albumCount: Int,
    val coverCount: Int,
    val albumNames: List<String>
)

data class RestoreOutcome(
    val albumCount: Int,
    val coverCount: Int,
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
 *  - covers/N.jpg：专辑封面原文件
 *
 * 不包含视频文件本身：换机后把视频拷到相同的相对目录，重新关联一次目录即可重新扫描出专辑。
 */
@Singleton
class BackupManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val albumDao: AlbumDao,
    private val settingsStore: SettingsStore
) {

    /** 导出到用户通过 ACTION_CREATE_DOCUMENT 选定的位置 */
    suspend fun export(targetUri: Uri): BackupStats = withContext(Dispatchers.IO) {
        val settings = settingsStore.settings.first()
        val albums = albumDao.getAll()
        val now = System.currentTimeMillis()

        val root = JSONObject().apply {
            put("app", APP_TAG)
            put("format", FORMAT_VERSION)
            put("createdAt", now)
            put("settings", settingsToJson(settings))
            put("albums", albumsToJson(albums))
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
        BackupStats(albumCount = albums.size, coverCount = coverCount, createdAt = now)
    }

    /** 只读取备份摘要，用于恢复前确认 */
    suspend fun peek(uri: Uri): RestorePreview = withContext(Dispatchers.IO) {
        val parsed = readBackup(uri, loadCovers = false)
        RestorePreview(
            createdAt = parsed.createdAt,
            albumCount = parsed.albums.size,
            coverCount = parsed.albums.count { it.coverEntry != null },
            albumNames = parsed.albums.map { it.name }
        )
    }

    /**
     * 应用备份：覆盖全部设置，按 id 合并专辑（保留本机已有的目录授权，便于同机恢复），
     * 还原封面到应用私有 covers 目录。
     */
    suspend fun restore(uri: Uri): RestoreOutcome = withContext(Dispatchers.IO) {
        val parsed = readBackup(uri, loadCovers = true)
        val coversDir = File(context.filesDir, "covers").apply { mkdirs() }

        settingsStore.replaceAll(parsed.settings)

        var restoredCovers = 0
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
            if (restored.treeUri.isNullOrBlank()) pendingIds += restored.id
        }

        RestoreOutcome(
            albumCount = parsed.albums.size,
            coverCount = restoredCovers,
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

        return ParsedBackup(
            createdAt = root.optLong("createdAt", 0L),
            settings = parseSettings(root.optJSONObject("settings")),
            albums = parseAlbums(root.optJSONArray("albums")),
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
            jumpHintEnabled = bool("jumpHintEnabled", d.jumpHintEnabled)
        )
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
        const val FORMAT_VERSION = 1
        const val ENTRY_JSON = "backup.json"
        const val COVERS_DIR = "covers/"
        const val MAX_COVER_BYTES = 8 * 1024 * 1024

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