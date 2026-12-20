# 第三方组件与许可声明

HoopCut（篮刻）项目整体（源码、构建脚本及随应用分发的 YOLOv8n 权重）以 GNU Affero General Public License v3.0（AGPL-3.0）发布，详见根目录 `LICENSE`。对应源码仓库：<https://github.com/yananzhi/-HoopCut>。

项目使用的第三方组件、算法参考与第三方模型仍分别遵循其自身许可；打包分发时，请保留相应许可证与署名文本。本仓库的 `licenses/` 目录保存了主要许可证原文，打包脚本还会把运行时依赖包自带的许可证文件收集到产物中。

## 运行时组件（Windows 版）

| 组件 | 版本 | 许可 | 说明 / 分发要求 |
| --- | --- | --- | --- |
| Qt / PySide6 / PySide6-Essentials / PySide6-Addons / Shiboken6 | 6.10.2 | LGPL-3.0-only（或 GPL-2.0-only / GPL-3.0-only / 商业许可） | 本项目按 LGPLv3 使用；以动态链接库形式位于 `_internal/PySide6`，可替换。分发时需附带 `licenses/LGPL-3.0.txt` 及 Qt 源码获取说明。 |
| FFmpeg / FFprobe（Gyan.dev essentials 构建） | 9.1 | GPL-3.0 | 作为独立可执行文件通过子进程调用。分发时需附带 GPLv3 文本（`licenses/FFmpeg-GPL-3.0.txt`，构建产物中为 `licenses/FFmpeg-LICENSE`）及对应源码信息（`licenses/FFmpeg-README.txt`）。 |
| ONNX Runtime (DirectML) | 1.24.4 | MIT | 随包附带 `onnxruntime/LICENSE` 与 `onnxruntime/ThirdPartyNotices.txt`。 |
| OpenCV（opencv-python-headless） | 5.1.0.95 | Apache-2.0 | 随包附带 `cv2/LICENSE.txt` 与 `cv2/LICENSE-3RD-PARTY.txt`（含其内置第三方组件声明）。 |
| NumPy | 2.5.5 | BSD-3-Clause | 随包附带其 `LICENSE.txt` 及内置第三方组件许可文本。 |
| flatbuffers | 26.12.11 | Apache-2.0 | 随包附带许可证文本。 |
| protobuf | 7.37.0 | BSD-3-Clause | 随包附带许可证文本。 |
| packaging | 26.4 | Apache-2.0 OR BSD-2-Clause | 随包附带双许可文本。 |
| SymPy / mpmath | 1.14.0 / 1.3.0 | BSD-3-Clause | 随包附带许可证文本。 |
| PyInstaller | 6.22.3 | GPL-2.0-or-later（含引导程序例外条款） | 仅作打包工具；其引导程序例外允许打包分发非 GPL 程序，随包附带 `COPYING.txt`。 |
| Python | 3.12 | PSF-2.0 | 随包附带 `Python.txt`。 |

## 运行时组件（Android 版）

| 组件 | 版本 | 许可 | 说明 / 分发要求 |
| --- | --- | --- | --- |
| ONNX Runtime Android (`com.microsoft.onnxruntime:onnxruntime-android`) | 1.24.3 | MIT | 随 APK 分发其原生库；保留 MIT 许可声明。 |
| AndroidX Media3（`media3-transformer`、`media3-exoplayer` 及其传递依赖） | 1.9.0 | Apache-2.0 | 保留 Apache-2.0 许可与 NOTICE（如有）。 |
| AndroidX / Jetpack 传递依赖 | 随依赖解析 | Apache-2.0 | 保留相应许可声明。 |
| Kotlin 标准库（如经传递依赖打入） | 随依赖解析 | Apache-2.0 | 保留相应许可声明。 |

Android 构建已将根目录 `LICENSE`、`THIRD_PARTY_NOTICES.md` 与 `licenses/` 下的许可文本打入 APK 的 `assets/`。

## 算法参考与代码来源

| 来源 | 许可 | 说明 |
| --- | --- | --- |
| [efella/LivePhoto](https://github.com/efella/LivePhoto) | MIT（Copyright (c) 2026 efella） | Live Photo 的 Apple MakerNote 与 MOV 元数据写入参考实现；许可证见 `licenses/LivePhoto-MIT.txt`。 |
| [yangzhen-23/video-to-live-photo](https://github.com/yangzhen-23/video-to-live-photo) | Apache-2.0（Copyright 2026 杨振） | Motion Photo 1.0 XMP / JPEG 封装参考实现；必须保留 `licenses/video-to-live-photo-LICENSE.txt` 与 `licenses/video-to-live-photo-NOTICE.txt`。 |

## 模型与训练来源

- **YOLOv8n 球 / 篮筐模型（BHE）**：检查点来自 [yananzhi/basketball-highlight-editor](https://github.com/yananzhi/basketball-highlight-editor) 与 [josephattalla/Basketball-Shot-Detection](https://github.com/josephattalla/Basketball-Shot-Detection)。检查点元数据标注为 **AGPL-3.0**，来源与校验值见 `models/YOLOv8n-BHE.txt`，许可证文本见 `models/LICENSE-YOLOv8-AGPL-3.0.txt`。模型权重不随源码仓库提供，但会随打包后的 Windows / Android 应用分发；其 AGPL-3.0 许可与本项目整体许可一致。导出脚本使用 Ultralytics 8.1.46（AGPL-3.0）仅作离线格式转换；训练数据与标注未包含在内。
- **RF-DETR-M 640**：历史评测权重，Apache-2.0，见 `models/MODEL.txt` 与 `models/LICENSE-2.0.txt`；不随应用运行时或安装包分发。

## 仅开发 / 构建期使用

以下工具不进入应用运行时，但仍列出以便审计：Ultralytics 8.1.46（AGPL-3.0，仅用于 ONNX 导出）、Gradle 8.11.1（Apache-2.0）、Android Gradle Plugin 8.6.1（Apache-2.0）、JDK 17（GPL-2.0-with-Classpath-Exception）、JUnit 4.13.2（EPL-1.0，仅单元测试）、Robolectric 4.14.1（MIT，仅单元测试）。
