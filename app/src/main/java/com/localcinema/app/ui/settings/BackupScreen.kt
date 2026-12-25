package com.localcinema.app.ui.settings

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.localcinema.app.data.backup.BackupManager
import com.localcinema.app.data.backup.PendingProgressStore
import com.localcinema.app.data.backup.RestorePreview
import com.localcinema.app.data.db.AlbumDao
import com.localcinema.app.data.db.AlbumEntity
import com.localcinema.app.data.repo.LibraryRepository
import com.localcinema.app.data.repo.ScanState
import com.localcinema.app.ui.theme.Dimens
import com.localcinema.app.ui.theme.PlayerColors
import com.localcinema.app.ui.theme.PlayerType
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

@HiltViewModel
class BackupViewModel @Inject constructor(
    private val backupManager: BackupManager,
    private val pendingProgress: PendingProgressStore,
    private val libraryRepository: LibraryRepository,
    private val albumDao: AlbumDao,
    @ApplicationContext private val appContext: Context
) : ViewModel() {

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _preview = MutableStateFlow<RestorePreview?>(null)
    val preview: StateFlow<RestorePreview?> = _preview.asStateFlow()

    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice.asStateFlow()

    val scanState: StateFlow<ScanState> = libraryRepository.scanState

    /** 尚未授权本机目录的专辑（来自备份恢复） */
    val pendingAlbums: StateFlow<List<AlbumEntity>> = albumDao.observeAll()
        .map { list -> list.filter { it.treeUri.isNullOrBlank() } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private var pendingRestoreUri: Uri? = null

    fun export(uri: Uri) {
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            val result = runCatching { backupManager.export(uri) }
            _busy.value = false
            result.onSuccess { stats ->
                toast(
                    "已备份 ${stats.albumCount} 个专辑、${stats.coverCount} 张封面、" +
                        "${stats.progressCount} 条播放进度和全部设置"
                )
            }.onFailure { e ->
                _notice.value = "备份失败：${e.message ?: "未知错误"}"
            }
        }
    }

    fun onBackupFilePicked(uri: Uri) {
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            val result = runCatching { backupManager.peek(uri) }
            _busy.value = false
            result.onSuccess { preview ->
                pendingRestoreUri = uri
                _preview.value = preview
            }.onFailure { e ->
                _notice.value = "无法读取备份：${e.message ?: "文件损坏或格式不支持"}"
            }
        }
    }

    fun dismissPreview() {
        _preview.value = null
        pendingRestoreUri = null
    }

    fun confirmRestore() {
        val uri = pendingRestoreUri ?: return
        _preview.value = null
        pendingRestoreUri = null
        viewModelScope.launch {
            _busy.value = true
            val result = runCatching { backupManager.restore(uri) }
            _busy.value = false
            result.onSuccess { outcome ->
                val text = buildString {
                    append("已恢复全部设置和 ${outcome.albumCount} 个专辑（${outcome.coverCount} 张封面）。")
                    if (outcome.progressCount > 0) {
                        append("\n\n播放进度：备份中有 ${outcome.progressCount} 条，")
                        append("已立即恢复 ${outcome.restoredProgressCount} 条")
                        if (outcome.pendingProgressCount > 0) {
                            append("；还有 ${outcome.pendingProgressCount} 条等待匹配到视频，")
                            append("重新扫描或重新关联目录后会自动恢复。")
                        } else {
                            append("。")
                        }
                    }
                    if (outcome.pendingCount > 0) {
                        append("\n\n其中 ${outcome.pendingCount} 个专辑需要重新关联本机视频目录。")
                        append("请点击下方「重新关联专辑目录」，选择视频所在的文件夹")
                        append("（例如手机存储里的 Movies，或直接选中所有视频所在的上级目录），")
                        append("应用会按备份里的相对路径自动找到各专辑并重新扫描。")
                    }
                }
                _notice.value = text
            }.onFailure { e ->
                _notice.value = "恢复失败：${e.message ?: "未知错误"}"
            }
        }
    }

    fun dismissNotice() {
        _notice.value = null
    }

    /** 用户选定了一个目录（祖先目录或专辑目录本身），按相对路径批量关联并扫描 */
    fun relinkFromRoot(rootTreeUri: Uri) {
        if (_busy.value) return
        viewModelScope.launch {
            val pendingIds = albumDao.observeAll().first()
                .filter { it.treeUri.isNullOrBlank() }
                .map { it.id }
            if (pendingIds.isEmpty()) return@launch

            _busy.value = true
            val result = runCatching {
                val progressBefore = pendingProgress.count()
                val relink = libraryRepository.relinkAlbumsFromRoot(rootTreeUri, pendingIds)
                var failedScan = 0
                relink.matchedIds.forEach { id ->
                    libraryRepository.scanAlbum(id)
                    if (libraryRepository.scanState.value is ScanState.Failed) failedScan++
                }
                val progressRestored = (progressBefore - pendingProgress.count()).coerceAtLeast(0)
                Triple(relink, failedScan, progressRestored)
            }
            _busy.value = false
            libraryRepository.resetScanState()

            result.onSuccess { (relink, failedScan, progressRestored) ->
                val text = buildString {
                    append("已重新关联 ${relink.matchedIds.size} 个专辑")
                    if (relink.matchedIds.isNotEmpty()) append("并完成扫描。")
                    else append("。")
                    if (progressRestored > 0) {
                        append("\n已自动恢复 $progressRestored 条播放进度。")
                    }
                    if (failedScan > 0) {
                        append("\n其中 $failedScan 个专辑未扫描到视频，请确认选中的目录下确实有对应的视频文件。")
                    }
                    if (relink.unmatchedIds.isNotEmpty()) {
                        append("\n\n还有 ${relink.unmatchedIds.size} 个专辑没有在所选的目录下找到。")
                        append("请确认视频已放在相同的相对路径；也可以回到首页长按该专辑，")
                        append("选择「重新关联目录」直接选中它的文件夹。")
                    }
                }
                _notice.value = text
            }.onFailure { e ->
                _notice.value = "重新关联失败：${e.message ?: "未知错误"}"
            }
        }
    }

    private fun toast(message: String) {
        Toast.makeText(appContext, message, Toast.LENGTH_LONG).show()
    }
}

@Composable
fun BackupScreen(
    onBack: () -> Unit,
    viewModel: BackupViewModel = hiltViewModel()
) {
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val preview by viewModel.preview.collectAsStateWithLifecycle()
    val notice by viewModel.notice.collectAsStateWithLifecycle()
    val pendingAlbums by viewModel.pendingAlbums.collectAsStateWithLifecycle()
    val scanState by viewModel.scanState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var showRelinkDialog by remember { mutableStateOf(false) }

    val createBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { uri: Uri? ->
        if (uri != null) viewModel.export(uri)
    }

    val openBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) viewModel.onBackupFilePicked(uri)
    }

    val relinkLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) viewModel.relinkFromRoot(uri)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
    ) {
        // 顶栏
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Dimens.pagePadding - 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onBack),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "返回",
                    tint = PlayerColors.TextPrimary,
                    modifier = Modifier.size(18.dp)
                )
            }
            Text(
                text = "备份与恢复",
                style = PlayerType.TopBarTitle,
                color = PlayerColors.TextPrimary,
                modifier = Modifier.padding(start = 4.dp)
            )
        }

        Column(modifier = Modifier.padding(horizontal = Dimens.pagePadding)) {
            Text(
                text = "换手机时，先导出备份到文件；在新手机恢复后，选择视频所在的文件夹即可按相对路径自动找回各专辑。",
                style = PlayerType.Caption,
                color = PlayerColors.TextSecondary,
                lineHeight = 18.sp,
                modifier = Modifier.padding(top = 4.dp)
            )
        }

        if (busy) {
            val running = scanState as? ScanState.Running
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Dimens.pagePadding, vertical = 10.dp)
                    .clip(RoundedCornerShape(Dimens.radiusControl))
                    .background(PlayerColors.Surface)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 2.dp,
                    color = PlayerColors.Accent
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = if (running != null) {
                        "正在扫描… 已查看 ${running.scanned} 个文件 · 找到 ${running.found} 个视频"
                    } else {
                        "处理中，请稍候…"
                    },
                    fontSize = 11.5.sp,
                    color = PlayerColors.TextSecondary
                )
            }
        }

        SettingGroup(title = "备份") {
            SettingValueRow(
                title = "备份到文件",
                value = "设置 · 专辑 · 封面 · 播放进度",
                onClick = {
                    if (busy) {
                        toast(context, "正在处理，请稍候")
                    } else {
                        createBackupLauncher.launch(defaultBackupFileName())
                    }
                }
            )
            SettingDivider()
            SettingValueRow(
                title = "从备份恢复",
                value = "选择 .zip 备份文件",
                onClick = {
                    if (busy) {
                        toast(context, "正在处理，请稍候")
                    } else {
                        openBackupLauncher.launch(
                            arrayOf(
                                "application/zip",
                                "application/x-zip-compressed",
                                "application/x-zip",
                                "application/octet-stream"
                            )
                        )
                    }
                }
            )
        }

        Text(
            text = "备份包含：全部设置、专辑名称与排序、专辑封面、目录相对路径、播放进度与最近播放记录。不包含视频文件本身；换机并重新扫描到相同视频后，播放进度会自动恢复。",
            fontSize = 10.5.sp,
            color = PlayerColors.TextTertiary,
            lineHeight = 16.sp,
            modifier = Modifier.padding(start = 22.dp, end = 22.dp, top = 8.dp)
        )

        if (pendingAlbums.isNotEmpty()) {
            SettingGroup(title = "待关联目录（${pendingAlbums.size}）") {
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                    Text(
                        text = "以下专辑来自备份，尚未授权访问本机的视频目录：",
                        fontSize = 11.sp,
                        color = PlayerColors.TextSecondary
                    )
                    pendingAlbums.forEach { album ->
                        val path = album.relativePath?.takeIf { it.isNotBlank() }
                        Text(
                            text = "· ${album.name}" + if (path != null) "  $path" else "",
                            fontSize = 10.5.sp,
                            color = PlayerColors.TextTertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 5.dp)
                        )
                    }
                }
                SettingDivider()
                SettingValueRow(
                    title = "重新关联专辑目录",
                    value = "选择视频所在目录",
                    onClick = {
                        if (busy) {
                            toast(context, "正在处理，请稍候")
                        } else {
                            showRelinkDialog = true
                        }
                    }
                )
            }
        }

        Spacer(Modifier.height(28.dp))
    }

    // ---------- 恢复确认 ----------
    preview?.let { p ->
        AlertDialog(
            onDismissRequest = viewModel::dismissPreview,
            containerColor = PlayerColors.SurfaceElevated,
            titleContentColor = PlayerColors.TextPrimary,
            textContentColor = PlayerColors.TextSecondary,
            title = { Text("从备份恢复", fontSize = 16.sp) },
            text = {
                Column {
                    Text("备份时间：${formatTime(p.createdAt)}", fontSize = 12.sp, color = PlayerColors.TextPrimary)
                    Text(
                        text = "包含：${p.albumCount} 个专辑 · ${p.coverCount} 张封面 · ${p.progressCount} 条播放进度 · 全部设置",
                        fontSize = 12.sp,
                        color = PlayerColors.TextPrimary,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                    if (p.albumNames.isNotEmpty()) {
                        val names = p.albumNames.take(8).joinToString("、") +
                            if (p.albumNames.size > 8) " 等" else ""
                        Text(
                            text = "专辑：$names",
                            fontSize = 11.sp,
                            color = PlayerColors.TextSecondary,
                            modifier = Modifier.padding(top = 6.dp)
                        )
                    }
                    Text(
                        text = "恢复会覆盖当前全部设置；备份中的专辑会更新名称、排序与封面，本机其他专辑不受影响。播放进度只补充本机没有记录或比本机更旧的条目，不会覆盖更新的进度。",
                        fontSize = 11.sp,
                        color = PlayerColors.TextSecondary,
                        lineHeight = 16.sp,
                        modifier = Modifier.padding(top = 10.dp)
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = viewModel::confirmRestore) {
                    Text("恢复", color = PlayerColors.Accent)
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissPreview) {
                    Text("取消", color = PlayerColors.TextSecondary)
                }
            }
        )
    }

    // ---------- 结果提示 ----------
    notice?.let { message ->
        AlertDialog(
            onDismissRequest = viewModel::dismissNotice,
            containerColor = PlayerColors.SurfaceElevated,
            titleContentColor = PlayerColors.TextPrimary,
            textContentColor = PlayerColors.TextSecondary,
            title = { Text("提示", fontSize = 16.sp) },
            text = {
                Text(
                    text = message,
                    fontSize = 12.sp,
                    color = PlayerColors.TextSecondary,
                    lineHeight = 18.sp
                )
            },
            confirmButton = {
                TextButton(onClick = viewModel::dismissNotice) {
                    Text("知道了", color = PlayerColors.Accent)
                }
            }
        )
    }

    // ---------- 重新关联说明 ----------
    if (showRelinkDialog) {
        AlertDialog(
            onDismissRequest = { showRelinkDialog = false },
            containerColor = PlayerColors.SurfaceElevated,
            titleContentColor = PlayerColors.TextPrimary,
            textContentColor = PlayerColors.TextSecondary,
            title = { Text("重新关联专辑目录", fontSize = 16.sp) },
            text = {
                Text(
                    text = "请选择视频所在的文件夹：\n\n" +
                        "· 推荐选上级文件夹（如手机存储里的 Movies），可以一次匹配多个专辑；\n" +
                        "· 也可以直接选中某个专辑的文件夹。\n\n" +
                        "应用会按备份中记录的相对路径自动查找各专辑目录，授权后立即重新扫描视频。",
                    fontSize = 12.sp,
                    color = PlayerColors.TextSecondary,
                    lineHeight = 18.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showRelinkDialog = false
                    relinkLauncher.launch(null)
                }) {
                    Text("选择目录", color = PlayerColors.Accent)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRelinkDialog = false }) {
                    Text("取消", color = PlayerColors.TextSecondary)
                }
            }
        )
    }
}

private fun defaultBackupFileName(): String {
    val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.getDefault()).format(Date())
    return "LocalCinema-backup-$stamp.zip"
}

private fun formatTime(millis: Long): String {
    if (millis <= 0L) return "未知"
    return SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(millis))
}