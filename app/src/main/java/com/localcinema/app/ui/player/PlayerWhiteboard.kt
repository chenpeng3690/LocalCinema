package com.localcinema.app.ui.player

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localcinema.app.ui.theme.PlayerColors

/** 画板里的一笔：屏幕上按下的点序列 + 颜色 + 粗细（dp） */
private data class DrawStroke(
    val points: List<Offset>,
    val colorArgb: Long,
    val widthDp: Float
)

/** 可选的笔色：白、黄、红、绿、蓝 */
private val PEN_COLORS = listOf(
    0xFFFFFFFFL,
    0xFFFFE082L,
    0xFFFF6B6BL,
    0xFF69DB7CL,
    0xFF74C0FCL
)

/**
 * 暂停画板。
 *
 * 在播放页暂停时（锁定或未锁定均可）从右上角「画板」进入：
 *  - 底部仍是暂停的 PlayerView，整屏盖一层轻微压暗的遮罩，画面仍看得清；
 *  - 中间透明 Canvas 手写，只保留颜色选择、撤销、清空、退出；
 *  - 粗细不在这里调，来自设置里的「画板 → 画笔粗细」，这里只显示当前值。
 * 退出画板时笔画不保留（每次进入都是干净的一块）。
 */
@Composable
fun PlayerWhiteboard(
    penColorArgb: Long,
    penWidthDp: Float,
    onColorChange: (Long) -> Unit,
    onExit: () -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler(onBack = onExit)

    val strokes = remember { mutableStateListOf<DrawStroke>() }
    var currentStroke by remember { mutableStateOf<DrawStroke?>(null) }
    val hasStrokes = strokes.isNotEmpty()

    // 轻微压暗而不模糊：视频画面大半仍能看清，白/彩色笔迹有足够对比度
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0x4D000000))
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // ---------- 顶栏：退出 / 标题 / 撤销 / 清空 ----------
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(PlayerColors.Scrim)
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Row(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .clip(RoundedCornerShape(9.dp))
                        .clickable(onClick = onExit)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "退出画板",
                        tint = Color.White,
                        modifier = Modifier.size(17.dp)
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(text = "退出", color = Color.White, fontSize = 11.5.sp)
                }

                Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(text = "画板", color = Color.White, fontSize = 12.5.sp)
                    Spacer(Modifier.size(1.dp))
                    Text(
                        text = "背景为当前暂停画面 · 可直接书写计算",
                        color = PlayerColors.PlayerToolTint,
                        fontSize = 9.sp
                    )
                }

                Row(
                    modifier = Modifier.align(Alignment.CenterEnd),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ToolbarAction(
                        icon = Icons.AutoMirrored.Rounded.Undo,
                        label = "撤销",
                        enabled = hasStrokes,
                        onClick = {
                            if (strokes.isNotEmpty()) {
                                strokes.removeAt(strokes.lastIndex)
                                currentStroke = null
                            }
                        }
                    )
                    Spacer(Modifier.width(4.dp))
                    ToolbarAction(
                        icon = Icons.Rounded.Delete,
                        label = "清空",
                        enabled = hasStrokes,
                        onClick = {
                            strokes.clear()
                            currentStroke = null
                        }
                    )
                }
            }

            // ---------- 手写区：透明 Canvas，所有触摸都在这里消费 ----------
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .pointerInput(penColorArgb, penWidthDp) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            down.consume()
                            val pointerId = down.id
                            val points = ArrayList<Offset>()
                            points += down.position
                            currentStroke = DrawStroke(points.toList(), penColorArgb, penWidthDp)

                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                                val position = change.position
                                if (change.changedToUpIgnoreConsumed() || !change.pressed) {
                                    points += position
                                    change.consume()
                                    break
                                }
                                // 过滤过密的采样点，笔迹已经足够顺滑
                                if ((position - points.last()).getDistance() >= 1.5f) {
                                    points += position
                                    currentStroke = DrawStroke(points.toList(), penColorArgb, penWidthDp)
                                }
                                change.consume()
                            }

                            if (points.isNotEmpty()) {
                                strokes.add(DrawStroke(points.toList(), penColorArgb, penWidthDp))
                            }
                            currentStroke = null
                        }
                    }
            ) {
                strokes.forEach { drawStroke(it) }
                currentStroke?.let { drawStroke(it) }
            }

            // ---------- 底栏：颜色 + 当前粗细提示 ----------
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(PlayerColors.Scrim)
                    .padding(horizontal = 18.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(text = "笔色", color = PlayerColors.PlayerToolTint, fontSize = 11.sp)
                Spacer(Modifier.width(12.dp))
                PEN_COLORS.forEach { argb ->
                    val selected = argb == penColorArgb
                    Box(
                        modifier = Modifier
                            .padding(end = 10.dp)
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(if (selected) Color(0x33FFFFFF) else Color.Transparent)
                            .border(
                                width = if (selected) 2.dp else 1.dp,
                                color = if (selected) Color.White else Color(0x55FFFFFF),
                                shape = CircleShape
                            )
                            .clickable { onColorChange(argb) }
                            .padding(5.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(CircleShape)
                                .background(Color(argb))
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                Text(
                    text = "粗细 ${penWidthDp.toInt()}dp · 在设置里调整",
                    color = PlayerColors.PlayerToolTint,
                    fontSize = 10.5.sp
                )
            }
        }
    }
}

@Composable
private fun ToolbarAction(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val contentColor = if (enabled) Color.White else Color(0x66FFFFFF)
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(9.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = contentColor,
            modifier = Modifier.size(16.dp)
        )
        Spacer(Modifier.width(5.dp))
        Text(text = label, color = contentColor, fontSize = 11.5.sp)
    }
}

/** 用中点二次曲线把采样点连成顺滑笔迹，单点（轻点）画成圆点 */
private fun DrawScope.drawStroke(stroke: DrawStroke) {
    if (stroke.points.isEmpty()) return
    val color = Color(stroke.colorArgb)
    val widthPx = stroke.widthDp.dp.toPx()
    val first = stroke.points.first()

    if (stroke.points.size == 1 ||
        (stroke.points.size == 2 && (stroke.points[0] - stroke.points[1]).getDistance() < 2f)
    ) {
        drawCircle(color = color, radius = widthPx / 2f, center = first)
        return
    }

    val path = Path().apply {
        moveTo(first.x, first.y)
        for (i in 1 until stroke.points.size) {
            val prev = stroke.points[i - 1]
            val curr = stroke.points[i]
            val mid = Offset((prev.x + curr.x) / 2f, (prev.y + curr.y) / 2f)
            if (i == 1) {
                lineTo(mid.x, mid.y)
            } else {
                quadraticTo(prev.x, prev.y, mid.x, mid.y)
            }
        }
        val last = stroke.points.last()
        lineTo(last.x, last.y)
    }
    drawPath(
        path = path,
        color = color,
        style = Stroke(width = widthPx, cap = StrokeCap.Round, join = StrokeJoin.Round)
    )
}