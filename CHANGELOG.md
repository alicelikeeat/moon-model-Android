# Moon Studio for Android 更新记录 / Changelog

已签名 APK（arm64-v8a + x86_64，Android 8.0+），下载后直接安装（需要允许「安装未知来源应用」）。
Signed APK (arm64-v8a + x86_64, Android 8.0+). Download and install directly (allow "Install unknown apps").

## 1.1.0

### 导入动画到模型 / Add animation to a model
- 模型详情 › 动画 › 「导入动画到模型」：选一个只含动画的文件（Mixamo「Without Skin」FBX、ZIP 或另一个 GLB），按骨骼名字把动画加到当前模型上
  Model › Animation › "Add animation to model": pick an animation-only file (Mixamo "Without Skin" FBX, a ZIP or another GLB) and its clips are added to the current model by bone name
- 自动忽略 `mixamorig:` 等命名空间前缀和大小写；两边单位不同（cm / m）时自动换算平移
  Namespace prefixes such as `mixamorig:` and letter case are ignored; translations are converted when the units differ (cm / m)
- 同名动画自动改名；可以逐段删除；导入、删除都能撤销
  Duplicate clip names are renamed; clips can be deleted one by one; both are undoable
- 保存后写进 `edited.glb`，「导出 GLB」得到带全部动画的单个文件
  Save writes them into `edited.glb`, and Export GLB gives a single file with every clip
- 骨骼对不上（同名节点不到一半）时拒绝并说明原因
  Rejected with an explanation when the skeletons don't match (fewer than half the nodes share names)

## 1.0.0

iOS 版 Moon Studio 1.3.0 的原生 Android 移植（Kotlin + Jetpack Compose + Filament）。
A native Android port of Moon Studio for iOS 1.3.0 (Kotlin + Jetpack Compose + Filament).

### 模型库 / Library
- 从文件管理器导入（Storage Access Framework，可多选，带上 glTF 的 `.bin` 和贴图、OBJ 的 `.mtl`），也可以在其他 App 里「用 Moon Studio 打开」
  Import with the system file picker (multi-select, with glTF `.bin`/textures and OBJ `.mtl`), or "Open with Moon Studio" from other apps
- 格式：GLB / glTF（含 Draco、Meshopt 压缩和 WebP 贴图，即 Tripo 等 AI 工具的导出）、FBX（ufbx，与 iOS 版同一份 `moon_fbx.c`）、OBJ、STL、PLY、ZIP（自动解压并挑选主模型，例如 Tripo / Mixamo 的 FBX 包）
  Formats: GLB / glTF (Draco, Meshopt, WebP — what Tripo and other AI tools export), FBX (ufbx with the same `moon_fbx.c` as iOS), OBJ, STL, PLY, ZIP (auto-extracts and picks the main model, e.g. Tripo / Mixamo FBX packs)
- 按文件内容识别真实格式，扩展名错误也能打开；下载失败的网页和空文件会给出具体原因
  Detects the real format from the contents, so mislabeled files still open; expired downloads and empty files are explained
- 缩略图、评分、搜索、按格式筛选、收藏、重命名、复制、删除、分享
  Thumbnails, scores, search, format filter, favorites, rename, duplicate, delete, share

### 查看与体检 / Viewer and report
- Filament 渲染（PBR、蒙皮、动画），单指旋转、双指缩放平移
  Filament rendering (PBR, skinning, animation); one finger orbits, two fingers zoom and pan
- 体检：三角面、顶点、Draw Call、材质（含重复材质）、贴图尺寸和显存、骨骼、每顶点影响数、变形目标、动画、尺寸和落地情况，按目标平台打 0–100 分
  Report: triangles, vertices, draw calls, materials (incl. duplicates), texture sizes and memory, bones, influences, morph targets, animations, size and grounding, scored 0–100 per target

### 手指编辑 / Finger editing
- 视角 / 移动 / 旋转 / 缩放工具，单指拖动直接变换选中物体，可锁定 X / Y / Z 轴；选中框与坐标轴
  View / Move / Rotate / Scale tools: drag with one finger to transform the selection, optional X / Y / Z lock; selection box and axes
- 撤销 / 重做（连续拖动合并为一步）；删除 / 复制 / 隐藏；节点树、材质、骨骼姿态
  Undo / redo (continuous drags merge into one step); delete / duplicate / hide; node tree, materials, bone poses
- 编辑结果另存为 `edited.glb`，原始文件不会被覆盖，随时可以还原
  Edits are saved to `edited.glb`; the original is never overwritten and can be restored

### AI 优化 / AI optimization
- Claude（默认 `claude-opus-5-5`，结构化输出）根据体检报告生成方案；没有 API Key 时用本地规则
  Claude (`claude-opus-5-5` by default, structured outputs) plans from the report; local rules work without an API key
- 动作：清理空节点、合并重复材质、静态网格减面（顶点聚类，不动蒙皮网格）、缩小 / 压缩贴图、统一尺寸、落地居中；执行后可撤销
  Actions: remove empty nodes, merge duplicate materials, decimate static meshes (vertex clustering, skinned meshes untouched), downscale / compress textures, normalize scale, ground and center; all undoable
- API Key 在「设置」里填写，用 Android Keystore 加密保存；只发送统计数据，不上传模型文件
  Enter your API key in Settings (encrypted with the Android Keystore); only statistics are sent, never the model file

### 导出 / Export
- GLB：网格、PBR 材质与嵌入贴图、骨骼蒙皮、动画（按 30 fps 烘焙），CI 中用 Khronos glTF Validator 检查
  GLB with meshes, PBR materials and embedded textures, skinning and baked animation (30 fps), checked in CI with the Khronos glTF Validator

### 招式编辑器 / Move editor
- 与 Moon Action 骨架一致的 10 关节人偶；点关节选中，单指拖动摆姿势（可锁轴），身体位移 / 转身 / 空翻
  10-joint mannequin matching Moon Action; tap a joint and drag to pose (optional axis lock), body lunge / turn / flip
- 时间轴：拖动关键帧、命中帧、缓动（含「爆发」打击曲线）、0.1×–1× 慢放、循环；靶子受击反应、顿帧、震屏
  Timeline: drag keys, impact marker, easing (incl. the snap strike curve), 0.1×–1× slow motion, loop; target dummy reactions, hit-stop, shake
- 移植了 Moon Action 的动画器（蓄力 ×1.3、命中过冲 ×1.18、前冲 0.07 m、收势），预览与游戏一致
  Moon Action's animator ported (×1.3 wind-up, ×1.18 overshoot, 0.07 m lunge, settle) so the preview matches the game
- 83 个内置招式模板；导入 / 导出 `.moonmove`、`.moonmoves`（格式与 iOS 版、Moon Action 完全一致）
  83 built-in templates; import / export `.moonmove` and `.moonmoves` (identical format to iOS and Moon Action)

### 看视频模仿 / Learn a move from a video
- MediaPipe Pose Landmarker（3D world landmarks）逐帧识别，在设备上运行
  MediaPipe Pose Landmarker (3D world landmarks), frame by frame, on device
- One Euro 滤波、肩髋摆动 + 扭转重定向、命中帧检测与受击反应推测、关键帧精简（算法与 iOS 版相同）
  One Euro filtering, swing + twist retargeting, impact detection with a guessed hit reaction, keyframe reduction (same algorithms as iOS)

## 已知限制 / Known limitations
- 不支持 USD / USDZ / SCN（iOS 专有格式），请导出 GLB
  USD / USDZ / SCN (iOS-only formats) aren't supported; export GLB
- FBX 的粗糙度 / 金属度贴图按数值导入；每顶点最多 4 个骨骼影响；暂不导入表情变形
  FBX roughness / metalness maps import as values; up to 4 bone influences; morph targets not imported yet
- 导出 GLB 不包含变形目标（morph target）
  GLB export doesn't include morph targets
- 视频模仿的前后位移（深度）来自单摄像头估计，精度有限
  Depth movement in video imitation is estimated from a single camera and is approximate
