# M0 技术方案：EngineGateway（引擎进程接入层）

| 项目 | 内容 |
| --- | --- |
| 文档版本 | v1.0（评审稿） |
| 日期 | 2027-01-01 |
| 关联 PRD | `PRD-KataGo-NPU-GUI.md` v1.1（需求定稿） |
| 范围 | M0 技术原型：把 `libkatago.so gtp` 稳定接入 App，完成进程/管道/GTP/解析/状态机/恢复/探测的最小闭环 |
| 非范围 | 棋盘 UI、SGF、模型库界面、下载器、棋谱存储（M1+）；本阶段只做 debug 调试页验证 |
| 前置约定 | 不改引擎源码；不写业务代码，本文档仅定义契约、模块边界、时序与验证清单 |

---

## 1. 方案依据：对引擎源码的核对结果

以下事实来自仓库源码（`cpp/command/gtp.cpp`、`cpp/program/gtpconfig.cpp`、`cpp/neuralnet/hybridbackend.cpp`）核对，方案按此设计；标 ⚠ 的项需 M0 真机确认（见 §13.4）。

| # | 事实 | 依据（源码位置） | 对方案的影响 |
| --- | --- | --- | --- |
| F1 | **启动即加载模型**：`gtp` 入口先 `GTPEngine::setOrResetBoardSize()`，内部 `nnEval == NULL` 则同步 `initializeNNEvaluator()`，之后才进入 `while(getline(cin,line))` 命令循环 | gtp.cpp:2520 / 553–575 | 首次 HTP 编译期间，任何 `name` 请求都要排队等模型加载完；**就绪判定必须用"首个 `name` 响应到达"= 加载完成**，超时按首载档（默认 300 s） |
| F2 | **响应格式**：普通响应 `= <内容>` 或 `? <内容>`（`=`/`?` 后跟空格）；以**空行**结束。带数字前缀时是 `=123 <内容>`/**`=123`**（流式 header 无空格）。状态提示流式 header 为单独一行 `=` | gtp.cpp:2672–2712 | 响应拼装以"空行"为唯一结束标记；解析 `^([=?])\s?(\d+)?\s?(.*)$` 容错；**我们不用 id 前缀**，避免 `=` 后空格差异 |
| F3 | **命令中断语义**：读到任意输入行（**含空行**）就 `stopAndWait()` 当前 analyze 并 `cout << endl` 补一个换行；新命令继续处理 | gtp.cpp:2610–2628 | 取消 `kata-analyze` = 写一个空行，流以空行结束；取消后要等终结再发下一条 |
| F4 | **`kata-analyze` 参数**：`[player] [interval] key value …`；`interval` 单位为**厘秒**（`secondsPerReport = interval * 0.01`），即 100 ms → `10`；支持 key：`interval`、`rootInfo`、`ownership`、`ownershipStdev`、`movesOwnership`、`movesOwnershipStdev`、`pvVisits`、`pvEdgeVisits`、`noResultValue`、`minmoves`、`maxmoves`、`avoid`、`allow`、`focus` | gtp.cpp:2032–2116、2265 | **PRD 中 `interval 100` 写法是错的**，客户端做 ms→厘秒换算；⚠ `kata-analyze` **不接受** `maxVisits`/`maxTime`，搜索上限来自 cfg / `kata-time_settings`（或 M0 验证 `kata-set-param maxVisits` 是否热生效） |
| F5 | **可取消搜索**：`kata-search_analyze_cancellable` = 不落子 + 带 analyze 流 + 可被任意输入中断；实现走 `genMoveCancellable`，中断时 `onMove` 输出 `play cancelled`（`analyzing` 时），正常结束输出 `play <move>`；响应经 `printGTPResponseNoHeader` 以 `response\n\n` 结束 | gtp.cpp:1337–1357、3600–3641 | **对弈 AI 思考主路径改为 `kata-search_analyze_cancellable`**（可取消、无副作用、终局明确），客户端收到 move 后自己发 `play`。⚠ 取消竞态：可能先收到真实 `play <move>` 再结束 |
| F6 | `kata-genmove_analyze`/`genmove` 被中断时无 `play cancelled` 语义（`currentlyGenmoving` 只 `stopAndWait`） | gtp.cpp:2616–2620 | 不用于需要"停止思考"的场景；仅在不取消的流程用它 |
| F7 | **分析/思考参数动态性**：`kata-set-param KEY VALUE` / `kata-set-params {json}` 改的是 cfg；空值恢复默认；有 2 个禁改项（`dynamicPlayoutDoublingAdvantageCapPerOppLead`、`avoidRepeatedPatternUtility`） | gtp.cpp:~2985–3070 | 热参数用 `kata-set-params`；⚠ 是否每种参数实时生效以 `kata-list-params` 与真机为准 |
| F8 | **思考预算**：控制器未发时间设置时，`genmove` 系列默认回退时间控制（main 1 s）或 cfg 的 `maxVisits/maxPlayouts/maxTime`；`time_settings` / `kata-time_settings` 可设 | gtp.cpp:2543–2565、3208+ | AI 思考档位：时间档 → 思考前 `kata-time_settings`；访问数档 → cfg `maxVisits`（重启）或 ⚠`kata-set-param` |
| F9 | 启动时若 `logToStderr` 为 true，`startupPrintMessageToStderr` 的 `cerr` 输出被跳过（避免重复）；日志是否真的写 stderr 取决于仓库 Logger 默认级别（仓库称已降到 ERROR） | gtp.cpp:2393–2405 | **不能依赖 stderr 文本判断加载完成/失败**；stderr 只用于诊断与错误归因兜底 |
| F10 | 模型分派：真权重（`.bin.gz` ≥ 1,000,000 字节）→ Eigen；否则同名 `.dlc` → SNPE；否则同名 `.tflite` → TFLite/QNN；否则 Eigen | hybridbackend.cpp:119–180 | App 校验阈值与顺序必须逐字一致，不新增/不减 |
| F11 | `version` 可能输出空（仓库 building.md 记录），且 `name` 固定返回 `KataGo` | gtp.cpp:2739+ | `version` 空视为成功；**不要用 `name` 文本判断版本**，用它只做"已进入命令循环"的握手信号 |
| F12 | `-config` / `-model` / `-override-config KEY=VALUE,...` 为命令行参数；cfg 是 `KEY = VALUE` 行文本 | gtpconfig.cpp:21、commandline.cpp | 启动用全量 cfg 文件（App 每次重建）；不强依赖 `-override-config`（保留作调试），⚠确认没有必须走 override 的项 |

> 结论：引擎侧不需要改动即可支撑 M0；所有差异在 App 的 `EngineGateway` 层吸收。

---

## 2. 总体架构

```
┌──────────────────────────── :app (UI / ViewModel) ────────────────────────────┐
│  调试页(M0) / 对弈页(M1) / 分析页(M1) / 诊断页                                 │
└───────────────▲───────────────────────────────▲───────────────────────────────┘
                │ StateFlow<EngineState>        │ StateFlow<AnalyzeState> / logs
┌───────────────┴───────────────────────────────┴───────────────────────────────┐
│                     :engine（纯 Kotlin，无 Android 依赖 除少量接口）             │
│  EngineFacade ── EngineStateMachine ── Watchdog                               │
│       │                                                                        │
│       ├─ EngineProcess（spawn / stdin writer / stdout reader / stderr reader） │
│       ├─ GtpSession（事务队列：请求 / 流；响应拼装；取消；错误）                 │
│       ├─ AnalyzeParser（纯函数：行 → FrameDelta）  SearchParser（play/终结行）   │
│       ├─ LogRing（环形日志 + 异步落盘）                                         │
│       ├─ ConfigWriter（Settings → gtp.cfg + 启动参数）                          │
│       └─ ModelValidator（与 detectBackend 对齐）/ EnvProbe（SoC/HTP/库探测）     │
└───────────────┬───────────────────────────────────────────────────────────────┘
                │ ProcessBuilder(spawn, env, cwd)
        <nativeLibDir>/libkatago.so  gtp -model ... -config ...
                │ stdin / stdout / stderr（三条独立管道）
        ┌───────┴────────┐
        │ 子进程：引擎    │  (crash 隔离；App 被杀不拖累，反之亦然)
        └────────────────┘
```

设计原则：

1. **核心层纯 Kotlin**：`EngineProcess` 依赖可替换的 `ProcessFactory`；解析器/状态机/校验器都是纯函数或无 Android 依赖类，JVM 单测覆盖率优先。
2. **所有跨进程通信只走文本行**；不共享文件状态作为同步手段。
3. **线程模型显式**：读管道用专用 daemon 线程（阻塞 `read` 不可被协程取消），UI 用 `StateFlow` 消费（conflate）。
4. **一次只允许一个活动事务**（请求或流），杜绝响应错位；取消语义显式。

---

## 3. 模块职责与接口契约

> 下面是契约级签名（设计约定），实现细节在编码阶段确定；不包含实现体。

### 3.1 `EngineProcess`

```kotlin
class EngineProcess(
  private val factory: ProcessFactory,         // 真实现 ProcessBuilder；测试可注入假实现
  private val listeners: ProcessListeners      // onLine(stream, line), onExit(code), onError
) {
  fun start(cmd: List<String>, cwd: File, env: Map<String, String>): Boolean
  fun write(line: String): Boolean             // 写一行 + \n + flush；线程安全，串行
  fun writeBlank(): Boolean                    // 写一个空行（用于取消 analyze）
  fun destroy(graceMs: Long = 2_000)           // 先关闭 stdin；超时 SIGKILL
  @Volatile val isAlive: Boolean
  val pid: Int
}
```

- stdout / stderr 各一个 reader 线程；按 `\n` 切行，**单行上限 256 KB**，超限则截断并计数告警（防 `ownership` 异常行撑爆堆）。
- stderr 行不进入 GTP 事务，只进 `LogRing`。
- 进程退出回调只派发一次（`AtomicBoolean`）。
- `write` 失败立即上报"写失败 → 进程可能已死"，不等待 watchdog。

### 3.2 `GtpSession`（事务模型）

```kotlin
sealed interface GtpOutcome {
  data class Reply(val lines: List<String>) : GtpOutcome      // 普通响应（不含 =/? 与空行）
  data class Failure(val message: String) : GtpOutcome         // ? 错误响应
}
interface GtpHandle { fun cancel() ; val isActive: Boolean }

class GtpSession(private val proc: EngineProcess) {
  suspend fun request(cmd: String, timeout: Duration): GtpOutcome          // 普通请求
  fun startStream(cmd: String, onLine: (String) -> Unit, onEnd: (StreamEnd) -> Unit): GtpHandle
  suspend fun cancelActive(grace: Duration = 500.ms): CancelResult          // 写空行并等待流终结
}
sealed interface StreamEnd { data class Completed(val terminal: String?) : StreamEnd; data class Cancelled(val lateResult: String?) : StreamEnd; data class Broken(val reason: String): StreamEnd }
```

事务规则：

| 规则 | 说明 |
| --- | --- |
| 单活动事务 | `request`/`startStream` 排队；上一个流 `onEnd` 之前不会写新命令（`cancelActive` 除外） |
| 响应开始 | 行以 `=` 或 `?` 开头；流的 header 是单独 `=`（可能带 id 则 `=123`） |
| 响应结束 | 读到**空行**（strip `\r` 后为空） |
| `?` 错误 | 该响应内所有文本拼接为 `Failure.message`；事务结束 |
| 流 | header `=` 后每行回调 `onLine`（不含 `play` 行也照样回调）；空行 → `onEnd`。上层自己识别 `play <move>` / `play cancelled` |
| 取消 | `cancelActive` 写一个空行；在 `grace` 内收到空行（流正常终结）则按 `Cancelled`；超时则升级为杀进程 |
| 超时 | 由 `Watchdog` 统一触发；`request` 超时 → 杀进程重启；`stream` 无输出超时 → 杀进程重启 |
| 不使用 GTP id | 响应不带 id 解析歧义最小；串行事务已足够 |
| 编码 | UTF-8；命令里禁止 `\r`、`\n`；参数中不允许控制字符（校验后拒绝） |

### 3.3 `EngineStateMachine`

```kotlin
sealed interface EngineState {
  object Unconfigured : EngineState
  data class Launching(val modelId: String, val attempt: Int) : EngineState
  data class Warming(val modelId: String, val elapsedMs: Long, val softNotice: Boolean) : EngineState  // 已启动，等首个 name 响应
  object Ready : EngineState
  data class Searching(val kind: SearchKind, val elapsedMs: Long) : EngineState
  data class Analyzing(val sinceMs: Long) : EngineState
  data class Recovering(val attempt: Int) : EngineState
  data class Failed(val reason: FailureReason, val detail: String, val canRetry: Boolean) : EngineState
  object Stopped : EngineState
}
```

迁移表（事件 → 新状态 → 动作）：

| 当前 | 事件 | 新状态 | 动作 |
| --- | --- | --- | --- |
| Unconfigured | `start(model)` | Launching | 校验 → 写 cfg → spawn → 立即写 `name\n` |
| Launching | spawn 失败 / 写失败 | Failed(SpawnFailed) | 归因（ENOENT/EACCES/EPERM） |
| Launching | 进程退出 | Failed(ExitedEarly) | 抓 stderr 尾部 20 行归因 |
| Launching | 15 s 内无 `name` | Warming(softNotice=true) | 不失败，UI 切"首次加载可能 1–2 分钟" |
| Launching/Warming | 收到 `name` 响应 | Ready | 记 `loadDurationMs`；置首发状态；可选发 `version` |
| Launching/Warming | 超过 `initialLoadTimeout`（默认 300 s） | Failed(InitialLoadTimeout) | 杀进程；提示见 PRD E10 |
| Ready | 发起搜索 | Searching | 启动 `kata-search_analyze_cancellable`（或 `kata-analyze`） |
| Searching/Analyzing | 流结束（`play …` / 空行） | Ready | 清看门狗 |
| Searching/Analyzing | 用户取消 | 保持当前态直到 `onEnd` | 写空行；若已收到 `play <move>` 则按"已完成"处理（见 §7） |
| Searching/Analyzing | 无输出超时 / 进程退出 | Failed(Crashed/Unresponsive) | 记录；自动恢复（≤2 次） |
| Failed(Crashed…) | 自动恢复 | Recovering | respawn → 重放局面（M0 不重放，只到 Ready） |
| Recovering | 恢复成功 | Ready | M0：清空棋盘状态；M1：重放 §8 |
| 任意 | 用户停用/切模型 | Stopping → Launching/Stopped | `quit` → 2 s 强杀 |
| 任意 | 进程退出（非用户触发） | Failed(ExitedUnexpected) | 立刻（< 100 ms）检测到 |

### 3.4 `EngineFacade`（给 UI/ViewModel 的唯一入口）

```kotlin
class EngineFacade {
  val state: StateFlow<EngineState>
  val stats: StateFlow<EngineStats>           // visits, nps, lastFrameAt, model, backend
  fun configure(settings: EngineSettings, model: ModelRef)
  suspend fun start(): Result<Unit>            // 到 Ready 或 Failed
  suspend fun stop()
  suspend fun command(cmd: String): GtpOutcome // boardsize/play/undo/kata-set-params…
  fun analyze(params: AnalyzeParams): AnalyzeHandle
  fun searchAndSuggest(params: SearchParams): SearchHandle
  fun logSnapshot(level: LogLevel, filter: String?): List<LogEntry>
  fun diagnostics(): DiagnosticsReport
}
```

---

## 4. 进程与管道契约

### 4.1 启动命令（M0 固定）

```
<nativeLibDir>/libkatago.so  gtp
  -model  <filesDir>/models/<modelId>/model.bin.gz
  -config <filesDir>/engine/gtp.cfg
```

- **不使用 shell**（`ProcessBuilder(listOf(...))` 直接 spawn）；参数数组，不经引号转义。
- **cwd** = 模型包目录 `<filesDir>/models/<modelId>/`（引擎从 cwd 推 `hexagon/`）。
- **env**（继承 App 环境后追加/覆盖）：
  - `ADSP_LIBRARY_PATH = <nativeLibDir>;<modelDir>/hexagon;<filesDir>/runtimes;<filesDir>/runtimes/hexagon;/system/lib/rfsa/adsp;/system/vendor/lib/rfsa/adsp;/dsp`
  - 其余不设；不设 `LD_LIBRARY_PATH`。
- **文件命名归一化**：入库后统一为 `model.bin.gz` + `model.dlc`/`model.tflite`（基名 `model`），避免中文/空格/超长文件名对 cfg 与参数的影响；原始文件名仅作展示。
- **引擎二进制只放在 `jniLibs/arm64-v8a/libkatago.so`**（`extractNativeLibs=true`），绝不复制到私有目录执行（API 29+ W^X 会拒绝）。
- 依赖顺序：`logDir` 目录、`models/<id>/` 目录启动前确保存在。

### 4.2 cfg 生成

- 每次 `start()` 由 `ConfigWriter` 从 `EngineSettings + ModelRef` 全量生成并原子写入（写临时文件 → `renameTo`），内容见 PRD §4.8，另补：
  - `logDir = <filesDir>/logs/engine`（绝对路径，避免写进模型包目录）
  - `humanProfile` 等模型专属项
  - 访问数档位若走 cfg：`maxVisits = <n>`
  - 分析默认无限：不写 `maxVisits`/`maxTime`（或写极大值，M0 核对）
- 读取 cwd/配置键拼写错误的兜底：`kata-list-params` 响应缓存到 `EngineDebugInfo`，与 cfg 交叉对照，未知键记 warn 日志不阻塞。
- `-override-config`：M0 默认不用；诊断页提供"追加 override"仅调试。

### 4.3 stdio 策略（防死锁是硬要求）

- spawn 后立即起 3 个线程：stdout reader、stderr reader、stdin writer（阻塞队列）。
- **永远不停止消费** stdout/stderr，直到 EOF；UI 层订阅与否不影响消费。
- stderr → `LogRing`（容量 2000 条或 2 MB，满覆盖最旧）→ 异步落盘（单线程、队列满则丢并计数，绝不反压 reader）。
- stdout → 行分发器 → 当前事务；无活动事务时收到的行（理论不应有，除引擎主动输出如 `kata-benchmark` 中间行）进入 `orphanLines` 环形缓冲（调试用）。
- 启动时把 `logAllGTPCommunication=false`、`logSearchInfo=false`，避免 stderr 洪水；诊断页可开，开启需重启（M0 不做热切）。

### 4.4 生命周期

- 停止：`quit` → 等 EOF 或 2 s → `destroyForcibly()`；等待 reader 线程退出（≤ 1 s）；`Process.waitFor` 回收防僵尸。
- App 退到后台：不主动停引擎（消费线程保持）；系统回收是另一回事（v1.0 不做保活，见 PRD）。
- 同一时刻只允许一个引擎进程；`start()` 前必须 `stop()` 旧实例并确认其 reader 线程结束。

---

## 5. 就绪握手与首载 UX（F1/F9/F11）

```
start()
  ├─ 校验模型/写 cfg
  ├─ spawn（Launching）
  ├─ 立即写 "name\n"（不等待）
  ├─ 0–15 s：等待响应（Warming softNotice=false）
  ├─ >15 s：仍等待，softNotice=true → UI 文案切换为"首次加载 NPU 模型通常 1–2 分钟…"+ 滚动最近 stderr/日志
  ├─ 收到 "= KataGo"（≈模型加载完成）→ Ready，记录 loadDurationMs
  └─ > initialLoadTimeout（默认 300 s）→ 杀进程 → Failed(InitialLoadTimeout)
```

要点：

- **不把 15 s 当超时**：它只是一个"慢加载提示"阈值；真正超时只有 `initialLoadTimeout`。
- **不依赖 stderr 判断进度**：仓库把日志降到 ERROR，加载期可能一行都没有。UI 用不确定进度（indeterminate）+ 已耗时计时 + 日志尾部（有则显示）。
- 加载失败的典型形态：进程直接退出（缺库/dlopen 失败/模型不合法）→ 走 `ExitedEarly`，用 stderr 尾部关键词 + 退出码归因（映射表见 §10）。
- `version` 可选：Ready 后发一次（空响应视为成功），用于关于页/诊断。

---

## 6. 超时与看门狗

| 场景 | 软阈值（UI/日志） | 硬超时（动作） | 超时后 |
| --- | --- | --- | --- |
| 首个 `name` | 15 s（切提示） | `initialLoadTimeout`，默认 300 s（120–600 可配） | 杀 → `Failed(InitialLoadTimeout)`，不自动重试（避免无限循环），用户可手动重试 |
| 普通请求（boardsize/play/undo/kata-set-params…） | — | 10 s | 杀 → 自动恢复（≤2 次） |
| 分析流无输出 | `max(5 s, interval×10)` | 同左 | 杀 → `Failed(Unresponsive)` → 恢复 |
| 搜索流无输出 | 同上 | 同上 | 同上 |
| 搜索总时长 | 思考预算 + 10 s | 思考预算 + 30 s | 先 `cancelActive`，失败则杀 → 恢复 |
| `quit` | — | 2 s | `destroyForcibly` |
| 进程退出检测 | — | 立即（`waitFor`/流 EOF） | 进 Failed，自动恢复 |
| stdin 写失败 | — | 立即 | 视为进程死亡，走恢复 |

看门狗实现：单线程 `ScheduledExecutorService`，每 250 ms 检查 `activeTransaction` 的 `lastActivityAt` 与 `deadline`；命中即回调状态机。所有超时阈值集中在 `Timeouts` 对象，可被调试页覆盖（便于 M0 验证时缩短等待）。

---

## 7. 搜索与对弈的引擎交互（F3/F4/F5/F6/F8）

### 7.1 实时分析（不落子）

```
kata-analyze <color> <interval_cs> rootInfo true ownership true pvVisits true minmoves 1 maxmoves <N>
```

- `<interval_cs>` = UI 毫秒 / 100？**注意**：单位为厘秒（1/100 秒），100 ms → `10`；50 ms → `5`；200 ms → `20`；500 ms → `50`（允许小数如 `2.5` 表示 25 ms，M0 核对）。
- 取消：`cancelActive()`（写空行）；等空行；再发下一条。
- 默认分析不计上限（cfg 不写 `maxVisits`）；若设置"分析预算"：优先 ⚠`kata-set-params {"maxVisits":N}` 验证是否生效，否则 UI 侧到达 N 后主动取消，不改 cfg。

### 7.2 AI 思考（对弈落子）

采用 **`kata-search_analyze_cancellable`**（不落子、带流、可取消）：

```
1. 先设预算：
   - 时间档 T 秒 → kata-time_settings <...>（具体形式见 §13.4-5 核对）
   - 访问数档 N → prep：cfg maxVisits=N（重启）或 ⚠ kata-set-params {"maxVisits":N}
2. 发：kata-search_analyze_cancellable <color> <interval_cs> rootInfo true ownership true pvVisits true maxmoves <N>
3. 流：info/rootInfo/ownership 行 → AnalyzeParser → UI
4. 终结：
   - 正常：`play <vertex|pass|resign>`
   - 取消：`play cancelled`
   - 随后空行结束响应
5. 若正常得到 `play <vertex>`：由客户端发 `play <color> <vertex>` 落子（同步等 `=`）
   - 若返回 resign：不落子，标记 AI 认输
   - 若客户端此刻已切换局面（新局/悔棋）→ 丢弃该结果
```

取消竞态处理：

- `cancel()` 写空行后，可能先收到 `play <real move>` 或 `play cancelled`：
  - 收到 `play cancelled` → `SearchHandle.cancel()` 返回 `Cancelled`；
  - 收到真实 `play <move>` → 返回 `LateMove(move)`，由 UI 决定（PRD 默认：直接采用该手并提示"AI 已落子"；若当前局面已变则丢弃）；
- 取消命令发出后 1 s 未收流终结 → 杀进程重启（恢复后 UI 重放棋盘并提示）。

为何不用 `genmove`/`kata-genmove_analyze`：它们无法在保持分析流的同时安全取消（F6）；仅在"无取消需求"的路径（如深度分析一键走子、`kata-benchmark`）用普通请求/`genmove`。

### 7.3 基础对弈命令序列（M0 验证）

| 动作 | 命令 | 说明 |
| --- | --- | --- |
| 新局 | `boardsize 19` → `clear_board` → `kata-set-rules <r>` → `komi <k>` →（让子）`fixed_handicap <n>` | **必须显式 `boardsize`**（防 `wasDefault` 重置，Pitfalls 1370）；规则在 cfg 或 `kata-set-rules`，二选一 |
| 落子 | `play B D4` | 等 `=`；`?` → 非法（文案带回 UI 回滚） |
| 悔棋 | `undo` | 每次一手；人机对弈一次悔一手（AI 与玩家成对由 UI 逻辑控制） |
| 过手 | `play B pass` | — |
| 局面恢复 | 同上序列 + 逐手 `play` | 每手一个往返；300 手 < 1 s |

坐标系统一：内部用 `(x, y)`（0..18，左上角为 0,0）；GTP 坐标 = `('A'..'T' 跳过 'I')[x] + (19 - y)`；SGF 坐标 = `('a'+x)('a'+y)`。三套转换集中 `Coord` 工具类并单测。

---

## 8. 分析输出解析器（`AnalyzeParser`）

### 8.1 输入与输出

```kotlin
data class FrameDelta(
  val root: RootInfo? = null,
  val moves: List<MoveInfo>? = null,          // 本行给出的候选（全量快照）
  val ownership: FloatArray? = null,          // 行棋方视角；长度=361 才接受
  val ownershipStdev: FloatArray? = null
)
data class MoveInfo(val move: String, val order: Int?, val visits: Int?, val winrate: Float?,
  val scoreLead: Float?, val prior: Float?, val utility: Float?, val lcb: Float?, val pv: List<String>, val pvVisits: List<Int>?)
data class RootInfo(val visits: Int?, val winrate: Float?, val scoreLead: Float?, val utility: Float?)
```

### 8.2 逐行解析算法（鲁棒性优先）

1. 按空白 token 化（手写扫描，不构建正则每行）。
2. 用**已知键集合**预扫描 token 位置：`info`、`rootInfo`、`ownership`、`ownershipStdev`；以及段内键（`move/visits/edgeVisits/winrate/scoreLead/scoreStdev/scoreMean/scoreSelfplay/prior/utility/lcb/utilityLcb/weight/order/isSymmetryOf/noResultValue/pv/pvVisits/pvEdgeVisits/movesOwnership/movesOwnershipStdev`）。
3. 相邻已知键之间的 token 是前一个键的值；单值键只取第一个 token（多余的丢弃并记 `unknownTokens` 计数）；变长键（`pv`/`pvVisits`/`pvEdgeVisits`/`movesOwnership`/`movesOwnershipStdev`）取到下一个已知键前的全部 token（`pv` 再做合法性过滤：`^[A-HJ-T](1[0-9]|19)$|pass|resign`）。
4. 未知键（不在已知集合）按"占 1 个 token 的值"跳过；若落在变长键之后则被 `pv` 合法性过滤挡住 → 不会污染 PV。
5. 数值解析失败跳过该字段；`winrate` 超 [0,1] clamp 并计数；`ownership` 长度 ≠ 棋盘面积则整体丢弃。
6. 一行可有多个 `info` 段 + 结尾 `rootInfo` + `ownership`：任一存在即产出 `FrameDelta`。
7. 空行由 `GtpSession` 消费（不进入 parser）。

单测样本：真实抓取行（无 rootInfo 的 lz 风格行；带 rootInfo+ownership；`pvVisits`；乱序字段；未知新字段；缺 `order`；截断的 ownership；`movesOwnership` 长行 361×N）。

### 8.3 状态累积与 UI 流

- `AnalyzeState` 由 `AnalyzeParser` 输出合并：`root`/`ownership` 取最新；`moves` 按行替换后按 `order` 排序；`ownership` 换算黑/白视角由 UI 层按玩家设置完成（`-v` 白方视角=取反）。
- 暴露 `StateFlow<AnalyzeState>`（conflate）：UI 慢时丢中间帧，只保留最新；不排队、不阻塞 reader。
- 速率统计：`stats.visits/nps` 来自 `rootInfo.visits` 与时间差。

---

## 9. 模型校验与 `ConfigWriter`（对齐 F10）

`ModelValidator.validate(files: List<File>): ValidationResult`：

| 步骤 | 规则 | 结果 |
| --- | --- | --- |
| 分组 | 按 `.bin.gz` 基名分组；选文件必须含 `.bin.gz` | 缺主导出 `MissingStub`（提示"需要 .bin.gz 存根"） |
| 同名 | `.dlc`/`.tflite` 基名必须等于 `.bin.gz` 去掉 `.bin.gz` | `NameMismatch`（列出期望文件名）→ 自动归一化为 `model.*` |
| 存根判据 | `.bin.gz` size < 1,000,000 → 存根；≥ → 真权重（与引擎同阈值） | 存根无加速文件 → 警告"无法加载"（可强制导入） |
| 加速文件 | `.dlc` 存在 → SNPE；`.tflite` 存在 → TFLite；二者都有 → `.dlc` 优先（同 detectBackend 顺序） | 记录 `backend` 判定 |
| gzip 校验 | magic `1f 8b`；`GZIPInputStream` 读首行（≤ 4 KB） | 损坏 → `Corrupt` |
| 元数据 | 首行/描述符提取模型名（展示用）；文件名含 `humanv0` → `requiresHumanProfile=true` | 写入索引 |
| 棋盘推断 | `kata9x9` 前缀 → 9 路（仅提示 v1.0 不支持）；`M2` 系列 → 需 `gtpForceMaxNNSize` | 标签 |

`ConfigWriter.build(settings, model, filesDir): String` —— 模板见 PRD §4.8；固定项 + 动态项；键值全部来自白名单枚举（防注入）。

---

## 10. 环境探测（`EnvProbe`）与错误归因

### 10.1 探测项

| 项 | 方法 | 备注 |
| --- | --- | --- |
| ABI | `Build.SUPPORTED_ABIS` 含 `arm64-v8a` | 不含 → E01 |
| SoC | `Build.SOC_MODEL`(31+) → `Build.HARDWARE` → `Build.BOARD` → `/proc/cpuinfo` `Hardware` 行 | 正则抽取 `sm\d{4}`；映射 HTP 版本表（内置常量） |
| 预装库 | `File.exists()` 检查候选路径（`/vendor/lib64`、`/system/lib64`、`/vendor/lib/rfsa/adsp`、`/system/lib/rfsa/adsp`） | 读不到目录 → 状态 `Unknown` 不误报；只读 stat，不 `System.loadLibrary` |
| 应用自带库 | `runtimes/`、`<modelDir>/hexagon`、`filesDir/files/app/hexagon` 中的 `.so`/skel | skel 文件名与本机 HTP 版本比对，不匹配给警告 |
| 引擎二进制 | `nativeLibraryDir/libkatago.so` 存在且可执行 | 缺失 → E00（打包问题） |
| 存储 | `StatFs(filesDir)` 可用字节 | 低于阈值提示 |
| 进程信息 | `/proc/<pid>/status`（VmRSS）尝试读取 | 失败显示未知 |

判定策略：**软检测只做 UI 展示与预检提示；最终是否可用以"引擎启动 + 首个 `name` 成功"为准**（服务端真实 `dlopen` 行为可能受 SELinux/固件影响）。

### 10.2 启动失败归因（初版关键词表，M0 真机补充）

| stderr/退出特征 | 归类 | 用户提示（PRD 编号） |
| --- | --- | --- |
| `dlopen failed`、`library ... not found`、`libSNPE`、`libQnn`、`libtensorflowlite` | 缺运行库 | E06/E07/E08/E09 |
| `Could not open`、`No such file`、`Failed to open` | 模型/路径问题 | E02/E03/E05 |
| `humanSLProfile`、`SGFMetadata is required` | 需 human profile | E14 |
| `Failed to parse`、`Could not parse` | cfg 格式/参数问题 | 内部告警（记录 cfg 片段） |
| `out of memory`、`bad_alloc`、`SIGKILL`/exit 137 | 内存不足/被杀 | E15 类提示 |
| `boardsize`、`is larger than`、`nnXLen` | 棋盘/网络不匹配 | E13 |
| 其他退出码（非 0） | 未知失败 | E12 + 导出诊断 |

归因做成纯函数 `FailureClassifier(stderrTail, exitCode): FailureReason`，可单测。

---

## 11. 日志与诊断

- `LogEntry(ts, source=ENGINE_STDERR|APP|GTP, level, text)`；环形 2000 条；文件滚动（`logs/engine-YYYYMMDD.log`，单个 4 MB × 5）。
- UI 按可见性拉取快照（日志页每 200 ms 合批刷新）；不逐条事件化。
- GTP 调试（`logAllGTPCommunication=true`）只在诊断模式打开，写文件不写 UI 队列，避免 analyze 行洪水。
- 诊断报告内容：设备/SoC/HTP/ABI、库存在性表、引擎二进制信息、当前模型与 cfg（脱敏，不含用户路径？路径本身可保留但打码用户名）、最近 200 行日志、最近一次启动耗时与失败原因、GTP 最近 20 条命令（截断 200 字符）。生成纯字符串，用户手动分享。

---

## 12. 测试策略

### 12.1 JVM 单测（无 Android 依赖，`:engine` 模块）

| 对象 | 用例 |
| --- | --- |
| `AnalyzeParser` | 真实样本行 10+（含 rootInfo/ownership/pvVisits/乱序/未知字段/截断/缺 order）；空行不崩；ownership 长度校验；`pv` 合法性过滤 |
| `GtpSession` | 用假 `EngineProcess`（可编程的 stdout 脚本）测：请求-响应、`?` 错误、多行响应、流 + 空行、流中取消、取消竞态（先 play move）、id 前缀容错 |
| `EngineStateMachine` | 正常启动、15 s 软提示、300 s 硬超时、崩溃重启 ×2 后失败、取消后 Ready、写失败/退出竞态 |
| `ModelValidator` | 真权重（≥1 MB）、存根、缺 sibling、基名不匹配、gzip 损坏、`.dlc`+`.tflite` 并存取 `.dlc` |
| `ConfigWriter` | 键白名单、tsv 注入拒绝、每次输出确定性（快照测试） |
| `Coord`/`SocMapper`/`FailureClassifier` | 坐标互转穷举 19×19、SoC 字符串→HTP、关键词表 |

### 12.2 集成测试（真机 / 可选模拟器）

- 用 `androidTest` 或 debug 调试页手动跑：
  1. 启动 → `name` → Ready（记录耗时）；
  2. `boardsize 19`、`clear_board`、`play B D4`、`undo`；
  3. `kata-analyze b 10 rootInfo true ownership true pvVisits true`，断言 3 s 内 ≥ 10 帧且 `ownership.size==361`；
  4. `cancelActive()` 后 1 s 内回到 Ready，可立即发下一条；
  5. `kata-search_analyze_cancellable` 正常完成（`play X`）与取消（`play cancelled`）两条路径；
  6. `kill -9` 引擎 → 1 s 内检测到 → 自动重启 → Ready；
  7. `kata-benchmark 200` 返回可解析结果（M0 可跳过）。
- 故障注入（debug 构建）：用 `FakeProcess` 模拟慢输出、无输出、大量 stderr（>64 KB 不读测试）、大行（500 KB）、异常退出码；真机用 `run-as` + `kill -STOP` 模拟卡死。

### 12.3 性能基线（M0 记录，不设硬指标门槛）

- 冷启动到 Ready（warm）、首载耗时（首次编译）、analyze 帧间隔分布、reader 线程 CPU、App 内存增量、10 分钟长跑 RSS 曲线。

---

## 13. M0 任务拆解、退出标准与真机核对清单

### 13.1 任务拆解（约 10 个工作日）

| 天 | 任务 | 产出 |
| --- | --- | --- |
| D1–D2 | 工程骨架：`:engine`（纯 Kotlin）+ `:app`；`ProcessFactory`/`EngineProcess`、reader/writer 线程、`LogRing` | 能 spawn 引擎并在调试页看到 stdout/stderr 原始行 |
| D3 | `GtpSession`（请求/流/取消/错误）、`EngineStateMachine`、`Watchdog` | 调试页可输入任意 GTP 命令并收到响应；Ready 判定可用 |
| D4 | `AnalyzeParser` + 样本单测；`AnalyzeState` 合并与节流；调试页显示帧摘要（root visits/winrate、candidates、ownership 首尾） | 真机跑通 `kata-analyze` 流 |
| D5 | `search_analyze_cancellable`：`SearchHandle`、取消竞态、预算设置（`kata-time_settings`）、`play` 落子确认 | 调试页可"让引擎想一手→落子/取消" |
| D6 | `ModelValidator`、`ConfigWriter`、`EnvProbe`（SoC/HTP/库探测 + 诊断信息文本） | 诊断页可看检测结果与模型判定 |
| D7 | 崩溃检测与自动重启；失败归因函数；调试页故障注入按钮（杀进程/停止/超时缩短） | 崩溃恢复路径跑通（M0 不重放局面） |
| D8–D9 | 真机联调：DLC 与 TFLite 路线各跑通；首载提示逻辑验证；10 分钟长跑；填 §13.4 核对表 | 核对表回填、问题修复 |
| D10 | 收尾：单测补齐、契约常量固化、M0 演示与文档 | M0 评审 |

### 13.2 M0 退出标准（DoD）

1. 真机（SM8550 或同系，DLC 或 TFLite 任一路线）完成：启动→Ready→`boardsize/play/undo`→`kata-analyze` 流→取消→`search_analyze_cancellable` 完成/取消→`kill -9` 自动恢复，全部按预期。
2. 单测全绿：解析器（样本覆盖）、GtpSession（含取消竞态）、状态机（超时/恢复）、校验器、归因函数。
3. 连续 10 分钟 `kata-analyze`（interval 10）无死锁、无 OOM、内存曲线平稳（RSS 漂移 < 20%）。
4. 15 s 软提示与 300 s 硬超时行为正确（通过调试页缩短阈值验证）。
5. 进程退出检测 < 1 s；stdin 写失败能被及时归类。
6. stderr 大量输出（`logAllGTPCommunication=true` + 压测）不会阻塞引擎或 App。
7. 文档：§13.4 核对结果回填，形成《引擎契约实测记录》。

### 13.3 M0 明确不做

- 局面重放（崩溃恢复只到 Ready；重放逻辑 M1 实现并测试）。
- 棋盘、SGF、模型库/下载器、设置持久化、运行库导入 UI、工具页面完整交互。
- 多引擎实例、后台服务。

### 13.4 真机核对清单（M0 必须回填的 16 项）

| # | 待验证 | 预期/备选 |
| --- | --- | --- |
| 1 | `name` 响应精确字节（是否 `= KataGo\n\n`） | 按 F2 解析 |
| 2 | 启动期 stderr 有无输出、有无可用于进度提示的关键字 | 若无 → 保持不确定进度 |
| 3 | 启动到 Ready 的 warm 耗时与首载耗时 | 首载 1–2 min 量级 |
| 4 | `kata-analyze b 10 rootInfo true ownership true pvVisits true` 输出样本；`interval` 小数/厘秒行为 | 每 100 ms 一行 |
| 5 | `kata-analyze` 取消（写空行）后终结行是否为单独空行；流中多行之间无空行 | 是 |
| 6 | `kata-search_analyze_cancellable` 正常 `play xxx` / 取消 `play cancelled` 的格式；取消后会不会先来真实 move | 两路都要处理 |
| 7 | `kata-time_settings` 各形式下 AI 思考时间是否精确（时间档映射） | 例：5 s 档 ≈ 5 s 输出 |
| 8 | 访问数档：`kata-set-param maxVisits N` 是否热生效；否则只能重启写 cfg | 备选：重启 |
| 9 | `kata-set-param` 热生效范围（线程数 / komi / humanSLProfile / maxVisits） | 以 `kata-list-params` 为准 |
| 10 | `boardsize 19` 后是否重置规则/贴目（`wasDefault` 陷阱）；`clear_board` 清掉什么 | 显式设 komi/rules |
| 11 | `fixed_handicap N` 返回坐标与棋盘摆子是否一致；`set_free_handicap` 可用性 | 统一由 App 记录 |
| 12 | 9 路模型在 19 路上启动/落子时的报错文案 | 用于 E13 映射 |
| 13 | `humanv0` 未配 `humanSLProfile` 时是启动失败还是可运行后再报错 | 决定校验时机 |
| 14 | `logDir` 绝对路径接受；`logToStderr=true` 时 stderr 是否有仓库默认日志；`logLevel` 无配置键的确认 | 影响日志量与归因 |
| 15 | `quit` 退出码与退出耗时；kill -9 后 exitValue 表现（Java `Process`） | 记录 |
| 16 | `-override-config` 是否需要（全量 cfg 是否足够）；cfg 内含未知键引擎是否报错 | 若不报错更宽松 |

---

## 14. 对 PRD 的勘误与回写（M0 实施前同步修订 PRD）

| PRD 位置 | 原表述 | 修正为 |
| --- | --- | --- |
| §5.4.3 AI 行棋流程 | `kata-genmove_analyze`（或 `genmove`） | 主路径改为 **`kata-search_analyze_cancellable`** + 客户端 `play`；取消返回 `play cancelled`；竞态时采用已返回的 `play <move>`；`genmove` 仅用于无取消需求场景 |
| §5.5.1 分析命令 | `kata-analyze <color> <interval> rootInfo ownership pvVisits maxVisits <budget>` | 去掉不存在的 `maxVisits` 参数；`interval` 说明为**厘秒**（100 ms 写 `10`）；预算用 `kata-time_settings` / cfg / 客户端停止 |
| §4.8 cfg 基线 | `analysisPVLen = 10` 等 | 增加说明：`maxVisits` 默认不写（分析不限）；思考预算不写 cfg 时用 `kata-time_settings` |
| §14.1 命令清单 | 已有大部分 | 补 `kata-search_analyze_cancellable`、`kata-set-rules` 已在；标注常用命令的确定语义（终结行/单位） |

> 以上勘误只校正命令事实，不改变产品范围与流程结论。

---

## 15. 风险与备选

| 风险 | 概率 | 影响 | 备选/缓解 |
| --- | --- | --- | --- |
| 首载耗时在真机超出 300 s（低端机/大模型） | 低 | 误判超时 | 超时值 120–600 可配；软提示 15 s；超时后不自动重试，给"继续等待"或"换小模型" |
| `kata-set-param maxVisits` 不热生效 | 中 | 访问数档需重启 | 重启引擎（warm 快）或访问数档转为时间档近似 |
| 取消竞态导致 UI 与引擎棋盘不一致 | 中 | 落子错位 | 取消时若收到真实 `play` → 采用并提示；任何不一致触发"重放当前 App 棋盘局面"（M1 重放，M0 杀进程重启） |
| `kata-search_analyze_cancellable` 在部分模型/后端行为异常 | 低 | 对弈流程不可用 | 降级：`kata-analyze` 分析 + `genmove` 落子（不显示流式候选） |
| 引擎检测到"加载完"但实际不可用（如 HTP 失败回落 CPU） | 中 | 性能极差且用户不知 | 启动后读 `kata-list-params`/日志/耗时特征识别慢后端并提示；M1 在诊断页显示"实际后端"（可核对 `version` 中的模型名或日志） |
| 子进程被系统杀（后台） | 中 | 状态丢失 | v1.0 不做保活（已确认）；回到前台重建 → Failed(Unexpected)→自动恢复 → M1 重放局面 |
| stderr 日志在仓库构建里完全静默 | 中 | 归因困难 | 归因以"退出码 + 退出时机 + 主动探测（预检库文件）+ 受控诊断序列"为主；M0 确认后补充文案 |

---

## 16. 附：M0 调试页（最小验证界面）

一个仅 debug 可见的页面，用于跑通以上所有契约（不进入正式信息架构）：

- 顶部：状态机当前状态、PID、启动耗时、当前模型与判定后端。
- 按钮：`启动`、`停止`、`发 name/version`、`新局(19)`、`落子 B D4`、`撤销`、`开始分析`、`停止分析`、`AI 想一手`、`取消思考`、`杀进程(kill -9)`、`导出诊断`。
- 输入框：任意 GTP 命令 → 显示响应/错误。
- 输出区：AnalyzeStats（帧数、最后 root visits/winrate、candidates 前 3、ownership 首行 5 个数）、最近 50 行 stderr、最近 20 条 GTP。
- 时长/阈值调试：可把 15 s/300 s/10 s 缩短到 2 s/10 s/2 s 方便验证超时路径。

---

*本文档为 M0 设计依据；§13.4 的 16 项核对是进入 M1 前的门槛。若核对结果与 §1 的事实冲突，以实测为准并同步修订本文档与 PRD §14 的勘误表。*
