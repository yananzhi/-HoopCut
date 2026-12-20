# 篮刻 HoopCut

篮刻（HoopCut）是一款**本机离线运行的篮球进球识别与集锦剪辑工具**，提供 Windows 桌面版与 Android 手机版。

导入一段篮球录像，HoopCut 会自动找出可能的进球时刻，由你在复核界面中逐球确认、回看、补记和微调导出范围，然后导出成集锦或每球单独的片段，并可为成片配上自定义音乐或解说。识别、播放、剪辑和导出全部在设备本地完成，不上传视频，也不申请联网或麦克风权限。

## 主要功能

- **离线进球识别**：应用内置 YOLOv8n 两阶段识别（固定时间网格粗扫 + 候选窗口精扫；模型权重不随仓库提供，见下文），再交给轨迹与穿筐规则判定；支持自动识别、固定机位、移动跟拍（实验中）三种拍摄模式。可设置进球前 1–15 秒 / 后 1–10 秒的片段范围，修改时长无需重新识别。
- **复核工作台**：大画面播放器、时间轴（保留绿带、排除点、近点聚合标记）、候选列表（异步缩略图、快速回看、全部 / 需核对筛选）、手动补记（0.5 秒内恢复原点）、空格 / ←→ / M 快捷键，以及自动保存与继续复核草稿。
- **片段详情与时长精调**：查看精确到 0.1 秒的进球时刻、帧条、快速回看与实际导出范围；统一调整所有片段的前后保留秒数。
- **导出**：支持四种格式 × 合成集锦 / 每球单独：
  - **MP4 视频**：保留原声或使用自定义音频；
  - **WebP 动图**：始终无声、循环播放；
  - **Motion Photo**（Android · 开发预览）：单张 JPG 内嵌带声音的视频；
  - **Live Photo**（iOS · 开发预览）：同名 JPG + MOV 配对资源。
  支持文件重名自动编号、导出前源文件 / 保存位置 / 空间 / 音频预检、部分失败保留已成功项并只重试失败项、Live Photo 成对回滚。
- **自定义声音**：支持仅原声、与原声混合、替换原声三种方案；可选择本地音频，显示真实波形，调整音频起点（±1 秒）、现场原声与导入音频音量、结尾淡出、循环以及音频用途（配乐 / 解说）；每球单独导出时可选择从头播放或按原片同步。试听与成品使用相同的裁切与增益；音频丢失或无法解码时会明确提示重新选择或改用原声，不会静默降级。WebP 不写音轨但会保留声音设置，切回有声格式自动恢复。
- **动态照片检查（开发预览）**：封面默认跟随当前球或取各自进球帧，可 ±0.5 秒微调；支持仅影响动态照片的专用范围；按当前在研配置单个动态照片不超过 30 秒（不是平台通用上限），超限时给出改为每球单独、缩短范围或改用 MP4 的替代方案，不自动丢球或去声。导出结果明确区分「配对资源已生成」与尚未验证的相册识别，并附朋友圈发布前检查步骤。
- **双端体验**：
  - **Windows 版**：Python + PySide6 桌面界面，支持点击 / 拖放导入、快捷键、窄窗口自动切换列表抽屉、全屏聚焦、草稿本地持久化。
  - **Android 版**：Java + Media3（ExoPlayer / Transformer）+ ONNX Runtime Android，竖屏单列、横屏两栏、低矮横屏全屏 + 可收起列表；导入时复制计量与空间不足提示；导出经 Media3 多序列混音写入音频。

## 性能说明：手机端明显慢于 PC 端

**手机端（Android）的运行速度会明显慢于 PC 端软件。** 在手机上进行视频解码、模型推理和导出时，受 CPU / GPU 算力、内存、散热与后台限制影响，同一段视频的识别耗时和导出耗时通常会明显长于 Windows 桌面版，中低端机型或长时间识别时差异更明显；不同机型之间的实际表现也会有很大差别。

因此：

- 长录像、批量导出或对速度有要求时，建议优先使用 **Windows 桌面版**（支持 DirectML GPU 加速，CPU 回退也可用）。
- 手机端更适合处理较短的视频片段；识别期间请保持应用在前台，避免系统降频或中断任务。
- 手机端的动态照片相册识别、Media3 混音、横屏与无障碍体验尚未在真机充分验证，使用前请在目标机型与相册中实际检查。

## 目录结构

- `main.py`、`style.py`、`widgets.py`、`thumbs.py`、`dialogs.py`、`export_ui.py`：Windows 版界面、状态机与交互。
- `audio_engine.py`：自定义音频分析、波形、覆盖计算、试听与混音滤镜。
- `export_plan.py`：导出命名、预检、批量执行、部分失败重试。
- `vision.py`、`media.py`、`dynamic_photo.py`：进球识别、FFmpeg 媒体处理、动态照片封装。
- `build.py`、`scripts/prepare_ffmpeg.py`：Windows 便携版打包与 FFmpeg 准备。
- `android/`：Android 工程（Java 源码、Robolectric 单测与构建配置），详见 `android/README.md`。
- `tests/`：Windows 端单元 / 集成测试。
- `scripts/`：模型导出、FFmpeg 准备等辅助脚本。
- `使用说明.txt`：Windows 便携版使用说明。
- `LICENSE`、`THIRD_PARTY_NOTICES.md`、`licenses/`、`models/`：项目 AGPL-3.0 许可证、第三方组件声明/许可证文本与模型来源说明。
- `logo.ico`：应用图标。

## 构建与运行

### Windows 版

环境：Python 3.12（推荐），依赖：

```bash
pip install PySide6 opencv-python-headless numpy onnxruntime-directml pyinstaller
```

运行时还需要 `ffmpeg` 与 `ffprobe`：可安装 FFmpeg 并把两者加入 `PATH`；或执行 `scripts/prepare_ffmpeg.py` 下载到 `.dev/ffmpeg/bin/`，再将该目录加入 `PATH`。

**模型文件不在本仓库中**（模型权重已被 `.gitignore` 忽略）。运行前需要准备 `models/yolov8n_ball_hoop.onnx`：

- 将 BHE 的 YOLOv8n 检查点放到 `models/yolov8n_ball_hoop.pt`（来源与校验值见 `models/YOLOv8n-BHE.txt`）；
- 在独立环境安装 `ultralytics==8.1.46` 与 `onnx==1.16.2`，运行 `python scripts/export_yolov8n_model.py` 生成 `models/yolov8n_ball_hoop.onnx`。

常用命令（在仓库根目录执行）：

```bash
# 从源码运行
.venv/Scripts/python.exe main.py

# 单元 / 集成测试
.venv/Scripts/python.exe -m unittest discover -s tests -v

# 准备精简版 FFmpeg 并打包为 dist/篮刻-v1.0.0/ 便携目录与 dist/篮刻-Windows-x64-v1.0.0.zip
.venv/Scripts/python.exe scripts/prepare_ffmpeg.py
.venv/Scripts/python.exe build.py
```

`build.py` 会在打包后运行 `--self-check` 验证产物；`dist/篮刻-v1.0.0/` 为解压即可直接运行的目录（运行其中的 `篮刻.exe`），`dist/篮刻-Windows-x64-v1.0.0.zip` 为同内容的压缩包。

### Android 版

环境：JDK 17、Android SDK Platform 35、Build-Tools 35.0.0、Gradle 8.11.1。构建前同样需要准备 `models/yolov8n_ball_hoop.onnx`（Gradle 会自动将其与来源 / 许可文本一起打入资源）。

```bash
cd android
gradle testDebugUnitTest   # Robolectric / 纯 Java 单测
gradle lintDebug
gradle assembleDebug       # 产物：android/app/build/outputs/apk/debug/篮刻-Android-v1.0.0.apk
```

## 许可与第三方声明

- 本项目整体（包括源码、构建脚本以及随应用分发的 YOLOv8n 权重）以 **GNU Affero General Public License v3.0（AGPL-3.0）** 发布，许可证全文见 `LICENSE`。对应源码仓库：<https://github.com/yananzhi/-HoopCut>。
- 第三方组件与模型的完整声明见 `THIRD_PARTY_NOTICES.md`，许可证原文见 `licenses/`；Windows 打包产物会在 `licenses/` 中附带这些文本，Android APK 会在 `assets/` 中附带。第三方组件仍分别遵循其自身许可，AGPL-3.0 不改变其原有许可与署名要求。
- 分发时需要特别注意的组件：
  - **Qt / PySide6 / Shiboken6**：按 LGPL-3.0 使用（动态链接库位于 `_internal/PySide6`，可替换），分发时须附带 `licenses/LGPL-3.0.txt` 等许可文本与 Qt 源码获取说明。
  - **FFmpeg / FFprobe**（Gyan.dev essentials 构建，GPLv3）：作为独立可执行程序调用，分发时须附带 GPLv3 文本与源码信息（`FFmpeg-LICENSE`、`FFmpeg-README.txt`）。
  - **ONNX Runtime / DirectML**（MIT）、**OpenCV**（Apache-2.0）、**NumPy**（BSD-3-Clause）、**flatbuffers**（Apache-2.0）、**protobuf**（BSD-3-Clause）、**packaging**、**SymPy / mpmath**、**Python**（PSF-2.0）、**AndroidX Media3**（Apache-2.0）等：保留各自许可证与 NOTICE（如有）文本。
  - **Live Photo** 参考 [efella/LivePhoto](https://github.com/efella/LivePhoto)（MIT，`licenses/LivePhoto-MIT.txt`）；**Motion Photo** 参考 [yangzhen-23/video-to-live-photo](https://github.com/yangzhen-23/video-to-live-photo)（Apache-2.0，须保留 `licenses/video-to-live-photo-LICENSE.txt` 与 `licenses/video-to-live-photo-NOTICE.txt`）。
  - **PyInstaller**：仅作打包工具，其引导程序按 GPL-2.0-or-later 附带例外条款使用。
- 模型权重不随源码仓库提供（`.gitignore` 已排除）。`models/YOLOv8n-BHE.txt` 说明：YOLOv8n 检查点来自 BHE 及其上游项目，检查点元数据标注为 **AGPL-3.0**（见 `models/LICENSE-YOLOv8-AGPL-3.0.txt`），与本项目整体许可一致；训练数据与标注未包含在内。模型来源、校验值和许可文本随应用一起分发，见 `使用说明.txt` 与 `build.py` 中的说明。
- 运行时不包含 PyTorch 或 Ultralytics；Ultralytics 仅用于离线导出 ONNX 模型。
