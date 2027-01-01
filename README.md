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
| M1 界面 | 🚧 第一版：**主页「分析」**（自由摆子 + 实时胜率/候选/形势/PV，`set_position` + `kata-analyze`）+ 入口「对弈」（人黑机白、悔棋/停手/认输）+「调试」；待真机验证 |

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

### 主页「分析」怎么用

1. 打开 App 默认进入「**分析**」页（底栏三页签：分析 / 对弈 / 调试）。
2. 引擎未启动时点顶部「启动引擎」；Ready 后会自动对当前局面开始分析（空棋盘也可以分析）。
3. 点棋盘空点摆子（当前刷子颜色，底部可切「黑子/白子」），点已有子删除；「撤销」「清空」用于编辑。
4. 用「轮黑行棋 / 轮白行棋」指定行棋方（分析视角与胜率/形势归属都随之换算成黑方视角展示）。
5. 每次改局面约 120 ms 后自动重算：引擎侧用 `boardsize 19` + `komi 7.5` + `kata-set-rules Chinese`
   + `set_position B D4 W Q16 …`（空盘用 `clear_board`）一次性下发布局，再发
   `kata-analyze <B|W> 10 rootInfo true ownership true pvVisits true maxmoves 5`。
   - 若摆出无气棋子，`set_position` 会被引擎拒绝并在状态行提示；
   - 叠加显示：胜率条（黑/白胜率 + scoreLead）、候选前 3 圆标（胜率数字）、ownership 半透明形势块、
     下方候选摘要（胜率 / visits / PV 前 6 手）；「分析/形势/候选」可分别开关。
6. 右上角「**对弈 →**」（或底栏「对弈」页签）进入对弈；再切回分析时引擎棋盘会被重置回分析局面。

### 「对弈」页怎么用

1. 从「分析」页右上角「对弈 →」或底栏「对弈」进入；若引擎未启动，点顶部卡片里的 **「启动引擎」**
   （模型路径/运行库在「调试」页准备好；首次加载 NPU 模型 1–2 分钟内）。
2. 引擎 Ready 后会自动开新局：你执黑，点击棋盘落子（本地先判提子/自杀/劫，再同步给引擎）。
3. 你落子后 AI（白）自动思考并落子；**AI 每步上限** 可选 2s / 5s / 10s / 20s（通过
   `kata-time_settings absolute N` 每步重置时钟）。AI 思考中点「取消思考」可中断，之后点
   「AI 走一手」继续。
4. 棋盘叠加：
   - **胜率条**：黑/白胜率（来自 `rootInfo.winrate`，已从行棋方视角换算成黑方视角）+ scoreLead；
   - **候选点**：前 3 个候选画成带胜率数字的圆标（蓝色描边）；
   - **形势**：`ownership` 半透明色块（黑/白归属），可分别用「分析/形势/候选」按钮开关。
5. 悔棋会撤到你的回合（AI 的最后一手一起撤）；「停一手」= pass；「认输」结束本局。
6. 若引擎崩溃会自动重启并重放本地棋局（`resyncAfterRecovery`）。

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
