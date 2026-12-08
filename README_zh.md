<div align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="./docs/capy-logo-dark.svg" />
    <source media="(prefers-color-scheme: light)" srcset="./docs/capy-logo-light.svg" />
    <img alt="CAPY" src="./docs/capy-logo-light.svg" width="280" />
  </picture>

  <p>
    <strong>Capy</strong> — 终端 AIOps 与 Shell AI Harness
  </p>

  <h3>生产告警别慌，让 Capy 冷静接管终端。</h3>

  <p>
    <a href="./README.md">English</a> ·
    <a href="#运行截图">运行截图</a> ·
    <a href="#核心特性">核心特性</a> ·
    <a href="#快速开始">快速开始</a> ·
    <a href="#aiops-与-shell-ai-harness">AI Harness</a> ·
    <a href="#常用-tui-快捷键">快捷键</a> ·
    <a href="#本地调试靶机-agentapp">调试靶机</a>
  </p>

  <p>
    <img alt="Java 8+" src="https://img.shields.io/badge/Java-8%2B-orange?style=flat-square" />
    <img alt="Platform" src="https://img.shields.io/badge/Platform-Linux%20%7C%20macOS-blue?style=flat-square" />
    <img alt="AIOps & Shell AI" src="https://img.shields.io/badge/AIOps-Shell%20AI%20Harness-6366F1?style=flat-square" />
    <img alt="Tool Guardrails" src="https://img.shields.io/badge/Security-Read--Only%20Harness-16A34A?style=flat-square" />
  </p>
</div>

---

**Capy** 是一款面向 Linux 与 macOS 的轻量级终端 **AIOps 与 Shell AI Harness**，提供零侵入 Java 8 本地 JVM 诊断、离线 HTML 报告导出、兼容 OpenAI 协议的流式 AI 以及受控运维工具。

## 运行截图

### 应用发现与深度资源体检（`[1]`）

实时展示本机 Java 进程列表与深度资源面板，涵盖 CPU / 内存占用、堆与 GC 参数风险提醒、监听端口及脱敏启动命令。

![应用发现与深度资源体检](./docs/screenshots/process-discovery.jpg)

### AI 流式辅助诊断（按 `I`）

自动汇聚进程、线程、锁竞争、GC、网络与容量调优数据，流式输出 `P0`/`P1`/`P2` 分级优化建议与后续排查指引，并支持携带上下文继续追问。

![AI 流式辅助诊断](./docs/screenshots/ai-diagnosis.jpg)

### AI 多轮对话与工具 Harness（按 `C`）

支持在终端内直接发起多轮咨询、开启新会话并随时从历史列表切回旧对话继续追问，同时按需自主调用白名单工具（如 `list_java_processes`）核实真实进程与宿主机状态。

![AI 多轮对话与工具 Harness](./docs/screenshots/ai-chat.jpg)

## 核心特性

- **10 大终端交互视图**
  - `[1] 应用发现`：按 `CPU%` / `均CPU` / `RSS` / `PID` 排序与关键字过滤，展示深度系统资源、FD / Swap / cgroup 限额与脱敏启动命令
  - `[2] 一键体检`：多维度健康评分与风险项汇总，回车直达对应排查视图
  - `[3] JStack`：线程状态过滤、关键字搜索、线程池健康画像与离线堆栈导入
  - `[4] CPU 热点`：识别高 CPU 线程与热点方法栈帧
  - `[5] 锁分析`：死锁检测、真实锁竞争归因与条件等待切换
  - `[6] 堆栈对比`：多帧堆栈采集与对比，定位持续 `RUNNABLE` / `BLOCKED` 卡死线程
  - `[7] GC 采样`：支持后台持续录制（`jstat` 优先，跨用户只读受限时自动降级解析 GC 日志）与停顿统计
  - `[8] 网络聚合`：下游端点、上游 IP、本地监听端口与原始明细四维聚合
  - `[9] 堆直方图`：手动安全触发（绝不带 `:live` 触发 Full GC）及两次快照增长 Diff
  - `[0] 容量调优`：结合宿主机内存 / CPU / VM 混部数量评估启动参数并给出推荐配置
- **无头巡检与离线报告**：支持 `--inspect`、`--inspect-all`、`--tune` 直接命令行输出并导出单文件离线 HTML 报告（内嵌 SVG 趋势图）。

## AIOps 与 Shell AI Harness

无需引入任何重型 AI 框架依赖，基于标准 `HttpURLConnection` 实现原生流式 SSE（支持推理模型思考流 `reasoning_content`）与最多 6 轮 OpenAI Function Calling ReAct 编排循环：

- **应用 AI 诊断（按 `I`）**：自动收集除堆直方图外的全量运行态信息（进程/系统资源、风险体检、JStack 与线程池、锁竞争、CPU 热点、多帧对比、GC、网络、容量调优），流式输出诊断结论，并支持携带完整诊断上下文多轮追问（追问阶段支持按当前权限档位调用本地工具）。
- **黑屏多会话咨询（按 `C`）**：无需锁定任何 Java 进程即可在黑屏终端内直接调用公网或内网 OpenAI 兼容服务进行多轮咨询；支持随时按 `n` / `Ctrl+N` 开启新会话，按 `h` / `Ctrl+L` 打开内存历史会话列表并切回任意对话继续追问（也可用 `[` / `]` 快速切换、`d` 删除会话），按 `w` 导出为 Markdown。
- **默认「只读+审批运维」模式**：开箱即启用只读工具自动查证与中高危运维指令人工审批能力，无需额外手动切换开关。
- **4 类只读自动工具（免确认）**：
  - `list_java_processes`：列出本机全部 Java 进程及资源占用
  - `get_host_resources`：采集宿主机内存、Swap、CPU 核数与负载
  - `inspect_jvm_process`：对指定 PID 执行非堆综合排查
  - `run_readonly_cmd`：通过 `ProcessBuilder` 参数数组直调单条白名单只读命令（**严禁经过 `sh -c`**，硬拦截管道/重定向/写操作/危险参数与 `.ssh`/`/etc/shadow`/`.env` 等敏感路径，输出自动脱敏并限制 8 秒超时）
- **受控中高危运维工具 `run_ops_cmd`（分级人工审批 + 审计落盘）**：默认处于开启状态，强制要求模型提供执行原因 `reason`，并通过内嵌底部审批面板逐条人工确认（**永不自动记住免审**，支持随时用 `↑`/`↓` 滚动回看分析上下文）：
  - **覆盖 5 大类受控指令**：JVM 深度干预（`jmap`/`jcmd`/`jinfo -flag`/`jstack -F`）、进程与服务治理（`kill`/`pkill`/`systemctl`/`service`/`launchctl`/`docker`）、磁盘清理归档（`truncate`/`rm`/`mv`/`cp`/`tar`/`gzip`/`zip`）、网络探测抓包（`curl`/`wget`/`tcpdump -c`）、系统与权限变更（`sysctl -w`/`chmod`/`chown`/`mkdir`/`touch`）；全部仍走 `ProcessBuilder` 直调（超时 30 秒，支持 `Ctrl+S` 强制中断子进程），硬拦截 `/`、`/etc`、`/usr`、`/System`、通配符、`..`、`kill <= 1`、核心进程与敏感凭证路径。
  - **分级防误触确认**：**中危**指令按 `y` 允许 / `n` 或 `Esc` 拒绝；**高危**指令（如 `kill`、`rm`、`truncate`、服务启停、`sysctl -w`、`jinfo` 改参、`jstack -F` 等）需手动输入大写 `YES` 后回车放行。拒绝后将结果回传 AI 自动改给替代方案。
  - **本地审计日志**：每次策略拦截、人工审批决策、脱敏命令、原因与退出码/耗时均自动追加写入 `<exportDir>/capy-ops-audit.log`（默认 `./reports/capy-ops-audit.log`）。

## 环境要求

- **JDK 8+**（用于编译及调用本地 `jps` / `jstat` / `jstack` / `jmap`）
- **Maven 3.x**（仅构建可执行 JAR 时需要）

## 快速开始

### 1. 构建

```bash
mvn clean package
```

构建完成后生成可执行单文件：`target/capy.jar`。

### 2. 配置 AI 接口（默认对接 DeepSeek 公网地址）

在项目根目录创建 `.env.local`（已被 `.gitignore` 忽略，不会提交到仓库）：

```bash
CAPY_AI_URL="https://api.deepseek.com/v1/chat/completions"
CAPY_AI_KEY="sk-your-api-key"
CAPY_AI_MODEL="deepseek-chat"
```

内网环境可将 `CAPY_AI_URL` 修改为内网 OpenAI Chat Completions 兼容地址（支持根域名、`/v1` 或完整 `/v1/chat/completions`）；同时兼容 `OPENAI_BASE_URL` / `OPENAI_API_KEY`、旧版 `SYSTOOL_AI_*` 环境变量及 `-Dcapy.ai.*` 系统属性，也支持命令行参数 `--ai-url` / `--ai-key` / `--ai-model` 覆盖。

### 3. 启动与停止

```bash
# 启动 TUI
./start.sh

# 在另一个终端优雅停止
./stop.sh
```

部署时将 `start.sh`、`stop.sh` 和构建好的 `target/capy.jar` 按相同目录结构复制到目标机器。启动时无需源码和 Maven。

常用无头命令行示例：

```bash
java -jar target/capy.jar --inspect <PID>
java -jar target/capy.jar --inspect-all
java -jar target/capy.jar --tune
```

### 测试环境遥测采集

将发布包中的 `opentelemetry-javaagent.jar` 与 `capy.jar` 放在同一目录。使用 Maven 打包时，这两个文件都在 `target/` 中。

需要在报告里查看未覆盖区间的请求线程栈时，将 `capy-request-stack.jar` 也放在同一目录。Capy 生成的 JVM 参数会包含 `-Dotel.javaagent.extensions`。重启被测应用后，扩展会采样 JDK `HttpServer` 同步请求的处理线程，将样本随请求 Trace 导出。报告在瀑布图中标出落在未覆盖区间内的采样点。

该扩展也会采集池指标。报告的「池级监控」显示 `ThreadPoolExecutor` 的大小、忙闲、线程状态、队列深度和队列峰值。HikariCP 需要启用 `registerMbeans`，Jedis 需要启用 Commons Pool2 的 JMX 监控。连接池指标包括当前连接数、上限、活跃和空闲连接数，以及等待连接的线程数和峰值。

启动 TUI 后按大写 `O` 打开遥测采集，按 `Enter` 启动接收端。窗口按 P95 显示最近 60 秒采集到的 HTTP 接口 Top 10、样本数、P50 和 P99。按 `Tab` 查看 Agent 参数，按 `w` 将参数保存到采集目录的 `agent-args.txt`。按 `r` 生成快照报告，或按 `Enter` 停止采集并生成报告，文件均为采集目录下的 `analysis.html`。报告以同一时间刻度对比同接口的典型请求和最慢请求，标出子调用覆盖的时间与未覆盖区间。按 `Esc` 返回诊断台时采集继续运行。

在遥测窗口按 `b` 启停 Web 查看。默认地址为 `http://127.0.0.1:8088`，启动 Capy 时可用 `--otlp-web-port` 修改端口。浏览器每 2 秒读取内存里的接口、JVM 和池指标。有新批次时，Capy 每 15 秒生成一份 HTML 快照。停止采集后，仍可在 Web 页面查看和下载最终报告。

也可从命令行启动接收端：

```bash
java -jar target/capy.jar --otlp-receive --out ./reports
```

将 Capy 输出的 JVM 参数放在被测应用的 `-jar` 之前并重启应用。接收端默认监听 `127.0.0.1:4318`，可用 `--otlp-port` 改端口。Capy 和被测应用需共享回环网络，例如在同一台主机直接运行。接收的 Trace 和指标会保存到独立的 `otlp-*` 目录，格式为 OTLP Protobuf。

使用项目自带的靶机验证时，`--with-agent` 加载 OpenTelemetry Agent 和 Capy 扩展，`--http-load` 持续访问 `/api/fast` 和 `/api/slow`：

```bash
./agentApp/start.sh --with-agent --http-load
tail -f agentApp/logs/http-load.log
# 验证结束后停止靶机和请求循环
./agentApp/stop.sh
```

需要手动发请求时，只加 `--with-agent`。Agent 和扩展默认从 Capy 的 `target/` 目录读取，缺少文件时在项目根目录执行 `mvn package` 生成。如果 Capy 使用其他接收端口，启动时用 `CAPY_OTLP_ENDPOINT` 指定窗口里显示的地址。

靶机启动时会初始化 H2 内存数据库。`/api/fast` 用一条 JOIN 查询订单总价，`/api/slow` 先查订单明细，再逐项查商品价格，共五条 SQL。两个接口返回相同的订单总价，并保留固定的模拟等待时间。报告在对应的数据库调用下显示采集到的 SQL，JDBC 参数保留为 `?`。

## 常用 TUI 快捷键

| 快捷键 | 说明 |
| :--- | :--- |
| `←` / `→` 或 `0-9` | 切换诊断视图 |
| `↑` / `↓` 或 `j` / `k` | 移动光标或滚动详情 |
| `Tab` | 切换列表 / 详情焦点（AI 弹窗内切换输入 / 浏览模式） |
| `Enter` | `[1]`/`[0]` 锁定或取消锁定目标；AI 弹窗浏览态切入输入 |
| `I`（大写） | 对选中/锁定应用执行 AI 流式辅助诊断（排除堆直方图） |
| `C`（大写） | 打开独立的 AI 多轮对话窗口（黑屏内网自由咨询） |
| `n` / `Ctrl+N` | 在 AI 对话内开启新会话（原会话保留在内存历史中） |
| `h` / `Ctrl+L` 或 `[`/`]` | 打开历史会话列表切回旧对话（列表内 `d` 删除），或快速前后切换会话 |
| `y` / `n` / `YES+Enter` | 审批面板内确认执行中危（`y`）或高危（输入大写 `YES` 回车）指令，或拒绝（`n`/`Esc`） |
| `s` / `Ctrl+S` / `r` / `w` / `f` | AI 弹窗内：停止流式或中断命令 / 重试重诊 / 导出 Markdown / 切换跟随底部 |
| `r` / `e` / `?` / `q` | 刷新当前视图 / 导出 HTML / 查看帮助 / 退出 |

## 本地调试靶机 (agentApp)

仓库内置独立的零依赖 Java 8 模拟目标应用 `agentApp/`（模拟线程池波动、可控 CPU 热点、轻度锁竞争/可选死锁、Minor GC 与本地回环连接），便于开箱调试 Capy：

```bash
# 启动后台模拟 JVM（默认监听 127.0.0.1:18080）
./agentApp/start.sh

# 可选：开启真实死锁或更换端口
JAVA_OPTS="-Dagent.deadlock=true -Dagent.port=18081" ./agentApp/start.sh

# 停止模拟 JVM
./agentApp/stop.sh
```
