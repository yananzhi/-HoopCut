# 篮刻 HoopCut · Android 版 v1.0.0

本机离线的篮球进球识别与集锦剪辑工具（Android 版 v1.0.0）。支持两阶段进球识别、逐球复核与片段时长精调、MP4 / WebP / Motion Photo / Live Photo 导出，以及自定义音频（配音 / 配乐），对 MP4、Live Photo（MOV）与 Motion Photo（内嵌 MP4）统一生效。全部处理在手机上完成，应用不申请联网权限，也不申请麦克风权限。性能上手机端会明显慢于 PC 桌面版，详见根目录 `README.md`。

## 界面与交互（P5–P12）

| 页面 | 实现要点 |
| --- | --- |
| 引导 | 品牌栏 + 帮助；球场图案；「从一段篮球录像开始」「找出可能的进球，再由你挑选。视频只在手机上处理。」底部固定「＋ 选择视频」，副说明「再次选择同一视频可继续复核」 |
| 准备识别 | 返回 / 标题 / 帮助；首帧预览与时长角标（读取中 / 无法预览，换一段视频）；片名 + 更换；`1080p · 有原声 · 已复制到本机`；拍摄机位分段「自动 / 固定 / 跟拍」+ 说明；「片段时长 前 6 秒 / 后 3 秒 ›」+「识别后也可以改，不用重扫」；草稿卡片；底部固定「开始识别」，有草稿时改为「重新识别」+「继续复核（已选 N 球）」 |
| 导入计量 | 复制到私有目录 `files/videos/`（沿用 URI + 大小 + 名称哈希去重复用）；有总量显示「已复制 x / y MB」与进度，否则只报已复制大小；选文件前检查可用空间，不足提示需要 / 可用 / 缺口；选择器取消留在原页；可取消导入 |
| 识别进球 | 文件卡（自动截图 + 片名 + 时长 · 机位）；「正在寻找投篮 → 正在核对投篮」+「第 1/2 步 · 共 2 步」；大百分比 + 总进度条；「已用 mm:ss」；解码回退重试提示「正在换一种方式重试，进度将重新计算」并重置百分比；超过 8 秒无更新显示最近更新时间；进度 ≥8% 且已用 ≥8 秒后可给出「约剩 X 分钟」；步骤状态；「请保持应用在前台」卡；底部「取消识别」→ 确认弹窗「继续等待 / 停止识别」；取消中禁用；中断态「识别中断，草稿还在」+「返回草稿 / 重新开始」；恰好完成则直接进复核 |
| 进球复核 | 固定播放器 + 角标（原片 / 快速回看 · 第 N 球 / 完整片段 · 秒数）；时间轴（保留绿带、保留点、排除空心点、当前球竖线、播放头、拖动定位）；播放/暂停、时间、＋ 补记、列表（低矮横屏可收起）、全屏；「前 X 秒 / 后 Y 秒 ⌄」+「▶ 看完整片段 / ↺ 快速回看」；筛选「全部 n / 需核对 k」+「全选 / 全不选（筛选中为选中此项 / 排除此项）」；独立滚动列表（勾选框 44×64dp 热区、异步关键帧缩略图 / 时间占位、等宽时间、状态「自动 / ◇ 需核对（琥珀）/ 手动（蓝）/ 已排除」、当前行左竖线 + 底色）；勾选不跳播；取消勾选显示「第 N 球已排除 · 撤销」；底部「导出设置 · 已选 n / m」，零选禁用「请先勾选进球」；补记在当前位置插入手动行并滚动到它，0.5 秒内恢复原点；观看完整片段按当前保留秒数播放 |
| 片段时长 | 进入即暂停并切到本页预览（裁切起点自动渲染首帧并暂停）；角标「完整片段 · N 秒」；`起 进球 止` 时刻；帧条；进球前 / 后步进器（前 1–15、后 1–10，界面上限与截断由导出范围计算）；说明「应用到所有片段，不影响进球时间。」；「▶ 试看这个片段」；底部「应用到所有片段」；返回放弃临时修改并回到原球。从准备页进入时为全局设置，无预览区 |
| 导出设置 | 四张格式卡（MP4 视频 / 保留原声或配音；WebP 动图 / 无声 · 循环播放；Motion Photo / Android · 开发中；Live Photo / iOS · 开发中）；导出方式「合成集锦 / 每球单独」+ 方式说明；声音行（默认「保留原声」；WebP 显示「WebP 动图始终无声 / 不支持音频 · 切回有声格式恢复」）；底部摘要（份数 · 时长）、保存位置（`Movies / 篮刻`、`Pictures / 篮刻`、`DCIM / 篮刻`）与主按钮「保存到相册 · N 个」/「检查照片兼容性」 |
| 声音 | 三选一「仅原声 / 与原声混合 / 替换原声」；首次选混合/替换或「更换音频」打开系统音频选择器（不请求麦克风），取消保持旧方案；文件卡 + 更换；真实波形解码（失败用稳定占位波形）+ 拖动起点 + −1 秒 / +1 秒；使用长度与结尾淡出 / 循环 / 同步说明；用途「配乐 / 解说」；「循环音频」「结尾淡出」；每球单独时「每球从头播放 / 按原片同步」+ 对齐点步进器；现场原声（仅混合且原片有声可用）与导入音频两条 SeekBar；说明列举短音频不循环、余段处理、同步空缺；「▶ 试听合成效果」；「应用并返回」；返回/系统返回放弃临时配置 |
| 检查动态照片 | 「Motion Photo / Live Photo」+「开发预览」标签；目标相册（Android 相册 / iPhone 相册）与份数；封面预览 + 徽标「封面候选 · 第 N 球」（默认跟随当前复核球，可左右切换）/ 逐球显示各自进球帧；封面微调 ±0.5 秒 / 复位；「▶ 试听动态」；「照片专用范围」进球前 / 后步进器（仅影响动态照片）；当前配置说明（单个 ≤ 30 秒）；检查卡：通过（绿色）或超限（琥珀）——合并超限给「改为每球单独检查」主按钮与「改用 MP4」，逐球超限给「改用 MP4」并提示缩短范围；底部「保存到相册 / 保存配对资源到相册」 |
| 导出结果 | 自定义 AlertDialog：导出中（标题随 Exporter/WebpExporter 进度变化、文件名、进度条、「取消导出」→ 确认）；成功（已保存 N 个…、描述与位置、自定义音频写入说明、Live/Motion 的「资源已生成（相册识别未验证）」与朋友圈检查步骤、动态照片额外提示、完成 / 查看）；失败（原因、临时文件已清理、返回导出设置 / 重试）；取消（已取消导出说明、关闭） |
| 系统 / 视觉 | 色板：工作区 #101315、面板 #1B2023、主文字 #F5F6F7、辅助 #AAB5BC、主操作 #CDF969、需核对 #FFBF70、手动 #A9D7FF；状态栏 / 手势区 Insets 适配；正文 14–16sp、标题 18–22sp；TalkBack 内容描述（行「第 N 球，X 分 Y 秒，需核对，回看」；勾选框「第 N 球，保留，已勾选 / 未勾选」；按钮与图标均有描述） |
| 横屏 | 可用宽度 ≥720dp 且高度 ≥420dp：左播放器（含时间轴与控制）/ 右列表两栏；低矮横屏（宽 ≥720dp、高 <420dp）：默认全屏播放器 + 控制行「列表」按钮展开为两栏，可再收起；竖视频由 AspectBox 等比完整显示并居中黑边；全屏按钮打开独立全屏预览 Dialog，返回时切回原 TextureView |

## 自定义音频实现

- 数据模型 `AudioSettings`（与桌面 `audio_engine.py` 同构）：`mode=original|mix|replace`、`file`、`start`、`end`、`duration`、`kind=music|voice`、`originalVolume`、`audioVolume`、`fadeOut`、`loop`、`perHitSync=restart|source`、`syncSource`；`planPiece` 计算合成 / 逐球从头 / 逐球按原片同步的覆盖区间、前置 / 尾部空缺、循环与淡出；`notes` 生成短音频与同步空缺说明。
- `AudioStore`：把系统选择器返回的音频 URI 复制到 `files/audio/`（之后导出不再依赖 URI 授权），用 `MediaMetadataRetriever` 读取时长，用 `MediaExtractor + MediaCodec` 解码单声道预览并生成波形峰值（失败时退回按文件内容生成的确定性波形）。
- `Exporter`（Media3 1.9 `Composition` 多序列混音）：
  - 主序列：`withAudioAndVideoFrom`（保留原声，混合时用 `GainProcessor` 施加现场原声增益）或 `withVideoFrom`（替换原声 / 原片无声）。
  - 导入音频序列：`EditedMediaItemSequence.Builder({TRACK_TYPE_AUDIO})` + 裁切到 `[audioStart, audioEnd]` + `GainProcessor`（音量与淡出包络）；`per-hit` 按原片同步时用 `addGap` 补前置空缺；循环用 `setIsLooping(true)` 并在 Composition 级别施加结尾淡出。
  - 复用现有发布流程：MP4 → `Movies/篮刻/`；Motion Photo → `Pictures/篮刻/*MP.jpg`（`MotionPhotoPackager` / Media3 官方 `MuxerUtil`）；Live Photo → `DCIM/篮刻/` 同名 `.jpg + .mov`（`LivePhotoPackager`）。封面时间支持逐项传入 `coversMs`。
  - 原片无声：仅原声模式不写音轨；混合等价于只添加导入音频；替换即添加音频。音频缺失 / 无法解码时 `Exporter` 直接报错，界面提供「重新选择音频 / 改用原声」选择，不静默降级。
- 试听（简化近似）：声音页与检查动态照片页用主播放器（原片，按增益静音 / 调音量）+ 第二 `ExoPlayer`（导入音频，按增益与裁切起点）同时播放近似合成效果；不渲染临时混音文件。与桌面版「按成品精确渲染试听」有差别，已列入真机验收清单。

## 草稿与数据

- `DraftStore` 保存事件（时间、保留、手动、来源 refined/coarse/manual）、机位、前后秒数、是否已扫、导出格式 / 方式、`AudioSettings`、照片专用前后秒数、封面球序 / 微调 / 是否手动选择；对旧草稿（仅在旧格式中缺失字段）容错加载。
- 草稿键与桌面一致：`path:length:lastModified` 的 SHA-256；草稿失败时顶栏按钮显示「草稿未保存 · 重试」，不吞掉错误。
- 导入副本、音频副本、草稿、模型副本位于应用私有目录；导出文件经 MediaStore 写入系统相册，卸载应用不会删除已导出文件。

## 目录结构

```
android/app/src/main/java/app/hoopcut/local/
  MainActivity.java       单 Activity 八页状态机（引导/准备/识别/复核/片段时长/导出/声音/动态照片）+ 结果弹窗
  Ui.java                 色板、按钮 / 圆角 / chip 工厂与尺寸工具
  GlyphView.java          矢量图标（播放、格式、声音、返回等）
  WaveformView.java       波形与可拖动起点标记
  AudioSettings.java      自定义音频配置、JSON、覆盖计算、警告（对应 audio_engine.py）
  PhotoPolicy.java        动态照片 30 秒当前配置、超限文案、封面夹取
  AudioStore.java         音频复制到私有目录、时长、MediaCodec 波形峰值与占位
  Exporter.java           Media3 Transformer 导出（MP4 / Live / Motion）+ 多序列混音 + 封面时间
  WebpExporter.java       WebP 动图导出（无声）
  VideoScan.java / YoloFrameInput.java / BasketballModel.java / Shots.java   两阶段识别与轨迹规则
  LivePhotoPackager.java / MotionPhotoPackager.java   动态照片封装
  DraftStore.java / Hit.java / TimelineView.java / HitCheckBox.java / LimeProgress.java / AspectBox.java / CourtView.java / BallMarkView.java / FrameBitmap.java / FrameInput.java / TimeGridSampler.java / AnimWebpWriter.java / LimeSlider.java / ModeOptionView.java
android/app/src/test/java/app/hoopcut/local/
  MainActivitySmokeTest.java  (10 项) 引导 / 准备草稿 / 复核选择撤销筛选预览补记 / 片段时长 / 导出设置 / 动态照片检查 / 声音 / 帮助 / 草稿与静态规则
  AudioSettingsTest.java      (9 项) 覆盖计算、同步、循环、说明、JSON 与摘要
  PhotoPolicyTest.java        (3 项) 30 秒策略、超限标题、封面上限
  ShotsTest / YoloFrameInputTest / BasketballModelTest / AnimWebpWriterTest / FrameBitmapTest / LivePhotoPackagerTest / MotionPhotoPackagerTest（既有 24 项，保持通过）
```

## 构建与验证（本机实测）

环境：JDK 17、Android SDK（platform 35 / build-tools 35.0.0）、Gradle 8.11.1。构建前需在 `../models/` 准备 `yolov8n_ball_hoop.onnx`（不随仓库提供，生成方式见根目录 `README.md`）。

```bash
cd android
gradle testDebugUnitTest    # 46 项测试全部通过（0 failed）
gradle lintDebug            # 0 errors, 55 warnings（SetTextI18n / DrawAllocation / ViewConstructor 等）
gradle assembleDebug        # app/build/outputs/apk/debug/篮刻-Android-v1.0.0.apk（约 80.7 MB）
```

构建产物：`app/build/outputs/apk/debug/篮刻-Android-v1.0.0.apk`（debug 签名，versionCode 10 / versionName 1.0.0，arm64-v8a + x86_64）。

## 尚未在真机 / 模拟器验证的部分（重要）

当前开发与验证以编译、Robolectric 单测和静态审查为主。以下内容尚未在真实 Android 运行时 / 真机验证：

1. MediaCodec 两遍解码识别、Media3 Transformer 实际转码发布、ExoPlayer 实际画面与音频；
2. 本次新增的 Media3 多序列混音（自定义音频写入 MP4 / Live MOV / Motion 内嵌 MP4）、循环序列、GainProcessor 音量 / 淡出、`addGap` 前置空缺与 Composition 级淡出；
3. 声音页近似试听（双 ExoPlayer 同步）、导入音频的真实波形解码与失败占位；
4. 真实系统文件选择器复制（视频 / 音频）、空间不足提示、导入取消；
5. 横屏两栏 / 低矮横屏全屏 + 列表、全屏预览 Dialog、TextureView 切换、Insets / 状态栏 / 手势区；
6. TalkBack 实读、字体放大换行、触控目标（部分次级控件高度 36–44dp，低于设计 48dp 目标）；
7. 与既有功能对比：合并导出在 Android 上目前为硬切，没有桌面版约 0.3 秒淡出淡入；导出取消 / 发布失败为整批回滚或整批重试，没有桌面版的「部分成功保留 + 只重试失败项」；导出前没有空间估算。

以上真机项建议在目标机型与系统版本上逐项验证。既有模型规则与封装测试仍全部通过。
