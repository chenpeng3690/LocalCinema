# 本地影院 LocalCinema

Android 本地视频播放器。纯离线、无网络权限、数据只存在本机。

- 包名：`com.localcinema.app`
- 技术栈：Kotlin 2.0.20 · Jetpack Compose · Hilt · Room · DataStore · Media3
- 安装包：**release 3.3MB**（R8 压缩后），debug 约 22MB
- 最低版本：Android 7.0（minSdk 24），targetSdk 34
- 当前版本：1.2.0（versionCode 15）

---

## 一、怎么跑起来

### 方式 A：覆盖到 Android Studio 新建的项目（推荐）

1. AS → **New Project** → **Empty Activity**（Compose 模板）
2. Name `LocalCinema`，Package `com.localcinema.app`，Minimum SDK `API 24`
3. 等 Gradle Sync 完成（这一步会生成 `gradle-wrapper.jar`、`gradlew`、`local.properties`）
4. 用本仓库的这些文件**覆盖**过去：

```
app/build.gradle.kts
app/src/main/AndroidManifest.xml
app/src/main/java/...        （整个 java 目录）
app/src/main/res/            （values / drawable / mipmap）
build.gradle.kts
settings.gradle.kts
gradle.properties
app/proguard-rules.pro
```

**不要覆盖** `local.properties`、`gradlew`、`gradlew.bat`、`gradle/wrapper/` —— 这些和你的机器绑定。

5. 再 Sync → Run。

### 方式 B：直接打开仓库目录

仓库不含 `gradle-wrapper.jar`（二进制文件未提交）。若报 `Could not find or load main class org.gradle.wrapper.GradleWrapperMain`，在本机执行一次：

```powershell
gradle wrapper --gradle-version 8.9
```

### 构建配置

| 项 | 值 | 说明 |
|---|---|---|
| `release.isMinifyEnabled` | `true` | R8 代码压缩，移除未引用的类 |
| `release.isShrinkResources` | `true` | 移除未引用的资源 |
| `release.signingConfig` | **debug keystore** | 方便直接安装试用，正式发布必须换正式签名 |
| `debug.isMinifyEnabled` | `false` | 开发期保留可读堆栈与断点 |
| `lint.checkReleaseBuilds` | `false` | lint 与 R8 并发会超容器内存 |

**体积构成**（release）：

| 项 | 压缩前 | 说明 |
|---|---|---|
| `classes.dex`（单 dex） | 4.5MB | 从 7 个 dex 合并，依赖 R8 删掉未用类 |
| 资源 | 约 300KB | shrinkResources 后 |
| **总计** | **3.3MB** | 对比 debug 的 22MB |

`material-icons-extended` 单独就有 14.3MB（5000+ 图标），实际只用了三十来个。R8 会按引用裁剪，所以不需要手工换成 `material-icons-core`。

### 环境要求

| 项 | 版本 |
|---|---|
| Android Studio | Ladybug (2024.2)+ |
| JDK | 17（用 AS 自带 JBR） |
| Gradle | 8.9 |
| AGP / Kotlin | 8.5.2 / 2.0.20 |

---

## 二、已完成的功能

### 媒体库
- **目录建专辑**：SAF 选文件夹 → 递归扫描 → 自动建专辑
- **扫描性能**：`DocumentsContract` 批量查询（一次拿整个目录），不是逐文件查
- **增量同步**：以 `(uri, size, mtime)` 判断增删改；未扫到的旧记录标 `missing` 而非删除
- **自然排序**：`第2集` 排在 `第10集` 前，不是字典序
- **排序切换**：名称 / 最近加入 / 修改时间 / 时长，按专辑独立记忆
- **缩略图**：取第 120 秒的帧（跳过片头黑屏），失败回退 1/3 处、再回退首帧，落盘缓存
- **专辑封面**：默认自动抽帧；Hero 卡右上角可自选图片（复制进私有目录，不受 SAF 授权失效影响）
- **专辑管理**：长按卡片 → 重新扫描 / 重命名 / 删除（只删记录，不动视频文件）
- **失效文件**：扫描发现文件已不在时标 `missing`，专辑页顶部提示，可一键清理记录
- **单集操作**：长按列表项 → 播放 / 标记已看完 / 清除观看进度 / 从专辑移除
- **批量操作**：顶栏「☑」进多选 → 勾选多项 → 标记已看 / 清进度 / 移除记录；支持全选（只作用于当前搜索结果）

### 首页「继续观看」
- 冷启动后**一次点击回到上次的剧**，不用先进专辑再翻集
- 数据来自 `playback_state` join `videos`，只看未看完、有进度、文件还在的记录
- **同一专辑只留最近 1 条**：横滑里最多 6 部不同的剧，而不是同一部剧占满整条
- 卡片显示缩略图、进度条、「已看 12:30 / 45:20 · 专辑名」
- 长按可「继续播放 / 打开所在专辑 / 从继续观看移除」
- 首页统计改为「N 个专辑 · M 个视频 · K 个未看完」

### 最近播放 Tab
- 全部播放记录（含已看完），按「今天 / 昨天 / 本周 / 更早」分组
- 每项显示缩略图、进度、专辑名、相对时间（刚刚 / 12 分钟前 / 昨天 / 3 天前）
- 与首页「继续观看」的分工：这里是完整历史，那里是未看完的快捷入口
- 顶部「清空」二次确认，只清进度，不动视频与专辑

### 搜索
- **全局搜索**：首页搜索框实时匹配专辑名与视频名，结果分组，点视频直接起播
- **专辑内搜索**：详情页顶栏搜索图标，只过滤当前专辑

### 播放
- **内核**：ExoPlayer（Media3），运行在 `PlaybackService` 里，与界面解耦
- **进度记忆**：每视频独立记录，5 秒心跳 + 暂停 + 退后台 + 播完四个时机落库
- **续播规则**：从上次位置 **-5 秒** 开始；距结尾不足 10 秒视为看完，从头播
- **播放模式**：顺序 / 单集循环 / 随机 / 播完停止，四态在「更多」面板切换
- **上下集切换**：工具条「上一集 / 下一集」在本专辑内切换，到边界时顶部提示「已经是第一集 / 最后一集」
- **下一集倒计时**：播完弹「N 秒后播放下一集」，可取消或立即播放；可在设置里关掉改成直接跳
- **手势**：左半屏上下滑调亮度、右半屏上下滑调音量、水平滑拖进度、双击暂停/播放
- **长按加速**：按住画面临时切到 1.5x / 2.0x / 3.0x（可关），松开还原，不改用户设置的倍速
- **睡眠定时**：15 / 30 / 60 / 90 分钟，到点暂停播放，顶栏显示剩余时间
- **锁屏**：一键锁定，控件全隐、手势失效，只留解锁按钮
- **暂停画板**：播放页暂停时右上角出现「画板」入口（未锁定时位于顶部控制栏下方，锁定时固定右上角）；点进后背景就是当前暂停画面并略微压暗，可在画面上直接手写计算
  - 画板顶/底栏为紧凑单行（约 32dp），尽量少遮挡画面；底栏切换笔色（白 / 黄 / 红 / 绿 / 蓝 / 黑），顶栏支持撤销、清空、退出；清空后可用撤销找回，退出时清空本次笔迹
  - 画笔粗细在设置 → 画板里用滑块调整（1–24dp），并带实时粗细预览；画板内只提示当前粗细
  - 只有暂停时才出现入口（缓冲中不出现）；开始播放或恢复播放会自动退出画板
- **画面比例**：适应 / 铺满 / 裁剪
- **倍速 0.5x–5.0x**：内部用百分数整数存储，`±` 每次 0.1x，长按连续步进，9 档快捷位，变速不变调，速度持久化

### 外观
- **深色 / 浅色 / 跟随系统**三态，即时生效，系统栏图标明暗跟着切
- 播放页与封面覆盖层**不参与主题**：它们叠在视频/封面上，底色不可预测，固定深色遮罩 + 白字

### 字幕
- **外挂自动配对**：扫描时把同目录同名 `srt / ass / ssa / vtt / sub / smi` 与视频绑定
- **手动挂载 + 记忆**：手动选的字幕会被记住，下次进来自动加载，可一键恢复自动匹配
- **自解析渲染**：自己解析字幕文件后按播放位置筛选，因此支持 **±60 秒延迟微调**
- **样式持久化**：字号 10–30、四色、底部位置、延迟，退出重进仍然生效
- **内嵌轨**：列出文件自带字幕轨，可切换可关闭
- **编码兼容**：BOM 检测 + UTF-8/GBK 自动回退

### 悬浮按钮（核心差异化）
- 左右**完全独立**：启用、秒数 1–120、直径 36–96dp、透明度 10–100%、位置、常驻、长按连续
- 位置按**屏幕比例**存储，换设备不会跑出屏幕
- **常驻显示**：开启后控件自动隐藏时按钮仍保留；锁定态一律隐藏
- 设置页带实时预览 + 九宫格预设 + 水平/垂直滑块
- 设置根列表每行显示「秒数 · 是否常驻」，点进二级页调整；启用开关只在二级页（避免两处开关重复）
- **显示跳转提示**：快退/快进后在屏幕中央弹出的秒数提示可关闭，关闭后不再遮挡画面

### 上次状态恢复
- 进入专辑记录 `lastAlbumId`，开始播放记录 `lastVideoId`
- 冷启动按开关直达上次专辑（专辑已删则回退首页）
- 专辑列表用浅橙底 + 1.5dp 橙边 + 「上次播放」角标标记上次那集，并自动滚动到该位置
- 可选「自动续播上次视频」：进入专辑直接起播

### 后台与通知
- `MediaSessionService` 承载播放器，退后台/锁屏继续播放
- 通知栏自动生成播放控制与进度，锁屏可控
- 设置项「后台播放」控制退到后台是否暂停

### 备份与恢复（换机迁移）
- 入口：设置 → 数据 → 备份与恢复
- **备份到文件**：导出一个 `.zip`，包含全部设置、专辑（名称、排序、递归、封面、存储相对路径）、专辑封面图片、**播放进度与最近播放记录**
- **从备份恢复**：恢复前先展示备份时间、专辑数、封面数、播放进度条数与专辑名；确认后覆盖设置、合并专辑并还原封面（同机恢复保留已有目录授权）
- **换机重新关联**：恢复后的专辑先显示「待关联」，在备份页选择一次视频所在的上级目录（如 `Movies`），
  应用按备份中记录的相对路径逐级查找同名子目录、重新授权并自动扫描，相同相对目录即可识别出视频
- **播放进度迁移**：视频主键是 `sha1(uri + size + mtime)`，换机或换目录后 id 会变，不能直接按 id 恢复。
  备份会记录每条进度所属专辑、视频存储相对路径、文件名、大小与时长；恢复时先暂存到 `filesDir/pending_progress.json`，
  同机已有视频立即匹配，换机则在重新扫描 / 重新关联目录后按「同专辑 + 相对路径优先，其次文件名 + 大小」自动写回，
  并把「上次播放的视频」映射到新 id；本机已有更新进度时不会覆盖
- 单个专辑目录搬家时：首页长按专辑 → **重新关联目录**，直接选中新文件夹即可
- 不包含视频文件本身；相对路径依赖外部存储的 `卷:相对路径` documentId（如 `primary:Movies/权力的游戏`）
- 备份格式升级到 format 2（新增 `progress` 数组与画板粗细设置），仍兼容读取 1.1.0 的 format 1 旧备份
- 专辑封面（自动抽帧与用户自选）都会打包进备份；恢复后重新扫描不会覆盖恢复出来的封面
- 恢复后如果手动用「＋」重新添加同一相对路径的目录，会自动复用原来的待关联专辑（保留封面、名称与排序），不会产生重复专辑
- 数据库升级到 v4：`albums` 新增 `docId`、`relativePath` 字段，旧版本数据启动时自动迁移（播放进度备份未改表结构）

---

## 三、待办与暂缓

| 项 | 状态 | 说明 |
|---|---|---|
| **VLC / libVLC 兜底内核** | **暂缓** | 见下方说明 |
| 画中画（PiP） | **不需要** | 明确不做 |
| 截图 | **不需要** | 明确不做 |

### 关于 VLC（暂缓原因）

VLC 的解码核心 libVLC 可以播 ExoPlayer 解不了的东西：**RMVB/RealVideo、部分 WMV/AVI、DTS 音轨、ASS 特效字幕**。

暂缓的原因：当前片源以 MP4/MKV 为主，用不上；而代价不小 ——
- 体积：全 ABI 约 100MB+，做 ABI 分包后 APK 仍会从十几 MB 涨到 **40MB 左右**
- 许可证：LGPL 2.1，商用需动态链接并在「关于」页列明
- 复杂度：双内核要同步播放位置、切换时不能黑屏，约 300–400 行

**什么时候该加**：手上出现 RMVB 老剧、WMV 录屏、或带 DTS 音轨的蓝光压制片，ExoPlayer 黑屏/无声时。届时按「ExoPlayer 主 + libVLC 兜底，解码异常自动切换」实现。

---

## 四、架构与目录

```
app/src/main/java/com/localcinema/app/
├── LocalCinemaApp.kt            @HiltAndroidApp
├── MainActivity.kt              单 Activity + 边到边
├── playback/
│   ├── PlaybackService.kt       MediaSessionService，持有 ExoPlayer
│   └── PlayerConnection.kt      MediaController 异步连接
├── data/
│   ├── db/                      Room v4：albums / videos / playback_state
│   ├── prefs/                   DataStore：设置、按钮配置、播放模式、字幕样式
│   ├── scanner/                 SAF 扫描、目录相对路径解析、自然排序、格式判定
│   ├── subtitle/                SRT/VTT/ASS 解析 + 编码探测
│   ├── thumb/                   抽帧与磁盘缓存
│   ├── backup/                  备份导出 / 预览 / 恢复（zip + backup.json）、待匹配播放进度暂存
│   └── repo/                    LibraryRepository / PlaybackRepository
├── ui/
│   ├── nav/AppRoot.kt           四 Tab + 路由 + 冷启动直达
│   ├── home/                    首页：搜索、继续观看、专辑网格、扫描进度
│   ├── recent/                  最近播放：历史记录与时间分组
│   ├── album/                   专辑详情：Hero、排序、搜索、失效提示、单集菜单
│   ├── player/                  播放页、ViewModel、面板（倍速/字幕/音轨/更多）、暂停画板
│   ├── settings/                设置根页、按钮配置页、备份与恢复页
│   ├── common/                  自绘开关、占位页
│   └── theme/                   Color / Type / Dimens / Theme（token）
└── util/VideoId.kt              sha1(uri+size+mtime)
```

**数据流**：`PlaybackService`（持有 player）→ `MediaController` → `PlayerViewModel` → Compose UI。界面销毁不影响播放。

**设计约束**：全工程禁止硬编码色值，除 `ui/theme/Color.kt` 外不应出现 `Color(0xFF...)`。尺寸走 `Dimens`，字号走 `PlayerType`。

---

## 五、播放性能调优

### 已生效的配置（`PlaybackService`）

| 项 | 值 | 作用 |
|---|---|---|
| `SeekParameters` | 前后各 **2 秒**容差 | 精确 seek 要从关键帧解到目标帧（实测 200~700ms），放宽后直接落到附近关键帧，解一帧即出画面 |
| `maxBufferMs` | 50 秒 | 与默认一致，够覆盖 30 秒快进 |
| `backBuffer` | **30 秒**（默认 0） | 保住已播数据，快退不必重新读盘 |
| `targetBufferBytes` | 96MB | 按字节封顶：1080p 可缓冲上百秒，4K 自动压缩，避免后台被杀 |

内存代价约 +20~100MB（随码率），耗电不升反降（seek 时少解 100+ 帧）。

**一个坑**：`SeekParameters` 的容差单位是**微秒**，写 `2000` 只是 2 毫秒，等于没改；要写 `2_000_000`。

### 诊断

## 六、播放性能回归验证

调优后（容差 5 秒 + 20 秒前向缓冲 + 30 秒回退缓冲）实测：

| 场景 | 调优前 | 调优后 |
|---|---|---|
| 快进 30 秒（中位） | 357ms | **94ms** |
| 快进 30 秒（最慢） | 662ms | **160ms** |
| 跨 20 分钟跳转 | 291~755ms | **106~180ms** |
| 快退 10 秒 | 445~650ms | 231ms |

快退仍偏慢的原因：`backBuffer` 让目标点落在缓冲内，而缓冲内移动读取位置不经过 `SeekParameters`，只能从最近关键帧解码。

## 七、踩过的坑（改代码前先看这里）

**1. `@Insert(REPLACE)` + 外键 CASCADE = 更新即删除子记录**

SQLite 的 REPLACE 是 `DELETE + INSERT`，DELETE 会触发 `ON DELETE CASCADE`。
- 更新专辑封面（`albumDao.upsert`）→ 删 albums 行 → **videos 全部级联删除 → 列表清空**
- 重扫视频（`videoDao.upsertAll`）→ 删 videos 行 → **playback_state 级联删除 → 进度全丢**

已全部改为 `@Upsert`（冲突走 UPDATE，不产生 DELETE）。新增需要"存在则更新"的表时务必注意。

**2. Media3 的 `Cue` 没有起止时间**

`Cue` 只描述"此刻显示什么"，时间信息在 `CueGroup.presentationTimeUs` 上，且只是一个时间点。
所以**用 ExoPlayer 的字幕轨无法实现延迟**。外挂字幕因此改为自解析（`SubtitleRepository`），按位置筛选渲染。

**3. SAF 的 `size` 可能是 0**

部分 provider 不返回 `COLUMN_SIZE`。原逻辑 `size in 0 until 1MB` 会把整个目录的文件判定为"过小"全部过滤掉。现在改为 `size > 0 && size < 128KB`。

**4. 扫描结果为 0 时不能继续往下跑**

后续的 `markMissing` 会把所有已有记录标记失效，等于清空专辑。现在扫到 0 条直接报错返回。

**5. `LaunchedEffect(Unit)` 首次执行时 `currentRoute` 为 null**

冷启动导航不能用 `currentRoute == 首页` 做判断，否则永远不跳转。改用 `rememberSaveable` 标记只执行一次。

**6. 悬浮按钮层必须在控件层之上**

控件层有一层全屏黑色渐变（保证文字可读），按钮画在下面会被压暗，看起来像"设了 60% 透明度实际只有 40%"。

**7. 多通道手势不能用多个 `pointerInput`**

Compose 的多个 `pointerInput` 会**并行**接收同一串事件。把「长按加速」「双击暂停」「上下滑音量/亮度」「横滑进度」拆成四个 modifier，会互相抢事件（调音量顺带触发双击）。
播放页现在只有**一个** `pointerInput` + `awaitEachGesture` 手写状态机，按下先起长按计时，超过 touchSlop 就取消计时转拖动，抬起时按位移判定单击/双击。

**8. `WhileSubscribed` 的 StateFlow 没人订阅时 `.value` 永远是初始值**

`AlbumDetailViewModel.resolveAutoResume()` 一开始读 `autoResume.value`，但页面没 collect 这个流，`WhileSubscribed` 不会启动，值一直是 `false`，导致自动续播永远不触发。改成直接 `settingsStore.settings.first()`。

**9. `object` 常量做不了运行时主题切换**

`PlayerColors` 原本是 `object` + `Color(0xFF...)` 常量。这种写法编译期就定死了值，`CompositionLocal` 换了也没人读——界面不会重组。
现在拆成 `Palette` 数据类 + `DarkPalette/LightPalette` + `staticCompositionLocalOf`，`PlayerColors.Xxx` 改成 `@Composable @ReadOnlyComposable get()`。
副作用：这些 token 只能在 `@Composable` 上下文读取，普通函数里用（例如原来的 `DarkColors` 顶层 val）会编译失败。

**10. `WhileSubscribed` 的 StateFlow 没人订阅，`.value` 永远是初始值**

`PlayerViewModel.videos` 原本是 `stateIn(WhileSubscribed(5000), emptyList())`，而播放页从来没 collect 过它。
结果 `videos.value` 一直是空列表，`playNext/playPrevious` 拿到空列表，上一集下一集全部无效 —— 但首次播放走的是 `videoFlow.first()`，所以看起来"第一次能播，切集就死"。
改为 `SharingStarted.Eagerly`。凡是要在方法里读 `.value` 的流，都不能用 WhileSubscribed。

**11. 卡片整体加 `clip` 会把下方文字切出缺角**

`Column(...).clip(RoundedCornerShape(13.dp))` 是裁剪**整块内容**，而圆角半径会吃掉四角。
如果标题/副标题贴着卡片左下角，文字就会被切掉一块。
正确做法：只给封面/缩略图那个 `Box` 加 clip，外层 Column 不加。

**12. 沙箱到 GitHub 的链路不稳**

`api.github.com` 稳定，但 `github.com:443`（git 传输）会间歇性 TLS 中断。已把 git 切到 HTTP/1.1 + 短超时重试，成功率从 1/5 提升到约 4/6。推送失败属网络问题，重试即可。

**13. `MediaController.seekTo()` 在 prepare 之后会被丢掉 —— 冷启动续播失效**

`MediaController.seekTo(pos)` 先检查 `COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM` 是否可用；
这个命令只有在 `isCurrentMediaItemSeekable == true` 时才进入可用命令集（见
`Util.getAvailableCommands`）。`setMediaItem()` 之后、媒体项真正 ready 之前播放器还不是
seekable，命令被 session 拒成 `ERROR_PERMISSION_DENIED`；**但控制器已经在本地把 position
掩码成目标值**，于是「界面显示的时间是对的，声音却从头开始」。

进程还活着时播放器早已 seekable，永远命中不了；只有冷启动（进程被杀、ExoPlayer 新建）必现。
正确做法是把起始位置**随媒体项一起下发**：`player.setMediaItem(item, startPositionMs)`，
它走 `setMediaItems(items, index, startPos)`，在准备阶段一次性生效，不依赖 seek 命令。

**14. 播放页自己按的暂停，回前台要自己撤销**

`onPause` 不只发生在按返回键：通知授权弹窗、分屏、锁屏都会走。原实现无条件 `pause()`，
回前台又没有对应恢复，于是表现为「打开视频没自动播，要手动点一下」。
现在记 `pausedByLeaving`（只有本来是播放中才记），`onResume` 里还原；另外
`startPlaybackIfNeeded` 遇到「Service 里还停在这一集」时不再直接 return，会补一次 `play()`。

**15. `PlayerConnection` 必须做引用计数**

新播放页 `onCreate` 里 `connect()`，上一个播放页这时才走到 `onCleared → release()`，
连接被拆掉，新页面永远等不到 player：**黑屏，只能退出重进**。
改成 acquire / release 计数，最后一个使用者退出才断开；再配 5 次 `ensureConnected()` 重连兜底。

**16. 通知栏没有图标：是 small icon 和 artwork 都没给**

media3 的 `DefaultMediaNotificationProvider` 不设置就用它自带的占位图（黑圆 + 白三角），
本地视频又没有内嵌封面，`MediaMetadata.artworkUri` 是空的，锁屏大图也空着。
两处都要补：`DefaultMediaNotificationProvider.setSmallIcon(R.drawable.ic_stat_cinema)` 管通知小图标，
`MediaSession.Builder.setBitmapLoader()` 管锁屏/通知大图。

封面刻意走 `BitmapLoader` 而不是 `MediaMetadata.setArtworkData`：播放队列可能上百集，
每个 `MediaItem` 都带一份图片字节，timeline 经 Binder 传给控制器时会直接撑爆事务上限。

小图标必须是单色矢量（系统会整体染色），带灰阶的 PNG 在部分 ROM 上会糊成一团。

**17. 通知/锁屏没有「上一集/下一集」：因为播放器里只有一集**

`DefaultMediaNotificationProvider.getMediaButtons()` 判断要不要画这两个键，看的是
`playerCommands.containsAny(COMMAND_SEEK_TO_NEXT/PREVIOUS_MEDIA_ITEM)`；而这条命令只在
`hasNextMediaItem()` / `hasPreviousMediaItem()` 为真时才会进可用命令集。
原实现每集 `setMediaItem()` 单个媒体项，player 眼里永远只有一集，于是只剩一个播放/暂停键 ——
不是没画，是系统认为没有下一集。耳机线控、锁屏、车机走的是同一套命令，一起失效。

改法：把整张专辑作为队列下发（`setMediaItems(list, index, startMs)`）。带动画的两条连锁反应要一起处理：

- `onMediaItemTransition(AUTO)` 现在是**每集播完**的触发点，`STATE_ENDED` 只在最后一集出现。
  「播完停止」「下一集倒计时」靠把位置退回刚播完那集的末尾（`seekTo(index, C.TIME_END_OF_SOURCE)`）
  再交给原有的 `onEnded()`，否则这两个设置会静默失效。
- `onMediaItemTransition(SEEK)` 是用户点了通知/锁屏上下集的信号，界面状态（标题、字幕、
  最近播放、播放次数）必须跟着换，否则全停在上一条上。

队列上限 500：`MediaItem` 列表随 timeline 走 Binder，单次事务约 1MB。
超过就退化成单集队列（通知里没有上下集，但不会崩）。

---

## 八、已知限制

- ASS 只渲染文本，字体/位置/动画等特效不支持（自解析的边界）
- 字幕延迟仅对外挂字幕生效，内嵌轨不支持（面板已注明）
- 首次扫描较慢：每个视频都要读一次时长/分辨率，100 个约 10–20 秒
- 缩略图首次进专辑逐条生成，滚到哪生成到哪
- `fallbackToDestructiveMigration()` 仍在（作为迁移失败的最后兜底），上线前应移除
- 播放模式是全局设置，不按专辑记忆
- 深色主题下启动无闪屏；浅色主题冷启动会先看到一帧深色窗口背景（`themes.xml` 的 `windowBackground` 是静态资源，无法跟随应用内设置）
- 备份不包含视频文件本身，但包含播放进度与最近播放；换机后视频需自行拷贝到相同的相对目录，重新关联扫描后进度会按相对路径 / 文件名 + 大小自动匹配（找不到匹配视频的条目会留在待匹配文件里）
- Android 11+ 的系统文件夹选择器不允许直接选内部存储根目录，换机重新关联时请选择 `Movies` 这类上级目录；分散在不同上级目录的专辑可多次关联，或首页长按单个专辑单独关联

---

## 九、更新日志

### v1.2.0（versionCode 15）
- 备份与恢复扩展播放进度：
  - 导出 zip 新增 `progress` 数组（format 2），记录播放位置、时长、是否看完、播放次数、更新时间及视频相对路径 / 文件名 / 大小
  - 换机重新关联扫描后，按「同专辑 + 视频相对路径优先，其次文件名 + 大小」自动把进度和最近播放写回本机视频
  - 未匹配到的进度暂存在 `filesDir/pending_progress.json`，之后扫描到对应视频时继续匹配；本机已有更新进度时不覆盖
  - 恢复时同步重映射 `lastVideoId`（上次播放的视频），兼容读取 format 1 旧备份
- 新增 **暂停画板**：
  - 播放页暂停时（无论是否锁定）右上角出现「画板」入口；锁定时固定在右上角，未锁定时避开顶部控制栏显示在下方
  - 进入后背景为当前暂停画面并轻微压暗，支持手写、切换笔色（白 / 黄 / 红 / 绿 / 蓝 / 黑）、撤销、清空（误清空可撤销找回）、退出；顶/底栏采用紧凑单行，减少遮挡
  - 画笔粗细移到设置 → 画板（1–24dp 滑块 + 实时笔迹预览），画板内只显示当前粗细
  - 播放恢复或缓冲中自动退出画板；系统返回键优先退出画板
- 备份/恢复界面同步显示播放进度条数，设置页版本更新为 1.2.0

### v1.1.0（versionCode 14）
- 新增 **备份与恢复**（设置 → 数据 → 备份与恢复）：
  - 备份到 `.zip` 文件：全部设置 + 专辑（名称、排序、递归、封面、存储相对路径）+ 专辑封面图片
  - 从备份恢复：先预览备份摘要再确认，恢复设置、合并专辑并还原封面
  - 换机重新关联：选择一次视频上级目录，按相对路径批量找回各专辑并自动重新扫描
- 首页专辑长按菜单新增 **重新关联目录**，专辑文件夹搬家或恢复后未自动匹配时可单独指定
- 专辑详情在目录未关联时给出重新关联提示
- `albums` 表新增 `docId` / `relativePath`（Room v3 → v4 自动迁移），`SafScanner` 支持从授权树内指定子目录开始扫描
- 重新扫描不再覆盖用户自定义专辑封面
- 设置页「关于 → 版本」显示更新为 1.1.0；`local.properties` 补齐本机 SDK 路径（已 gitignore，不随仓库提交）
