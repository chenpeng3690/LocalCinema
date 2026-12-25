package com.localcinema.app.data.scanner

import android.net.Uri
import android.provider.DocumentsContract

/**
 * 专辑目录的路径解析。
 *
 * 外部存储（primary 或 SD 卡）的 documentId 形如 "primary:Movies/权力的游戏"：
 * 冒号前是存储卷标识，冒号后是相对存储卷根目录的路径。
 * 备份只记录相对路径，换手机 / 换 SD 卡后仍能按相同的相对路径找到目录。
 */
object AlbumPath {

    data class Parsed(
        /** 存储卷标识，如 "primary"；非外部存储的 provider 可能为空 */
        val volume: String?,
        /** 相对存储卷根目录的路径，如 "Movies/权力的游戏"；无法解析时为 null */
        val relativePath: String?
    )

    fun parse(docId: String?): Parsed {
        if (docId.isNullOrBlank()) return Parsed(null, null)
        val colon = docId.indexOf(':')
        if (colon < 0) return Parsed(null, null)
        val volume = docId.substring(0, colon).ifBlank { null }
        val relative = normalize(docId.substring(colon + 1))
        return Parsed(volume, relative)
    }

    /** 从 tree uri 解析相对路径，解析失败返回 null */
    fun relativePathFromTreeUri(treeUri: String?): String? {
        if (treeUri.isNullOrBlank()) return null
        val docId = runCatching {
            DocumentsContract.getTreeDocumentId(Uri.parse(treeUri))
        }.getOrNull() ?: return null
        return parse(docId).relativePath
    }

    /** 从文档（视频/字幕）uri 解析存储相对路径，如 "Movies/权力的游戏/S01E01.mp4" */
    fun relativePathFromDocumentUri(documentUri: String?): String? {
        if (documentUri.isNullOrBlank()) return null
        val docId = runCatching {
            DocumentsContract.getDocumentId(Uri.parse(documentUri))
        }.getOrNull() ?: return null
        return parse(docId).relativePath?.takeIf { it.isNotEmpty() }
    }

    /** 统一成无首尾斜杠、用 / 分隔的形式；空路径表示存储卷根目录 */
    fun normalize(path: String): String =
        path.replace('\\', '/').trim('/')

    /**
     * 计算 target 相对 root 的剩余路径段。
     * root 必须是 target 的祖先（或相同），否则返回 null。
     */
    fun remainingSegments(rootRelative: String, targetRelative: String): List<String>? {
        val root = normalize(rootRelative)
        val target = normalize(targetRelative)
        if (target.isEmpty()) return null
        if (root == target) return emptyList()
        if (root.isEmpty()) return target.split('/').filter { it.isNotBlank() }
        if (!target.startsWith("$root/")) return null
        return target.removePrefix("$root/").split('/').filter { it.isNotBlank() }
    }
}