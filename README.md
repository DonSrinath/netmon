# netmon

[![CI](https://github.com/DonSrinath/netmon/actions/workflows/ci.yml/badge.svg)](https://github.com/DonSrinath/netmon/actions/workflows/ci.yml)
[![Java 21](https://img.shields.io/badge/Java-21-orange.svg)](https://adoptium.net/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.3.4-brightgreen.svg)](https://spring.io/projects/spring-boot)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

> Speedtests tell you how fast your line is; SmokePing tells you *that* latency spiked. **netmon** continuously probes every network layer from your router outward and tells you **which layer** — Wi-Fi/LAN, ISP, DNS, or bandwidth/bufferbloat — is actually causing slowness.

Self-hosted network monitor that stores probe data in PostgreSQL, detects slowdown incidents with diagnostic snapshots (`traceroute`, Wi-Fi RSSI, interface saturation), alerts via Telegram/webhook, exports Prometheus metrics, and serves a live Chart.js dashboard.

**Stack:** Java 21 · Spring Boot 3.3.4 · Maven · PostgreSQL 16 · Chart.js 4 · Micrometer/Prometheus

---

## Live Preview

![netmon dashboard walkthrough](docs/media/dashboard-demo.gif)

<details>
<summary><strong>More screenshots &amp; interactive help walkthrough</strong></summary>

### Full Dashboard (Optimal Targets &amp; Color-Coded Badges)
![netmon full dashboard](docs/media/dashboard.png)

### Built-In Per-Section Help Toggle
![netmon help toggle walkthrough](docs/media/help-demo.gif)

![netmon dashboard with help expanded](docs/media/dashboard-help.png)

</details>

---

## Architecture

Every 5 seconds (configurable), `ProbeService` dispatches probes in parallel on Java 21 virtual threads, persists results in PostgreSQL via JDBC batch inserts, samples host interface `rx`/`tx` counters, updates Prometheus gauges, and runs the rolling slowdown event detector:

| Layer (`kind`) | Default Targets | Method | Isolates | Optimal | Default Alert Threshold |
|---|---|---|---|---|---|
| `gateway` | Auto-detected router IP | `ping -c 1` (macOS & Linux parser) | Wi-Fi / LAN / Router | p95 < 5 ms, jitter < 2 ms, loss 0% | p95 > 30 ms or loss > 2% |
| `tcp` | `1.1.1.1:443`, `8.8.8.8:443` | Raw TCP connect (3s timeout) | ISP / upstream (no DNS) | p95 < 30 ms, jitter < 5 ms, loss 0% | p95 > 120 ms or loss > 5% |
| `dns` | `google.com`, `cloudflare.com`, `wikipedia.org` | `InetAddress.getByName` (JVM DNS cache disabled) | DNS resolver | p95 < 30 ms, jitter < 10 ms, loss 0% | p95 > 150 ms or loss > 5% |
| `http` | gstatic `generate_204`, Cloudflare trace | HTTPS GET (8s timeout, `ok` if status < 400) | Bandwidth saturation / remote path | p95 < 300 ms, jitter < 30 ms, loss 0% | p95 > 1200 ms or loss > 5% |

### Diagnosis Engine (`DiagnosisService`)
Evaluates the selected window from the router outward; first breached layer wins:
1. `LOCAL_NETWORK` — `gateway` p95 or loss exceeds threshold
2. `ISP_OR_UPSTREAM` — `tcp` p95 or loss exceeds threshold
3. `DNS` — `dns` p95 or loss exceeds threshold
4. `BANDWIDTH_OR_REMOTE` — `http` p95 or loss exceeds threshold
5. `HEALTHY` / `NO_DATA` — all layers within thresholds / no samples

### Slowdown Event Detection & Snapshots (`EventDetectorService`)
- Evaluates a rolling 2-minute window after every probe cycle.
- Opens an incident in `events` after **3 consecutive breach cycles** on a layer, continuously tracks `peak_p95` and `peak_loss`, and closes after **3 consecutive healthy cycles**.
- On open, asynchronously captures a JSON diagnostic snapshot containing:
  - Per-layer stats (`p50`, `p95`, `jitter`, `loss%`)
  - Structured per-hop `traceroute` (`TracerouteService`) with per-hop RTT, loss %, and detected `failingHop`
  - Host Wi-Fi metrics (when on Wi-Fi)
  - Host interface `rxMbps`/`txMbps` and `saturated` flag
  - `topTalker` device attribution (when router bandwidth API is configured)
- Dispatches async **Telegram** and/or **Webhook** notifications on event open and close (`AlertService`).

### Deep Diagnostics
- **DNS Resolver Comparison (`DnsResolverService`)**: Compares `system` DNS against direct RFC 1035 UDP A-record queries to `1.1.1.1:53` and `8.8.8.8:53`.
- **Throughput & Bufferbloat (`ThroughputService`)**: Runs every 30 minutes (or on demand) — measures median idle TCP latency, downloads 10 MB from Cloudflare while probing loaded latency every 200ms, computes download `Mbps`, `bloat = loaded - idle`, and grades `A+` (<5 ms) through `D` (≥200 ms).
- **Wi-Fi Signal (`WifiMetricsService`)**: Collects host RSSI, noise, channel, PHY mode, and transmit link rate (`system_profiler SPAirPortDataType` on macOS, `iw dev` on Linux).
- **Host Interface Counters (`InterfaceStatsService`)**: Auto-detects the default route interface (`en0` / `eth0`), computes `rxMbps` / `txMbps` deltas every 5s (`netstat -ibn` / `/proc/net/dev`), persists to `interface_samples`, and flags LAN saturation.
- **Router & LAN Devices (`RouterDeviceService`)**: Supports **Linksys JNAP** (`GetDevices3` + `GetNetworkConnections2` + `GetWANStatus3` for friendly names, Ethernet vs. Wi-Fi band, per-client RSSI, and WAN status), generic Router JSON API, SNMPv2c, and automatic local `arp -an` fallback.

---

## Dashboard (`http://localhost:8099/`)

Static single-page UI served by Spring Boot with Chart.js 4:
- **Verdict Banner & 4 Layer Cards**: Auto-refresh (5s), selectable window (`15m` / `1h` / `24h`), `p95`/`p50` toggle, live optimal targets and configured alert thresholds.
- **Charts**: Latency Timeline, Packet Loss (%), and Jitter (ms).
- **Slowdown Events**: Incident history with expandable JSON snapshots.
- **Deep Diagnostics Grid (2×2)**: DNS Resolver Comparison, Throughput & Bufferbloat (with "Run Speed Test" button and color-coded grades), Wi-Fi Signal, and Host Interface (`rx`/`tx`).
- **LAN Devices (Full-Width)**: Active clients with friendly names, MAC addresses, link type, and color-coded Wi-Fi RSSI badges (`≥ -60 dBm` green, `-61..-74 dBm` amber, `≤ -75 dBm` red).
- **Built-in Help**: Every section has a `?` help button plus a global **Show Help / Hide Help** toggle explaining how each metric is calculated and why it matters for speed.

---

## API Reference

| Method & Path | Description |
|---|---|
| `GET /` | Interactive Chart.js dashboard |
| `GET /api/diagnose?minutes=15` | Verdict, findings, per-layer `p50`/`p95`/`jitter`/`lossPct`, resolved gateway, configured thresholds |
| `GET /api/timeseries?minutes=15` | Bucketed latency (`p50`/`p95`), `loss_pct`, and `jitter` per layer (`10s` / `30s` / `300s` buckets) |
| `GET /api/samples?minutes=15&kind=gateway` | Raw probe samples, newest first (max 5,000) |
| `GET /api/events?limit=50` | Recent slowdown events with peak metrics and diagnostic snapshots |
| `GET /api/dns-compare?domain=google.com` | Live comparison of `system` vs `1.1.1.1` vs `8.8.8.8` |
| `GET /api/throughput?limit=20` | Recent throughput & bufferbloat runs |
| `POST /api/throughput/run` | Trigger an on-demand download speed & bufferbloat test |
| `GET /api/wifi` | Host Wi-Fi RSSI, noise, channel, PHY mode, and link rate |
| `GET /api/traceroute?target=1.1.1.1` | On-demand traceroute with per-hop avg RTT, loss %, and `failingHop` |
| `GET /api/interfaces?minutes=15` | Host interface `rx`/`tx` Mbps counters and saturation status |
| `GET /api/devices` | LAN devices (Linksys JNAP / Router API / SNMP / ARP fallback) |
| `GET /api/router/wan` | Router WAN status, IP, gateway, and ISP DNS (Linksys JNAP) |
| `POST /api/alerts/test` | Send a live test alert to configured Telegram / Webhook channels |
| `GET /actuator/prometheus` | Prometheus metrics (`netmon_probe_latency_ms`, `netmon_probe_ok`, `netmon_open_events`, `netmon_iface_rx_mbps`, `netmon_iface_tx_mbps`) |
| `GET /actuator/health` | Spring Boot Actuator health check |

---

## Configuration

All settings live in `src/main/resources/application.yml` and can be overridden via environment variables (see `.env.example`):

```bash
cp .env.example .env
```

| Environment Variable | Default | Purpose |
|---|---|---|
| `SPRING_DATASOURCE_URL` | `jdbc:postgresql://localhost:5432/netmon` | PostgreSQL JDBC URL |
| `NETMON_GATEWAY` | `auto` | Auto-detects default gateway (`route -n get default` / `ip route`); or specify an IP |
| `NETMON_ALERTS_WEBHOOK_URL` | *(empty)* | Generic JSON webhook URL for event open/close alerts |
| `NETMON_ALERTS_TELEGRAM_BOT_TOKEN` | *(empty)* | Telegram Bot API token |
| `NETMON_ALERTS_TELEGRAM_CHAT_ID` | *(empty)* | Telegram chat/group ID |
| `NETMON_ROUTER_JNAP_URL` | *(empty)* | Linksys JNAP endpoint (e.g. `http://192.168.0.1/JNAP/`) |
| `NETMON_ROUTER_JNAP_USERNAME` | `admin` | Linksys JNAP username |
| `NETMON_ROUTER_JNAP_PASSWORD` | *(empty)* | Linksys JNAP admin password |
| `NETMON_ROUTER_API_URL` | *(empty)* | Optional generic router JSON endpoint (`[{ip,mac,name,rxMbps,txMbps}]`) |
| `NETMON_ROUTER_SNMP_HOST` | *(empty)* | Optional router IP for SNMPv2c polling |

---

## Running

### Option 1: Docker Compose (recommended for always-on deployment)
```bash
cp .env.example .env
# edit .env with optional Telegram/webhook/router credentials
docker compose up -d --build
```

### Option 2: Local Development (Maven + Postgres)
```bash
docker run -d --name netmon-pg \
  -e POSTGRES_USER=netmon -e POSTGRES_PASSWORD=netmon -e POSTGRES_DB=netmon \
  -p 5432:5432 postgres:16

set -a && source .env && set +a
mvn spring-boot:run
```

### Running Tests
```bash
mvn test
```
Runs 27 unit tests covering diagnosis rules, macOS/Linux ping & gateway parsing, slowdown event lifecycle, traceroute parsing, RFC 1035 DNS packet encoding, bufferbloat grading, Wi-Fi metrics parsing, interface byte counter parsing, ARP parsing, and Linksys JNAP transaction parsing.

---

## Project Layout

```text
Dockerfile
docker-compose.yml
.env.example
pom.xml
src/main/resources/
  application.yml              # defaults, thresholds, alerts, router config
  schema.sql                   # samples, events, throughput_runs, interface_samples
  static/index.html            # Chart.js dashboard with per-section help & targets
src/main/java/sg/netmon/
  NetmonApplication.java       # Spring Boot entry point, scheduling, DNS cache off
  NetmonProperties.java        # typed @ConfigurationProperties
  GatewayDetector.java         # macOS / Linux default gateway auto-detection
  ProbeService.java            # 5s virtual-thread probes, batch insert, retention job
  DiagnosisService.java        # p50/p95/jitter/loss SQL & router-outward verdict
  EventRepository.java         # PostgreSQL persistence for slowdown events
  EventDetectorService.java    # consecutive-breach detector & async snapshot capture
  TracerouteService.java       # per-hop latency/loss parser & failing hop detection
  DnsResolverService.java      # direct RFC 1035 UDP DNS comparison
  ThroughputService.java       # scheduled/on-demand download speed & bufferbloat check
  WifiMetricsService.java      # macOS / Linux Wi-Fi RSSI, channel, link rate
  InterfaceStatsService.java   # host rx/tx byte counter polling & saturation flag
  RouterDeviceService.java     # Linksys JNAP, generic router API, SNMP, ARP fallback
  AlertService.java            # Telegram & webhook notifications + /api/alerts/test
  NetmonMetrics.java           # Micrometer / Prometheus gauges
  ReportController.java        # REST API endpoints
src/test/java/sg/netmon/
  DiagnosisServiceTest.java
  EventDetectorServiceTest.java
  ProbeAndGatewayTest.java
  DeepDiagnosticsTest.java
```

---

## Prometheus & Grafana Integration

`netmon` exports live Micrometer/Prometheus metrics at `GET /actuator/prometheus`, and includes a ready-to-import Grafana dashboard at [`docs/grafana-dashboard.json`](docs/grafana-dashboard.json).

### 1. Verify the Prometheus endpoint
```bash
curl -s http://localhost:8099/actuator/prometheus | grep "^netmon_"
```

Exported metrics:

| Metric | Labels | Description |
|---|---|---|
| `netmon_probe_latency_ms` | `kind`, `target` | Latest probe round-trip / connect latency in ms |
| `netmon_probe_ok` | `kind`, `target` | Latest probe health (`1` = ok, `0` = failed) |
| `netmon_open_events` | — | Number of currently open slowdown events |
| `netmon_iface_rx_mbps` | — | Host interface receive throughput (Mbps) |
| `netmon_iface_tx_mbps` | — | Host interface transmit throughput (Mbps) |

### 2. Configure Prometheus to scrape `netmon`
Add this job to your `prometheus.yml`:

```yaml
scrape_configs:
  - job_name: "netmon"
    metrics_path: "/actuator/prometheus"
    scrape_interval: 10s
    static_configs:
      # Use "netmon:8099" if Prometheus is on the same Docker network,
      # or "<host-ip>:8099" / "host.docker.internal:8099" if running locally.
      - targets: ["netmon:8099"]
```

### 3. (Optional) Spin up Prometheus + Grafana with Docker
If you don't already run Prometheus & Grafana in your homelab, you can start them alongside `netmon`:

```yaml
# Example snippet to add to docker-compose.yml (mount your prometheus.yml)
  prometheus:
    image: prom/prometheus:latest
    restart: unless-stopped
    volumes:
      - ./prometheus.yml:/etc/prometheus/prometheus.yml:ro
    ports:
      - "9090:9090"

  grafana:
    image: grafana/grafana:latest
    restart: unless-stopped
    ports:
      - "3000:3000"
    environment:
      GF_SECURITY_ADMIN_PASSWORD: change-me
```

### 4. Connect Grafana & Import the Dashboard
1. Open Grafana (`http://localhost:3000`) and go to **Connections → Data sources → Add data source → Prometheus**.
2. Set **Prometheus server URL** to `http://prometheus:9090` (or your existing Prometheus URL) and click **Save & test**.
3. Go to **Dashboards → New → Import**.
4. Click **Upload dashboard JSON file** and select [`docs/grafana-dashboard.json`](docs/grafana-dashboard.json).
5. Choose your Prometheus data source and click **Import**.

### Useful PromQL Queries
- **Gateway latency spikes (> 30 ms):** `netmon_probe_latency_ms{kind="gateway"} > 30`
- **Packet loss % over 15m per layer:** `100 * (1 - avg_over_time(netmon_probe_ok[15m]))`
- **Combined host interface traffic (Mbps):** `netmon_iface_rx_mbps + netmon_iface_tx_mbps`

---

## Security Notes

- **Trusted LAN only**: `netmon` has no built-in authentication and exposes trigger endpoints (`POST /api/throughput/run`, `POST /api/alerts/test`, `GET /api/traceroute`) as well as LAN topology (`/api/devices`, `/api/router/wan`). Do **not** expose port `8099` directly to the internet — place it behind a VPN or reverse proxy with authentication if remote access is needed.
- **Credentials**: Never commit `.env` (gitignored). Override the default `POSTGRES_PASSWORD=netmon` in `.env` when deploying to an always-on host.
- See [SECURITY.md](SECURITY.md) and [CONTRIBUTING.md](CONTRIBUTING.md).

---

## Milestones

### M1 — Validate & harden
- [x] Build and run; fix compile/runtime issues
- [x] Verify ping parsing on macOS and Linux
- [x] Auto-detect default gateway (fallback to config)
- [x] Retention job: delete samples older than N days (configurable)
- [x] Move diagnosis thresholds to `application.yml`
- [x] Unit tests for diagnosis rules (healthy / LAN / ISP / DNS / bandwidth cases)

### M2 — Dashboard
- [x] Static page served by Spring Boot (Chart.js)
- [x] Verdict banner with auto-refresh
- [x] Latency timeline per kind/target, selectable window (15m / 1h / 24h)
- [x] Packet loss and jitter charts

### M3 — Slowdown events
- [x] `events` table: start, end, layer, peak p95, loss
- [x] Detector: open/close an event when a layer crosses thresholds for N consecutive samples
- [x] `GET /api/events` and event list in dashboard
- [x] Capture a diagnostic snapshot when an event opens

### M4 — Deeper diagnosis
- [x] Traceroute/mtr snapshot on event start, per-hop latency and loss to find the failing hop
- [x] DNS resolver comparison: system vs 1.1.1.1 vs 8.8.8.8 via direct UDP queries
- [x] Jitter and bufferbloat check (latency under load)
- [x] Scheduled throughput test (e.g. every 30 min) to track speed vs plan
- [x] Wi-Fi metrics when on Wi-Fi: RSSI, channel, link rate

### M5 — Per-device / per-link visibility
- [x] Router bandwidth & device visibility via Linksys JNAP / SNMP / router API / ARP
- [x] Interface counters (rx/tx) to detect LAN saturation
- [x] Attribute `BANDWIDTH_OR_REMOTE` events to the top talker device

### M6 — Alerting & deployment
- [x] Notifications on event open/close (Telegram / webhook) + test endpoint
- [x] Dockerfile + `docker-compose.yml` (app + Postgres)
- [ ] Deploy to always-on host, wired connection
- [x] Prometheus metrics endpoint (`/actuator/prometheus`)

---

## Author

Created and maintained by **Srinath Gamage** ([@DonSrinath](https://github.com/DonSrinath)).

Licensed under the [MIT License](LICENSE).
