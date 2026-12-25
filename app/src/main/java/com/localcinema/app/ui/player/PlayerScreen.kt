package com.localcinema.app.ui.player

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Brush
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.localcinema.app.data.prefs.JumpButtonConfig
import com.localcinema.app.data.prefs.PlaylistMode
import com.localcinema.app.ui.theme.PlayerColors
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot

private enum class GestureMode { None, Undecided, Seek, Brightness, Volume }

private enum class PlayerPanel { None, Subtitle, Audio, Speed, More }

/** 长按多久开始临时加速 */
private const val LONG_PRESS_MS = 380L

/** 双击判定窗口 */
private const val DOUBLE_TAP_MS = 260L

@Composable
fun PlayerScreen(
    viewModel: PlayerViewModel,
    onBack: () -> Unit
) {
    val player by viewModel.player.collectAsStateWithLifecycle()
    val current by viewModel.currentVideo.collectAsStateWithLifecycle()
    val isPlaying by viewModel.isPlaying.collectAsStateWithLifecycle()
    val playWhenReady by viewModel.playWhenReady.collectAsStateWithLifecycle()
    val boardPenWidthDp by viewModel.boardPenWidthDp.collectAsStateWithLifecycle()
    val resumeHint by viewModel.resumeHint.collectAsStateWithLifecycle()
    val subtitleText by viewModel.subtitleText.collectAsStateWithLifecycle()
    val subtitlePrefs by viewModel.subtitlePrefs.collectAsStateWithLifecycle()
    val textTracks by viewModel.textTracks.collectAsStateWithLifecycle()
    val selectedTextIndex by viewModel.selectedTextIndex.collectAsStateWithLifecycle()
    val audioTracks by viewModel.audioTracks.collectAsStateWithLifecycle()
    val selectedAudioIndex by viewModel.selectedAudioIndex.collectAsStateWithLifecycle()
    val speedPercent by viewModel.speedPercent.collectAsStateWithLifecycle()
    val jumpLeft by viewModel.jumpLeft.collectAsStateWithLifecycle()
    val jumpRight by viewModel.jumpRight.collectAsStateWithLifecycle()
    val nextUp by viewModel.nextUp.collectAsStateWithLifecycle()
    val playlistMode by viewModel.playlistMode.collectAsStateWithLifecycle()
    val boosting by viewModel.boosting.collectAsStateWithLifecycle()
    val sleepRemaining by viewModel.sleepRemainingSec.collectAsStateWithLifecycle()
    val activeBoost by viewModel.activeBoostPercent.collectAsStateWithLifecycle()
    val jumpHintEnabled by viewModel.jumpHintEnabled.collectAsStateWithLifecycle()
    val manualSubtitle by viewModel.externalSubtitleManual.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val activity = context as? Activity

    val audioManager = remember {
        context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }
    val maxVolume = remember {
        audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    }

    var controlsVisible by remember { mutableStateOf(true) }
    var locked by remember { mutableStateOf(false) }
    var whiteboardVisible by remember { mutableStateOf(false) }
    var penColorArgb by remember { mutableLongStateOf(0xFFFFFFFFL) }
    var aspectMode by remember { mutableIntStateOf(AspectRatioFrameLayout.RESIZE_MODE_FIT) }
    var overlay by remember { mutableStateOf<String?>(null) }

    // 外部恢复播放（耳机/通知/自动续播）时自动退出画板，避免继续在播放画面上书写
    LaunchedEffect(playWhenReady) {
        if (playWhenReady) whiteboardVisible = false
    }

    // 控制器还没连上时画面是全黑的。给个 1.5 秒的缓冲再提示，避免一闪而过，
    // 也让「黑屏」变成一句可读懂的状态。
    var connecting by remember { mutableStateOf(false) }
    LaunchedEffect(player) {
        if (player != null) {
            connecting = false
            return@LaunchedEffect
        }
        delay(1_500)
        if (player == null) connecting = true
    }

    // 按钮 / 双击 / 手势触发的提示统一在这里自动消失，避免残留
    LaunchedEffect(overlay) {
        val currentText = overlay ?: return@LaunchedEffect
        delay(1_500)
        if (overlay == currentText) overlay = null
    }

    var panel by remember { mutableStateOf(PlayerPanel.None) }

    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }

    var sliderDragging by remember { mutableStateOf(false) }
    var sliderValue by remember { mutableFloatStateOf(0f) }
    var seekPreview by remember { mutableStateOf<Long?>(null) }

    val subtitlePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.loadExternalSubtitle(uri)
            Toast.makeText(context, "已挂载字幕，下次进自动加载", Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            if (!sliderDragging) {
                positionMs = viewModel.positionMs()
                durationMs = viewModel.durationMs()
            }
            delay(400)
        }
    }

    LaunchedEffect(controlsVisible, isPlaying, locked, panel) {
        // 锁定态也要按时收掉右侧的解锁按钮：锁定的意义就是屏幕上什么都不留。
        // 非锁定态沿用原规则——暂停时不自动隐藏，方便接着操作。
        val shouldHide = if (locked) {
            controlsVisible && panel == PlayerPanel.None
        } else {
            controlsVisible && isPlaying && panel == PlayerPanel.None
        }
        if (shouldHide) {
            delay(3_000)
            controlsVisible = false
        }
    }

    val gestureModifier = rememberVideoGestureModifier(
        locked = locked,
        viewModel = viewModel,
        durationProvider = { if (durationMs > 0) durationMs else viewModel.durationMs() },
        audioManager = audioManager,
        maxVolume = maxVolume,
        activity = activity,
        onTap = { controlsVisible = !controlsVisible },
        onDoubleTap = {
            // 双击暂停/播放，与单击切控件互不干扰：单击要等 260ms 的判定窗口，
            // 双击则在第二次抬手的瞬间直接执行，不会再触发单击。
            overlay = if (viewModel.togglePlay()) "播放" else "暂停"
        },
        onOverlay = { overlay = it },
        onSeekPreview = { seekPreview = it }
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    // ALWAYS 而不是 WHEN_PLAYING：起播失败/被抑制时如果连缓冲圈都没有，
                    // 用户看到的就是纯黑屏，分不清是在加载还是卡死了
                    setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)
                }
            },
            update = { view ->
                if (view.player !== player) view.player = player
                view.resizeMode = aspectMode
            },
            modifier = Modifier.fillMaxSize()
        )

        // ---------- 手势层：单击显隐、双击暂停/播放、长按加速、上下滑音量亮度、横滑进度 ----------
        // 画板打开时整层手势禁用，所有触摸交给画板消费
        if (!whiteboardVisible) {
            Box(modifier = Modifier.fillMaxSize().then(gestureModifier))
        }

        if (!locked && controlsVisible && !whiteboardVisible) {
            PlayerControls(
                title = current?.displayName ?: "",
                isPlaying = isPlaying,
                positionMs = seekPreview ?: if (sliderDragging) sliderValue.toLong() else positionMs,
                durationMs = durationMs,
                speedPercent = speedPercent,
                displayedSpeedPercent = if (boosting) activeBoost else speedPercent,
                boosting = boosting,
                sleepRemainingSec = sleepRemaining,
                onOpenSpeed = { panel = PlayerPanel.Speed },
                onBack = onBack,
                onTogglePlay = { viewModel.togglePlay() },
                onPrev = viewModel::playPrevious,
                onNext = { viewModel.playNext() },
                onSliderStart = {
                    sliderDragging = true
                    sliderValue = positionMs.toFloat()
                },
                onSliderChange = { value ->
                    sliderValue = value
                    positionMs = value.toLong()
                },
                onSliderFinish = {
                    viewModel.seekTo(sliderValue.toLong())
                    sliderDragging = false
                },
                onOpenSubtitle = { panel = PlayerPanel.Subtitle },
                onOpenAudio = { panel = PlayerPanel.Audio },
                onOpenMore = { panel = PlayerPanel.More }
            )
        }

        // ---------- 快退 / 快进悬浮按钮（按配置渲染） ----------
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val containerWidth = maxWidth
            val containerHeight = maxHeight

            // 锁定锁的是滑动误触，不锁这两个按钮：锁定后 controlsVisible 已被置 false，
            // 靠 `|| locked` 让快退/快进仍然显示可用（用户配了 enabled 才有）
            if (jumpLeft.enabled && (controlsVisible || jumpLeft.constantVisible || locked) && !whiteboardVisible) {
                ConfigJumpButton(
                    config = jumpLeft,
                    forward = false,
                    containerWidth = containerWidth,
                    containerHeight = containerHeight,
                    onTrigger = {
                        viewModel.seekBy(-jumpLeft.seconds * 1000L)
                        if (jumpHintEnabled) overlay = "快退 ${jumpLeft.seconds}s"
                    }
                )
            }
            if (jumpRight.enabled && (controlsVisible || jumpRight.constantVisible || locked) && !whiteboardVisible) {
                ConfigJumpButton(
                    config = jumpRight,
                    forward = true,
                    containerWidth = containerWidth,
                    containerHeight = containerHeight,
                    onTrigger = {
                        viewModel.seekBy(jumpRight.seconds * 1000L)
                        if (jumpHintEnabled) overlay = "快进 ${jumpRight.seconds}s"
                    }
                )
            }
        }

        // ---------- 字幕 ----------
        if (!whiteboardVisible && subtitlePrefs.enabled && subtitleText.isNotBlank()) {
            Text(
                text = subtitleText,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(
                        start = 24.dp,
                        end = 24.dp,
                        bottom = subtitlePrefs.bottomPaddingDp.dp
                    ),
                color = Color(subtitlePrefs.colorArgb),
                textAlign = TextAlign.Center,
                style = TextStyle(
                    fontSize = subtitlePrefs.fontSizeSp.sp,
                    lineHeight = (subtitlePrefs.fontSizeSp * 1.35f).sp,
                    shadow = Shadow(
                        color = Color(0xE6000000),
                        offset = Offset(0f, 2f),
                        blurRadius = 8f
                    )
                )
            )
        }

        // ---------- 长按加速提示 ----------
        if (!whiteboardVisible && boosting) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 56.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(PlayerColors.Scrim)
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text(text = "松开恢复原速", color = Color.White, fontSize = 10.5.sp)
            }
        }

        // ---------- 下一集倒计时 ----------
        if (!whiteboardVisible) nextUp?.let { state ->
            NextUpCard(
                state = state,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 18.dp, bottom = 76.dp),
                onCancel = viewModel::cancelCountdown,
                onPlayNow = viewModel::playNextNow
            )
        }

        // ---------- 右侧中部的锁定 / 解锁按钮 ----------
        // 只在控件可见时出现（进页面、点屏幕唤出），跟着控件一起 3 秒后收掉。
        // 全屏看片时右侧不该常年挂着一个按钮。
        if (controlsVisible && !whiteboardVisible) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 16.dp)
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(PlayerColors.PlayerPlayBg)
                    .clickable {
                        if (locked) {
                            locked = false
                            controlsVisible = true
                        } else {
                            locked = true
                            controlsVisible = false
                            overlay = "已锁定，滑动已禁用"
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (locked) Icons.Rounded.LockOpen else Icons.Rounded.Lock,
                    contentDescription = if (locked) "解锁" else "锁定",
                    tint = Color.White,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        // ---------- 锁定态的只读进度条 ----------
        // 锁定后工具条不出现，点一下屏幕只想瞄一眼播到哪了：给一条进度 + 两个时间，
        // 不可拖动（拖动属于被冻结的滑动手势），跟着 controlsVisible 一起 3 秒后收掉
        if (locked && controlsVisible && !whiteboardVisible) {
            val fraction = if (durationMs > 0) {
                (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
            } else 0f

            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 10.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(PlayerColors.Scrim)
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(text = formatMs(positionMs), color = Color.White, fontSize = 10.sp)
                    Text(text = formatMs(durationMs), color = Color.White, fontSize = 10.sp)
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                        .height(3.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(PlayerColors.PlayerPlayBg)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(fraction)
                            .height(3.dp)
                            .background(PlayerColors.Accent)
                    )
                }
            }
        }

        // ---------- 暂停时的画板入口（锁定时固定右上角，未锁定时让开顶部控制栏） ----------
        // 用 playWhenReady 排除缓冲状态：只有用户主动暂停时才出现
        if (!isPlaying && !playWhenReady && !whiteboardVisible) {
            val boardTopPadding = if (!locked && controlsVisible) 60.dp else 16.dp
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = boardTopPadding, end = 16.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(PlayerColors.PlayerPlayBg)
                    .clickable { whiteboardVisible = true }
                    .padding(horizontal = 14.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.Brush,
                    contentDescription = "打开画板",
                    tint = Color.White,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(text = "画板", color = Color.White, fontSize = 11.5.sp)
            }
        }

        if (!whiteboardVisible) overlay?.let { text ->
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .clip(RoundedCornerShape(11.dp))
                    .background(PlayerColors.Scrim)
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                Text(text = text, color = Color.White, fontSize = 12.sp)
            }
        }

        if (!whiteboardVisible) resumeHint?.let { hint ->
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 64.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(PlayerColors.Scrim)
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Text(text = hint, color = Color.White, fontSize = 11.5.sp)
            }
        }

        if (!whiteboardVisible && connecting) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .clip(RoundedCornerShape(11.dp))
                    .background(PlayerColors.Scrim)
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                Text(text = "正在连接播放器…", color = Color.White, fontSize = 12.sp)
            }
        }

        // ---------- 暂停画板：盖在暂停画面上方 ----------
        if (whiteboardVisible) {
            PlayerWhiteboard(
                penColorArgb = penColorArgb,
                penWidthDp = boardPenWidthDp.toFloat(),
                onColorChange = { penColorArgb = it },
                onExit = { whiteboardVisible = false }
            )
        }
    }

    // ---------- 面板 ----------
    when (panel) {
        PlayerPanel.Subtitle -> SubtitleSheet(
            prefs = subtitlePrefs,
            tracks = textTracks,
            selectedIndex = selectedTextIndex,
            manual = manualSubtitle,
            onDismiss = { panel = PlayerPanel.None },
            onToggleEnabled = viewModel::setSubtitleEnabled,
            onSelectTrack = viewModel::selectTextTrack,
            onPickExternal = {
                panel = PlayerPanel.None
                subtitlePicker.launch(arrayOf("*/*"))
            },
            onClearManual = viewModel::clearManualSubtitle,
            onFontSize = viewModel::setSubtitleFontSize,
            onColor = viewModel::setSubtitleColor,
            onDelay = viewModel::adjustSubtitleDelay
        )

        PlayerPanel.Audio -> AudioTrackSheet(
            tracks = audioTracks,
            selectedIndex = selectedAudioIndex,
            onDismiss = { panel = PlayerPanel.None },
            onSelect = viewModel::selectAudioTrack
        )

        PlayerPanel.Speed -> SpeedSheet(
            percent = speedPercent,
            onDismiss = { panel = PlayerPanel.None },
            onStep = viewModel::stepSpeed,
            onSet = viewModel::setSpeed
        )

        PlayerPanel.More -> MoreSheet(
            playlistMode = playlistMode,
            aspectMode = aspectMode,
            sleepRemainingSec = sleepRemaining,
            onDismiss = { panel = PlayerPanel.None },
            onSelectMode = viewModel::setPlaylistMode,
            onSelectAspect = { mode ->
                aspectMode = mode
                overlay = when (mode) {
                    AspectRatioFrameLayout.RESIZE_MODE_FIT -> "画面：适应屏幕"
                    AspectRatioFrameLayout.RESIZE_MODE_FILL -> "画面：铺满"
                    else -> "画面：裁剪"
                }
            },
            onSelectSleep = viewModel::setSleepTimer
        )

        PlayerPanel.None -> Unit
    }
}

/**
 * 播放页手势。
 *
 * 合并到一个 pointerInput 里手写状态机，是因为 Compose 的多个 pointerInput 会并行接收事件：
 * 「长按加速」「双击暂停」「上下滑调亮度/音量」「横滑拖进度」四条通道分开写会互相抢事件，
 * 表现为调音量时顺带触发双击、长按加速时找不到停下的时机。
 *
 * 双击不再分左右半屏（那是快退/快进的玩法），统一按「暂停/播放」，
 * 快退快进留给工具条上的跳转按钮与悬浮按钮，两者都能单独配秒数。
 */
@Composable
private fun rememberVideoGestureModifier(
    locked: Boolean,
    viewModel: PlayerViewModel,
    durationProvider: () -> Long,
    audioManager: AudioManager,
    maxVolume: Int,
    activity: Activity?,
    onTap: () -> Unit,
    onDoubleTap: () -> Unit,
    onOverlay: (String?) -> Unit,
    onSeekPreview: (Long?) -> Unit
): Modifier {
    val scope = rememberCoroutineScope()
    var lastTapTime by remember { mutableLongStateOf(0L) }
    var pendingTap by remember { mutableStateOf<Job?>(null) }

    return Modifier.pointerInput(locked) {
        val slop = viewConfiguration.touchSlop

        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val startX = down.position.x
            val startY = down.position.y
            val downTime = down.uptimeMillis

            val basePosition = viewModel.positionMs()
            val baseVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            val rawBrightness = activity?.window?.attributes?.screenBrightness ?: -1f
            val baseBrightness = if (rawBrightness < 0f) 0.5f else rawBrightness

            var mode = GestureMode.Undecided
            var moved = false
            var boosting = false
            var preview: Long? = null

            val boostJob = scope.launch {
                delay(LONG_PRESS_MS)
                // 锁定态也保留长按加速：锁的只是滑动误触，长按是主动行为
                if (!moved) {
                    boosting = true
                    viewModel.beginTemporarySpeedUp()
                }
            }

            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (change.changedToUpIgnoreConsumed()) break

                val dx = change.position.x - startX
                val dy = change.position.y - startY
                if (!moved && hypot(dx, dy) > slop) {
                    moved = true
                    boostJob.cancel()
                }
                if (!moved || boosting) continue

                if (mode == GestureMode.Undecided) {
                    // 锁定态只冻结「滑动类」手势（进度、音量、亮度）。
                    // 这里不能提前 return：点击/双击要在抬手时判定，提前退出就把双击暂停一起废了。
                    // 保持 Undecided 一路 continue 到抬手，由下面的分支处理。
                    if (locked) continue
                    mode = when {
                        abs(dx) > abs(dy) -> GestureMode.Seek
                        startX < size.width / 2f -> GestureMode.Brightness
                        else -> GestureMode.Volume
                    }
                }

                when (mode) {
                    GestureMode.Seek -> {
                        val total = durationProvider().coerceAtLeast(1L)
                        val delta = (dx / size.width.toFloat() * total * 1.5f).toLong()
                        val target = (basePosition + delta).coerceIn(0L, total)
                        preview = target
                        onSeekPreview(target)
                        onOverlay("跳到 ${formatMs(target)}")
                    }

                    GestureMode.Brightness -> {
                        val heightPx = size.height.toFloat().coerceAtLeast(1f)
                        val target = (baseBrightness - dy / heightPx * 1.4f).coerceIn(0.01f, 1f)
                        activity?.window?.let { window ->
                            val attrs = window.attributes
                            attrs.screenBrightness = target
                            window.attributes = attrs
                        }
                        onOverlay("亮度 ${(target * 100).toInt()}%")
                    }

                    GestureMode.Volume -> {
                        val heightPx = size.height.toFloat().coerceAtLeast(1f)
                        val delta = (-dy / heightPx * maxVolume * 1.4f).toInt()
                        val target = (baseVolume + delta).coerceIn(0, maxVolume)
                        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
                        onOverlay("音量 ${target * 100 / maxVolume}%")
                    }

                    else -> Unit
                }
            }

            boostJob.cancel()

            if (boosting) {
                viewModel.endTemporarySpeedUp()
                return@awaitEachGesture
            }

            when (mode) {
                GestureMode.Seek -> {
                    preview?.let { viewModel.seekTo(it) }
                    onSeekPreview(null)
                    onOverlay(null)
                }

                GestureMode.Brightness, GestureMode.Volume -> onOverlay(null)

                else -> if (!moved && !down.isConsumed) {
                    // 没有明显位移：判定为单击或双击。
                    // 两个守卫缺一不可：
                    // - moved：锁定态下滑动时 mode 停在 Undecided，不排除就会把「划一下」当成点击
                    // - down.isConsumed：锁定/解锁按钮和工具条都画在这一层之上，点它们时 down 已被
                    //   它们消费，但手势层用的是 requireUnconsumed=false 照样收得到，不排除就会在
                    //   260ms 后再补一次 onTap，把刚设好的 controlsVisible 又翻回去
                    if (downTime - lastTapTime < DOUBLE_TAP_MS) {
                        pendingTap?.cancel()
                        lastTapTime = 0L
                        onDoubleTap()
                    } else {
                        lastTapTime = downTime
                        pendingTap = scope.launch {
                            delay(DOUBLE_TAP_MS)
                            onTap()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NextUpCard(
    state: NextUpState,
    modifier: Modifier = Modifier,
    onCancel: () -> Unit,
    onPlayNow: () -> Unit
) {
    Column(
        modifier = modifier
            .width(196.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(PlayerColors.SurfaceElevated)
            .padding(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "${state.secondsLeft}",
                fontSize = 15.sp,
                color = PlayerColors.Accent,
                modifier = Modifier.width(20.dp)
            )
            Text(
                text = "秒后播放下一集",
                fontSize = 10.5.sp,
                color = PlayerColors.TextSecondary
            )
        }
        Text(
            text = state.title,
            fontSize = 11.5.sp,
            color = PlayerColors.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp)
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(28.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(PlayerColors.ChipBg)
                    .clickable(onClick = onCancel),
                contentAlignment = Alignment.Center
            ) {
                Text(text = "取消", fontSize = 10.5.sp, color = PlayerColors.TextSecondary)
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(28.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(PlayerColors.Accent)
                    .clickable(onClick = onPlayNow),
                contentAlignment = Alignment.Center
            ) {
                Text(text = "立即播放", fontSize = 10.5.sp, color = Color.White)
            }
        }
    }
}

@Composable
private fun PlayerControls(
    title: String,
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    speedPercent: Int,
    displayedSpeedPercent: Int,
    boosting: Boolean,
    sleepRemainingSec: Int?,
    onOpenSpeed: () -> Unit,
    onBack: () -> Unit,
    onTogglePlay: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onSliderStart: () -> Unit,
    onSliderChange: (Float) -> Unit,
    onSliderFinish: () -> Unit,
    onOpenSubtitle: () -> Unit,
    onOpenAudio: () -> Unit,
    onOpenMore: () -> Unit
) {
    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to PlayerColors.PlayerScrimTop,
                        0.28f to Color.Transparent,
                        0.72f to Color.Transparent,
                        1f to PlayerColors.PlayerScrimBottom
                    )
                )
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .padding(start = 14.dp, end = 14.dp, top = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButtonFlat(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "返回",
                    tint = Color.White,
                    modifier = Modifier.size(18.dp)
                )
            }
            Text(
                text = title,
                color = Color.White,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 10.dp)
            )

            // 定时关闭剩余时间
            sleepRemainingSec?.let { seconds ->
                Row(
                    modifier = Modifier.padding(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Bedtime,
                        contentDescription = "定时关闭",
                        tint = PlayerColors.RateBadge,
                        modifier = Modifier.size(12.dp)
                    )
                    Spacer(Modifier.width(3.dp))
                    Text(
                        text = formatRemaining(seconds),
                        color = PlayerColors.RateBadge,
                        fontSize = 9.5.sp
                    )
                }
            }

            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(5.dp))
                    .background(PlayerColors.RateBadge)
                    .clickable(onClick = onOpenSpeed)
                    .padding(horizontal = 7.dp, vertical = 3.dp)
            ) {
                Text(
                    text = formatSpeed(displayedSpeedPercent),
                    color = PlayerColors.RateBadgeInk,
                    fontSize = 10.sp
                )
            }
            Spacer(Modifier.width(8.dp))
            IconButtonFlat(onClick = onOpenMore) {
                Icon(
                    imageVector = Icons.Rounded.MoreVert,
                    contentDescription = "更多",
                    tint = Color.White,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .size(54.dp)
                .clip(CircleShape)
                .background(PlayerColors.PlayerPlayBg)
                .clickable(onClick = onTogglePlay),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                contentDescription = if (isPlaying) "暂停" else "播放",
                tint = Color.White,
                modifier = Modifier.size(24.dp)
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
        ) {
            Slider(
                value = positionMs.toFloat(),
                onValueChange = { value ->
                    onSliderStart()
                    onSliderChange(value)
                },
                onValueChangeFinished = onSliderFinish,
                valueRange = 0f..(if (durationMs > 0) durationMs.toFloat() else 1f),
                colors = SliderDefaults.colors(
                    thumbColor = Color.White,
                    activeTrackColor = PlayerColors.Accent,
                    inactiveTrackColor = PlayerColors.PlayerTrackInactive
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(22.dp)
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(text = formatMs(positionMs), color = PlayerColors.PlayerTimeText, fontSize = 10.sp)
                Text(text = formatMs(durationMs), color = PlayerColors.PlayerTimeText, fontSize = 10.sp)
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                ToolItem(icon = Icons.Rounded.SkipPrevious, label = "上一集", onClick = onPrev)
                ToolItem(icon = Icons.Rounded.SkipNext, label = "下一集", onClick = onNext)
                ToolItem(
                    icon = Icons.Rounded.Speed,
                    label = formatSpeed(speedPercent),
                    onClick = onOpenSpeed
                )
                ToolItem(icon = Icons.Rounded.Subtitles, label = "字幕", onClick = onOpenSubtitle)
                ToolItem(icon = Icons.Rounded.Audiotrack, label = "音轨", onClick = onOpenAudio)
            }
        }
    }
}

private fun formatRemaining(seconds: Int): String {
    val m = seconds / 60
    return if (m >= 1) "${m}分" else "${seconds}秒"
}

@Composable
private fun IconButtonFlat(onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

/**
 * 按用户配置渲染的悬浮按钮。
 * 位置用屏幕比例换算，换设备不会跑出屏幕；透明度作用于整体（含描边）。
 */
@Composable
private fun ConfigJumpButton(
    config: JumpButtonConfig,
    forward: Boolean,
    containerWidth: Dp,
    containerHeight: Dp,
    onTrigger: () -> Unit
) {
    val size = config.sizeDp.dp
    val scope = rememberCoroutineScope()

    val x = containerWidth * config.xRatio - size / 2
    val y = containerHeight * config.yRatio - size / 2

    Box(
        modifier = Modifier
            .offset(x = x, y = y)
            .size(size)
            .graphicsLayer(alpha = config.opacity)
            .clip(CircleShape)
            .background(PlayerColors.PlayerJumpBg)
            .border(1.dp, Color(0x47FFFFFF), CircleShape)
            .pointerInput(config) {
                detectTapGestures(
                    onPress = {
                        var repeated = false
                        val job = scope.launch {
                            if (config.longPressRepeat) {
                                delay(300)
                                repeated = true
                                while (isActive) {
                                    onTrigger()
                                    delay(300)
                                }
                            }
                        }
                        tryAwaitRelease()
                        job.cancel()
                        if (!repeated) onTrigger()
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = if (forward) "»" else "«",
                color = Color.White,
                fontSize = (config.sizeDp * 0.26f).sp,
                lineHeight = (config.sizeDp * 0.26f).sp
            )
            Text(
                text = config.seconds.toString(),
                color = Color.White,
                fontSize = (config.sizeDp * 0.22f).sp
            )
        }
    }
}

@Composable
private fun ToolItem(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = PlayerColors.PlayerToolTint,
            modifier = Modifier.size(15.dp)
        )
        Spacer(Modifier.height(3.dp))
        Text(text = label, color = PlayerColors.PlayerToolTint, fontSize = 8.5.sp)
    }
}
