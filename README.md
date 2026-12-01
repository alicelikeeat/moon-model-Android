# Moon Studio for Android · 3D 模型管理、编辑、AI 优化与打击动作编辑

[iOS 版 Moon Studio](https://github.com/alicelikeeat/moon-model) 的原生 Android 移植：Kotlin + Jetpack Compose（Material 3，动态取色）+ Google Filament。
A native Android port of [Moon Studio for iOS](https://github.com/alicelikeeat/moon-model): Kotlin + Jetpack Compose (Material 3, dynamic color) + Google Filament.

## 下载安装 / Install

从 [Releases](../../releases) 下载 `MoonStudio-<版本>.apk`，在手机上打开安装（首次需要允许「安装未知来源应用」）。APK 已签名，支持 arm64 真机和 x86_64 模拟器，Android 8.0+。
Download `MoonStudio-<version>.apk` from [Releases](../../releases) and open it on your phone (allow "Install unknown apps" the first time). The APK is signed and runs on arm64 phones and x86_64 emulators, Android 8.0+.

## 功能 / Features

| 模块 Module | 内容 What it does |
| --- | --- |
| 模型库 Library | SAF 导入（多选）、「用 Moon Studio 打开」、缩略图、评分、搜索、筛选、收藏、重命名、复制、删除、分享 / SAF import, "Open with", thumbnails, scores, search, filters, favorites, rename, duplicate, delete, share |
| 格式 Formats | GLB / glTF（Draco、Meshopt、WebP）、FBX（ufbx）、OBJ、STL、PLY、ZIP；按内容嗅探 / sniffed by content |
| 视口 Viewer | Filament：PBR、蒙皮、动画播放 / PBR, skinning, animation playback |
| 导入动画 Add animation | 把另一个文件（Mixamo「Without Skin」FBX / GLB / ZIP）的动画按骨骼名加到模型上，自动换算 cm / m / add clips from another file by bone name, with cm / m conversion |
| 体检 Report | 面数、材质、贴图、骨骼、动画等统计，按目标平台打分 / stats and a per-target score |
| 手指编辑 Editing | 移动 / 旋转 / 缩放 gizmo、轴锁定、撤销重做、删除 / 复制 / 隐藏、材质、骨骼姿态 / gizmos, axis lock, undo/redo, delete/duplicate/hide, materials, bone poses |
| AI 优化 AI | Claude（`claude-opus-5-5`，结构化输出）或本地规则；减面、合并、贴图压缩等 / Claude or local rules: decimation, merging, texture compression… |
| 导出 Export | GLB（含烘焙动画），Khronos glTF Validator 检查 / GLB with baked animation, validated |
| 招式 Moves | 10 关节 Moon Rig、时间轴、关键帧、缓动、83 个预设、`.moonmove` / `.moonmoves` |
| 看视频模仿 Video | MediaPipe Pose Landmarker → One Euro → 重定向 → 命中帧 → 关键帧精简 |

## 与 iOS 版 / Moon Action 的格式兼容 / Format compatibility

- 招式文件 `*.moonmove`（`"format": "moonaction.move"`）和招式包 `*.moonmoves`（`"format": "moonaction.moves"`）使用与 iOS 版 Moon Studio、Moon Action **完全相同**的 v1 格式，见 [docs/moonmove-format.md](docs/moonmove-format.md)。Android 导出的文件可以直接导入 iOS 版和 Moon Action，反之亦然。
  Move files and packs use **exactly the same** v1 format as Moon Studio for iOS and Moon Action ([docs/moonmove-format.md](docs/moonmove-format.md)); files move freely between the apps.
- 输出风格也一致：键排序、两空格缩进、数值保留 4 位小数；校验规则（ID、关键帧数、时间递增、角度 / 位移范围、命中帧）与 Moon Action 导入时相同——通过校验的文件 Moon Action 一定能导入。
  Output style matches too (sorted keys, 2-space indent, 4-decimal rounding), and validation mirrors Moon Action's importer, so anything that passes imports into the game.
- 关节值是 SceneKit `simdEulerAngles` 约定（x 俯仰、y 偏航、z 翻滚，q = qz·qy·qx），面朝 +Z、左侧 +X。动画器（`MoveEvaluator`）逐行移植自 Moon Action，打击感加工相同：命中前蓄力 ×1.3、命中帧过冲 ×1.18 并前冲 0.07 m、收势 +0.04 s。
  Joint values use the SceneKit `simdEulerAngles` convention; the animator is a line-by-line port of Moon Action's, with the same juice.
- 内置的 83 个招式与 iOS 版共用 `MoonActionPresets.moonmoves`。
  The 83 built-in moves share iOS's `MoonActionPresets.moonmoves`.
- 导出的 GLB 是标准 glTF 2.0，可用于 Tripo / Unity / Blender / Moon Action / iOS 版 Moon Studio。
  Exported GLBs are standard glTF 2.0.

## 架构 / Architecture

```
core/     纯 Kotlin（JVM）：招式格式、Moon Action 动画器、人偶、视频→招式、重定向、
          场景模型、glTF/FBX/OBJ/STL/PLY 读取、嗅探、ZIP、体检、优化、减面、GLB 导出、Claude
          Pure Kotlin: moves, animator, retargeting, scene model, loaders, analyzer, optimizer, exporter, Claude
native/   libmoonnative（C/C++，NDK + 宿主机）：ufbx + moon_fbx.c（与 iOS 相同）、Draco 解码、meshopt 解码、JNI
app/      Android App：Compose 界面、Filament 视口、MediaPipe、SAF、FileProvider
```

`core` 的单元测试在 JVM 上运行（会用 CMake 编译宿主机版本的 `libmoonnative`），覆盖与 iOS 测试相同的断言：Tripo 风格 GLB 各变体、Samba FBX ZIP、格式嗅探、`.moonmove` 往返、动画器数值、视频模仿合成测试、GLB 导出往返。`app` 的仪器测试在模拟器上用 NDK 编译的库再跑一遍，并检查 Filament 能加载渲染用的 GLB。
Core unit tests run on the JVM against a host build of `libmoonnative` and mirror the iOS assertions; instrumented tests repeat them on an emulator with the NDK build and check Filament loads the render GLB.

## 构建 / Build

```bash
# 只跑 core 测试（不需要 Android SDK；需要 cmake + ninja）
# Core tests only (no Android SDK needed; needs cmake + ninja)
MOON_CORE_ONLY=1 ./gradlew :core:test

# App（需要 Android SDK 37 + NDK；构建时会下载 MediaPipe 姿态模型）
# App (needs Android SDK 37 + NDK; downloads the MediaPipe pose model at build time)
./gradlew :app:assembleDebug
./gradlew :app:connectedDebugAndroidTest
```

GitHub Actions（`.github/workflows/android.yml`）：core 测试 + glTF Validator、构建签名 APK、模拟器仪器测试，全部通过后在 `main` 上发布 `moonstudio-android-v<版本>` Release（正文为 [CHANGELOG.md](CHANGELOG.md)）。Release APK 用仓库密钥 `RELEASE_KEYSTORE_B64` 里的自签证书签名，保证后续版本可以覆盖安装。
CI runs core tests + validator, builds the signed APK, runs instrumented tests on an emulator, and publishes the `moonstudio-android-v<version>` release from `main`. The release APK is signed with a self-signed key from the `RELEASE_KEYSTORE_B64` secret, so updates install over earlier versions.

## 第三方 / Third-party

- [Filament](https://github.com/google/filament)（Apache-2.0）：渲染、gltfio
- [ufbx](https://github.com/ufbx/ufbx) 0.23.1（MIT / Unlicense），`native/third_party/ufbx`
- [Draco](https://github.com/google/draco) 1.5.7 解码器（Apache-2.0），`native/third_party/draco`
- [meshoptimizer](https://github.com/zeux/meshoptimizer) 解码器（MIT），`native/third_party/meshoptimizer`
- [MediaPipe Tasks Vision](https://developers.google.com/mediapipe)（Apache-2.0）：Pose Landmarker
- [Anthropic Java SDK](https://github.com/anthropics/anthropic-sdk-java)（MIT）
- kotlinx.serialization、Jetpack Compose、Material 3
