<div align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="./docs/capy-logo-dark.svg" />
    <source media="(prefers-color-scheme: light)" srcset="./docs/capy-logo-light.svg" />
    <img alt="CAPY" src="./docs/capy-logo-light.svg" width="280" />
  </picture>

  <p>
    <strong>Capy</strong> — 终端 AIOps 与 Shell AI Harness
  </p>

  <p>
    <a href="./README.md">English</a> ·
    <a href="#快速开始">快速开始</a> ·
    <a href="#测试环境遥测采集">压测采集</a> ·
    <a href="#核心特性">核心特性</a> ·
    <a href="#aiops-与-shell-ai-harness">AI Harness</a> ·
    <a href="#常用-tui-快捷键">快捷键</a> ·
    <a href="#本地调试靶机-agentapp">调试靶机</a> ·
    <a href="#运行截图">运行截图</a>
  </p>

  <p>
    <img alt="Java 8+" src="https://img.shields.io/badge/Java-8%2B-orange?style=flat-square" />
    <img alt="Platform" src="https://img.shields.io/badge/Platform-Linux%20%7C%20macOS-blue?style=flat-square" />
    <img alt="AIOps & Shell AI" src="https://img.shields.io/badge/AIOps-Shell%20AI%20Harness-6366F1?style=flat-square" />
    <img alt="Tool Guardrails" src="https://img.shields.io/badge/Security-Read--Only%20Harness-16A34A?style=flat-square" />
  </p>
</div>

---

**Capy** 是面向 Linux 和 macOS 的 Java 系统诊断工具，提供终端界面（TUI）和 HTML 报告。本机诊断可直接查看线程、锁、GC 和网络。测试环境可通过 Java Agent 采集压测流量、SQL 耗时、请求线程栈和池指标。配置 AI 后，可在终端继续追问诊断结果。

## 快速开始

安装 JDK 8 或更高版本。本机 JVM 诊断使用 `jps`、`jstat`、`jstack` 等 JDK 工具。只有从源码构建时需要 Maven 3.x。

已有可执行 JAR 时，在文件所在目录运行：

```bash
java -jar capy.jar
```

从源码启动时，在项目根目录运行：

```bash
mvn clean package
java -jar target/capy.jar
```

进入 TUI 后，在 `[1]` 选中 Java 进程并按 `Enter` 锁定目标，可切换到线程、锁或 GC 视图继续排查。本机诊断和遥测采集无需配置 AI Key。

部署时可直接复制并运行 `capy.jar`。如需使用 `./start.sh` 和 `./stop.sh`，将两个脚本与 `target/capy.jar` 按仓库中的目录结构一并复制。

### 命令行巡检

将示例中的 `12345` 换成实际 PID。

```bash
java -jar target/capy.jar --inspect 12345
java -jar target/capy.jar --inspect-all
java -jar target/capy.jar --tune
```

## 测试环境遥测采集

Capy 内置 OTLP 接收端，压测采集无需已有 APM。Capy 与被测应用需共享回环网络，例如直接运行在同一台主机上。

| 文件 | 用途 |
| --- | --- |
| `capy.jar` | 运行 Capy，接收数据并生成报告 |
| `opentelemetry-javaagent.jar` | 加载到被测 JVM，采集受支持的 HTTP、JDBC 等调用 |
| `capy-request-stack.jar` | 可选扩展，用于请求线程栈采样和池级监控 |

将所需 JAR 放在同一目录。从源码构建时，文件均在 `target/` 中。检测到扩展后，Capy 会在生成的参数中加入 `-Dotel.javaagent.extensions`。

1. 在 TUI 按 `o` 打开遥测窗口，再按 `Enter` 启动接收端。默认监听 `127.0.0.1:4318`，可在启动 Capy 时用 `--otlp-port` 修改；默认生成 10% Trace 采样与 gzip 压缩传输（可用 `--otlp-sample-rate` 调整，如全量 `1.0`），并按 256 MiB 压缩上限自动滚动淘汰最旧 Trace（可用 `--otlp-max-mb` 调整，指标持续保留不中断）。
2. 按 `v` 查看生成的 Agent 参数，或按 `w` 保存到采集目录的 `agent-args.txt`。将参数加到被测应用的 JVM 启动命令中，放在 `-jar` 之前，然后重启应用。可用[本地调试靶机](#本地调试靶机-agentapp)验证。
3. 发起压测。窗口显示最近 60 秒按 P95 排序的 HTTP 接口 Top 10，以及样本数、P50 和 P99。按 `b` 启停 Web 查看。默认监听 `127.0.0.1:8088`（可用 `--otlp-web-port` 修改端口）。跨机访问需要指定 `--otlp-web-host` 并设置环境变量 `CAPY_OTLP_WEB_TOKEN`，浏览器使用用户名 `capy` 和该口令登录。经不受信任的网络访问时，使用 SSH 隧道或 HTTPS 反向代理。Web 每 2 秒刷新内存中的接口、JVM 和池指标，有新增数据时每 15 秒生成 HTML 快照。按 `Esc` 返回诊断台，采集会继续。
4. 按 `r` 生成报告快照，或按 `Enter` 停止采集并生成最终报告。默认路径为 `reports/otlp-*/analysis.html`，原始 Trace 和指标也会以 gzip 压缩的 OTLP Protobuf（`.pb.gz`）格式保存在对应目录。Web 已开启时，停止采集后仍可查看和下载最终报告。

### 报告内容

- **接口耗时与 SQL**。以相同时间刻度对比同一接口的典型请求（P50）和最慢请求，展示已采集的子调用及其耗时、SQL 文本，以及子调用未覆盖的时间段。JDBC 绑定参数保留为 `?`。
- **请求线程栈**。启用扩展后，可在主流同步 HTTP 容器（Tomcat / Jetty / Servlet / JDK `HttpServer`）请求瀑布图中查看落在未覆盖区间内的栈样本，并针对长慢请求动态调整步长以覆盖全生命周期。默认高亮业务代码、展示业务热点并折叠 Spring/容器/代理帧（可一键切换完整栈，也可用 `--app-pkg` 或在遥测窗口按 `p` 实时指定多个业务包前缀）。
- **池级监控**。启用扩展后，可查看 `ThreadPoolExecutor` 的线程数、忙闲状态、队列深度及峰值。HikariCP 需启用 `registerMbeans`，Jedis 需启用 Commons Pool2 JMX。连接池指标包括连接上限、活跃和空闲连接数、等待线程数及峰值。
- **AI 压测诊断（可选）**。配置模型后，在 TUI 按 `a`、在 Web 点击「提交 AI 分析」，或运行 `java -jar target/capy.jar --otlp-analyze <采集目录> --otlp-ai`，将接口分位、调用链、采集到的 SQL、线程栈和池指标发给配置的模型。通过 TUI 的 `c` 或 `--code-path` 指定本次部署的 JAR 或类目录，可一并提交热点类反编译片段。诊断结果写入 `analysis.html`，停止采集、导出和定时刷新会复用已有结果。

也可在命令行单独启动接收端：

```bash
java -jar target/capy.jar --otlp-receive --out ./reports --otlp-sample-rate 0.1 --otlp-max-mb 256
```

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

- **应用 AI 诊断（按 `z`）**：自动收集除堆直方图外的全量运行态信息（进程/系统资源、风险体检、JStack 与线程池、锁竞争、CPU 热点、多帧对比、GC、网络、容量调优），流式输出诊断结论，并支持携带完整诊断上下文多轮追问（追问阶段支持按当前权限档位调用本地工具）。
- **黑屏多会话咨询（按 `t`）**：无需锁定任何 Java 进程即可在黑屏终端内直接调用公网或内网 OpenAI 兼容服务进行多轮咨询；支持随时按 `n` / `Ctrl+N` 开启新会话，按 `h` / `Ctrl+L` 打开内存历史会话列表并切回任意对话继续追问（也可用 `[` / `]` 快速切换、`d` 删除会话），按 `w` 导出为 Markdown。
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

### 配置 AI 接口（可选）

使用 `./start.sh` 时，在脚本所在目录创建 `.env.local`，脚本会自动加载。默认使用 DeepSeek。

```bash
CAPY_AI_URL="https://api.deepseek.com/v1/chat/completions"
CAPY_AI_KEY="sk-your-api-key"
CAPY_AI_MODEL="deepseek-chat"
```

内网环境可将 `CAPY_AI_URL` 修改为内网 OpenAI Chat Completions 兼容地址（支持根域名、`/v1` 或完整 `/v1/chat/completions`）；同时兼容 `OPENAI_BASE_URL` / `OPENAI_API_KEY`、旧版 `SYSTOOL_AI_*` 环境变量及 `-Dcapy.ai.*` 系统属性，也支持命令行参数 `--ai-url` / `--ai-key` / `--ai-model` 覆盖。

直接使用 `java -jar` 时，在启动前导出对应环境变量，或传入 JVM 属性和命令行参数。

## 常用 TUI 快捷键

| 快捷键 | 说明 |
| :--- | :--- |
| `←` / `→` 或 `0-9` | 切换诊断视图 |
| `↑` / `↓` 或 `j` / `k` | 移动光标或滚动详情 |
| `Tab` | 切换列表 / 详情焦点（AI 弹窗内切换输入 / 浏览模式） |
| `Enter` | `[1]`/`[0]` 锁定或取消锁定目标；AI 弹窗浏览态切入输入 |
| `Ctrl+G` / `Enter` | 在 AI 输入框换行或发送消息 |
| `z` | 对选中/锁定应用执行 AI 流式辅助诊断（排除堆直方图） |
| `o` | 打开遥测采集窗口 |
| `t` | 打开独立的 AI 多轮对话窗口（黑屏内网自由咨询） |
| `m` / `Ctrl+P` | 打开命令菜单并搜索当前工作区的操作 |
| `u` | 查看后台任务。在任务面板按 `x` 取消所选任务，按 `Enter` 打开所选 AI 任务的会话 |
| `Esc` | 返回上一层，正在运行的采集和生成继续。待审批时拒绝本次操作 |
| `n` / `Ctrl+N` | 在 AI 对话内开启新会话（原会话保留在内存历史中） |
| `h` / `Ctrl+L` 或 `[`/`]` | 打开历史会话列表切回旧对话（列表内 `d` 删除），或快速前后切换会话 |
| `y` / `n` / `YES+Enter` | 审批面板内确认执行中危（`y`）或高危（输入大写 `YES` 回车）指令，或拒绝（`n`/`Esc`） |
| `s` / `Ctrl+S` / `r` / `w` / `f` | AI 弹窗内：停止流式或中断命令 / 重试重诊 / 导出 Markdown / 切换跟随底部 |
| `r` / `e` / `?` / `q` | 刷新当前视图 / 导出 HTML / 查看帮助 / 退出 |

在 AI 输入框内，方向键移动光标，`Home` / `End` 跳到行首或行尾。支持 Bracketed Paste 的终端会将多行内容插入草稿，按 `Enter` 整段发送。

窗口至少需要 60 列、18 行。窄屏使用单面板，通过 `Tab` 在可用的列表和详情间切换。设置 `NO_COLOR=1` 使用无彩模式。可用 `CAPY_TUI_COLOR` 指定 `none`、`16`、`256` 或 `truecolor`。

## 本地调试靶机 (agentApp)

仓库内置 Java 8 靶机 `agentApp/`，模拟线程池活动、CPU 热点、锁竞争、Minor GC 和本地回环连接，并通过 H2 内存数据库提供 HTTP 测试接口。

```bash
# 启动后台模拟 JVM（默认监听 127.0.0.1:18080）
./agentApp/start.sh

# 可选：开启真实死锁或更换端口
JAVA_OPTS="-Dagent.deadlock=true -Dagent.port=18081" ./agentApp/start.sh

# 停止靶机及请求循环
./agentApp/stop.sh
```

验证压测采集时，先在 Capy 按 `o`、`Enter` 启动接收端，再在另一个终端运行：

```bash
./agentApp/start.sh --with-agent --http-load
tail -f agentApp/logs/http-load.log
```

`--with-agent` 要求加载 Java Agent 和 Capy 扩展，可单独使用并手动发送 HTTP 请求。`--http-load` 持续请求 `/api/fast` 和 `/api/slow`，也会自动加载 Java Agent，并在扩展 JAR 存在时加载扩展。脚本会打印实际 HTTP 地址。Agent 默认向 `http://127.0.0.1:4318` 发送数据，可通过 `CAPY_OTLP_ENDPOINT` 指定其他地址。

两个接口返回相同的订单总价。`/api/fast` 执行一条 JOIN 查询，`/api/slow` 先查订单明细，再逐项查商品价格，共五条 SQL。接口还包含固定的模拟等待时间，可在报告中结合 SQL 耗时与请求栈查看。

## 运行截图

### 应用发现与深度资源体检（`[1]`）

实时展示本机 Java 进程列表与深度资源面板，涵盖 CPU / 内存占用、堆与 GC 参数风险提醒、监听端口及脱敏启动命令。

![应用发现与深度资源体检](./docs/screenshots/process-discovery.jpg)

### AI 流式辅助诊断（按 `z`）

自动汇聚进程、线程、锁竞争、GC、网络与容量调优数据，流式输出 `P0`/`P1`/`P2` 分级优化建议与后续排查指引，并支持携带上下文继续追问。

![AI 流式辅助诊断](./docs/screenshots/ai-diagnosis.jpg)

### AI 多轮对话与工具 Harness（按 `t`）

支持在终端内直接发起多轮咨询、开启新会话并随时从历史列表切回旧对话继续追问，同时按需自主调用白名单工具（如 `list_java_processes`）核实真实进程与宿主机状态。

![AI 多轮对话与工具 Harness](./docs/screenshots/ai-chat.jpg)
