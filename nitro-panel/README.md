# NITRO PANEL

A local Windows 11 PC monitoring, diagnostics and gaming-tuning app. Think Task Manager, but with history, network diagnostics and reversible tuners for Fortnite and NVIDIA GPUs.

- **Python + FastAPI** backend that reads real sensors (psutil, Windows performance counters, DXGI, NVIDIA NVML/NVAPI).
- **HTML/CSS/JS** frontend with a dark liquid-glass design. No frameworks, no CDNs, works offline.
- **Local only.** The server listens on `127.0.0.1`. No accounts, subscriptions, analytics or telemetry.
- **Honest readings.** Every number comes from a real source. Readings Windows doesn't expose are labelled **Unavailable**, never estimated.

---

## Install & run

1. Install **Python 3.10 or newer** from <https://www.python.org/downloads/windows/>. Tick **"Add python.exe to PATH"** during setup.
2. Download or clone this folder.
3. Double-click **`start.bat`**.

On the first run, `start.bat` creates a private virtual environment in `.venv` and installs four packages: `fastapi`, `uvicorn`, `psutil` and `nvidia-ml-py`. After that it starts in a few seconds.

NITRO PANEL opens in its own Microsoft Edge app window (Chrome or your default browser if Edge isn't there). The console window is the server:

- To stop NITRO PANEL, close the console or use **Quit NITRO PANEL** in the sidebar.
- To reopen it, run `start.bat` again. If it's already running, the existing instance opens.

| File | Purpose |
|---|---|
| `start.bat` | Normal start. Standard user rights are enough for all monitoring. |
| `start-admin.bat` | Starts elevated. Only needed if saving NVIDIA driver settings fails with a permissions error. |
| `start.bat --port 9000` | Use a different port (default 8765). |
| `start.bat --no-window` | Run the server only, then open `http://127.0.0.1:8765` yourself. |

### Optional: CPU temperature

Windows doesn't give normal programs the CPU die temperature. NITRO PANEL reads it automatically if you run the free, open-source [LibreHardwareMonitor](https://github.com/LibreHardwareMonitor/LibreHardwareMonitor), either through its WMI provider or its "Remote Web Server" on port 8085.

Without it, NITRO PANEL shows the ACPI thermal zone when one exists, clearly labelled as a motherboard approximation. Otherwise it shows **Unavailable**.

---

## Features

### Monitoring

| Page | What it shows | Sources |
|---|---|---|
| **Dashboard** | CPU usage, per-thread load, model, speed and temperature. GPU usage, model, VRAM, temperature, power and clock. RAM used, available and total. SSD/HDD capacity and free space. Live upload/download. Latency, jitter and loss. Uptime. Live charts with hover tooltips. | psutil · PDH performance counters · registry · NVML · DXGI · `Get-PhysicalDisk` |
| **Processes** | Apps (processes with visible windows) and background processes: CPU %, memory, threads and user. Sort, search and group by name. Details panel, Open file location, and **End process** (only after you confirm; protected Windows processes are refused). | psutil · Win32 `EnumWindows` |
| **Storage Analyser** | Scans a folder you choose: treemap breakdown, contents sortable by size or name, largest files, largest folders and file types. Uses a native folder picker or a built-in browser. **Read-only: never deletes anything.** | `os.scandir`; skips junctions and symlinks so nothing is counted twice |
| **Ping & Network** | Live latency/jitter/loss chart with a choice of target. Ping test (10–100 packets). Bottleneck diagnosis (router vs internet). Wi-Fi signal. Route trace. DNS benchmark and DNS configuration. Optional Cloudflare throughput and bufferbloat test. Exportable network report. | `IcmpSendEcho` · `Get-NetAdapter` · `netsh wlan` · raw UDP DNS queries · `tracert` |
| **Performance History** | CPU, GPU, RAM, VRAM, temperatures and ping recorded every 2 s to a local SQLite database. Overlay and compare up to 4 sessions, with avg/p95/min/max stats. Name sessions, for example "before tuning" and "after tuning". | `%LOCALAPPDATA%\NitroPanel\history.db` |
| **PC Diagnostics** | Memory analysis, disk-space analysis, network diagnostics, hardware report and Windows system information. Export as `.txt`; a copy is saved to `%LOCALAPPDATA%\NitroPanel\reports`. | All of the above + CIM |

### Gaming tuners

Every change follows the same rules:

1. **Backed up first.** The original value is captured the first time NITRO PANEL changes a setting, and is never overwritten later.
2. **Verified by reading it back.** If a setting doesn't stick, NITRO PANEL reports **Failed**, never "applied".
3. **Logged.** The before → after values and the result appear in **Changes & Restore**.
4. **Reversible.** Restore each setting individually, or everything with **Restore everything**.

| Tuner | What NITRO PANEL can change (and how) | Guidance only |
|---|---|---|
| **FPS Optimiser** | **Power plan** (`powercfg /setactive`)<br>**Game Mode** (Settings toggle, HKCU)<br>**Background recording** (Settings › Gaming › Captures, HKCU)<br>**Enhance pointer precision** (`SystemParametersInfo`)<br>**Optimizations for windowed games** (Settings › Graphics, HKCU)<br>**Fortnite GPU preference** (Settings › Graphics, HKCU; only offered when there are 2+ GPUs) | Hardware class, system checks, live bottleneck analysis (samples real CPU/GPU/VRAM/RAM while you play), Max FPS / Balanced / Visual Quality settings tables. HAGS is shown read-only because changing it needs admin and a reboot. |
| **Fortnite Optimiser** | Applies Competitive / Balanced / Visual presets to **`GameUserSettings.ini`** only: the user settings file Fortnite's own menu writes. It changes only keys that already exist, preserves everything else byte-for-byte, refuses while Fortnite is running, and backs up first. | Performance mode, DX12, FPS cap, NVIDIA Reflex, DLSS and NVIDIA Control Panel recommendations. Background-app analysis. Config backup list with restore. |
| **NVIDIA Graphics** | Driver profile settings through **NVIDIA's official NVAPI DRS interface**: power management mode, low latency mode, texture filtering (quality, anisotropic sample optimisation, trilinear optimisation, negative LOD bias), vertical sync, max frame rate and threaded optimisation. Applies to the Global profile or per game (Fortnite, VALORANT, CS2, Apex, Overwatch 2, Rocket League, Marvel Rivals). Save, apply and restore presets. | Live GPU info (NVML). Map of NVIDIA Control Panel and NVIDIA App settings. Buttons to open both. |
| **Bubble Builds** | **Digital vibrance** through the legacy NVAPI DVC functions (marked *experimental*, read-back verified)<br>**Brightness / contrast / gamma** through the documented Windows gamma ramp (`SetDeviceGammaRamp`)<br>Live before/after preview, multiple saved profiles, Reset to default, Restore original | Hue (NVIDIA Control Panel only; no public API). Fortnite in-game brightness, colour-blind mode and rendering mode, with a table of which side controls what. |
| **Gaming Profiles** | Fortnite Competitive, Fortnite Bubble Builds, Maximum FPS, Balanced Gaming and your own custom profiles. Each one combines the tuners above and shows **every** change as current → target before you apply. | Trade-offs listed per profile and per setting. |
| **DNS** (in Ping & Network) | Per-adapter DNS servers (Automatic, Cloudflare, Google, Quad9, OpenDNS) through `Set-DnsClientServerAddress`. Windows shows one UAC prompt for this change; the result is then verified. | An explanation that DNS affects lookup speed, **not** in-game ping. |

### What NITRO PANEL never does

- Disable Windows security features (Defender, firewall, VBS/HVCI, SmartScreen) or any Windows service.
- Apply undocumented registry "tweaks". Every registry value it writes is one a Windows Settings toggle writes.
- Modify game files, inject into games, use exploits or interact with anti-cheat.
- Delete files, end processes or change settings automatically.
- Claim to lower ping artificially, or guarantee FPS or latency improvements.
- Overclock, or change BIOS or firmware settings.

---

## Privacy & data

- **Data folder:** `%LOCALAPPDATA%\NitroPanel`. It holds history, backups, saved profiles, reports, settings and a log. Deleting the folder removes everything.
- **Network traffic NITRO PANEL generates:**
  - The latency monitor: one small ICMP echo every 2 s to `1.1.1.1` by default. You can change or disable it in Settings.
  - Tests you start yourself: ping, diagnosis, route trace and DNS benchmark.
  - The optional throughput test, which contacts `speed.cloudflare.com` only when you click **Start**.
- **Local security:**
  - The server binds to `127.0.0.1` and rejects requests whose Host header isn't `localhost`/`127.0.0.1`, which protects against DNS-rebinding attacks.
  - Every state-changing request must carry a random per-launch session token, so other websites open in your browser can't trigger actions.

## Requirements

- Windows 10 21H2+ or Windows 11; some features are Windows-11-only and are labelled.
- Python 3.10+, 64-bit recommended.
- Optional:
  - An NVIDIA GPU with a current driver, for NVML monitoring and NVAPI driver settings.
  - Fortnite installed through the Epic Games Launcher, for the Fortnite tools.
  - LibreHardwareMonitor, for CPU temperature.

AMD and Intel GPUs are monitored through Windows performance counters (utilisation and dedicated memory). GPU temperature for those isn't exposed by Windows and shows as Unavailable.

## Troubleshooting

| Problem | Fix |
|---|---|
| "Python was not found" | Install Python from python.org and tick *Add to PATH*. The Microsoft Store alias doesn't count. |
| GPU shows **Unavailable** | NVIDIA: update the driver (NVML ships with it). Other vendors: utilisation needs Windows 10 1709+ GPU counters; temperature isn't exposed. |
| NVIDIA setting fails with *Administrator rights are required* | Quit NITRO PANEL, then run `start-admin.bat`. |
| Vibrance shows *manual only* | Your driver doesn't expose the legacy vibrance interface. Set it in NVIDIA Control Panel › Display › Adjust desktop color settings. |
| Brightness/gamma *rejected by Windows* | Windows limits how far the gamma ramp may move from neutral. Use milder values. |
| Colours reset after reboot, driver update or a fullscreen game | Expected for display colour settings. Re-apply from Bubble Builds. |
| Fortnite preset says *Close Fortnite first* | Fortnite rewrites its settings file on exit, so it must be closed. |
| Port already in use | `start.bat --port 9000` |

Logs are in `%LOCALAPPDATA%\NitroPanel\nitro-panel.log`. Run `start.bat --debug` for verbose output.

## Development & tests

```bat
.venv\Scripts\python -m pip install pytest httpx
.venv\Scripts\python -m pytest tests -q
```

- The backend tests cover parsers, NVAPI structure layouts against the NVIDIA SDK, backup/verify/restore logic, the Fortnite config round-trip (backup → apply → byte-exact restore), the read-only storage scanner, history, API security and every endpoint.
- On Windows, the one test that would really apply a profile is skipped unless `NITRO_TEST_APPLY=1` is set. If you set it, the test restores everything afterwards.
- `tests/ui_smoke.js` is a Playwright browser test that clicks through every page. Run it with the server running: `node tests/ui_smoke.js`.

```
nitro-panel/
├─ start.bat / start-admin.bat     launchers
├─ requirements.txt
├─ backend/
│  ├─ main.py                      launcher (port, app window, uvicorn)
│  ├─ api.py                       REST API + static frontend + security middleware
│  ├─ core/                        monitoring: sensors, gpu, winapi (ctypes), netdiag, storage,
│  │                               processes, history (SQLite), sampler, diagnostics, sysinfo
│  └─ tuners/                      backup store, tweak framework, windows, nvapi, nvidia,
│                                  color (Bubble Builds), fortnite, dns, advisor, profiles
├─ frontend/                       index.html, css/app.css, js/ (app shell, charts, pages/*)
└─ tests/                          pytest suite + Playwright UI smoke test
```

NVAPI function IDs, structure layouts and driver-setting IDs/values come from NVIDIA's public NVAPI SDK headers (`nvapi_interface.h`, `nvapi.h`, `NvApiDriverSettings.h`). The digital-vibrance functions aren't in the current public headers, so they are marked experimental and always verified by reading the value back.
