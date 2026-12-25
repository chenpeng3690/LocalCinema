package com.localcinema.app.data.repo

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import com.localcinema.app.data.backup.PendingProgressStore
import com.localcinema.app.data.db.AlbumDao
import com.localcinema.app.data.db.AlbumEntity
import com.localcinema.app.data.db.VideoDao
import com.localcinema.app.data.db.VideoEntity
import com.localcinema.app.data.prefs.SettingsStore
import com.localcinema.app.data.scanner.AlbumPath
import com.localcinema.app.data.scanner.SafScanner
import com.localcinema.app.data.scanner.VideoFormats
import com.localcinema.app.data.thumb.ThumbnailStore
import com.localcinema.app.util.VideoId
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

sealed interface ScanState {
    data object Idle : ScanState
    data class Running(val albumId: String, val scanned: Int, val found: Int) : ScanState
    data class Done(val albumId: String, val count: Int) : ScanState
    data class Failed(val albumId: String?, val message: String) : ScanState
}

/** 批量重新关联的结果 */
data class RelinkResult(
    val matchedIds: List<String>,
    val unmatchedIds: List<String>
)

/**
 * 专辑与媒体库的唯一编排入口。
 * UI 不直接碰 SAF / 扫描器 / 缩略图，只调这里。
 */
@Singleton
class LibraryRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val albumDao: AlbumDao,
    private val videoDao: VideoDao,
    private val scanner: SafScanner,
    private val thumbs: ThumbnailStore,
    private val pendingProgress: PendingProgressStore,
    private val settingsStore: SettingsStore
) {

    private val _scanState = MutableStateFlow<ScanState>(ScanState.Idle)
    val scanState: StateFlow<ScanState> = _scanState.asStateFlow()

    @Volatile
    private var cancelled = false

    fun cancelScan() {
        cancelled = true
    }

    /**
     * 把用户选中的目录注册为专辑。已存在同一目录时直接复用，不重复建。
     */
    suspend fun addAlbum(treeUri: Uri): String? = withContext(Dispatchers.IO) {
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }

        val uriString = treeUri.toString()
        val allAlbums = albumDao.getAll()
        val existing = allAlbums.firstOrNull { it.treeUri == uriString }
        if (existing != null) return@withContext existing.id

        val relativePath = AlbumPath.parse(
            runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
        ).relativePath

        // 备份恢复后尚未关联目录的专辑：用户手动重新选中了相同相对路径的目录时，
        // 直接复用原专辑（保留封面、名称与排序），避免创建重复专辑
        if (relativePath != null) {
            val pending = allAlbums.firstOrNull { album ->
                album.treeUri.isNullOrBlank() &&
                    album.relativePath?.let { AlbumPath.normalize(it) == relativePath } == true
            }
            if (pending != null) {
                albumDao.upsert(
                    pending.copy(
                        treeUri = uriString,
                        docId = null,
                        rootPath = relativePath
                    )
                )
                return@withContext pending.id
            }
        }

        val now = System.currentTimeMillis()
        val id = UUID.randomUUID().toString()
        albumDao.upsert(
            AlbumEntity(
                id = id,
                name = resolveAlbumName(treeUri),
                treeUri = uriString,
                rootPath = relativePath,
                coverPath = null,
                createdAt = now,
                lastAccessedAt = now,
                // 新加入的专辑：treeUri 直接指向专辑目录，不需要单独的 docId
                docId = null,
                relativePath = relativePath
            )
        )
        id
    }

    suspend fun scanAlbum(albumId: String) {
        val album = albumDao.getById(albumId)
        if (album == null) {
            _scanState.value = ScanState.Failed(albumId, "专辑不存在")
            return
        }
        val treeUri = album.treeUri?.let { Uri.parse(it) }
        if (treeUri == null) {
            _scanState.value = ScanState.Failed(albumId, "目录未授权，请重新选择文件夹")
            return
        }

        cancelled = false
        _scanState.value = ScanState.Running(albumId, 0, 0)

        try {
            val scanned = scanner.scan(
                treeUri = treeUri,
                recursive = album.recursive,
                onProgress = { scannedCount, found ->
                    if (!cancelled) {
                        _scanState.value = ScanState.Running(albumId, scannedCount, found)
                    }
                },
                isCancelled = { cancelled },
                // 从备份恢复的专辑：授权树根目录可能高于专辑目录，从记录的目录 id 开始扫
                startDocId = album.docId
            )

            if (cancelled) {
                _scanState.value = ScanState.Idle
                return
            }

            if (scanned.isEmpty()) {
                // 扫描不到任何视频时，绝不能继续往下走：
                // 后面的 markMissing 会把已有记录全部标记失效，等于清空专辑
                _scanState.value = ScanState.Failed(
                    albumId,
                    "没有扫描到视频，请检查目录权限或文件格式"
                )
                return
            }

            val now = System.currentTimeMillis()
            val entities = scanned.map { v ->
                VideoEntity(
                    id = VideoId.of(v.uri.toString(), v.size, v.lastModified),
                    albumId = albumId,
                    uri = v.uri.toString(),
                    path = null,
                    displayName = v.displayName,
                    size = v.size,
                    durationMs = v.durationMs,
                    width = v.width,
                    height = v.height,
                    container = VideoFormats.extensionOf(v.fileName),
                    vcodec = null,
                    acodec = null,
                    lastModified = v.lastModified,
                    thumbPath = null,
                    subtitleUri = v.subtitleUri?.toString(),
                    missing = false,
                    addedAt = now
                )
            }

            videoDao.upsertAll(entities)

            // 备份恢复的播放进度：按专辑 + 视频相对路径 / 文件名+大小匹配到重新扫描出的视频
            val progressRemaps = pendingProgress.applyTo(album, entities)
            if (progressRemaps.isNotEmpty()) settingsStore.remapLastVideoId(progressRemaps)

            // 增量：本次没扫到的旧记录标为失效，不物理删除（保留其播放进度）
            val scannedUris = entities.mapTo(HashSet()) { it.uri }
            videoDao.listByAlbum(albumId).forEach { old ->
                if (old.uri !in scannedUris && !old.missing) {
                    videoDao.markMissing(old.id)
                }
            }

            // 专辑封面取第一个视频的缩略图；用户自定义的封面（covers 目录）不覆盖
            val latest = albumDao.getById(albumId) ?: album
            if (!hasCustomCover(latest.coverPath)) {
                entities.firstOrNull()?.let { first ->
                    val file = thumbs.ensure(
                        uri = Uri.parse(first.uri),
                        videoId = first.id,
                        durationMs = first.durationMs
                    )
                    if (file != null) {
                        albumDao.upsert(latest.copy(coverPath = file.absolutePath))
                    }
                }
            }

            albumDao.touch(albumId, now)
            _scanState.value = ScanState.Done(albumId, entities.size)
        } catch (e: Exception) {
            _scanState.value = ScanState.Failed(albumId, e.message ?: "扫描失败")
        }
    }

    /**
     * 删除专辑：先清缩略图文件，再删库。
     * videos 与 playback_state 由 Room 外键级联删除，不需要手工处理。
     */
    suspend fun deleteAlbum(album: AlbumEntity) = withContext(Dispatchers.IO) {
        videoDao.listByAlbum(album.id).forEach { video ->
            runCatching { thumbs.fileFor(video.id).delete() }
        }
        album.coverPath?.let { path -> runCatching { java.io.File(path).delete() } }
        albumDao.deleteById(album.id)
    }

    suspend fun renameAlbum(album: AlbumEntity, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return
        albumDao.upsert(album.copy(name = trimmed))
    }

    /**
     * 用用户选的图片替换专辑封面。
     * 复制进应用私有目录，避免 SAF 临时授权失效后封面变空白。
     */
    suspend fun setAlbumCover(album: AlbumEntity, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val dir = java.io.File(context.filesDir, "covers").apply { mkdirs() }
            val target = java.io.File(dir, "${album.id}.jpg")
            context.contentResolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            } ?: return@runCatching false
            albumDao.upsert(album.copy(coverPath = target.absolutePath))
            true
        }.getOrDefault(false)
    }

    /**
     * 用户为某个专辑直接选定了目录（换机后恢复、或文件夹搬家时用）。
     * 授权的是专辑目录本身，treeUri 直接指向它，docId 置空。
     */
    suspend fun relinkAlbum(albumId: String, treeUri: Uri): Boolean = withContext(Dispatchers.IO) {
        val album = albumDao.getById(albumId) ?: return@withContext false
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
        val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            ?: return@withContext false
        val relativePath = AlbumPath.parse(docId).relativePath
        albumDao.upsert(
            album.copy(
                treeUri = treeUri.toString(),
                docId = null,
                rootPath = relativePath ?: album.rootPath,
                relativePath = relativePath ?: album.relativePath
            )
        )
        true
    }

    /**
     * 换机恢复后批量重新关联：用户只授权一次祖先目录（如 Movies 或存储卷根），
     * 其余按每个专辑备份的相对路径逐级查找同名子目录。
     * 只更新关联信息，扫描由调用方随后逐个触发。
     */
    suspend fun relinkAlbumsFromRoot(rootTreeUri: Uri, albumIds: List<String>): RelinkResult =
        withContext(Dispatchers.IO) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    rootTreeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(rootTreeUri) }.getOrNull()
                ?: return@withContext RelinkResult(emptyList(), albumIds)
            val rootRelative = AlbumPath.parse(rootDocId).relativePath
            val rootTreeString = rootTreeUri.toString()
            val matched = ArrayList<String>()
            val unmatched = ArrayList<String>()

            albumIds.forEach { id ->
                val album = albumDao.getById(id) ?: return@forEach
                val targetRelative = (album.relativePath?.takeIf { it.isNotBlank() }
                    ?: AlbumPath.relativePathFromTreeUri(album.treeUri))
                val target = targetRelative?.takeIf { it.isNotBlank() }
                val foundDocId = if (rootRelative != null && target != null) {
                    val segments = AlbumPath.remainingSegments(rootRelative, target)
                    if (segments == null) {
                        null
                    } else {
                        var current: String? = rootDocId
                        for (segment in segments) {
                            current = current?.let { parent ->
                                scanner.findChildDirectoryId(rootTreeUri, parent, segment)
                            }
                            if (current == null) break
                        }
                        current
                    }
                } else {
                    null
                }

                if (foundDocId != null && target != null) {
                    val normalizedTarget = AlbumPath.normalize(target)
                    albumDao.upsert(
                        album.copy(
                            treeUri = rootTreeString,
                            // 专辑目录就是用户选中的根目录时无需额外 docId
                            docId = if (foundDocId == rootDocId) null else foundDocId,
                            relativePath = normalizedTarget,
                            rootPath = normalizedTarget
                        )
                    )
                    matched += id
                } else {
                    unmatched += id
                }
            }
            if (matched.isEmpty()) {
                // 没有任何专辑用上这次授权，释放掉避免白占持久化授权名额
                runCatching {
                    context.contentResolver.releasePersistableUriPermission(
                        rootTreeUri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
            }
            RelinkResult(matched, unmatched)
        }

    /** 自定义封面存在且位于应用私有 covers 目录 */
    private fun hasCustomCover(path: String?): Boolean {
        if (path.isNullOrBlank()) return false
        val file = java.io.File(path)
        if (!file.exists() || file.length() <= 0) return false
        val coversDir = java.io.File(context.filesDir, "covers")
        return runCatching {
            file.canonicalPath.startsWith(coversDir.canonicalPath + java.io.File.separator)
        }.getOrDefault(false)
    }

    /** 清理本专辑内已被判定失效的记录 */
    suspend fun clearMissing(albumId: String) = withContext(Dispatchers.IO) {
        videoDao.deleteMissing(albumId)
    }

    fun resetScanState() {
        _scanState.value = ScanState.Idle
    }

    /**
     * 从 tree uri 推导专辑名：documentId 形如 "primary:Movies/权力的游戏"。
     */
    private fun resolveAlbumName(treeUri: Uri): String {
        val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            ?: return "未命名专辑"
        val path = docId.substringAfter(':', docId)
        val last = path.trimEnd('/').substringAfterLast('/')
        return last.ifBlank { "未命名专辑" }
    }
}
