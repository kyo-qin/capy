# SysTool — Java 8 零侵入本地 JVM 诊断 TUI 工具

SysTool 是一款面向 Linux 与 macOS 的纯终端（TUI）Java 8 本地 JVM 诊断与问题排查工具，打包后仅单文件约 1MB，同时支持无头 CLI 一键巡检、离线 HTML 报告导出以及兼容 OpenAI Chat Completions 协议的流式 AI 辅助诊断与多轮终端咨询。

## 核心特性

- **10 大终端交互视图**
  - `[1] 应用发现`：按 CPU / 均 CPU / RSS / PID 排序与过滤，展示深度系统资源、FD/Swap/cgroup 与脱敏命令行
  - `[2] 一键体检`：多维度健康评分与风险项汇总，回车直达对应排查视图
  - `[3] JStack`：线程状态过滤、关键字搜索、线程池健康画像与离线堆栈导入
  - `[4] CPU 热点`：识别高 CPU 线程与热点方法栈帧
  - `[5] 锁分析`：死锁检测、真实锁竞争归因与条件等待切换
  - `[6] 堆栈对比`：多帧堆栈采集与对比，定位持续 `RUNNABLE` / `BLOCKED` 卡死线程
  - `[7] GC 采样`：支持后台持续录制（`jstat` 优先，受限自动降级读取 GC 日志）与停顿统计
  - `[8] 网络聚合`：下游端点、上游 IP、本地监听端口与原始明细四维聚合
  - `[9] 堆直方图`：手动安全触发（绝不带 `:live` 触发 Full GC）及两次快照增长 Diff
  - `[0] 容量调优`：结合宿主机内存/CPU/VM 混部数量评估启动参数并给出推荐配置
- **无头巡检与 HTML 报告**：支持 `--inspect`、`--inspect-all`、`--tune` 直接命令行输出并导出单文件离线 HTML 报告。
- **AI 流式诊断与只读工具 Harness（无新增第三方依赖）**
  - 按 **`I`**：收集除堆直方图外的全部运行态信息，流式输出 AI 诊断报告，并支持携带上下文多轮追问；
  - 按 **`C`**：随时开启独立多轮技术对话（适配内网黑屏环境调用内网 OpenAI 兼容服务）；
  - 内置严格只读白名单工具 Harness（`list_java_processes`、`get_host_resources`、`inspect_jvm_process`、`run_readonly_cmd`），不经 `sh -c` 直调、拦截写操作与敏感凭证路径，支持 **`t` / `Ctrl+T`** 一键开关。

## 环境要求

- JDK 8+（用于编译及调用本地 `jps` / `jstat` / `jstack` / `jmap`）
- Maven 3.x（构建可执行 JAR）

## 快速开始

### 1. 构建

```bash
mvn clean package
```

构建完成后生成可执行单文件：`target/systool.jar`。

### 2. 配置 AI 接口（可选，默认对接 DeepSeek 公网地址）

在项目根目录创建 `.env.local`（已被 `.gitignore` 忽略，不会泄露密钥）：

```bash
SYSTOOL_AI_URL="https://api.deepseek.com/v1/chat/completions"
SYSTOOL_AI_KEY="sk-your-api-key"
SYSTOOL_AI_MODEL="deepseek-chat"
```

内网环境可将 `SYSTOOL_AI_URL` 修改为内网 OpenAI Chat Completions 兼容地址（支持根域名、`/v1` 或完整 `/v1/chat/completions`）；也可通过环境变量或 CLI 参数 `--ai-url` / `--ai-key` / `--ai-model` 覆盖。

### 3. 启动与停止

```bash
# 启动 TUI（首次未构建会自动 mvn package；加 --build 强制重编译）
./start.sh

# 其他终端中优雅停止
./stop.sh
```

常用无头命令行示例：

```bash
java -jar target/systool.jar --inspect <PID>
java -jar target/systool.jar --inspect-all
java -jar target/systool.jar --tune
```

## 常用 TUI 快捷键

| 快捷键 | 说明 |
| :--- | :--- |
| `←` / `→` 或 `0-9` | 切换诊断视图 |
| `↑` / `↓` 或 `j` / `k` | 移动光标或滚动详情 |
| `Tab` | 切换列表 / 详情焦点（AI 弹窗内切换输入 / 浏览模式） |
| `Enter` | `[1]` 应用发现页锁定目标；AI 弹窗浏览态切入输入 |
| `I`（大写） | 对选中/锁定应用执行 AI 流式辅助诊断（排除堆直方图） |
| `C`（大写） | 打开独立的 AI 多轮对话窗口（黑屏内网自由咨询） |
| `t` / `Ctrl+T` | 在 AI 弹窗内一键开关只读系统/JVM 工具能力 |
| `r` / `e` / `?` / `q` | 刷新当前视图 / 导出 HTML / 查看帮助 / 退出 |

## 本地调试靶机 (`agentApp/`)

仓库内附带独立的零依赖 Java 8 模拟应用 `agentApp/`（模拟线程池波动、CPU 热点、锁竞争/可选死锁、Minor GC 与本地回环连接），便于本地调试 SysTool：

```bash
# 启动后台模拟 JVM（默认监听 127.0.0.1:18080）
./agentApp/start.sh

# 可选：开启真实死锁或指定端口
JAVA_OPTS="-Dagent.deadlock=true -Dagent.port=18081" ./agentApp/start.sh

# 停止模拟 JVM
./agentApp/stop.sh
```
