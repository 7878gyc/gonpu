# GoNPU

[![Android CI](https://github.com/7878gyc/gonpu/actions/workflows/android.yml/badge.svg)](https://github.com/7878gyc/gonpu/actions/workflows/android.yml)

面向 Android 骁龙设备的围棋客户端：**对弈 + AI 分析 + 引擎/模型管理**，引擎侧使用
[katago-npu-android](https://github.com/Fly143/katago-npu-android)（KataGo v1.19.0 的
Android NPU 引擎，arm64-v8a）。

> **非官方应用。** 本项目与 KataGo 项目、katago-npu-android 仓库作者无关联，名称与图标不使用
> "KataGo" 标识。项目的引擎与模型均来自上游开源发布，遵循其各自许可（见文末）。

## 当前状态

| 阶段 | 状态 |
| --- | --- |
| PRD（需求定稿 v1.2） | ✅ [docs/PRD.md](docs/PRD.md) |
| M0 技术方案（EngineGateway） | ✅ [docs/TECH-M0-EngineGateway.md](docs/TECH-M0-EngineGateway.md) |
| 工程骨架 + CI（本仓库起点） | ✅ Android 骨架（Kotlin + Compose）、`:engine` 纯 Kotlin 模块、GitHub Actions |
| M0 实现（引擎接入层） | ✅ 代码完成：核心层 + **App 调试页**；🧪 部分真机核对已完成（2009/分析命令已修） |
| M1 界面 | 🚧 第七版：**首次启动向导（PRD §5.1 五步：欢迎/设备检测/路线选择/模型获取/启动自检，可跳过可在设置重跑）** + **模型在线目录与下载器（§5.2.3：远端 models.json + ETag 缓存回退 + 镜像 + 断点续传 + 蜂窝确认 + 原子入库）**；其余同第六版；待真机验证 |

产品定位、功能范围与验收标准见 PRD；M0 的目标与真机核对清单见技术方案 §13。

## 仓库结构

```
docs/                   PRD 与技术方案
app/                    Android App（Jetpack Compose：底栏「对弈」GameScreen +「调试」DebugScreen，共用一个 ViewModel）
engine/                 纯 Kotlin 引擎接入层（无 Android 依赖，可 JVM 单测）
  game/                 GoGame：19 路围棋规则（提子/自杀/位置超级劫/悔棋/pass）
  process/              ProcessEndpoint 接口 + EngineProcess（真实进程/管道读线程）
  gtp/                  GtpSession：单活动事务、请求/流/取消/错误、空行终结
  analyze/              AnalyzeParser（行解析）+ AnalyzeState（帧累积）
  config/               EngineSettings / Timeouts + ConfigWriter（gtp.cfg 生成）
  model/                ModelValidator（与引擎 detectBackend 对齐的模型包校验）
  env/                  SocMapper（SoC→HTP）+ EnvProbe（运行库路径探测）
  failure/              FailureClassifier（stderr + 退出码归因）
  log/                  LogRing（环形日志）
  coord/                19×19 坐标（内部/GTP/SGF）
  EngineFacade.kt       门面：启动/就绪握手/请求/分析/搜索/取消/崩溃自动恢复
.github/workflows/      Android CI
```

M0 已按技术方案 §3 落地核心接口（`EngineFacade` / `GtpSession` / `EngineProcess` 等），
调试页（§16）已接入真实引擎；剩余：真机核对清单（§13.4）。

### 主页「分析」怎么用（zhizi-web 手机端布局与功能）

布局与交互参考 `zhizi-web` 手机端分析页（除「棋局分析」「鹰眼分析」外，其余 Tab 功能对齐）：

```
┌ 顶部紧凑栏：AI 分析 · 引擎状态 · [停止/开始分析] · [对弈 →] ┐
│                    棋盘（自适应居中）                      │
│ 第 N 手 · 轮黑/白                              状态小字     │
│ 实时速度 1,234 visits/s · 黑胜率 52.3%（随分析刷新；未运行时显示 —） │
├ 底部面板（▤ 展开/收起）────────────────────────────────────┤
│ Tab：棋局分析 | 落子树 | 胜率图 | 变化图 | 鹰眼分析        │
│  · 落子树（zhizi MoveTree 节点图）：主线横向延伸，分支在下方 │
│    虚线连接；节点显示手数（黑子/白子圆底），当前节点琥珀高亮  │
│    带脉冲光圈；点节点跳转，长按节点/右上「删除当前分支」删除  │
│    该分支及后续变化（确认弹窗）；自动滚动到当前节点          │
│  · 胜率图（默认）：横轴手数、纵轴黑方胜率（100/50/0 刻度、  │
│    50% 虚线）；数据为「扩展主线」= root→当前→首选子节点到叶  │
│    （分析区间渐变填充 + 琥珀折线 + 当前手琥珀点）；点击曲线   │
│    跳到对应节点；下方黑|白胜率条（百分比在条内，zhizi 配色）  │
│  · 变化图（zhizi AnalysisPanel compact）：双列候选卡片，按   │
│    「低先验/胜率损失大=红、第一=蓝、第二=黄、其余绿」配色；  │
│    卡片显示 序号 / 坐标 / 胜率(1位小数) / 目差(±) / visits； │
│    点卡片在棋盘上**预览**该候选的 PV（半透明棋子+虚线+手数， │
│    最多 10 手），再点取消；点棋盘对应点才真正落子形成分支；   │
│    下方「主要变化」显示第一候选 PV 前 10 手                   │
│  · 鹰眼分析：zhizi-web 为云端服务，本地离线版暂未提供（占位） │
├ 底部工具条：＋新棋谱 ▤面板 ⋯更多 [自动] … ◀ 手数 ▶ ┤
```

> 引擎未启动/加载中/失败/停止时，分析页会清空实时分析快照并同步状态文案（不会残留"分析中"或旧胜率/候选）。

- **落子全部走 `play` 指令**，默认黑白交替（可在「更多」/棋局分析里切手动颜色）；同一局面改点自动形成**并行分支**。
- **导航不再重放整谱**：引擎同步按树节点增量进行——前进只 `play` 一手、后退只 `undo` 一手、
  切换分支只 `undo` 1 手 + `play` 1 手；只有引擎重启/导入 SGF/清空/从对弈切回时才做一次
  `clear_board` + 逐手 `play` 的完整同步。
- **多分支并存**：每个树节点独立保存分析快照（胜率/目差/visits/前 15 候选），切回旧分支立即显示
  已记录的结果并继续分析；分析帧只写入发起它的节点，不会被旧局面覆盖。
- 「自动」：参考 zhizi-web 自动分析——当前节点已有分析结果时每 1.5s 沿主线前进一步，走到叶子自动停。
- 「⋯ 更多」：后退 5 步 / 前进 5 步 / 第一手 / 最后一手 / 删除当前分支 / 候选开关 / 形势开关 /
  导入 SGF / 保存 SGF / 保存带分析 SGF（LizzieYzy 兼容 `LZ/WV/DM/C`）。
- 配色对齐 zhizi DESIGN（背景 `#0F0F23`、面板 `#16213E`、强调 `#E8B931`、黑优 `#4A9EFF`）。

### 「对弈」页怎么用

1. 从「分析」页右上角「对弈 →」或底栏「对弈」进入；顶部「← 回分析」返回。未启动引擎时点状态条里「启动引擎」。
2. 对局参数由「设置」页控制（新局生效）：贴目 0.5–15.5（步进 0.5）、规则（中国/日本/AGA/新西兰）、玩家执子（黑/白）、
   让子 0–9（`fixed_handicap`，黑方摆子、白先）、双人本地对弈（无 AI，双方轮流落子）。
3. 引擎 Ready 后自动开新局；落子合法性本地先判，再 `play` 给引擎。AI 思考中可「取消思考」，之后「AI 走一手」继续。
4. **AI 强度**（设置页或对弈页快捷行）：
   - 时间档：3/5/10/20/30 s（`kata-time_settings absolute N`，每步重置时钟）；
   - 访问数档：300/1k/3k/10k（`kata-set-param maxVisits N`，切回时间档自动重置）。
5. 棋局控制：重开 / 悔棋 / 停一手 / 认输；「更多」：形势/候选开关、结束数子（估计）、导出对局 SGF。
   - **终局估计**：双方连续 pass 自动弹出，或点「结束数子（估计）」；展示 `scoreLead` 换算的黑/白领先目数估计，
     可「确认结束」（写入棋谱库）或「继续下」。v1.0 仅做估计展示，不做精确数子。
6. 叠加默认全关（候选/形势可在对弈页「更多」或设置页默认值调整）；胜率条与分析开关在顶部状态横条上。
7. 悔棋撤到你的回合；引擎崩溃自动重启并按本地棋局重放（含让子设定）。

### 「棋谱」页怎么用

- 对局结束（认输 / 确认结束 / AI 认输 / 重开上一局未完成）自动存 SGF 到 `files/sgfs/`（含 `RE`/`DT`/`KM`/`RU`）；
- 对弈每落一手自动写草稿 `_draft.sgf`（异常退出后在此显示「未完成对局（草稿）」）；
- 列表显示名称/日期/手数/结果；点击条目在「分析」页打开走查（导入的 SGF 也会存入棋谱库）；
- 顶部「导入 SGF」；每条可「删除」（二次确认）。

### 「设置」页怎么用（PRD §5.7）

- **对弈**：贴目、规则、玩家执子、让子、对局模式（人机/双人）、AI 强度（时间档/访问数档）— 新局生效。
- **分析**：刷新间隔（50/100/200/500 ms）、候选点数量（3–15）、默认显示形势、PV 长度（写入 `analysisPVLen`，重启生效）。
- **性能**（重启引擎生效）：搜索线程 1–8、NN cache 两种幂 2^16–2^21、Pondering。
- **引擎**：首次加载超时 120–600 s（重启生效）、调试页日志显示级别（ERROR/WARN/INFO/ALL，仅 App 侧过滤）。
- **入口**：模型库 → 模型页；调试与运行库 → 开发者工具箱（带返回按钮）。
- **关于**：版本、非官方声明与开源许可（MIT / Apache-2.0）、隐私说明；**恢复默认设置**。
- 所有设置持久化在 `SharedPreferences("gonpu")`，重启 App 保留；诊断报告附带调优/默认模型信息。

### 首次启动向导（PRD §5.1）

- 新安装且未配置模型时自动进入；底栏五个页签之外的全屏覆盖层，左上角「退出（仅浏览）」可随时离开，设置页可「重新运行首次启动向导」。
- 五步：**欢迎**（兼容性概要，可跳过）→ **设备检测**（系统/机型/ABI/SoC/运行库/TF Lite 状态，即时显示）→
  **路线选择**（DLC/SNPE、TFLite/QNN、仅 CPU Eigen；缺运行库的路线标红但可选，之后补库）→
  **获取模型**（目录按所选路线过滤，在线下载带进度/速度/取消/续传，蜂窝网络需确认；或 SAF 导入本地模型）→
  **启动自检**（启动引擎 → `name`/`version` → `kata-list-params` → 极短分析后取消；全绿自动标记完成，失败逐项给出细节）。
- 首次编译期间显示"首次加载 NPU 模型通常需要 1–2 分钟"提示；自检通过后不再自动出现。

### 模型在线目录与下载（PRD §5.2.3）

- **目录来源**：远端 `models.json`（默认源为 <https://raw.githubusercontent.com/7878gyc/gonpu/main/models/models.json>，
  即本仓库 `models/models.json`，随版本维护；可在设置页替换）。冷启动后台拉取一次；「模型」页顶部「在线模型目录」可随时刷新。
- **缓存与回退**：请求带 `If-None-Match`（ETag），304 沿用缓存并标注"缓存版"；失败一律回退本地缓存且**不清空**，
  无缓存显示"目录暂不可用：…（重试 / 检查目录地址）"；已安装模型的下载/对弈不依赖目录。
- **清单字段**：`schemaVersion`/`updatedAt`/`models[]`（id/name/desc/releaseTag/board/backend/requires/humanProfile/
  needsForceMaxNNSize/files[name,size,sha256,urls 主源+镜像]/license/source）；`schemaVersion` 高于 App 时提示更新并只读展示缓存。
- **下载**：顺序队列；HTTP Range 断点续传（`.part` 保留）；大小 + sha256（清单提供时）+ gzip/ELF 魔数校验；
  全部文件成功才原子入库到 `files/models/`，任一失败不留半成品包；显示进度/速度/文件序号；蜂窝网络需确认后开始；
  取消保留断点，重新下载从上次进度继续；镜像前缀对清单与文件下载均生效（设置页可配）。
- **默认清单**：包含上游 release 0.1.0 的 12 个模型包（SNPE 7 个：b18/b28/tf3-b10/tf3-b11/9 路/M2/humanv0；
  TFLite 5 个：b10/b15/b20/b40/b60），精确大小与下载地址随清单下发。

### 模型页与 HumanSL

1. 底栏「模型」：列出模型包（`.bin.gz` + 同名 `.dlc`/`.tflite`），显示后端/存根/可运行/大小/是否默认/调优状态；
   支持「导入模型文件(可多选)」「刷新」「设为默认」「删除」。
2. **默认模型**：「设为默认」会持久保存（SharedPreferences），下次打开 App 自动选中该模型并用它启动引擎；
   模型卡显示「默认」标记；删除默认模型会清除该设置并回退到自动发现。
3. **自动调优（genconfig）**：每个模型卡片有「自动调优」——调用引擎自带 `libkatago.so genconfig`
   （30 visits 基准）生成 cfg，一个模型对应一份 `files/tuned/<模型>.cfg`：
   - 调优前需停止引擎（独占 NPU）；调优过程实时显示 genconfig 日志，可取消（最长 15 分钟超时）；
   - 调优结果按模型保存；启动该模型时自动与运行时必需项合并（日志/规则/贴目/模型约束由 App 接管，
     `numSearchThreads`、`nnCacheSizePowerOfTwo`、`nnMutexPoolSizePowerOfTwo` 等性能项采用调优值）；
   - 模型卡显示「已调优：线程 N · 缓存 2^M」，可「查看 cfg」「清除调优」（删除结果即回退默认配置）。
4. **HumanSL 人味模型（humanv0）**：当前模型需要人味段位时出现段位选择（`rank_20k…rank_9d`、`preaz_20k…preaz_9d`），
   选择后写入 cfg 的 `humanSLProfile`；未选段位时点启动会被拦下并提示。

### M0 调试页怎么用

1. 安装 debug APK（CI 产物，或 `./gradlew :app:assembleDebug`）。
2. 模型二选一：
   - **推荐（免权限）**：调试页点「选择模型文件(可多选)」，一次选中 `.bin.gz` 与同名 `.dlc`/`.tflite`，
     App 会复制到私有 `filesDir/models/` 并自动填好路径；
   - 或 adb 推到 App 外部私有目录（此目录应用自身读取**不需要**存储权限）：
     ```bash
     adb push kata1-b18c384nbt-*.bin.gz  /sdcard/Android/data/com.gonpu.app/files/models/model.bin.gz
     adb push kata1-b18c384nbt-*.dlc     /sdcard/Android/data/com.gonpu.app/files/models/model.dlc
     ```
   - 若模型放在 /sdcard 自由目录（Android 10–12），可用「申请存储权限」按钮后再填路径。
   - App 启动时会自动扫描这两个目录下的 `*.bin.gz`。
3. 打开 GoNPU → 调试页：顶部显示状态 / PID / SoC·HTP；模型卡会实时做包校验（后端、存根/真权重、
   是否可运行、是否需要 `gtpForceMaxNNSize` / `humanSLProfile`）。
4. **运行库（重要）**：部分新机型（如 OnePlus 11 / Android 17）没有预装 SNPE 那套库
   （只有 QNN），而且只导 `libSNPE.so` + stub + skel 这几个文件会让 SNPE 2.51 去加载系统预装
   的不同版本 QNN 库，在 Build 阶段报错 2009
   （`QnnGraph_create() failed; QNN_COMMON_ERROR_LOADING_BINARIES`）。处理：
   - PC 上把 [`runtime.7z`](https://github.com/Fly143/katago-npu-android/releases/download/0.2.1/runtime.7z)
     解压出来（用 7-Zip；它用了 7z 的 ARM64 BCJ 过滤器，手机端纯 Java 解不了）。
   - 把解压目录里的 `runtime/lib/arm64-v8a/` 与 `runtime/hexagon/v73/`（按你机型 HTP 版本选目录）
     整个传到手机，如 `/sdcard/Download/runtime/`（含子目录）。
   - 调试页点 **「选文件夹导入运行库」**（推荐，只需授权一次目录）：在系统文件选择器里选中
     `runtime` 或包含它的上级目录（如 `Download`），点「使用此文件夹」允许访问，App 递归扫描
     并导入其中所有 `.so` / `.cat`（无用的大库自动跳过，已存在且大小相同的文件跳过）。
     - 也可以点「选文件(多选)」，分别全选 `lib/arm64-v8a` 与 `hexagon/v73` 里的文件导入。
   - App 按 **ELF 架构**自动归位（不依赖文件名）：ELF64/AArch64 → `files/runtimes/`；
     ELF32/QDSP6 与 `.cat` → `files/runtimes/hexagon/`，并镜像到 `models/hexagon/`；
     同时从 `/vendor/lib64` 复制 `libcdsprpc.so` 到 `files/lib/`。
     同名但架构不同的文件（如 `libQnnSystem.so` 两处都有）也能正确分开。
   - 状态行变「运行库: 就绪（host 50 / hexagon 17 · HTP v73）」即可启动。
   - 为什么必须导完整：`runtime.7z` 是一套版本一致（QAIRT 2.51）的库；只导几个文件时，SNPE
     会从 `/vendor/lib64` 取到系统自带的不同版本 QNN/QnnSystem，混用会触发 2009。
5. **崩溃自动记录**：应用闪退会把堆栈写入 `files/logs/last_crash.txt`，下次打开调试页顶部直接显示
   「上次崩溃记录」，可一键复制发给开发者。
4. 点「启动」：首次加载 NPU 模型可能 1–2 分钟，页面会显示已等待秒数与提示；成功后状态变 Ready。
5. 按钮依次可验证：`name/version`、`新局(19)`、`落子 B D4`、`撤销`、`开始分析`/`停止分析`、
   `AI 想一手`/`取消思考`、`杀进程(-9)`（验证崩溃检测与自动恢复）、`导出诊断`（生成可复制报告）。
6. 输入框可发任意普通 GTP 命令；「缩短超时」开关把启动 300s/命令 10s 降到 15s/3s 便于验证失败路径。

## 构建

前置：JDK 17、Android SDK（`ANDROID_HOME`），或直接交给 CI。

```bash
# JVM 单测（无需 Android SDK）
./gradlew :engine:test

# Debug APK（需 Android SDK；APK 需要引擎二进制才可在真机运行）
./gradlew :app:assembleDebug
```

引擎二进制 `libkatago.so`（PIE 可执行文件，8.5 MB）**不入库**。CI 会自动从上游
release `0.3.0` 下载到 `app/src/main/jniLibs/arm64-v8a/`（该目录已加入 `.gitignore`）。
本地构建想带引擎时：

```bash
mkdir -p app/src/main/jniLibs/arm64-v8a
curl -fL -o app/src/main/jniLibs/arm64-v8a/libkatago.so \
  https://github.com/Fly143/katago-npu-android/releases/download/0.3.0/libkatago.so
chmod 755 app/src/main/jniLibs/arm64-v8a/libkatago.so
```

CI（[android.yml](.github/workflows/android.yml)）在每次 push / PR 时执行：

1. 下载引擎二进制并校验是 ELF；
2. `./gradlew :engine:test`（单测）；
3. `./gradlew :app:assembleDebug`（产出 debug APK：约 13 MB，引擎与 dex 均压缩存储、安装时解压）；
4. 上传 APK 与测试报告为构建产物（Actions → 对应运行 → Artifacts）；
5. 推送 Telegram 构建通知：**先发文本消息**（标题带仓库名、分支、提交、产物名、运行链接），
   再把 **APK 作为附件发送**（`gonpu-debug-<短sha>.apk`，附简短 caption）。附件为单次上传并带
   超时/低速保护，失败只记 warning 不影响构建（文本里始终带 Artifacts 提示）。

### Telegram 构建通知

非 PR 的构建（push `main`、手动触发）结束后自动向 Telegram 推送；未配置时自动跳过，不影响构建。
变量放在仓库 **Settings → Secrets and variables → Actions**：

| Secret | 必填 | 说明 |
| --- | --- | --- |
| `TELEGRAM_BOT_TOKEN` | 是 | BotFather 给的 bot token（`123456:ABC...`） |
| `TELEGRAM_CHAT_ID` | 是 | 目标会话 id：私聊找 [@userinfobot](https://t.me/userinfobot)，群组填负数 id（或 `-100...` 超级群） |
| `TELEGRAM_MESSAGE_THREAD_ID` | 否 | 发到论坛群某个话题（topic）时填该话题 id |

推送内容（两步，避免大文件上传拖住整个 job）：

1. **文本消息**（`sendMessage`，小请求，通常 1 秒内到达）
   - 标题：`✅ 7878gyc/gonpu · 构建成功`（带仓库名，便于一个群接多个仓库的 CI）
   - 正文：仓库、分支、提交链接与说明、触发事件/人、APK 文件名与大小、运行链接
   - 若构建失败：`❌ 7878gyc/gonpu · 构建失败`，不含附件
2. **APK 附件**（`sendDocument`，仅在构建成功且有 APK 时）
   - 文件名 `gonpu-debug-<短sha>.apk`（约 13 MB；Bot API 上限 50 MB），caption 带仓库名/分支/提交
   - 单次尝试：`--connect-timeout 15 --max-time 300 --speed-limit 2048/speed-time 60`
     （流式上传太慢或卡死会尽早失败，不重试；失败记 warning，APK 仍可在 Actions Artifacts 下载）
   - GitHub runner 到 Telegram 的大文件上传可能较慢；本地/一般网络下 13 MB 远小于 300s 预算。

命令行配置（也可在网页上配置）：

```bash
gh secret set TELEGRAM_BOT_TOKEN --repo 7878gyc/gonpu --body "123456:ABC..."
gh secret set TELEGRAM_CHAT_ID   --repo 7878gyc/gonpu --body "-1001234567890"
# 可选
gh secret set TELEGRAM_MESSAGE_THREAD_ID --repo 7878gyc/gonpu --body "42"
```

> 注意：bot 需与你指定的 chat 有过互动（私聊先 `/start`，群组把 bot 拉进群并允许发言），
> 否则 Telegram 会返回 `chat not found` / `Bad Request`。通知步骤失败只记 warning，不会把构建标红。

## 许可与归属

- 本项目代码与文档：MIT（见 [LICENSE](LICENSE)）。
- KataGo：MIT，Copyright 2025 David J Wu。
- katago-npu-android（引擎）：MIT（基于 KataGo 的 Android NPU 移植）。
- 模型权重与运行库（`runtime.7z` 等）来自上游发布，遵循其各自许可；高通的
  `libSNPE.so`、`libQnn*.so`、Skel 等专有库**不随本仓库或 APK 分发**。
