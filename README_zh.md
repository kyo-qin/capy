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
    <img alt="Single JAR" src="https://img.shields.io/badge/Single%20JAR-%3C%201MB-0F766E?style=flat-square" />
    <img alt="AIOps & Shell AI" src="https://img.shields.io/badge/AIOps-Shell%20AI%20Harness-6366F1?style=flat-square" />
    <img alt="Tool Guardrails" src="https://img.shields.io/badge/Security-Read--Only%20Harness-16A34A?style=flat-square" />
  </p>
</div>

---

**Capy** 是一款轻量级黑屏终端 **AIOps 与 Shell AI Harness** 工具（面向 Linux 与 macOS，单文件可执行 JAR 小于 `1 MB`）——现已内置零侵入 Java 8 本地 JVM 全维诊断、离线 HTML 报告导出以及兼容 OpenAI 协议的流式 AI 与安全只读工具护栏，持续演进为面向生产环境的终端 AI 运维工作台。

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

无需引入任何重型 AI 框架依赖，基于标准 `HttpURLConnection` 实现原生流式 SSE 与 OpenAI Function Calling 循环：

- **应用 AI 诊断（按 `I`）**：自动收集除堆直方图外的全量运行态信息（进程/系统资源、风险体检、JStack 与线程池、锁竞争、CPU 热点、多帧对比、GC、网络、容量调优），流式输出诊断结论，并支持携带完整诊断上下文多轮追问。
- **黑屏多会话咨询（按 `C`）**：无需锁定任何 Java 进程即可在黑屏终端内直接调用公网或内网 OpenAI 兼容服务进行多轮咨询；支持随时按 `n` / `Ctrl+N` 开启新会话，按 `h` / `Ctrl+L` 打开内存历史会话列表并切回任意对话继续追问（也可用 `[` / `]` 快速切换），按 `w` 导出为 Markdown。
- **受控安全工具 Harness**：在多轮对话与追问中允许模型自主调用 4 类只读工具核实真实机器状态（按 **`t`** 或 **`Ctrl+T`** 一键开关）：
  - `list_java_processes`：列出本机全部 Java 进程及资源占用
  - `get_host_resources`：采集宿主机内存、Swap、CPU 核数与负载
  - `inspect_jvm_process`：对指定 PID 执行非堆综合排查
  - `run_readonly_cmd`：通过 `ProcessBuilder` 参数数组直调单条白名单只读命令（**不经过 `sh -c`**，硬拦截管道/重定向/写操作/危险参数与 `.ssh`/`/etc/shadow`/`.env` 等敏感路径，输出自动脱敏并限制 8 秒超时）

## 环境要求

- **JDK 8+**（用于编译及调用本地 `jps` / `jstat` / `jstack` / `jmap`）
- **Maven 3.x**（构建可执行 JAR）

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

内网环境可将 `CAPY_AI_URL` 修改为内网 OpenAI Chat Completions 兼容地址（支持根域名、`/v1` 或完整 `/v1/chat/completions`）；向下兼容旧版 `SYSTOOL_AI_*` 环境变量，也支持命令行参数 `--ai-url` / `--ai-key` / `--ai-model` 覆盖。

### 3. 启动与停止

```bash
# 启动 TUI（首次未构建会自动打包；加 --build 强制重编译）
./start.sh

# 在另一个终端优雅停止
./stop.sh
```

常用无头命令行示例：

```bash
java -jar target/capy.jar --inspect <PID>
java -jar target/capy.jar --inspect-all
java -jar target/capy.jar --tune
```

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
| `h` / `Ctrl+L` 或 `[`/`]` | 打开历史会话列表切回旧对话，或快速前后切换会话 |
| `t` / `Ctrl+T` | 在 AI 弹窗内一键开关只读系统/JVM 工具能力 |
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
