<div align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="./docs/logo-dark.svg" />
    <source media="(prefers-color-scheme: light)" srcset="./docs/logo-light.svg" />
    <img alt="SYSTOOL" src="./docs/logo-light.svg" width="320" />
  </picture>

  <p>
    <strong>Sys</strong>tem &amp; JVM <strong>Tool</strong>kit — Zero-Intrusion Java 8 Local JVM Diagnostics TUI
  </p>

  <h3>A single-JAR terminal toolkit combining 10 diagnostic views, offline inspection, and a streaming AI harness.</h3>

  <p>
    <a href="./README_zh.md">简体中文</a> ·
    <a href="#screenshots">Screenshots</a> ·
    <a href="#features">Features</a> ·
    <a href="#quick-start">Quick Start</a> ·
    <a href="#ai-diagnostics--read-only-harness">AI Harness</a> ·
    <a href="#keybindings">Keybindings</a> ·
    <a href="#local-demo-target-agentapp">Demo Target</a>
  </p>

  <p>
    <img alt="Java 8+" src="https://img.shields.io/badge/Java-8%2B-orange?style=flat-square" />
    <img alt="Platform" src="https://img.shields.io/badge/Platform-Linux%20%7C%20macOS-blue?style=flat-square" />
    <img alt="Single JAR" src="https://img.shields.io/badge/Single%20JAR-%3C%201MB-0F766E?style=flat-square" />
    <img alt="AI Streaming" src="https://img.shields.io/badge/AI-OpenAI%20%2F%20DeepSeek-6366F1?style=flat-square" />
    <img alt="Read-Only Harness" src="https://img.shields.io/badge/Security-Read--Only%20Harness-16A34A?style=flat-square" />
  </p>
</div>

---

**SysTool** is a cross-platform Java 8 terminal UI (TUI) and CLI diagnostic toolkit for local JVM troubleshooting on Linux and macOS. Packaged into a single executable JAR under `1 MB`, it requires zero agent injection and includes OpenAI Chat Completions streaming AI diagnostics plus a strict read-only tool harness.

## Screenshots

### Process Discovery & Resource Health (`[1]`)

Lists local JVMs with real-time `CPU%`, average CPU, `RSS`, threads, GC/heap configuration warnings, listening ports, and masked startup commands.

![Process Discovery & Resource Health](./docs/screenshots/process-discovery.jpg)

### Streaming AI Diagnostics (`I`)

Collects non-heap runtime snapshots across process, threads, locks, GC, network, and VM tuning to produce prioritized (`P0`/`P1`/`P2`) recommendations and follow-up guidance.

![Streaming AI Diagnostics](./docs/screenshots/ai-diagnosis.jpg)

### Multi-Turn AI Chat & Read-Only Tool Harness (`C`)

Terminal-native multi-turn chat that invokes allowlisted read-only tools (such as `list_java_processes`) on demand to verify live host and JVM state.

![Multi-Turn AI Chat & Read-Only Tool Harness](./docs/screenshots/ai-chat.jpg)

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

## AI Diagnostics & Read-Only Harness

Built in pure Java 8 over standard `HttpURLConnection` with zero extra framework dependencies, supporting SSE streaming and OpenAI Function Calling:

- **Target AI Diagnosis (`I`)**: Automatically collects all non-heap runtime data (process/OS health, risk check, JStack & pools, locks, hot threads, stack diff, GC, network, and VM tuning) for streaming diagnosis, and supports multi-turn follow-up questions with full context retained.
- **Standalone Multi-Turn Chat (`C`)**: Open a persistent terminal chat modal anytime without locking a JVM—ideal for air-gapped or intranet terminals connected to internal OpenAI-compatible endpoints. Export transcripts to Markdown with `w`.
- **Strict Read-Only Tool Harness**: Lets the model inspect live host/JVM state via 4 built-in read-only tools (toggle anytime with **`t`** or **`Ctrl+T`**):
  - `list_java_processes`: Lists running local JVMs and resource usage.
  - `get_host_resources`: Reads effective/available memory, Swap, CPU cores, and 1m load average.
  - `inspect_jvm_process`: Runs non-heap multi-dimensional inspection for a given PID.
  - `run_readonly_cmd`: Executes a single allowlisted read-only OS/JDK binary directly via `ProcessBuilder` (**never via `sh -c`**), blocking shell metacharacters, write flags, blocking interactive flags, and sensitive credential paths (`.ssh`, `/etc/shadow`, `.env`, etc.), with output masking and an 8s timeout.

## Requirements

- **JDK 8+** (for compiling and invoking local `jps` / `jstat` / `jstack` / `jmap`)
- **Maven 3.x** (to build the shaded JAR)

## Quick Start

### 1. Build

```bash
mvn clean package
```

This produces the self-contained executable JAR at `target/systool.jar`.

### 2. Configure AI Endpoint (Optional, defaults to DeepSeek)

Create `.env.local` in the repository root (ignored by `.gitignore`):

```bash
SYSTOOL_AI_URL="https://api.deepseek.com/v1/chat/completions"
SYSTOOL_AI_KEY="sk-your-api-key"
SYSTOOL_AI_MODEL="deepseek-chat"
```

For intranet deployments, point `SYSTOOL_AI_URL` to your internal OpenAI Chat Completions endpoint (supports base URLs, `/v1`, or full `/v1/chat/completions`). Values can also be overridden via environment variables or `--ai-url` / `--ai-key` / `--ai-model`.

### 3. Start & Stop

```bash
# Launch the TUI (auto-builds if JAR is missing; pass --build to force rebuild)
./start.sh

# Gracefully stop from another terminal
./stop.sh
```

Headless CLI examples:

```bash
java -jar target/systool.jar --inspect <PID>
java -jar target/systool.jar --inspect-all
java -jar target/systool.jar --tune
```

## Keybindings

| Key | Action |
| :--- | :--- |
| `←` / `→` or `0-9` | Switch diagnostic views |
| `↑` / `↓` or `j` / `k` | Move cursor or scroll details |
| `Tab` | Toggle list/detail focus (or input/browse mode inside AI modals) |
| `Enter` | Lock/unlock target process in `[1]`/`[0]`; enter input mode in AI browse view |
| `I` (uppercase) | Run streaming AI diagnosis (non-heap data) for the target JVM |
| `C` (uppercase) | Open standalone multi-turn AI chat modal |
| `t` / `Ctrl+T` | Toggle read-only tool harness inside AI modals |
| `r` / `e` / `?` / `q` | Refresh / Export HTML / Help / Quit |

## Local Demo Target (agentApp)

A standalone zero-dependency Java 8 mock application is included under `agentApp/` (simulating thread pool activity, controlled CPU hotspots, mild lock contention / optional deadlock, Minor GC, and loopback connections) for testing SysTool locally:

```bash
# Start background mock JVM (listens on 127.0.0.1:18080 by default)
./agentApp/start.sh

# Optional: enable a real deadlock or custom port
JAVA_OPTS="-Dagent.deadlock=true -Dagent.port=18081" ./agentApp/start.sh

# Stop mock JVM
./agentApp/stop.sh
```
