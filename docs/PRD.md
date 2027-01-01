# KataGo 引擎（Android NPU）配套 GUI 产品需求文档（PRD）

| 项目 | 内容 |
| --- | --- |
| 产品工作名 | GoNPU（暂定；**不使用上游 KataGo 名称与标识作为应用名/包名**，发布前最终定名） |
| 包名 | `com.gonpu.app`（暂定，发布前确认域名归属） |
| 文档版本 | v1.2（需求定稿 + M0 契约勘误同步） |
| 文档日期 | 2027-01-01 |
| 状态 | 需求定稿，决策已全部确认；未进入开发 |
| 关联技术方案 | `TECH-M0-EngineGateway.md`（M0 引擎接入层技术方案） |
| 关联仓库 | [Fly143/katago-npu-android](https://github.com/Fly143/katago-npu-android)（引擎侧，只读依赖） |
| 引擎基线 | KataGo v1.19.0 + LiteRT/QNN、SNPE、Eigen 三后端（Android arm64-v8a） |
| 目标平台 | Android（原生 Kotlin + Jetpack Compose） |

---

## 目录

1. [背景与目标](#1-背景与目标)
2. [产品定位与用户](#2-产品定位与用户)
3. [范围与版本规划](#3-范围与版本规划)
4. [技术约束与引擎集成契约](#4-技术约束与引擎集成契约)
5. [功能需求](#5-功能需求)
6. [信息架构与页面](#6-信息架构与页面)
7. [关键流程](#7-关键流程)
8. [数据与配置设计](#8-数据与配置设计)
9. [非功能需求](#9-非功能需求)
10. [错误与提示矩阵](#10-错误与提示矩阵)
11. [合规、隐私与许可](#11-合规隐私与许可)
12. [里程碑与验收](#12-里程碑与验收)
13. [风险与决策记录](#13-风险与决策记录)
14. [附录](#14-附录)

---

## 1. 背景与目标

### 1.1 引擎现状（研究结论）

`katago-npu-android` 是**只有引擎、没有 App** 的仓库：它把 KataGo 的 MCTS 搜索与 GTP 协议封装成一个 Android arm64 PIE 可执行文件，改名 `libkatago.so` 放进 APK 的 `lib/arm64-v8a/`。一个二进制内同时编译三个神经后端，运行时按模型文件自动分派：

| 优先级 | 模型文件形态 | 后端 | 运行时依赖 |
| --- | --- | --- | --- |
| 1 | `.bin.gz` 且为真实权重（≥ 1 MB，解压后是合法 float32 权重） | Eigen（CPU） | 无外部运行库 |
| 2 | `.bin.gz` 存根 + 同名 `.dlc` | SNPE（HTP） | `libSNPE.so`、`libSnpeHtpV<NN>Stub.so`、`libSnpeHtpV<NN>Skel.so`（设备预装，专有） |
| 3 | `.bin.gz` 存根 + 同名 `.tflite` | TFLite + QNN（NPU） | `libtensorflowlite.so`（Apache-2.0，需自备）、`libQnnTFLiteDelegate.so`（专有）、`libQnnHtp*.so` + Skel |
| 4 | 以上都没有 | Eigen（回退） | 无 |

关键事实：

- **进程模型**：宿主通过 stdin/stdout 与引擎子进程走 **GTP 文本协议**（含 KataGo 扩展命令）。不是 JNI 同进程调用。理由：崩溃隔离、内存隔离、可直接读管道调试。
- **宿主 App 责任**（仓库明确不提供）：模型文件落盘与同名配对、运行库分发与加载路径（`ADSP_LIBRARY_PATH`）、GTP 配置生成、首次加载 HTP 的超时/进度提示、**持续读取 stdout/stderr 防止 64 KB 管道死锁**。
- **首载代价**：大 transformer 模型首次在 HTP 上 online prepare 需 **1–2 分钟**，不可简单按普通命令超时处理。
- 真机验证平台：小米 13 Pro（**SM8550 / HTP v73**）；HTP 版本与 SoC 对照关系（v68–v81）已在仓库 README 给出，可作为 App 内兼容性判断依据。
- 模型资产：Release 提供 DLC 路线（b18 56 MB、b28 151 MB、M2、humanv0、kata9x9、TF3 系列）与 TFLite 路线（b10 3.0 MB、b15 9.7 MB、b20 22.7 MB、b40 45.1 MB、b60 104.6 MB），以及 `runtime.7z`（118 MB 运行库合集）。
- 能力接口：`genmove`、`kata-analyze`（流式候选点/胜率/目差/PV/ownership）、`kata-search_analyze_cancellable`（带分析流且可取消、不落子）、`kata-genmove_analyze`、`kata-search_cancellable`、`kata-raw-nn`、`kata-set-param`/`kata-get-param`/`kata-list-params`、`kata-benchmark` 等。

### 1.2 要解决的问题

引擎目前只能通过 adb 推文件、手写 `gtp.cfg`、盯命令行调试。普通用户无法使用，开发者也缺少可视化的模型/运行库管理与问题定位手段。需要一个 Android 宿主 App，把"引擎能跑"变成"用户能下棋、能复盘、能自诊断"。

### 1.3 产品目标与成功指标

| 目标 | 成功指标（v1.0） |
| --- | --- |
| 零命令行可完成首次配置 | 新装用户从打开 App 到完成第一手人机对弈，全程不接触 adb；向导完成率 ≥ 90%（测试环境） |
| NPU 引擎稳定可用 | 连续 30 分钟人机对弈 + 分析不崩溃；引擎异常退出后 30 s 内自动恢复并可继续落子 |
| 理解引擎状态 | 用户可在 2 次点击内看到"当前后端 / 模型 / 运行库是否就绪 / 失败原因与修复指引" |
| 分析体验达标 | 分析模式流式胜率/候选点刷新延迟 ≤ 300 ms（相对引擎输出），棋盘渲染 ≥ 50 fps |
| 模型管理闭环 | 支持手动导入与在线下载（远端可更新目录）两条路径；导入校验失败给出可操作的原因，不产生半成品目录 |

---

## 2. 产品定位与用户

### 2.1 一句话定位

**面向 Android 骁龙设备的三合一围棋客户端**：以 NPU KataGo 引擎为核心，提供**对弈**（人机/双人）、**AI 分析复盘**，以及**引擎与模型管理工具箱**。

### 2.2 目标用户与核心场景

| 用户 | 场景 | 关键诉求 |
| --- | --- | --- |
| 普通围棋爱好者（主） | 手机上下棋，用 AI 复盘 | 开箱即用、棋力强、界面顺手；不关心模型与库 |
| 进阶玩家 / 围棋老师 | 导入自己的 SGF，逐手分析、看形势与候选点 | 分析可信、形势图、PV 预览、胜率曲线 |
| 引擎开发/折腾者（次） | 验证模型与后端、对比速度、抓日志、调参 | 诊断面板、GTP 控制台、基准测试、原始日志导出 |

### 2.3 术语

| 术语 | 含义 |
| --- | --- |
| 模型包 | App 内一组同目录同名的 `*.bin.gz` + 可选 `*.dlc`/`*.tflite`，是引擎可加载的最小单位 |
| 存根（stub） | 仅含网络描述符元数据的 `.bin.gz`（几 KB），**必须**有同名加速文件才能用 NPU；只有存根无加速文件时引擎回落 Eigen 并失败 |
| 真权重 | 含完整 float32 权重的 `.bin.gz`，可单独走 Eigen CPU |
| 引擎进程 | `libkatago.so gtp …` 启动的独立进程，warm 后常驻 |
| 首次编译 | 引擎首次加载 NPU 模型时的 HTP online prepare，耗时 1–2 分钟 |

---

## 3. 范围与版本规划

### 3.1 v1.0 范围（P0，本文档重点）

- **首次启动向导**：设备检测 → 路线选择 → 模型获取（下载/导入）→ 运行库补齐 → 启动自检。
- **模型管理**：导入（SAF）、在线目录与下载（目录远端更新，不内置）、校验、列表、删除、切换当前模型、占用统计。
- **运行库与环境诊断**：SoC/HTP 检测、预装库检测、TFLite 运行库与 QNN delegate 导入、诊断报告导出。
- **对弈（19 路）**：人机（执黑/执白、让子、贴目、规则）、双人本地；落子合法性、提子、悔棋、认输/终局；AI 思考档位（时间/访问数）。
- **实时分析**：胜率条、目差、候选点 Top-N（访问数与胜率）、PV 预览、思考中流式刷新；分析模式可逐手走查；ownership 形势显示。
- **棋谱**：SGF 导入/导出/最近棋局；对局自动保存记录。
- **引擎设置**：思考预算、规则贴目、线程、pondering、日志级别、重置默认。
- **开发者工具箱（基础）**：引擎状态与日志查看、原始 GTP 控制台、基准测试（`kata-benchmark`）、诊断报告。
- **稳定性**：管道持续消费、看门狗、崩溃自动重启与局面恢复、切后台/来电中断恢复。

### 3.2 v1.1 及以后（P1/P2，不在本次交付）

| 版本 | 内容 |
| --- | --- |
| v1.1 | 9/13/15 路及自定义棋盘；humanv0 人味模型与 `humanSLProfile` 档位；多次悔棋与分支变化图；后台分析（前台服务） |
| v1.2 | 棋力评测/升降级、题目/诘棋模式、分析结果嵌入 SGF 注释、`kata-raw-nn` 可视化、多引擎并发/后台分析队列 |
| 远期 | 在线对战、云同步、棋谱库统计、自对弈生成 |

### 3.3 明确不做（v1.0）

- 不做账号系统、云同步、联网对战、社区。
- 不内置任何高通专有运行库（`libSNPE.so`、`libQnn*.so`、Skel 等），不绕过许可分发。
- 不自行训练/量化模型；不内置模型转换工具链。
- 不做 9 路专用模型在 19 路棋盘上的适配（引擎侧已限制）。
- 不自动下载运行库到系统目录，不引导 root、不修改 `/vendor`。

---

## 4. 技术约束与引擎集成契约

> 本章是工程实现的硬约束，功能设计不得违背。

### 4.1 运行环境

| 项 | 要求 |
| --- | --- |
| ABI | `arm64-v8a` only（引擎为 aarch64 PIE）；APK 只打 `arm64-v8a` |
| minSdk | 29（Android 10，已确认）。理由：从应用 native 库目录执行文件、分区存储与 SAF 行为一致；`extractNativeLibs` 需为 `true` 使引擎以真实文件落盘可执行 |
| targetSdk | 跟随当年 Play 要求（≥ 34） |
| 设备 | 骁龙 8 系优先（HTP v68–v81）；非骁龙/非 8 系允许安装但降级提示"仅 CPU 回退，速度很慢" |
| 引擎二进制 | 放 `src/main/jniLibs/arm64-v8a/libkatago.so`（保持 PIE 可执行，不 `System.load`） |

### 4.2 目录约定（App 私有目录，由 App 进程创建）

```
filesDir/
├── engine/
│   ├── gtp.cfg                 # App 生成，每次启动重建
│   └── gtp.lock / 临时文件
├── models/
│   └── <modelId>/              # 一个模型包一个目录
│       ├── <name>.bin.gz       # 必需（存根或真权重）
│       ├── <name>.dlc | .tflite  # 可选，同名
│       └── hexagon/            # 可选，模型专属 skel
├── runtimes/
│   ├── libtensorflowlite.so    # 用户导入
│   ├── libQnnTFLiteDelegate.so # 用户导入
│   └── hexagon/                # 用户导入的 skel
├── logs/                       # 滚动日志（上限 20 MB）
└── sgfs/                       # 内部棋谱库
```

- 引擎工作目录（cwd）统一设为**模型包目录**：这样引擎能从 cwd 推导 `hexagon/` 子目录；同时把 `runtimes/` 加入 `ADSP_LIBRARY_PATH` 兜底。该约定在 M0 固化为常量，不在多处重复推导。
- **SELinux/属主**：所有文件由 App 进程自己写入，天然正确属主与标签；不引导用户用 adb 推送进私有目录。

### 4.3 进程启动契约

启动命令（字段以实际引擎 `--help` 为准，PRD 锁定语义）：

```
<nativeLibDir>/libkatago.so gtp \
  -model  <filesDir>/models/<modelId>/<name>.bin.gz \
  -config <filesDir>/engine/gtp.cfg \
  -override-config key=value,key=value,...
```

> `nativeLibDir` 即 `context.applicationInfo.nativeLibraryDir`（APK `lib/arm64-v8a/` 解压后的只读目录），APK 需 `android:extractNativeLibs="true"`。

- 环境变量：
  - `ADSP_LIBRARY_PATH = <nativeLibDir>;<modelDir>/hexagon;<filesDir>/runtimes;<filesDir>/runtimes/hexagon;/system/lib/rfsa/adsp;/system/vendor/lib/rfsa/adsp;/dsp`（引擎自身会推导并在启动前后各设一次，App 显式设置作为兜底；注意 `ADSP_LIBRARY_PATH` 会被 FastRPC 初始化重置，因此**必须同时把 skel 放在引擎可推导的 `<模型包目录>/hexagon` 或 `<pkg>/files/app/hexagon`**）。
  - 不依赖外部 `LD_LIBRARY_PATH`（Android 限制）。
- **stdio 纪律**：
  - 独立读线程/协程持续消费 stdout 与 stderr，**永不停止**（直到进程退出）。stdout 是 GTP 响应流，stderr 是日志。
  - 内部日志缓冲为环形队列（默认 2000 条 / 2 MB），满了覆盖最旧，绝不反压到管道。
  - 单条输出行上限保护（如 64 KB），超长行按截断处理，防止 `ownership` 等大行耗尽内存。
- **命令通道**：串行写入器 + 单活动事务（不用 GTP id 前缀）；含流式输出的命令（`kata-analyze`、`kata-search_analyze_cancellable`、`kata-search_analyze`）走事件流模型，非流式命令走 request/reply 模型；一条响应以**空行**结束。
- **就绪判定**：进程启动后先发送 `name`（超时 10 s）与 `version`（允许空输出，按成功处理，见仓库 building.md），再发 `kata-list-params` 缓存参数列表。三步成功 = Ready。
- **超时分层**：
  - 进程 spawn → 首次响应：15 s。
  - 模型首次加载/HTP 编译（配置档 `InitialLoadTimeout`，默认 **300 s**，设置中可调 120–600 s），期间 UI 展示"首次加载 NPU 模型，可能需要 1–2 分钟"的不确定进度状态并滚动最近日志。
  - 普通 GTP 命令：10 s（`play`、`undo`、`boardsize` 等）。
  - `kata-search_analyze_cancellable` / `genmove`：配置思考时间 × 1.5 + 20 s（按访问数模式取 60 s 基准 + 余量，可配）。
  - 超时 → 判定引擎卡死 → 强杀 → 走崩溃恢复流程。

### 4.4 引擎状态机

```
Unconfigured ──(设置当前模型+运行库自检通过)──> Launching
Launching ──(进程起、name/version 成功)──> Ready
Launching ──(失败/超时)──> Failed(错误类型+修复建议)
Ready ──(analyze/genmove/benchmark 进行中)──> Busy
Busy ──(完成或取消)──> Ready
Busy/Ready ──(崩溃/无响应/被杀)──> Failed(Crashed) ──(自动重启×1)──> Launching
Ready/Busy ──(用户切模型/改需要重启的配置/退后台释放)──> Stopping ──> Stopped / Launching
```

- 崩溃恢复：记录失败前的棋盘局面（SGF + 手序）与当前模式；重启后新进程 `boardsize`/`komi`/`rules` 重放全部手数，再恢复分析。**自动恢复最多连续 2 次**，再失败则停在 Failed 页并给出诊断报告入口。
- App 切后台：默认保留引擎进程（短时切回不重载）；内存紧张或系统杀进程后回到前台则重建并重放局面（P1 可改为前台服务常驻）。v1.0 不做前台服务，但需在切后台期间**继续消费管道**（读线程不随 UI 暂停）。

### 4.5 模型分派与校验规则（App 侧必须与引擎完全一致）

判定顺序（对齐 `hybridbackend.cpp` 的 `detectBackend`，App 不发明新规则）：

1. 模型路径为 `.bin.gz` 且文件大小 ≥ 1 MB → 视为**真权重**，后端 Eigen（单文件可用）。
2. 同名 `.dlc` 存在 → SNPE（需要 `libSNPE.so` + 对应 SoC 的 Skel）。
3. 同名 `.tflite` 存在 → TFLite/QNN（需要 `libtensorflowlite.so` + `libQnnTFLiteDelegate.so`）。
4. 否则 → Eigen 回退（仅存根会失败：存根不含权重，加载应即报错）。

App 侧校验（导入/下载完成后、以及设为当前模型前）：

| 检查 | 规则 | 失败提示 |
| --- | --- | --- |
| 文件配对 | 必须存在 `*.bin.gz`；加速文件基名（去掉 `.bin.gz`）与 `.dlc`/`.tflite` **完全一致** | 指出"缺少存根"或"名称不匹配"，列出期望文件名 |
| 存根/真权重 | `.bin.gz` 大小 < 1 MB → 存根，必须配到加速文件；≥ 1 MB → 真权重（Eigen 可单独跑） | 存根无加速文件时提示"仅 CPU 回退也无法加载该存根" |
| gzip 头 | 读取 `.bin.gz` 前 2 字节确认 `1f 8b`，读取首行（描述符）提取模型名/架构用于展示 | 文件损坏/非 gzip |
| 棋盘能力 | 从描述符/模型名推断支持范围：`kata9x9-*` 仅 9 路；M2 支持 1–50 路且启动需 `gtpForceMaxNNSize=true`；其余 1–19 路 | 棋盘不匹配时阻止在 19 路对弈中选用 |
| human 模型 | 文件名含 `humanv0` 或参数 `requiresSGFMetadata` → 必须设 `humanSLProfile`（如 `rank_1d`），否则引擎 fatal | 选用时强制要求填 profile，否则不允许启动 |
| 运行库 | 按第 4.6 节检测结果判定该模型当前"可运行 / 缺运行库 / 仅 CPU / 不适用" | 徽标 + 修复指引 |

### 4.6 运行库依赖与检测

| 库 | 归属 | 分发策略 | 检测方式 |
| --- | --- | --- | --- |
| `libSNPE.so`、`libSnpeHtpV<NN>Stub.so` | 高通专有 | 不随 App 分发；设备通常预装 | 检查 `/vendor/lib64/`、`/system/lib64/` 是否存在（读取目录/文件） |
| `libSnpeHtpV<NN>Skel.so`、`libQnnHtpV<NN>Skel.so` | 高通专有 | 不随 App 分发 | 检查 `/vendor/lib/rfsa/adsp/`、`/system/lib/rfsa/adsp/` 及 `runtimes/hexagon`、模型包 `hexagon/` |
| `libQnnHtp.so`、`libQnnHtpV<NN>Stub.so` | 高通专有 | 不随 App 分发 | 同上 `/vendor/lib64/` |
| `libtensorflowlite.so` | Apache-2.0 | 随 `runtime.7z` 在应用内触发下载（或用户导入） | `runtimes/` 或引擎同目录；检查 ELF aarch64 |
| `libQnnTFLiteDelegate.so` | 高通专有 | 不随 APK 分发；`runtime.7z` 在应用内触发下载（或用户导入） | 同目录 |
| `hexagon/` skel 集合 | 高通专有 | 不随 APK 分发；`runtime.7z` 在应用内触发下载，解压到私有目录 | 检查目标 skel 是否存在 |

SoC → HTP 映射（内置常量表，来自仓库 README）：

| HTP | SoC |
| --- | --- |
| v68 | SM8350、SA8295、QCM6490、SC8280X |
| v69 | SM8450、SM8475、SM7450 |
| v73 | SM8550、SM8635、SC8380XP、QCS9100 |
| v75 | SM8650、SA8620 |
| v79 | SM8750 |
| v81 | SM8850、SA8797 |

SoC 识别优先级：`Build.SOC_MODEL`（API 31+）→ `Build.HARDWARE` → `/proc/cpuinfo` 中的 Qualcomm 型号串 → 落空则显示"未知，按通用处理"。显示检测结果时给出"检测到 SM8550 / HTP v73"。

### 4.7 必须规避的引擎陷阱（实现检查项）

| 陷阱 | 现象 | App 对策 |
| --- | --- | --- |
| 管道写满死锁 | 引擎阻塞在 `pipe_write`，GTP 无响应 | 双管道持续读，独立于 UI 生命周期；日志环形缓冲 |
| 首次 HTP 编译 1–2 分钟 | 误判超时、重复启动 | 独立超时档 + 进度提示 + 启动期间禁用重复触发 |
| `ADSP_LIBRARY_PATH` 被重置 | SNPE/QNN 找不到 skel，全零输出或报错 | 显式设置 + 把 skel 放到 cwd/`hexagon` 或 `files/app/hexagon` + 导入时复制到 `runtimes/hexagon` |
| `gtpForceMaxNNSize` 缺失 | 小棋盘正常，超 19 路报错/崩溃 | 对 50 路/大棋盘模型自动在配置中开启 |
| humanv0 缺 `humanSLProfile` | 启动即 fatal | 选用前强制校验并写入配置 |
| 胜率视角 | 默认按"行棋方"，展示与用户直觉错位 | 统一解析为"当前行棋方视角"，UI 提供"黑/白视角"切换并显式标注 |
| `ownership` 顺序与视角 | 361 个浮点，row-major 从 A19 起，行棋方视角 | 按 19×19 row-major 映射；展示前转换为黑/白视角；负值=白/正值=黑需在 UI 图例写明 |
| `kata-analyze` 字段漂移 | 字段顺序不定、可能新增 | 键值对解析器，未知键忽略，缺省 `order` 按顺序兜底；不依赖固定位置 |
| `version` 空输出 | 部分 fork 返回 0 字节且 rc=0 | 视为成功，不报错 |
| 日志刷屏/性能 | `logSearchInfo=true` 大量 stderr | 默认 `logAllGTPCommunication=false`、`logSearchInfo=false`、`logToStderr=true`（只进 App 日志缓冲），工具箱可临时打开 |

### 4.8 生成的 `gtp.cfg` 基线

```ini
# 由 App 生成，勿手工编辑
logDir = <filesDir>/logs/engine          # 不落在模型包目录
logAllGTPCommunication = false
logSearchInfo = false
logToStderr = true
ponderingEnabled = false
numSearchThreads = 2
reportAnalysisWinratesAs = SIDETOMOVE
nnCacheSizePowerOfTwo = 18
# 网络
numNNServerThreadsPerModel = 1
# 规则（随对局设置变化）
# 二选一：用 rules 预设（Chinese/Japanese/AGA/NewZealand…），或逐项指定
# koRule/scoringRule/taxRule 等；两者不能同时出现，否则引擎抛错
rules = Chinese
komi = 7.5
# 棋盘（大棋盘模型时）
# gtpForceMaxNNSize = true
# humanv0 时
# humanSLProfile = rank_1d
# 分析
analysisPVLen = 10
```

- `logLevel` 不是上游配置键（仓库在引擎代码内把日志默认降到 ERROR），App 的"日志级别"仅做**显示过滤**（ERROR/WARN/INFO/ALL），不写进 cfg。
- `analysisContempt`、`nnMiscCacheSizePowerOfTwo` 在本次核对的源码中不存在，不写入配置。
- 运行期改单项参数优先用 `kata-set-param <name> <value>`（不重启），仅对需要重建网络的项（模型、`gtpForceMaxNNSize`、`humanSLProfile`、线程数等）重启引擎。哪些参数热生效以 `kata-list-params` 返回为准，不硬编码。
- 每次启动按"设置 + 当前对局参数 + 模型特性"重建 cfg，不手改持久化 cfg，避免 `gtpForceMaxNNSize` 丢失类问题。
- 分析默认不限量：cfg 不写 `maxVisits`/`maxTime`；对弈思考预算优先用 `kata-time_settings`（时间档）或 `maxVisits`（访问数档，热设是否生效以 M0 核对为准）。

---

## 5. 功能需求

> 优先级：P0 = v1.0 必须；P1 = v1.1；P2 = 远期。每条含验收标准（AC）。

### 5.1 首次启动向导（P0）

**描述**：新安装或未配置模型时自动进入 5 步向导。

| 步骤 | 内容 | AC |
| --- | --- | --- |
| 1 欢迎 | 说明"需要 NPU 模型与运行库才能发挥性能"；列出兼容性概要 | 可跳过进入"仅浏览"模式 |
| 2 设备检测 | 展示 SoC、HTP 版本、ABI、预装库状态（逐项灯） | 检测 ≤ 1 s；未知 SoC 显示"通用"并继续 |
| 3 路线选择 | DLC（SNPE）/ TFLite（QNN）/ 仅 CPU（Eigen，推荐仅验证用）；每项标注所需运行库与预计速度档位 | 缺库路线置灰并给出"补齐方式"入口；默认推荐可用且最快的路线 |
| 4 模型获取 | 推荐列表（按路线过滤）+ 手动导入；显示大小、棋盘范围、是否需额外配置 | 下载/导入完成即入库并校验；失败不产生残留目录 |
| 5 启动自检 | 启动引擎 → `name`/`version` → `kata-list-params` → 一次极短搜索（`kata-analyze` 约 100 ms 后取消） | 全绿则完成并进入对弈；失败展示具体错误 + 建议（第 10 章矩阵） |

- 向导可随时左上角退出，下次再进；已完成的步骤不重复。
- 首次编译期间：全屏 Loading 卡片 + "首次加载 NPU 模型通常需要 1–2 分钟，请耐心等待" + 实时滚动引擎日志（尾部 3 行）+ 取消按钮（取消即停止进程，不残留）。

### 5.2 模型库管理（P0）

**5.2.1 列表**

- 每项展示：显示名（可编辑）、模型原始名、后端徽标（DLC / TFLite / 真权重 Eigen）、文件大小合计、支持棋盘、状态徽标（可用 / 缺运行库 / 需配置 / 不可用）、是否当前模型。
- 顶部显示总占用 / 可用存储；支持按名称搜索（> 6 个模型时）。
- 空态：引导"下载推荐模型"或"导入本地模型"。

**5.2.2 导入（SAF）**

- 入口：系统文件选择器，`ACTION_OPEN_DOCUMENT`，允许多选；支持一次选择同一模型包的多个文件（`.bin.gz` + `.dlc`/`.tflite`）。
- 流程：读取文件名 → 按基名分组 → 逐组按 4.5 校验 → 复制到 `models/<modelId>/`（先写临时目录 `.tmp-<uuid>`，校验通过后原子改名）→ 解析描述符提取元数据 → 入库。
- 边界：
  - 只选了一个加速文件没有存根：提示"缺少 `.bin.gz` 存根，引擎无法识别该模型"，不落库。
  - 只选了存根：提示"缺少同名加速文件，将只能回退 CPU 且无法加载"，允许"仍然导入"并标"需运行库/不可用"。
  - 同名冲突：询问"替换 / 重命名导入 / 取消"。
  - 复制中取消/失败：删除临时目录。
  - 单文件 > 300 MB：二次确认（存储与内存风险）；可用空间不足（预留 1.2 倍）直接拒绝并给数字。
- AC：100 MB 包导入 ≤ 15 s（UFS 设备）；中断后无残留；校验错误文案可操作。

**5.2.3 模型目录与下载（目录远端更新，不内置）**

- **模型目录来源**：由远端清单 `models.json` 提供，**不内置**到 APK。App 在冷启动（有网）与用户进入"浏览模型"/下拉刷新时拉取；请求带 `schemaVersion` / `If-None-Match`，304 则沿用缓存，200 则写入本地缓存与 ETag。
- **清单字段**：`schemaVersion`、`updatedAt`、`models[]`：`id`、`name`、`desc`、`releaseTag`、`board`、`backend`（`snpe`/`tflite`/`eigen`）、`requires[]`（运行库需求）、`humanProfile`（humanv0 必填）、`files[]`（`name`、`size`、`sha256`、`urls[]` 主源 + 镜像）、`license`/`source` 说明。
- **离线与失败策略**：拉取失败一律回退本地缓存并标注"目录为缓存版本（更新于 …）"；无缓存时显示"目录暂不可用"→ 重试 / 手动导入 / 检查下载源；失败**不清空**缓存。已安装模型的下载/对弈不依赖目录可用。
- **可更新性**：新增模型随清单下发即出现；已下架模型仅不再展示，已下载的不删除；`schemaVersion` 高于 App 支持范围时提示"请更新 App"并只读展示缓存。
- **配置**：设置页提供"模型目录地址"（高级，默认官方源）与"下载源/镜像前缀"；镜像对清单拉取与文件下载均生效。
- **下载任务**：多任务队列，Wi-Fi 默认不限、蜂窝网络需确认；显示进度、速度、剩余时间；支持取消、失败重试、断点续传（HTTP Range）；下载到 `cacheDir/dl/`，完成后校验（大小 + sha256 + gzip/ELF 头）再原子入库。**模型包原子性**：同一模型的所有文件全部成功才入库，任一失败不留半成品。
- 下载运行库入口：`runtime.7z`（118 MB）在应用内触发下载——先弹窗展示"来源（仓库 Release）、体积、包含的高通专有库仅用于本机运行、不随 APK 分发"的说明，用户确认后下载 → 解压页（见 5.3）。
- AC：拉取失败回退缓存且不阻塞对弈；取消/断网不留半个模型包；镜像切换后任务可继续；清单更新后新增模型立即可见。

**5.2.4 模型详情与操作**

- 操作：设为当前、重命名显示名、查看文件清单与路径、重新校验、删除（二次确认，若为当前模型先提示切换）、导出（P1，复制到用户选择目录）。
- 详情展示：后端判定过程（为什么走 SNPE/TFLite/Eigen，例如"sibling .dlc 存在"）、需不需要 `gtpForceMaxNNSize`、human profile 要求（humanv0 模型在此提供 `humanSLProfile` 档位选择，未选不允许启动）、历史使用耗时（最近一次成功启动耗时/首载耗时，本地记录）。

### 5.3 运行库管理与环境诊断（P0）

- **环境总览**：SoC、HTP、Android 版本、ABI、引擎版本（`version`/`name`）、当前模型、后端、运行库逐项状态（✅ / ⚠️ 缺失 / — 不适用）。
- **检测逻辑**：按 4.6 表逐项检查文件存在与可读；对 `runtimes/` 下的 `.so` 做 ELF aarch64 魔数校验；对导入的 skel 检查文件名是否匹配本机 HTP 版本（如 `libSnpeHtpV73Skel.so`），不匹配给出警告（"本机为 v73，你导入的是 v75"）。
- **导入运行库**：SAF 选择 `.so`；或在应用内触发下载/选择已下载的 `runtime.7z` 走解压页（选择解压目录、进度、结果清单，只解压到 App 私有 `runtimes/`）。
- **补齐指引**：每个缺失项给出"这是什么 / 为什么需要 / 获取方式 / 放到哪"。专有库不随 APK 分发，获取方式为"应用内触发下载 `runtime.7z`"（用户确认后下载并解压到私有目录，全程展示来源与许可说明）或用户自行从 QAIRT SDK / TensorFlow Lite SDK 获取后导入。
- **诊断报告**：一键生成 Markdown/文本报告：设备信息、库清单（路径/是否存在/大小）、模型清单、最近一次引擎启动日志尾部 200 行、配置脱敏副本；支持分享/复制。AC：报告不含任何个人身份信息；生成 ≤ 2 s。

### 5.4 对弈（P0）

**5.4.1 棋盘与交互**

- 19×19 棋盘，自定义 Canvas 绘制；支持双指缩放（1×–3×）、拖动平移（放大后）、点击落子（命中容差 ≥ 0.4 格）、最后一手标记、星位、坐标（可选显示）。
- 视觉：木纹/纯色两套主题（浅色/深色跟随系统）；棋子带轻微阴影；落子/提子有 ≤ 150 ms 的简单过渡（可关）。
- 状态：当前行棋方、手数、提子数、（可选）计时；顶部胜率条（对弈中始终显示，可由设置关闭）。
- 落子合法性：本地判定（越界、已有子、自杀、禁入点、简单劫）；全局同形/复杂规则由引擎 `play` 兜底：若引擎返回错误，回滚落子并提示引擎给出的原因。
- 禁入点与提子显示：合法落子点可选高亮（P1）。

**5.4.2 对局模式与设置**

- 人机：玩家执黑/执白；让子 0–9（`fixed_handicap` 或等价摆子）；贴目（默认 7.5，可 0.5–15.5 步进 0.5）；规则（中国/日本/AGA/纽西兰，v1.0 默认中国且切换时需重启引擎或 `kata-set-rules`）；AI 强度三档语义：
  - 时间档：1 s / 3 s / 5 s / 10 s / 30 s；
  - 访问数档：300 / 1000 / 3000 / 10000（用于弱设备可控）；
  - 默认"标准 5 s"。
- 双人：本地轮流落子，无 AI；可随时开"分析当前局面"。
- 对局控制：新局、悔棋（人机回退到玩家上一手，AI 一手一并撤销）、认输、pass、请求终局确认、暂停分析。
- 终局：连续两次 pass 或用户"结束数子"→ 展示引擎估计结果（`scoreLead` 换算为目差/子差估计）与"确认结束 / 继续下"；**v1.0 只做估计展示，不宣称精确数子**（精确数子 UI P1）。
- AI 认输：`kata-search_analyze_cancellable` 返回 `play resign` 时按引擎行为判负。
- 对局记录：每次落子即自动快照（SGF 草稿），异常退出后可恢复"未完成对局"。

**5.4.3 AI 行棋流程**

- 玩家落子 → 引擎 `play <color> <vertex>` 同步确认 → 发 `kata-search_analyze_cancellable <aiColor> <interval_cs> rootInfo true ownership true pvVisits true …` → 流式更新候选点与胜率 → 收到终局 `play <move>` 后由 App 发 `play <color> <move>` 落在棋盘（`play resign` 则判 AI 认输；取消返回 `play cancelled`）。
- AI 思考期间：棋盘只读、显示"AI 思考中 · 已思考 1.2 s · 600 visits"；提供"停止思考"（写空行取消，引擎返回 `play cancelled`；若取消同时已返回真实 `play <move>`，则默认直接采用该手并提示"AI 已落子"，避免 UI 与引擎棋盘不一致）。
- 玩家在 AI 思考中点到棋盘：提示"AI 正在思考"，不排队。
- 对局与分析共用同一引擎进程，串行命令队列，避免交叉输出（分析流未结束时禁止再发新分析）。

**5.4.4 验收标准**

- 完整下一局 19 路让 2 子贴 7.5 的棋，流程无死锁、无重复落子、无非法落子进入棋盘。
- 悔棋 20 次、认输、连续 pass、AI 认输、新局中途切换均状态正确。
- 引擎被强杀（模拟）后 30 s 内恢复，棋盘手数与落子一致。
- 思考中断在 500 ms 内生效（发出取消到 UI 响应）。

### 5.5 实时分析（P0）

**5.5.1 分析模式**

- 入口：对弈界面"分析"开关（侧栏/底部面板）或独立"分析"标签（更简洁：与对弈同一棋盘，模式切换）。
- 命令：`kata-analyze <color> <interval_cs> rootInfo true ownership true pvVisits true`；`interval_cs` 单位为**厘秒**（UI 选 100 ms 即传 `10`；50/100/200/500 ms → `5/10/20/50`）。
- 展示：
  - **胜率条**：当前行棋方视角，随流更新；标注黑/白胜率；可切黑/白视角。
  - **目差**：`scoreLead` 带符号，单位"目"；同时显示 `visits` 与 `nps`。
  - **候选点**：按 `order` 取 Top N（默认 5，可 3–10）；每项：坐标、胜率、目差、访问数、权益比例条；棋盘上对应位置以方块大小/透明度映射访问占比，按当前落子方颜色着色。
  - **PV**：每条候选可展开显示前 10 手（`analysisPVLen`）；点击某条 PV 可在棋盘上以半透明"虚影"预览整条变化（不改变实际棋局）；再点取消。
  - **形势（ownership）**：棋盘叠加热力层：黑归属为正（黑区）、白归属为负（白区）、中性灰；透明度按 |ownership| 映射；图例明示"预测归属（行棋方视角换算）"；可开关。
  - 流式数据做 UI 节流合并（每个 interval 合并一次，不逐条重绘）。
- 走查：分析模式下用 ←/→ 或按钮逐手切换（实际对局中只分析当前局面）；切到历史某手 → 引擎 `undo`/重放至该局面再分析；返回"最新"恢复到当前手。
- 预算：分析默认"无限制持续分析"；可选分析预算（如 500/2000/5000）——通过 `kata-set-param` 验证热设 `maxVisits`（无效则重启写 cfg）或由 App 到达上限后主动停止并显示"已完成"（实现方式以 M0 核对为准）。
- AC：100 ms interval 下 UI 刷新 ≥ 4 Hz 且 60 fps 不卡顿；361 点 ownership 渲染 ≤ 1 帧；解析器对未知字段/乱序字段不崩溃（用构造样本做单测）。

**5.5.2 数据解析（实现的硬要求）**

- 单行可能包含多个 `info …` 片段与 `rootInfo …`、`ownership …`；以空白分词，键后跟对应数量的值（`pv` 为变长直到下一个已知键）。
- 所有字段按 key 检索，缺省字段不报错；`order` 缺失时按出现顺序编号；数值解析失败跳过该项。
- 一行 > 64 KB（361 个 float 约 3–4 KB，安全）仍做上限保护。
- 不要假设中文注释、本地化小数点；按 ASCII 浮点解析。
- 只有在收到**空行（双换行）**时才判定该次响应彻底结束；流式期间按行增量事件派发。

### 5.6 棋谱（SGF）（P0）

- 导入：SAF 单/多选 `.sgf`（≤ 2 MB/个）；解析失败给出行内原因（第几手/哪条属性）。
- 解析支持：`FF`、`GM`、`SZ`（仅 19 路，非 19 路棋谱导入时明确提示"当前版本仅支持 19 路"且不进入棋谱库）、`KM`、`HA`、`AB`/`AW` 摆子、`B`/`W` 落子、`C` 注释、`RE`、`RU`、`PB`/`PW`、`DT`；变着（同一节点多子节点）取第一变化并提示"已忽略 N 个变着"。
- 棋谱库：导入即存 `sgfs/`；列表显示对局者、结果、手数、日期、来源；支持重命名、删除（二次确认）、导出/分享（SGF 文本）。
- 对局自动保存：对局结束（认输/终局/新局）自动写 SGF 到棋谱库；进行中崩溃恢复用草稿。
- AC：KataGo 导出的 SGF（含 `AB/AW` 让子、注释）往返导入导出不丢手数；棋谱打开后分析正常逐手走查。

### 5.7 引擎与对局设置（P0）

分组与项：

| 分组 | 项 | 默认 | 说明 |
| --- | --- | --- | --- |
| 对弈 | 贴目 | 7.5 | 步进 0.5 |
| 对弈 | 规则 | 中国规则 | 优先 `kata-set-rules` 热改，失败则新局生效 |
| 对弈 | AI 强度 | 标准 5 s | 时间档/访问数档 |
| 对弈 | 玩家执子/让子 | 执黑/0 | 新局时生效 |
| 分析 | 刷新间隔 | 100 ms | 50/100/200/500 |
| 分析 | 候选点数量 | 5 | 3–10 |
| 分析 | 显示形势 | 开 | ownership 开关 |
| 分析 | 显示 PV 长度 | 10 | 1–20 |
| 性能 | 搜索线程 | 2 | 1–8；提示线程多发热大 |
| 性能 | 持久化 NN cache 项 | 18（2^18） | 低内存设备可降 |
| 性能 | Pondering | 关 | 开启后 AI 思考玩家回合（对弈更流畅但更耗电），v1.0 可选 |
| 引擎 | 首次加载超时 | 300 s | 120–600 |
| 引擎 | 日志显示级别 | ERROR | ERROR / WARN / INFO / ALL；仅 App 侧过滤，不写引擎配置 |
| 引擎 | 强制最大棋盘 | 自动 | 仅 M2 等 50 路模型自动开，普通模型关 |
| 下载 | 下载源（镜像前缀） | 默认 | 可填镜像前缀，对模型目录与文件下载生效 |
| 下载 | 模型目录地址 | 官方源 | 高级项；用于切换目录托管地址 |
| 关于 | 版本/许可/开源声明 | — | 见第 11 章 |

- 所有设置存 `DataStore`；恢复默认一键。
- 修改后标注哪些"立即生效"（走 `kata-set-param`）与哪些"重启引擎生效"（下次启动提示）。
- 配置项最终以 `kata-list-params` 校验：写入的设置若引擎不认，记录告警并在诊断页展示，不阻塞启动。

### 5.8 开发者工具箱（P0 基础，P1 增强）

| 功能 | 优先级 | 描述 | AC |
| --- | --- | --- | --- |
| 引擎状态页 | P0 | 进程 PID、运行时长、后端与判定原因、加载耗时（首次/非首次）、内存占用（可读 `/proc/<pid>` 或 `ActivityManager`，失败则显示未知）、当前模型 | 实时刷新 ≤ 2 s；引擎停止时显示上次错误摘要 |
| 日志查看 | P0 | 引擎 stdout/stderr 滚动日志（分级着色）、关键字过滤、暂停跟随、复制、导出 txt；GTP 通信日志开关（会重启/或阈值） | 1 万行日志滚动不卡顿（LazyColumn + 环形缓冲上限） |
| GTP 控制台 | P0 | 输入任意 GTP 命令，显示响应/流式输出，历史记录；发送前危险命令提示（`quit`、`clear_board`、`genmove` 会改变引擎/棋盘状态）；流式命令可"停止"（发空行） | 与主界面共用同一引擎会话；控制台操作会同步刷新棋盘状态（或提示"返回对弈后将重放局面"） |
| 基准测试 | P0 | `kata-benchmark <nvisits>`（默认 1000/5000/20000 可选），显示总耗时、visits/s、nnEval/s；结果记本地历史可对比（同模型同配置） | 运行中可取消并强杀；结果包含模型名/后端/线程数 |
| 诊断报告 | P0 | 同 5.3 | 同 5.3 |
| 原始 NN 可视化 | P1 | `kata-raw-nn 0 <sym>` 的 policy 热图、value 三项、ownership 展示 | — |
| 性能浮层 | P1 | 全局开关：右上角显示 nps / visits / 内存 / 温度（能取到则） | — |

---

## 6. 信息架构与页面

### 6.1 底部导航（4 个）

```
[ 对弈 ]   [ 分析 ]   [ 棋谱 ]   [ 设置 ]
                               ├─ 模型库
                               ├─ 引擎与运行库
                               ├─ 对弈/分析设置
                               ├─ 开发者工具箱
                               └─ 关于
```

- **对弈页**：棋盘为主视图；顶部状态条（当前模型、胜率条、手数、行棋方）；底部操作条（新局/悔棋/认输/pass/分析开关/设置强度）；对局设置抽屉（贴目、让子、执子、AI 强度）。
- **分析页**：同一棋盘组件 + 底部"候选点列表/形势/PV"三标签面板 + 手数导航条（首手/上一手/下一手/最新）；顶部"分析中/已完成/已停止"状态与 nps。
- **棋谱页**：最近对局 + 本地 SGF 列表 + 导入按钮 + 打开后进入分析页。
- **设置页**：分组列表；模型库/引擎与运行库/工具箱为二级页。
- **首次向导**：全屏流程（5.1）。
- **全局状态条**（引擎非 Ready 时出现在所有页顶部）：如"引擎启动中 · 首次加载模型 00:47" / "引擎异常 · 点击查看"。

### 6.2 关键空态与异常态

- 未配置模型：对弈页显示空态卡片 → 去下载/导入。
- 引擎 Failed：全屏错误卡片（原因 + 修复按钮 + 诊断报告），可"重试"。
- 首次编译中：阻塞式进度卡片（可取消），附带提示与日志。
- 离线：模型目录页显示"缓存版本（更新于 …）"或"目录暂不可用"提示，保留下载任务重试与手动导入入口；已安装模型的对弈与分析不受影响。

---

## 7. 关键流程

### 7.1 冷启动 → 可对弈

```
App 启动 → 读配置/当前模型 → 有模型? ─否→ 首次向导
                                     └是→ 检测运行库 → 启动引擎进程
                                              → name/version/list-params（≤15s）
                                              → 加载模型（首次：1–2min 进度卡）
                                              → 自检短搜索成功 → 对弈页 Ready
```

### 7.2 人机一手（端到端）

1. 玩家点 D4 → 本地合法性判定通过 → 棋盘先落子（乐观更新）→ 发送 `play B D4` 等 `=` 确认；若失败则回滚并提示。
2. 发送 `kata-search_analyze_cancellable W 10 rootInfo true ownership true pvVisits true maxmoves 10`（思考预算由设置决定：时间档走 `kata-time_settings`，访问数档见 M0 核对结论）。
3. 读取协程逐行解析 `info/rootInfo/ownership` → 节流合并 → UI 更新胜率条/候选点/形势。
4. 引擎输出终局行 `play Q16`（或 `play pass` / `play resign` / 取消时 `play cancelled`）→ App 发 `play W Q16` 落子 → AI 思考状态结束。
5. 进入玩家回合；若开启 pondering 则发 `kata-analyze B …`（P1/可选）。

### 7.3 引擎崩溃恢复

1. 读线程检测到进程退出（exit code / signal）或看门狗超时（Busy 状态超时）。
2. 状态 → Failed(Crashed)；记录最近 200 行日志与退出码。
3. 自动重启（最多连续 2 次）：重新 spawn → 重放局面（`boardsize`、`komi`、`rules`、`fixed_handicap`、依次 `play` 全部手数）→ Ready。
4. 若恢复失败 → 留在错误页，提供"重试 / 切换模型 / 查看日志 / 导出诊断"。
5. 恢复期间棋盘保持可查看但禁止落子。

### 7.4 模型切换

1. 模型库点"设为当前" → 若引擎 Busy 先取消当前搜索。
2. 停旧进程（`quit`，超时强杀）→ 写新配置 → 启动新进程 → 自检。
3. 首次编译按 4.3 超时档处理；失败保持旧模型可用并提示。

---

## 8. 数据与配置设计

### 8.1 本地存储

| 数据 | 位置/机制 | 说明 |
| --- | --- | --- |
| 设置 | DataStore Preferences | 键值扁平化，版本迁移 |
| 模型元数据 | Room 或 JSON 索引 `models/index.json` | id、显示名、原始文件名、后端、大小、sha256、导入时间、使用统计 |
| 模型文件 | `files/models/<id>/` | 见 4.2 |
| 棋谱 | `files/sgfs/<id>.sgf` + 索引 | 索引含名称、手数、日期、结果 |
| 日志 | `files/logs/engine-YYYYMMDD.log` | 滚动，上限 20 MB |
| 模型目录缓存 | `files/catalog/models.json` + `meta.json`（ETag/更新时间/schemaVersion） | 远端拉取缓存；不内置；失败回退此缓存 |
| 基准历史 | `files/benchmarks.json` | 模型/配置/nps/时间 |

### 8.2 配置 ↔ 引擎映射

| App 设置 | 写入方式 | 映射 |
| --- | --- | --- |
| 贴目 | cfg `komi` | 启动前/新局 |
| 规则 | cfg `rules = Chinese/Japanese/AGA/NewZealand`，或运行期 `kata-set-rules` | 二选一，不能与 `koRule` 等逐项键共存；切换优先热改，失败则重启 |
| AI 时间档 | 思考前 `kata-time_settings` | 影响 `kata-search_analyze_cancellable`；访问数档用 `maxVisits`（cfg 或热设，M0 核对） |
| 分析间隔 | 命令参数 `interval`（厘秒） | `kata-analyze` 参数；ms ÷ 10 |
| 线程数 | cfg `numSearchThreads` | 重启生效 |
| pondering | cfg `ponderingEnabled` | 重启生效 |
| 日志显示级别 | 不写 cfg；App 侧过滤 | 引擎日志默认 ERROR，显示级别只影响日志页 |
| 大棋盘 | cfg `gtpForceMaxNNSize = true` | 限定模型自动 |
| human profile | cfg `humanSLProfile` | humanv0 必填 |
| 分析 PV 长度 | cfg `analysisPVLen` | 重启或 `kata-set-param` |

> 实现时须以 `kata-list-params` 与引擎实际读取的配置键为准做一次核对，本文档中的键名以仓库文档为准，若引擎版本不同需更正。

### 8.3 分析输出解析模型（伪代码级约定）

```
AnalyzeFrame {
  root: { visits, winrate, scoreLead, utility, ... }
  moves: [ { move, order, visits, winrate, scoreLead, prior, pv[], pvVisits[], ... } ]
  ownership: FloatArray(361)?   // 行棋方视角, row-major A19→T1
}
```

- 一方多行之间以"一次 rootInfo/ownership 收尾"为一帧；未含 `rootInfo` 的行也更新 moves（lz 风格兼容）。
- `winrate` 与 `scoreLead` 视角：KataGo 默认按行棋方；`reportAnalysisWinratesAs=SIDETOMOVE` 时解析后按当前行棋方处理，展示黑/白胜率时做 1−x / ±换算并按钮切换。

---

## 9. 非功能需求

| 类别 | 要求 |
| --- | --- |
| 性能 | App 冷启动到可交互 ≤ 1.5 s（不含引擎）；非首次引擎就绪 ≤ 5 s；分析 UI 刷新 ≥ 4 Hz；棋盘渲染 ≥ 50 fps（中端机）；模型库页 20 个模型滚动流畅 |
| 内存 | App 进程 ≤ 250 MB（不含引擎）；日志缓冲 ≤ 2 MB；ownership 数组复用 |
| 存储 | 模型导入需预留 1.2 倍空间；缓存清理入口；下载临时目录异常退出后下次启动清理 |
| 稳定性 | 引擎崩溃自动恢复（≤ 2 次）；管道消费永不阻塞；所有命令有超时；无 ANR（所有 IO 在 IO 协程，GTP 等待不阻塞主线程）；进程死亡后无僵尸/泄漏 zygote 子进程 |
| 电量/热 | 空闲不闪烁不重绘；分析默认非无限运行（对弈思考按档）；后台不轮询；设置页提示高线程/pondering 发热 |
| 兼容 | arm64-v8a；Android 10–16；SoC 检测失败也不阻止 CPU 路线；横竖屏：竖屏为主，横屏棋盘自适应（P1 可锁竖屏） |
| 可观测 | 本地日志 + 诊断报告；无痕埋点默认关闭（不收集、不上传） |
| 可维护 | 引擎契约（启动参数、GTP 命令、配置键、模型校验）集中在单一 `EngineGateway` 层；解析器与引擎解耦，可单测 |
| 本地化 | v1.0 纯简体中文（不做多语言）；文案集中资源文件，便于后续扩展；数字/单位用中文与常用符号 |
| 无障碍 | 关键操作有 contentDescription；字体缩放不破版；颜色不作为唯一信息载体（候选点同时有数字） |
| 安全 | 不导出私有目录到外部；导出动作由用户主动触发；不请求不必要权限（仅通知可选，无存储权限需求走 SAF；网络权限用于下载） |

---

## 10. 错误与提示矩阵

| 编号 | 场景 | 判定 | 用户提示（要点） | 操作 |
| --- | --- | --- | --- | --- |
| E01 | 非 arm64 设备 | `Build.SUPPORTED_ABIS` 不含 arm64 | 不支持该设备架构 | 退出 |
| E02 | 无模型 | 模型库为空 | 还没有模型 | 去下载 / 导入 |
| E03 | 存根缺加速文件 | 校验 4.5 | 缺少同名 `.dlc/.tflite`，无法加载 | 重新导入/下载 |
| E04 | 名称不匹配 | 基名不一致 | 两个文件名不一致，列出期望名 | 重命名后重试 |
| E05 | 文件损坏 | gzip 头失败/大小异常 | 文件可能不完整 | 重新获取 |
| E06 | 缺 `libSNPE.so` | 检测 | 设备未预装 SNPE 运行库，可改用 TFLite 路线或补齐 | 看指引 / 切路线 |
| E07 | 缺 Skel | 检测 | 缺少 HTP v73 对应的 skel | 看指引 / 导入 runtime |
| E08 | 缺 TFLite 运行时 | 检测 | 需要 `libtensorflowlite.so` | 应用内下载 `runtime.7z` / 导入 |
| E09 | 缺 QNN delegate | 检测 | 需要 `libQnnTFLiteDelegate.so` | 看指引 / 导入 |
| E10 | 首次编译超时 | 超时档 | 首次加载超过 N 分钟，可能设备负载高或模型不兼容 | 继续等待 / 取消 / 看日志 |
| E11 | 引擎无响应 | 命令/看门狗超时 | 引擎无响应，已自动重启 | 重试 / 导出诊断 |
| E12 | 引擎崩溃 | 退出码/信号 | 引擎异常退出（退出码 x） | 已自动恢复 / 重启 / 诊断 |
| E13 | 棋盘不匹配 | 9 路模型 + 19 路 | 该模型仅支持 9 路 | 换模型 |
| E14 | humanv0 未配 profile | 模型标记 | 该模型需要选择人味档位 | 去选择 `humanSLProfile` |
| E15 | 空间不足 | 可用空间 < 1.2× | 空间不足（需要 x MB，可用 y MB） | 清理 / 取消 |
| E16 | 下载/目录拉取失败 | 网络/HTTP/超时 | 下载中断或目录无法更新（已用缓存版本） | 重试 / 换源 / 手动导入 |
| E17 | `play` 被引擎拒绝 | GTP 返回 `?` | 引擎判定该手非法：{原文} | 自动回滚 |
| E18 | 解析异常 | 帧结构失败 | 分析数据格式异常（已忽略） | 记录日志，不打扰 |
| E19 | `version` 无输出 | 空响应 rc=0 | 视为成功，不提示 | — |
| E20 | 存储权限被拒(SAF) | 回调取消 | 未选择文件 | 重试 |

---

## 11. 合规、隐私与许可

- **专有运行库不入 APK**：`libSNPE.so`、`libQnn*.so`、Skel、`libQnnTFLiteDelegate.so` 不随 APK 分发。用户可在**应用内触发下载**（主源为仓库 Release 的 `runtime.7z`，118 MB）：下载前弹窗明示来源、体积与"仅用于本机运行、不再分发"的说明，下载后解压到 App 私有 `runtimes/`；不写入系统目录。也支持导入用户自备的库或从 QAIRT SDK 获取。
- **TFLite 运行时**（Apache-2.0）：随 `runtime.7z` 在应用内触发下载，关于页保留 Apache-2.0 声明。
- **商标与官方归属**：应用名、包名、图标、界面文案**不使用 "KataGo" 作为产品标识**；关于页显著注明"非官方应用，与 KataGo 项目/仓库作者无关联，未获其背书"。引擎内部及说明文字中提及 KataGo 仅作描述性引用。
- **版权声明**：关于页完整保留——KataGo（MIT，Copyright 2025 David J Wu，见 `LICENSE` 与 `CONTRIBUTORS`）、引擎仓库新增代码（MIT）、TFLite（Apache-2.0）、以及 `runtime.7z` 内各库的来源与许可说明。模型权重页注明来源（KataGo 官方发布权重）与下载即表示知悉其许可。
- **隐私**：无账号、无遥测、不自动上传任何数据；拉取模型目录仅为普通 GET（不带设备标识、不上报安装信息）；所有文件留在 App 私有目录；诊断报告仅在用户手动分享时离开设备，生成前展示内容预览。
- **权限**：`INTERNET`（模型/运行库下载、可选镜像）；通知权限（P1 前台服务时）；其余走 SAF，不申请存储读写权限。
- **引擎进程**：不引导 root、不修改系统分区、不写 `/vendor`。

---

## 12. 里程碑与验收

| 里程碑 | 周期（估） | 内容 | 出口标准 |
| --- | --- | --- | --- |
| M0 技术原型 | 2 周 | `EngineGateway`：进程启动（native lib 目录执行）、双管道消费、GTP 客户端、超时分层、最小界面显示 `name/version` 与 `kata-analyze` 原始流 | 真机（SM8550 或同系）上 DLC/TFLite 任一路线跑通 analyze，连续 10 分钟无死锁 |
| M1 对弈 + 分析 | 3 周 | 棋盘 Canvas、对弈流程、分析面板（候选点/胜率/PV/ownership）、状态机 | 用 5.4/5.5 的 AC 验收；模拟崩溃可恢复 |
| M2 模型库 + 向导 | 2 周 | 模型导入/下载、校验、运行库检测/导入、首次向导、诊断报告 | 新装到首手对弈全程无命令行；导入失败无残留 |
| M3 棋谱 + 设置 | 1.5 周 | SGF 导入导出、棋谱库、设置项、自动保存/恢复 | SGF 往返与逐手走查通过 |
| M4 工具箱 + 稳定性 | 2 周 | GTP 控制台、日志查看、基准测试、错误矩阵逐项验证、性能打磨 | 第 10 章矩阵全项有人工验证记录；连续 30 分钟对弈无崩溃 |

总计约 **10–11 周**（1 名 Android 开发 + 1 名可协助真机测试的同学；引擎侧无改动假设）。如引擎需改动（例如需要额外的启动自检输出、`kata-analyze` 字段扩展），另算。

**v1.0 验收（DoD）**：

- 5.1–5.8 所有 P0 需求 AC 通过。
- 第 10 章错误矩阵逐项可复现并有预期提示。
- 真机测试矩阵至少覆盖：SM8550（HTP v73，主验证机）+ 一台非骁龙/骁龙 7 系设备（验证 CPU 回退与兼容提示）。
- 冷启动、后台切换、来电/闹钟中断、引擎被杀、存储不足、断网下载等异常用例通过。
- 无 P0/P1 级崩溃与 ANR；日志与诊断报告可定位问题。
- 合规自查通过（无专有库入包、无越权权限、关于页"非官方"声明与 KataGo/TFLite/模型版权声明齐全、不申请存储权限）。

---

## 13. 风险与决策记录

### 13.1 风险

| 风险 | 影响 | 缓解 |
| --- | --- | --- |
| 引擎启动参数/配置键与文档不一致（如 `-override-config` 语法、`kata-set-rules` 行为） | 启动失败或配置不生效 | M0 先做"契约核对"：以真机 `--help` 与 `kata-list-params` 为准，固化到 `EngineGateway` 常量并加集成测试 |
| 远端模型目录/下载源不可达 | 无法浏览/下载新模型 | 回退本地目录缓存（可标注缓存时间）；支持镜像与自定义目录地址；手动导入兜底；已装模型不受影响 |
| 非骁龙设备体验差 | 差评 | 明确引导 CPU 路线并给速度预警；不承诺性能 |
| 首次编译超时误判/重复启动 | 用户流失 | 独立超时档 + 进度卡 + 禁重复触发 + 日志滚动 |
| HTP 在多设备上的兼容差异（Skel/固件） | 部分机型加载失败 | 设备检测 + 诊断报告 + 引导导入匹配 Skel；错误码可追踪 |
| 管道/大输出导致内存或卡顿 | ANR/死锁 | 读线程独立、环形缓冲、行上限、UI 节流合并 |
| 复杂规则合法性（劫/全局同形/数子） | 误判 | 本地仅做基础判定，引擎仲裁兜底；终局只展示估计并明示 |
| 引擎仓库后续更新 | 契约漂移 | `EngineGateway` 隔离 + 版本探测（`version`/`kata-list-params`） |

### 13.2 已确认决策（2027-01-01 评审）

| # | 决策 | 结论 |
| --- | --- | --- |
| 1 | 应用名与包名 | 避让 KataGo 上游商标：不用 "KataGo" 作产品/包名/图标；关于页注明"非官方"并带完整版权声明 |
| 2 | 最低 Android 版本 | minSdk 29（Android 10） |
| 3 | 棋盘范围 | v1.0 仅 19 路（含 19 路让子）；9/13/15 路及自定义放 v1.1 |
| 4 | 运行库获取 | 允许在**应用内触发下载** `runtime.7z` 并解压到私有目录（下载前明示来源/许可）；专有库不随 APK 分发 |
| 5 | 语言 | v1.0 纯简体中文 |
| 6 | 产品名/包名 | 暂保留占位（GoNPU / `com.gonpu.app`），发布前定名 |
| 7 | humanv0 | v1.0 仅"检测 + 强制引导填 `humanSLProfile`"（详情/选用时选档位）；人味对弈档位放 v1.1 |
| 8 | 模型目录 | 远端清单、**不内置**、可更新；本地仅缓存；失败回退缓存 |
| 9 | AI 认输 | 沿用引擎默认认输行为，不隐藏 |
| 10 | 后台保活 | v1.0 不做前台服务；切后台过久由系统回收，回前台重建并重放局面 |

### 13.3 剩余开放问题

无。实现阶段如出现新问题另行记录（产品定名与包名发布前确认）。

---

## 14. 附录

### 14.1 参考的引擎 GTP 命令

`boardsize`、`clear_board`、`komi`、`fixed_handicap`、`play`、`genmove`、`undo`、`pass`、`final_score`、`kata-set-rules`、`kata-analyze`、`kata-genmove_analyze`、`kata-search`、`kata-search_cancellable`、`kata-search_analyze`、`kata-search_analyze_cancellable`、`kata-time_settings`、`kata-raw-nn`、`kata-get-param`、`kata-set-param`、`kata-get-params`、`kata-set-params`、`kata-list-params`、`kata-benchmark`、`kata-query`（P1 私有查询）、`name`、`version`、`quit`。

> 实测约定（见 `TECH-M0-EngineGateway.md` §1）：`kata-analyze` 的 `interval` 单位为厘秒且**没有** `maxVisits` 参数；对弈思考主路径用可取消、不落子的 `kata-search_analyze_cancellable`；普通响应以空行结束；括号内不传 GTP id。

### 14.2 关键参考文档（仓库内）

- `README.md`：状态、架构、模型下载、运行库来源、**集成方职责**、HTP/SoC 对照、许可。
- `docs/architecture.md`：子进程模型、后端分派、int8 量化、对称性。
- `docs/building.md`：构建与运行库、已知陷阱（`BYTE_ORDER`、C++17、`version` 空输出）。
- `docs/Pitfalls.md`：部署陷阱（`ADSP_LIBRARY_PATH` 重置、`files/app/hexagon`、短名、`gtpForceMaxNNSize`、humanv0、winrate 视角、缓存失效）。
- `docs/GTP_Extensions.md`：`kata-analyze` 输出字段与 `lz-analyze` 差异。
- `docs/Analysis_Engine.md`：分析引擎（若后续做批量分析）。
- `docs/Quantization.md`：模型生成与存根格式（用于导入校验的描述符字段理解）。

### 14.3 引擎集成契约速查（实现用）

| 项 | 值 |
| --- | --- |
| 启动 | `libkatago.so gtp -model <bin.gz> -config <cfg> [-override-config k=v,…]` |
| 工作目录 | 模型包目录（`hexagon/` 同级推导） |
| 环境 | `ADSP_LIBRARY_PATH`（含 nativeLib、modelDir/hexagon、runtimes、系统 adsp、/dsp） |
| 就绪序 | `name` → `version`（可空）→ `kata-list-params` |
| 失败判据 | 进程退出 / 看门狗超时 / 响应 `?`（命令级错误） |
| 结束 | `quit`；超时强杀 |
| 日志 | stderr，必须持续读；默认仅 ERROR |
| 首次加载 | 1–2 分钟（超时档 300 s） |
| 分析流 | `kata-analyze <color> <interval_cs> rootInfo ownership …`（interval 厘秒），空行结束响应 |

---

*本文档基于仓库 `Fly143/katago-npu-android`（克隆日期 2027-01-01，基线 KataGo v1.19.0）的 README 与 `docs/` 研究编写；引擎侧细节以仓库为准，实现前需以真机 `--help` 与 `kata-list-params` 做一次契约核对。*
