import { h, card, icon, bytes, rate, pct, temp, num, duration, barFill, pill, unavailable, tweenNumber, isNum, timeOnly, btn } from "../ui.js";
import { LineChart, Sparkline, ring, legend, COLORS } from "../charts.js";
import { primaryGpu } from "../app.js";

let charts = [];

function metricCard(title, iconName, color) {
  const r = ring(color);
  const value = metricValue();
  const name = h("div", { class: "metric-name" }, "");
  const kv = h("div", { class: "metric-kv" });
  const extra = h("div");
  const c = card(title, { icon: iconName },
    h("div", { class: "metric" },
      h("div", { class: "metric-row" }, h("div", { style: { minWidth: 0 } }, value.el, name), r),
      kv, extra));
  return { el: c, ring: r, value, name, kv, extra };
}

function setKV(kvEl, rows) {
  kvEl.replaceChildren(...rows.flatMap(([k, v]) => [h("span", {}, k), h("b", {}, v === null || v === undefined ? unavailable() : v)]));
}

export default {
  async mount(root, ctx) {
    charts = [];
    ctx.setSubtitle("Live readings from this PC · updates every second");
    ctx.setActions([btn("Diagnostics report", () => ctx.go("diagnostics"), { icon: "report", class: "sm" })]);

    const cpu = metricCard("Processor", "cpu", COLORS.s1);
    const gpu = metricCard("Graphics", "gpu", COLORS.s2);
    const ram = metricCard("Memory", "ram", COLORS.s3);
    const cores = h("div", { class: "cores", title: "Per-thread load" });
    cpu.extra.appendChild(cores);

    // Network tile
    const down = h("div", { class: "metric-value", style: { fontSize: "26px" } }, "—");
    const up = h("div", { class: "metric-value", style: { fontSize: "26px" } }, "—");
    const netKV = h("div", { class: "metric-kv" });
    const netCard = card("Network", { icon: "network" },
      h("div", { class: "metric" },
        h("div", { class: "row between", style: { alignItems: "flex-end" } },
          h("div", {}, h("div", { class: "small muted row", style: { gap: "6px" } }, h("i", { class: "dot", style: { background: COLORS.s1, color: COLORS.s1 } }), "Download"), down),
          h("div", { style: { textAlign: "right" } }, h("div", { class: "small muted row end", style: { gap: "6px" } }, h("i", { class: "dot", style: { background: COLORS.s2, color: COLORS.s2 } }), "Upload"), up)),
        netKV));
    const netSpark = new Sparkline(netCard, COLORS.s1);

    // Performance chart
    const perfRange = h("div", { class: "small muted" }, "Last 5 minutes");
    const perfCard = card("Utilisation", { icon: "dashboard", sub: "CPU, GPU and RAM usage (%)", right: perfRange, class: "span-2" });
    const perfSeries = [
      { key: "cpu", label: "CPU", color: COLORS.s1, fill: true },
      { key: "gpu", label: "GPU", color: COLORS.s2 },
      { key: "ram", label: "RAM", color: COLORS.s3 },
    ];
    perfCard.appendChild(legend(perfSeries));
    const perfChart = new LineChart(perfCard, { series: perfSeries, yMax: 100, size: "tall", yFormat: (v) => `${v.toFixed(0)}%`, xFormat: (t) => timeOnly(t), smooth: true });
    charts.push(perfChart);

    // Latency card
    const pingVal = metricValue();
    const latKV = h("div", { class: "metric-kv" });
    const latTarget = h("div", { class: "metric-name" });
    const latCard = card("Internet latency", { icon: "ping", right: btn("Test", () => ctx.go("network"), { class: "sm ghost" }) },
      h("div", { class: "metric" }, h("div", {}, pingVal.el, latTarget), latKV));
    const latSpark = new Sparkline(latCard, COLORS.s4);

    // Network chart
    const netChartCard = card("Throughput", { icon: "network", sub: "All physical adapters", class: "span-2" });
    const netSeries = [
      { key: "net_down", label: "Download", color: COLORS.s1, fill: true, format: rate },
      { key: "net_up", label: "Upload", color: COLORS.s2, format: rate },
    ];
    netChartCard.appendChild(legend(netSeries));
    const netChart = new LineChart(netChartCard, { series: netSeries, yMax: null, yFormat: (v) => rate(v).replace(" ", " "), xFormat: (t) => timeOnly(t) });
    charts.push(netChart);

    // System card
    const sysKV = h("dl", { class: "kv" });
    const sysCard = card("System", { icon: "clock" }, sysKV);

    // Temperatures chart
    const tempCard = card("Temperatures", { icon: "temp", sub: "°C — only sensors this PC exposes" });
    const tempSeries = [
      { key: "cpu_temp", label: "CPU", color: COLORS.s1, format: (v) => `${v.toFixed(0)}°C` },
      { key: "gpu_temp", label: "GPU", color: COLORS.s2, format: (v) => `${v.toFixed(0)}°C` },
    ];
    tempCard.appendChild(legend(tempSeries));
    const tempChart = new LineChart(tempCard, { series: tempSeries, yMax: null, yMin: 0, size: "short", yFormat: (v) => `${v.toFixed(0)}°`, xFormat: (t) => timeOnly(t) });
    const tempNote = h("div", { class: "small muted", style: { marginTop: "8px" } });
    tempCard.appendChild(tempNote);
    charts.push(tempChart);

    // Drives
    const drivesBody = h("div", { class: "stack", style: { gap: "14px" } });
    const drivesCard = card("Storage", { icon: "disk", right: btn("Analyse", () => ctx.go("storage"), { class: "sm ghost" }) }, drivesBody);
    const diskIO = h("div", { class: "small muted", style: { marginTop: "12px" } });
    drivesCard.appendChild(diskIO);

    root.append(
      h("div", { class: "grid g-4" }, cpu.el, gpu.el, ram.el, netCard),
      h("div", { class: "grid g-3 mt" }, perfCard, latCard),
      h("div", { class: "grid g-3 mt" }, netChartCard, sysCard),
      h("div", { class: "grid g-2 mt" }, tempCard, drivesCard),
    );

    let lastDriveRender = 0;
    ctx.onLive((s) => {
      if (!s || !s.cpu) return;
      // CPU
      cpu.value.set(s.cpu.usage, "%");
      cpu.ring.set(s.cpu.usage);
      cpu.name.textContent = s.cpu.model;
      cpu.name.title = s.cpu.model;
      setKV(cpu.kv, [
        ["Temperature", isNum(s.cpu.temp_c) ? temp(s.cpu.temp_c) : null],
        ["Speed", isNum(s.cpu.freq_mhz) ? `${(s.cpu.freq_mhz / 1000).toFixed(2)} GHz` : null],
        ["Cores / threads", `${s.cpu.cores_physical ?? "?"} / ${s.cpu.cores_logical ?? "?"}`],
        ["Processes", s.cpu.process_count],
      ]);
      if (s.cpu.temp_note) cpu.kv.title = s.cpu.temp_note;
      const per = s.cpu.per_core || [];
      if (cores.children.length !== per.length) cores.replaceChildren(...per.map(() => h("div", { class: "core" }, h("i"))));
      per.forEach((v, i) => { const bar = cores.children[i].firstChild; bar.style.height = `${Math.max(3, v)}%`; cores.children[i].title = `Thread ${i}: ${v.toFixed(0)}%`; });

      // GPU
      const g = primaryGpu(s.gpus);
      if (g) {
        gpu.value.set(g.util, "%");
        gpu.ring.set(g.util);
        gpu.name.textContent = g.name || "GPU";
        gpu.name.title = `${g.name} · source: ${g.source || "none"}`;
        setKV(gpu.kv, [
          ["Temperature", isNum(g.temp_c) ? temp(g.temp_c) : null],
          ["VRAM", isNum(g.vram_used) && isNum(g.vram_total) ? `${bytes(g.vram_used)} / ${bytes(g.vram_total)}` : isNum(g.vram_total) ? `— / ${bytes(g.vram_total)}` : null],
          ["Power", isNum(g.power_w) ? `${g.power_w.toFixed(0)} W${isNum(g.power_limit_w) ? ` / ${g.power_limit_w.toFixed(0)} W` : ""}` : null],
          ["Clock", isNum(g.clock_core_mhz) ? `${g.clock_core_mhz.toFixed(0)} MHz` : null],
        ]);
        gpu.extra.replaceChildren(isNum(g.vram_used) && isNum(g.vram_total) ? barFill((100 * g.vram_used) / g.vram_total, COLORS.s4) : h("div", { class: "small muted" }, g.source ? `Source: ${g.source}` : "No GPU telemetry source available"));
      } else {
        gpu.value.set(null);
        gpu.ring.set(null);
        gpu.name.textContent = "No GPU detected";
        setKV(gpu.kv, [["Telemetry", null]]);
      }

      // RAM
      const m = s.memory;
      ram.value.set(m.percent, "%");
      ram.ring.set(m.percent);
      ram.name.textContent = `${bytes(m.used)} of ${bytes(m.total)}`;
      setKV(ram.kv, [
        ["Available", bytes(m.available)],
        ["Total", bytes(m.total)],
        [m.commit_limit ? "Committed" : "Swap", m.commit_limit ? `${bytes(m.commit_used)} / ${bytes(m.commit_limit)}` : `${bytes(m.swap_used)} / ${bytes(m.swap_total)}`],
      ]);

      // Network tile
      down.textContent = rate(s.network?.down_bps);
      up.textContent = rate(s.network?.up_bps);
      const phys = (s.network?.interfaces || []).filter((i) => !i.virtual && (i.down_bps > 0 || i.up_bps > 0 || i.speed_mbps));
      setKV(netKV, [
        ["Adapters active", phys.length || null],
        ["Received (since boot)", bytes(s.network?.total_recv)],
        ["Sent (since boot)", bytes(s.network?.total_sent)],
      ]);
      const tl = ctx.timeline;
      netSpark.set(tl.map((p) => p.net_down));

      // Latency
      const L = s.latency || {};
      if (isNum(L.last_ms)) pingVal.set(L.last_ms, "ms");
      else pingVal.text(L.sent ? "Timeout" : "…");
      latTarget.textContent = `Target ${L.host || "?"}${L.method === "tcp443" ? " (TCP timing)" : ""}${L.enabled === false ? " · paused" : ""}`;
      setKV(latKV, [
        ["Average", isNum(L.avg_ms) ? `${L.avg_ms} ms` : null],
        ["Jitter", isNum(L.jitter_ms) ? `${L.jitter_ms} ms` : null],
        ["Packet loss", isNum(L.loss_pct) ? `${L.loss_pct}% of ${L.sent}` : null],
        ["Min / max", isNum(L.min_ms) ? `${L.min_ms} / ${L.max_ms} ms` : null],
      ]);
      latSpark.set(tl.map((p) => p.ping));

      // Charts
      const xs = tl.map((p) => p.ts);
      perfChart.setData(xs, { cpu: tl.map((p) => p.cpu), gpu: tl.map((p) => p.gpu), ram: tl.map((p) => p.ram) });
      netChart.setData(xs, { net_down: tl.map((p) => p.net_down), net_up: tl.map((p) => p.net_up) });
      tempChart.setData(xs, { cpu_temp: tl.map((p) => p.cpu_temp), gpu_temp: tl.map((p) => p.gpu_temp) });
      tempNote.textContent = s.cpu.temp_source ? `CPU source: ${s.cpu.temp_source}${s.cpu.temp_note ? " — " + s.cpu.temp_note : ""}` : (s.cpu.temp_note || "");

      // System
      sysKV.replaceChildren(
        ...kvPairs([
          ["Uptime", duration(s.uptime_s)],
          ["Booted", new Date(s.boot_time * 1000).toLocaleString()],
          ["OS", ctx.info?.summary?.os],
          ["Computer", ctx.info?.summary?.hostname],
          ["Battery", s.battery ? `${s.battery.percent.toFixed(0)}% · ${s.battery.plugged ? "plugged in" : "on battery"}` : "No battery (desktop)"],
          ["GPU telemetry", s.gpu_status ? (s.gpu_status.nvml ? "NVIDIA NVML" : s.gpu_status.nvidia_smi ? "nvidia-smi" : s.gpu_status.perf_counters ? "Windows performance counters" : null) : null],
        ]),
      );

      // Drives (every 5 s)
      if (Date.now() - lastDriveRender > 5000) {
        lastDriveRender = Date.now();
        const parts = s.disk?.partitions || [];
        drivesBody.replaceChildren(...(parts.length ? parts.map((p) => {
          const level = p.percent >= 90 ? "bad" : p.percent >= 80 ? "warn" : "";
          return h("div", {},
            h("div", { class: "row between", style: { marginBottom: "6px" } },
              h("div", { class: "row", style: { gap: "8px" } }, h("b", {}, p.mount), p.media ? pill(p.media === "Unknown" || p.media === "Unspecified" ? "Type unknown" : p.media, "") : null, p.bus ? h("span", { class: "small muted" }, p.bus) : null),
              h("span", { class: "small muted tnum" }, `${bytes(p.free)} free of ${bytes(p.total)}`)),
            barFill(p.percent, level === "bad" ? "var(--bad)" : level === "warn" ? "var(--warn)" : "linear-gradient(90deg,#9a9aa6,#e4e4ea)"),
            level ? h("div", { class: "small", style: { marginTop: "4px", color: level === "bad" ? "#f6a7a8" : "#fdd88a" } }, `${p.percent}% full`) : null);
        }) : [h("div", { class: "empty" }, "No drives reported")]));
      }
      diskIO.textContent = `Disk activity — read ${bytes(s.disk?.read_bps)}/s · write ${bytes(s.disk?.write_bps)}/s`;
    });
  },
  unmount() { charts.forEach((c) => c.destroy()); charts = []; },
};

function metricValue() {
  const num = h("span", {}, "—");
  const unit = h("small", {}, "");
  const el = h("div", { class: "metric-value" }, num, unit);
  return {
    el,
    set(v, u = "") {
      if (!isNum(v)) { num.textContent = "N/A"; num._v = undefined; unit.textContent = ""; num.title = "Unavailable on this PC"; return; }
      num.title = "";
      tweenNumber(num, v, (x) => x.toFixed(0));
      unit.textContent = u;
    },
    text(t) { num.textContent = t; num._v = undefined; unit.textContent = ""; },
  };
}

function kvPairs(pairs) {
  return pairs.flatMap(([k, v]) => [h("dt", {}, k), h("dd", {}, v === null || v === undefined ? unavailable() : v)]);
}
