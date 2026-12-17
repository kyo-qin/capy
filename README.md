<div align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="./docs/capy-logo-dark.svg" />
    <source media="(prefers-color-scheme: light)" srcset="./docs/capy-logo-light.svg" />
    <img alt="CAPY" src="./docs/capy-logo-light.svg" width="280" />
  </picture>

  <p>
    <strong>Capy</strong> — Terminal AIOps &amp; Shell AI Harness
  </p>

  <p>
    <a href="./README_zh.md">简体中文</a> ·
    <a href="#quick-start">Quick Start</a> ·
    <a href="#load-test-telemetry">Load Test Telemetry</a> ·
    <a href="#features">Features</a> ·
    <a href="#aiops--shell-ai-harness">AI Harness</a> ·
    <a href="#keybindings">Keybindings</a> ·
    <a href="#local-demo-target-agentapp">Demo Target</a> ·
    <a href="#screenshots">Screenshots</a>
  </p>

  <p>
    <img alt="Java 8+" src="https://img.shields.io/badge/Java-8%2B-orange?style=flat-square" />
    <img alt="Platform" src="https://img.shields.io/badge/Platform-Linux%20%7C%20macOS-blue?style=flat-square" />
    <img alt="AIOps & Shell AI" src="https://img.shields.io/badge/AIOps-Shell%20AI%20Harness-6366F1?style=flat-square" />
    <img alt="Tool Guardrails" src="https://img.shields.io/badge/Security-Read--Only%20Harness-16A34A?style=flat-square" />
  </p>
</div>

---

**Capy** is a Java diagnostics tool for Linux and macOS with a terminal UI (TUI) and HTML reports. Inspect threads, locks, GC, and network activity on local JVMs, or use a Java agent in a test environment to capture HTTP traffic, SQL timings, request thread stacks, and pool metrics. Configure an AI endpoint to ask follow-up questions from the terminal.

## Quick Start

Install JDK 8 or later. Local JVM diagnostics use JDK tools such as `jps`, `jstat`, and `jstack`. Maven 3.x is required to build from source.

If you already have the executable JAR, run it from its directory:

```bash
java -jar capy.jar
```

To build and run from source, use the repository root:

```bash
mvn clean package
java -jar target/capy.jar
```

In the TUI, select a Java process in `[1]` and press `Enter` to lock onto it. Then switch to the thread, lock, or GC views to investigate. Local diagnostics and telemetry collection work without an AI key.

For deployment, copy and run `capy.jar` directly. To use `./start.sh` and `./stop.sh`, copy both scripts and `target/capy.jar` with the same directory layout as the repository.

### Headless Inspection

Replace `12345` with the target PID.

```bash
java -jar target/capy.jar --inspect 12345
java -jar target/capy.jar --inspect-all
java -jar target/capy.jar --tune
```

## Load Test Telemetry

Capy includes an OTLP receiver and works without an existing APM setup. Capy and the application under test must share the same loopback network, for example by running directly on the same host.

| File | Purpose |
| --- | --- |
| `capy.jar` | Runs Capy, receives data, and generates reports |
| `opentelemetry-javaagent.jar` | Loads into the target JVM and captures supported calls such as HTTP and JDBC |
| `capy-request-stack.jar` | Optional extension for request thread stack sampling and pool monitoring |

Place the JARs in the same directory. When building from source, they are in `target/`. If Capy finds the extension, it adds `-Dotel.javaagent.extensions` to the generated JVM options.

1. In the TUI, press `o` and then `Enter` to start the receiver. It listens on `127.0.0.1:4318` by default (`--otlp-port`). Generated agent options default to 10% trace sampling (`--otlp-sample-rate`) and gzip compression; traces rotate automatically at the 256 MiB compressed limit (`--otlp-max-mb`) while metrics stay continuous.
2. Press `v` to view the generated agent options or `w` to save them to `agent-args.txt` in the collection directory. Add them before `-jar` in the target application's JVM command and restart the application. You can use the [local demo target](#local-demo-target-agentapp) to try this workflow.
3. Run the load test. The TUI shows the top 10 HTTP endpoints from the last 60 seconds ranked by P95, with sample counts, P50, and P99. Press `b` to toggle the web view. It listens on `127.0.0.1:8088` by default. To enable remote access, set `--otlp-web-host` and the `CAPY_OTLP_WEB_TOKEN` environment variable, then sign in using `capy` as the username and the token as the password. Use an SSH tunnel or an HTTPS reverse proxy across untrusted networks. The web view refreshes in-memory endpoint, JVM, and pool metrics every two seconds. Capy generates an HTML snapshot every 15 seconds when new data arrives. Press `Esc` to return to the main TUI while collection continues.
4. Press `r` for a report snapshot or `Enter` to stop collection and generate the final report. The default path is `reports/otlp-*/analysis.html`. Raw traces and metrics are stored as gzip-compressed OTLP Protobuf (`.pb.gz`) in the same directory. If the web view is enabled, you can still view and download the final report after collection stops.

### What the Report Shows

- **Endpoint latency and SQL.** Compare the typical (P50) and slowest requests for the same endpoint on a shared timeline. The waterfalls show recorded child calls, their duration, captured SQL, and time outside those calls. JDBC bind parameters appear as `?`.
- **Request thread stacks.** With the extension enabled, waterfalls for synchronous HTTP server requests (Tomcat, Jetty, Servlet, or JDK `HttpServer`) can show stack samples taken outside recorded child calls, with adaptive thinning across long slow requests. Business frames are highlighted with hotspots surfaced and framework/proxy frames collapsed by default (toggleable to full stack, or narrowed via `--app-pkg` or pressing `p` in the telemetry modal).
- **Pool monitoring.** With the extension enabled, see `ThreadPoolExecutor` thread counts, busy and idle states, and current and peak queue depth. Enable `registerMbeans` for HikariCP or Commons Pool2 JMX for Jedis. Connection pool metrics include the connection limit, active and idle connections, and current and peak waiter counts.
- **AI load-test diagnosis (optional).** Once a model is configured, press `a` in the TUI, submit an analysis in the web view, or run `java -jar target/capy.jar --otlp-analyze <capture-directory> --otlp-ai` to send telemetry, including captured SQL and thread stacks, to the configured model. Use `c` in the TUI or `--code-path` to provide the deployed JAR or class directory and include decompiled hot methods. Stopping collection, exporting, and refreshing the report reuse the saved analysis in `analysis.html`.

To run the receiver from the command line:

```bash
java -jar target/capy.jar --otlp-receive --out ./reports --otlp-sample-rate 0.1 --otlp-max-mb 256
```

## Features

- **10 Interactive TUI Views**
  - `[1] Process Discovery`: Sort and filter local JVMs by `CPU%`, average CPU, `RSS`, or `PID`, with deep OS resource details, FD / Swap / cgroup limits, and masked command lines.
  - `[2] Health Check`: Multi-dimensional risk scoring with jump-to-view shortcuts.
  - `[3] JStack`: Thread state filtering, text search, thread-pool health summaries, and offline dump import.
  - `[4] Hot Threads`: CPU-consuming thread attribution and hot stack frames.
  - `[5] Lock Analysis`: Deadlock detection, real monitor contention grouping, and optional condition-wait inspection.
  - `[6] Stack Diff`: Multi-frame sampling to pinpoint stuck `RUNNABLE` or `BLOCKED` threads.
  - `[7] GC Monitor`: Background continuous recording (`jstat` primary with read-only GC log fallback) and pause statistics.
  - `[8] Network`: 4-way aggregation across remote endpoints, hosts, listening ports, and raw connections.
  - `[9] Heap Histogram`: On-demand safe sampling (never uses `:live` to avoid triggering Full GC) with snapshot diffing.
  - `[0] Capacity Tuning`: Evaluates host memory/CPU headroom across co-located JVMs and suggests tuned flags.
- **Headless CLI & Offline HTML Reports**: Run `--inspect`, `--inspect-all`, or `--tune` to print summaries and export self-contained HTML reports with inline SVG charts.

## AIOps & Shell AI Harness

Built in pure Java 8 over standard `HttpURLConnection` with zero extra framework dependencies, supporting SSE streaming (including reasoning streams `reasoning_content`) and up to 6 rounds of OpenAI Function Calling ReAct orchestration:

- **Target AI Diagnosis (`z`)**: Automatically collects all non-heap runtime data (process/OS health, risk check, JStack & pools, locks, hot threads, stack diff, GC, network, and VM tuning) for streaming diagnosis, and supports multi-turn follow-up questions with full context retained (follow-ups can also invoke local tools according to the active permission mode).
- **Multi-Session Terminal AI Chat (`t`)**: Open a terminal chat modal anytime without locking a JVM—ideal for air-gapped or intranet terminals connected to internal OpenAI-compatible endpoints. Start new conversations (`Ctrl+N` / `n`), browse, switch, or delete in-memory history (`Ctrl+L` / `h`, `[`/`]`, or `d`), and export transcripts to Markdown (`w`).
- **Default `Read + Approved Ops` Mode**: Out of the box, read-only tools execute automatically while medium/high-risk ops commands require explicit human confirmation—no manual mode switching needed.
- **4 Auto-Executed Read-Only Tools**:
  - `list_java_processes`: Lists running local JVMs and resource usage.
  - `get_host_resources`: Reads effective/available memory, Swap, CPU cores, and 1m load average.
  - `inspect_jvm_process`: Runs non-heap multi-dimensional inspection for a given PID.
  - `run_readonly_cmd`: Executes a single allowlisted read-only OS/JDK binary directly via `ProcessBuilder` (**never via `sh -c`**), blocking shell metacharacters, write flags, blocking interactive flags, and sensitive credential paths (`.ssh`, `/etc/shadow`, `.env`, etc.), with output masking and an 8s timeout.
- **Controlled Medium/High-Risk Ops Tool (`run_ops_cmd`) with Human Approval & Audit Log**: Enabled by default; requires the model to state a clear `reason`, pauses for per-command confirmation in an inline bottom approval dock (**never remembered/auto-approved**, while keeping `↑`/`↓` scrolling available to review context):
  - **5 Controlled Categories**: JVM deep ops (`jmap`, `jcmd`, `jinfo -flag`, `jstack -F`), process & service control (`kill`, `pkill`, `systemctl`, `service`, `launchctl`, `docker`), disk cleanup & archiving (`truncate`, `rm`, `mv`, `cp`, `tar`, `gzip`, `zip`), network probing & capture (`curl`, `wget`, `tcpdump -c`), and system/permission changes (`sysctl -w`, `chmod`, `chown`, `mkdir`, `touch`). Always executed directly via `ProcessBuilder` (**never `sh -c`**) with a 30s timeout, `Ctrl+S` process cancellation, and hard redlines blocking `/`, `/etc`, `/usr`, `/System`, wildcards, `..`, `kill <= 1`, core daemons, and sensitive credentials.
  - **Tiered Anti-Misclick Confirmation**: **Medium-risk** commands accept `y` (allow) or `n`/`Esc` (deny); **High-risk** commands (`kill`, `rm`, `truncate`, service restarts, `sysctl -w`, `jinfo` flag edits, `jstack -F`, etc.) require typing uppercase `YES` + `Enter`. Denials feed back to the model so it pivots to safer alternatives.
  - **Local Audit Trail**: Every policy block, approval decision, masked command, reason, exit code, and duration is appended to `<exportDir>/capy-ops-audit.log` (default `./reports/capy-ops-audit.log`).

### Configure an AI Endpoint (Optional)

For `./start.sh`, create `.env.local` next to the script. The script loads it automatically. The default provider is DeepSeek.

```bash
CAPY_AI_URL="https://api.deepseek.com/v1/chat/completions"
CAPY_AI_KEY="sk-your-api-key"
CAPY_AI_MODEL="deepseek-chat"
```

For intranet deployments, point `CAPY_AI_URL` to your internal OpenAI Chat Completions endpoint (supports base URLs, `/v1`, or full `/v1/chat/completions`). Also supports `OPENAI_BASE_URL` / `OPENAI_API_KEY`, legacy `SYSTOOL_AI_*` environment variables, `-Dcapy.ai.*` system properties, or CLI flags `--ai-url` / `--ai-key` / `--ai-model`.

When starting with `java -jar`, export the variables first or pass JVM properties or CLI flags.

## Keybindings

| Key | Action |
| :--- | :--- |
| `←` / `→` or `0-9` | Switch diagnostic views |
| `↑` / `↓` or `j` / `k` | Move cursor or scroll details |
| `Tab` | Toggle list/detail focus (or input/browse mode inside AI modals) |
| `Enter` | Lock/unlock target process in `[1]`/`[0]`; enter input mode in AI browse view |
| `Ctrl+G` / `Enter` | Insert a newline or send the prompt while editing an AI message |
| `z` | Run streaming AI diagnosis (non-heap data) for the target JVM |
| `o` | Open the telemetry collection window |
| `t` | Open standalone multi-turn AI chat modal |
| `m` / `Ctrl+P` | Search commands in the current workspace |
| `u` | View background tasks. Press `x` to cancel the selected task or `Enter` to open its AI session |
| `Esc` | Go back while capture or generation continues. Decline the current action when approval is pending |
| `n` / `Ctrl+N` | Start a new conversation inside AI chat (keeps history in memory) |
| `h` / `Ctrl+L` or `[`/`]` | Open conversation history (`d` deletes) or cycle between chat sessions |
| `y` / `n` / `YES+Enter` | Approve medium-risk (`y`), high-risk (`YES` + `Enter`), or deny (`n`/`Esc`) in approval dock |
| `s` / `Ctrl+S` / `r` / `w` / `f` | In AI modal: stop stream/command / retry / export Markdown / toggle auto-follow |
| `r` / `e` / `?` / `q` | Refresh / Export HTML / Help / Quit |

In the AI input box, use the arrow keys and `Home` / `End` to move the cursor. Terminals with bracketed paste insert multiline text into the draft. Press `Enter` to send it.

The terminal requires at least 60 columns and 18 rows. Use `Tab` to switch between available list and detail panes on narrow screens. Set `NO_COLOR=1` for no color. Set `CAPY_TUI_COLOR` to `none`, `16`, `256`, or `truecolor` to override the detected color depth.

## Local Demo Target (agentApp)

The Java 8 demo application under `agentApp/` simulates thread pool activity, CPU hotspots, lock contention, minor GC, and loopback connections. Its HTTP endpoints use an H2 in-memory database.

```bash
# Start background mock JVM (listens on 127.0.0.1:18080 by default)
./agentApp/start.sh

# Optional: enable a real deadlock or custom port
JAVA_OPTS="-Dagent.deadlock=true -Dagent.port=18081" ./agentApp/start.sh

# Stop the demo and request loop
./agentApp/stop.sh
```

To try load test telemetry, press `o` and `Enter` in Capy to start the receiver, then run the following in another terminal:

```bash
./agentApp/start.sh --with-agent --http-load
tail -f agentApp/logs/http-load.log
```

`--with-agent` requires the Java agent and Capy extension. Use it by itself to send HTTP requests manually. `--http-load` continuously calls `/api/fast` and `/api/slow`. It also loads the Java agent and uses the extension if present. The script prints the HTTP address. The agent sends to `http://127.0.0.1:4318` by default. Set `CAPY_OTLP_ENDPOINT` to override it.

Both endpoints return the same order total. `/api/fast` uses one JOIN query. `/api/slow` first fetches the order lines and then fetches individual prices, running five SQL queries in total. The endpoints also include simulated waits, which you can investigate alongside SQL timings and request stacks.

## Screenshots

### Process Discovery & Resource Health (`[1]`)

Lists local JVMs with real-time `CPU%`, average CPU, `RSS`, threads, GC/heap configuration warnings, listening ports, and masked startup commands.

![Process Discovery & Resource Health](./docs/screenshots/process-discovery.jpg)

### Streaming AI Diagnostics (`z`)

Collects non-heap runtime snapshots across process, threads, locks, GC, network, and VM tuning to produce prioritized (`P0`/`P1`/`P2`) recommendations and follow-up guidance.

![Streaming AI Diagnostics](./docs/screenshots/ai-diagnosis.jpg)

### Multi-Turn AI Chat & Tool Harness (`t`)

Terminal-native multi-turn chat with in-memory sessions and history switching that invokes allowlisted tools (such as `list_java_processes`) on demand to verify live host and JVM state.

![Multi-Turn AI Chat & Tool Harness](./docs/screenshots/ai-chat.jpg)
