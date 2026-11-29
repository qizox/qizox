import { h, card, btn, toast, finding, kv, rate, bytes, note, clear, pill, seg, confirmDialog, downloadText, timeOnly, icon, isNum, unavailable, statusPill } from "../ui.js";
import { LineChart, legend, COLORS } from "../charts.js";

let charts = [];
let speedPoll = null;

const ms = (v) => (isNum(v) ? `${v} ms` : null);

function statsGrid(st) {
  const cell = (k, v) => h("div", {}, h("div", { class: "small muted" }, k), h("div", { class: "tnum", style: { fontWeight: 600, fontSize: "17px" } }, v ?? unavailable()));
  return h("div", { class: "grid", style: { gap: "10px", gridTemplateColumns: "repeat(auto-fit, minmax(105px, 1fr))" } },
    cell("Average", ms(st.avg_ms)), cell("Jitter", ms(st.jitter_ms)), cell("Packet loss", isNum(st.loss_pct) ? `${st.loss_pct}%` : null), cell("Min / max", isNum(st.min_ms) ? `${st.min_ms} / ${st.max_ms} ms` : null));
}

export default {
  async mount(root, ctx) {
    charts = [];
    ctx.setSubtitle("Measure latency, jitter and packet loss · find the bottleneck · NITRO PANEL never claims to lower ping artificially");
    const ov = await ctx.api.get("/api/net/overview");

    // ---------- Live latency ----------
    const targetSel = h("select", { class: "input", style: { width: "220px" } },
      ...ov.targets.map((t) => h("option", { value: t.host }, `${t.label}`)),
      ov.gateway ? h("option", { value: ov.gateway.ip }, `Your router (${ov.gateway.ip})`) : null,
      h("option", { value: "__custom" }, "Custom host…"));
    targetSel.value = ov.latency.host;
    if (targetSel.value !== ov.latency.host) { targetSel.prepend(h("option", { value: ov.latency.host }, ov.latency.host)); targetSel.value = ov.latency.host; }
    targetSel.onchange = async () => {
      let host = targetSel.value;
      if (host === "__custom") { host = prompt("Host name or IP to ping continuously:", "") || ""; if (!host) { targetSel.value = ov.latency.host; return; } targetSel.append(h("option", { value: host }, host)); targetSel.value = host; }
      await ctx.api.post("/api/net/latency-target", { host });
      toast(`Live latency target: ${host}`);
    };
    const liveStats = h("div");
    const liveCard = card("Live latency", { icon: "ping", sub: "One small ICMP echo every 2 seconds", right: targetSel, class: "span-2" }, liveStats);
    const pingSeries = [{ key: "ping", label: "Latency", color: COLORS.s4, fill: true, format: (v) => `${v.toFixed(0)} ms` }];
    const pingChart = new LineChart(liveCard, { series: pingSeries, yMax: null, yFormat: (v) => `${v.toFixed(0)} ms`, xFormat: timeOnly, smooth: false });
    charts.push(pingChart);
    const methodNote = h("div", { class: "small muted", style: { marginTop: "6px" } });
    liveCard.appendChild(methodNote);

    // ---------- Live throughput ----------
    const tpNow = h("div", { class: "row", style: { gap: "26px" } });
    const tpCard = card("Live upload / download", { icon: "network", sub: "Measured from adapter counters (all traffic on this PC)" }, tpNow);
    const tpSeries = [{ key: "net_down", label: "Download", color: COLORS.s1, fill: true, format: rate }, { key: "net_up", label: "Upload", color: COLORS.s2, format: rate }];
    tpCard.appendChild(legend(tpSeries));
    const tpChart = new LineChart(tpCard, { series: tpSeries, yMax: null, size: "short", yFormat: (v) => rate(v), xFormat: timeOnly });
    charts.push(tpChart);

    root.append(h("div", { class: "grid g-3" }, liveCard, tpCard));

    ctx.onLive((s) => {
      const L = s.latency || {};
      liveStats.replaceChildren(statsGrid(L));
      methodNote.textContent = L.method === "tcp443" ? "ICMP unavailable here; showing TCP handshake time to port 443 instead." : L.last_error && !L.received ? `Last error: ${L.last_error}` : `Window: last ${L.sent} probes to ${L.host}.`;
      const tl = ctx.timeline;
      pingChart.setData(tl.map((p) => p.ts), { ping: tl.map((p) => p.ping) });
      tpChart.setData(tl.map((p) => p.ts), { net_down: tl.map((p) => p.net_down), net_up: tl.map((p) => p.net_up) });
      tpNow.replaceChildren(
        h("div", {}, h("div", { class: "small muted" }, "Download"), h("div", { class: "metric-value", style: { fontSize: "24px" } }, rate(s.network?.down_bps))),
        h("div", {}, h("div", { class: "small muted" }, "Upload"), h("div", { class: "metric-value", style: { fontSize: "24px" } }, rate(s.network?.up_bps))));
    });

    // ---------- Diagnose ----------
    const diagBody = h("div", { class: "empty" }, "Runs ~50 pings to your router and the internet, then explains where any delay comes from.");
    const diagCard = card("Find network bottlenecks", { icon: "search", right: btn("Run diagnosis", async () => {
      clear(diagBody, h("div", { class: "skeleton", style: { height: "140px" } }));
      const r = await ctx.api.post("/api/net/diagnose");
      diagBody.className = "";
      clear(diagBody,
        h("div", { class: "grid g-2" },
          h("div", {}, h("div", { class: "section-title" }, `Router ${r.gateway ? r.gateway.ip : "(not found)"}`), r.gateway_stats ? statsGrid(r.gateway_stats) : h("div", { class: "muted small" }, "No default gateway detected.")),
          h("div", {}, h("div", { class: "section-title" }, `Internet (${r.internet_stats.host})`), statsGrid(r.internet_stats))),
        h("div", { class: "small muted mt" }, `DNS lookup via system resolver: ${isNum(r.dns_lookup_ms) ? r.dns_lookup_ms + " ms" : "failed"}`),
        h("div", { class: "mt" }, ...r.findings.map(finding)));
    }, { class: "primary sm", icon: "play" }) }, diagBody);

    // ---------- Ping test ----------
    const hostIn = h("input", { class: "input grow", value: "1.1.1.1", placeholder: "Host or IP" });
    const countSel = h("select", { class: "input", style: { width: "120px" } }, ...[10, 20, 50, 100].map((n) => h("option", { value: n }, `${n} pings`)));
    countSel.value = "20";
    const pingOut = h("div");
    const pingCard = card("Latency, jitter & packet-loss test", { icon: "target" },
      h("div", { class: "row" }, hostIn, countSel, btn("Start test", async () => {
        clear(pingOut, h("div", { class: "skeleton mt", style: { height: "120px" } }));
        const r = await ctx.api.post("/api/net/ping", { host: hostIn.value.trim(), count: +countSel.value, interval: 0.2 });
        const box = h("div", { class: "mt" });
        clear(pingOut, h("div", { class: "mt" }, statsGrid(r)),
          h("div", { class: "small muted", style: { marginTop: "6px" } }, `${r.received}/${r.sent} replies from ${r.ip || r.host}${r.p95_ms ? ` · 95th percentile ${r.p95_ms} ms` : ""}${r.method === "tcp443" ? " · TCP timing" : ""}${r.last_error && !r.received ? ` · ${r.last_error}` : ""}`), box);
        const c = new LineChart(box, { series: [{ key: "rtt", label: "Round trip", color: COLORS.s4, format: (v) => `${v.toFixed(1)} ms` }], yMax: null, size: "short", smooth: false, yFormat: (v) => `${v.toFixed(0)}`, xFormat: (i) => `#${i + 1}`, tipTitle: (i) => `Ping #${i + 1}${r.samples[i] === null ? " — lost" : ""}` });
        c.setData(r.samples.map((_, i) => i), { rtt: r.samples });
        charts.push(c);
      }, { icon: "play" })), pingOut);

    root.append(h("div", { class: "grid g-2 mt" }, diagCard, pingCard));

    // ---------- Speed / bufferbloat ----------
    const spOut = h("div", { class: "small muted" }, "Downloads ~25 MB and uploads ~10 MB using Cloudflare's public speed-test service while measuring latency. Only runs when you click Start — it contacts speed.cloudflare.com.");
    const spCard = card("Throughput & bufferbloat test", { icon: "download", right: btn("Start", async () => { await ctx.api.post("/api/net/speedtest", {}); pollSpeed(); }, { class: "sm", icon: "play" }) }, spOut);
    function pollSpeed() {
      clearInterval(speedPoll);
      speedPoll = setInterval(async () => {
        const s = await ctx.api.get("/api/net/speedtest");
        const phase = { "idle-latency": "Measuring idle latency…", download: "Testing download…", upload: "Testing upload…", done: "Complete", error: "Failed" }[s.phase] || s.phase;
        clear(spOut, h("div", { class: "row between" }, h("b", {}, phase), s.running ? pill("Running", "info") : null),
          h("div", { class: "grid g-3 mt", style: { gap: "10px" } },
            ...[["Download", isNum(s.download_mbps) ? `${s.download_mbps} Mbps` : isNum(s.download_mbps_live) ? `${s.download_mbps_live} Mbps…` : null],
              ["Upload", isNum(s.upload_mbps) ? `${s.upload_mbps} Mbps` : null],
              ["Idle latency", s.idle ? ms(s.idle.avg_ms) : null],
              ["Latency under download", s.loaded_download ? ms(s.loaded_download.avg_ms) : null],
              ["Latency under upload", s.loaded_upload ? ms(s.loaded_upload.avg_ms) : null],
              ["Bufferbloat grade", s.bufferbloat_grade ? `${s.bufferbloat_grade} (+${s.bufferbloat_ms} ms)` : null]]
              .map(([k, v]) => h("div", {}, h("div", { class: "small muted" }, k), h("div", { class: "tnum", style: { fontWeight: 600 } }, v ?? (s.running ? "…" : unavailable()))))),
          s.error ? h("div", { class: "small", style: { color: "#f6a7a8", marginTop: "8px" } }, s.error) : null,
          s.bufferbloat_grade && "CDF".includes(s.bufferbloat_grade) ? finding({ level: "warn", title: "Latency rises a lot when the line is busy", detail: "This is bufferbloat. Enabling SQM / Smart Queue / Adaptive QoS on your router is the most effective fix; otherwise avoid big downloads while gaming." }) : null);
        if (!s.running) clearInterval(speedPoll);
      }, 600);
    }

    // ---------- Traceroute ----------
    const trHost = h("input", { class: "input grow", value: "1.1.1.1" });
    const trOut = h("div");
    const trCard = card("Route trace", { icon: "network", sub: "Shows each hop between you and a host (can take ~30 s)" },
      h("div", { class: "row" }, trHost, btn("Trace", async () => {
        clear(trOut, h("div", { class: "skeleton mt", style: { height: "160px" } }));
        const r = await ctx.api.post("/api/net/traceroute", { host: trHost.value.trim() });
        if (!r.hops.length) { clear(trOut, h("pre", { class: "report mt" }, r.raw || "No output (traceroute not available).")); return; }
        clear(trOut, h("div", { class: "table-wrap mt", style: { maxHeight: "320px" } }, h("table", { class: "t" },
          h("thead", {}, h("tr", {}, h("th", { class: "num" }, "Hop"), h("th", {}, "Address"), h("th", { class: "num" }, "Average"), h("th", { class: "num" }, "Timeouts"))),
          h("tbody", {}, ...r.hops.map((x) => h("tr", {}, h("td", { class: "num muted" }, x.hop), h("td", { class: "mono" }, x.ip || "*"), h("td", { class: "num" }, x.avg_ms != null ? `${x.avg_ms} ms` : "—"), h("td", { class: "num muted" }, x.timeouts)))))),
          h("div", { class: "small muted", style: { marginTop: "6px" } }, "Hops that time out often just ignore trace packets — only consistent increases that continue to later hops indicate a problem."));
      }, { icon: "play" })), trOut);

    root.append(h("div", { class: "grid g-2 mt" }, spCard, trCard));

    // ---------- DNS ----------
    const dnsCard = card("DNS configuration", { icon: "settings" });
    root.append(h("div", { class: "mt" }, dnsCard));
    await renderDns();

    async function renderDns() {
      const d = await ctx.api.get("/api/dns");
      const bench = h("div");
      const adaptersTbl = h("div", { class: "table-wrap" }, h("table", { class: "t" },
        h("thead", {}, h("tr", {}, h("th", {}, "Adapter"), h("th", {}, "Mode"), h("th", {}, "Servers"), h("th", {}, "Change to"), h("th", {}))),
        h("tbody", {}, ...(d.adapters.length ? d.adapters.map((a) => {
          const sel = h("select", { class: "input", style: { width: "200px" } }, ...d.presets.map((p) => h("option", { value: p.id }, p.name)));
          sel.value = a.preset || "auto";
          return h("tr", {},
            h("td", {}, h("b", {}, a.name), h("div", { class: "small muted" }, a.kind)),
            h("td", {}, a.mode === "auto" ? "Automatic" : "Manual"),
            h("td", { class: "mono small" }, a.servers.join(", ") || "—"),
            h("td", {}, sel),
            h("td", { class: "num" }, h("div", { class: "row end", style: { flexWrap: "nowrap" } },
              btn("Apply", async () => {
                const p = d.presets.find((x) => x.id === sel.value);
                if (!(await confirmDialog(`Use ${p.name} DNS on ${a.name}?`, h("div", {}, h("p", {}, p.about), h("p", { class: "muted" }, "Windows will ask for administrator permission for this one change. Your current setting is backed up and can be restored with one click.")), "Continue"))) return;
                const r = await ctx.api.post("/api/dns/apply", { if_index: a.if_index, servers: p.servers });
                toast(r.ok ? `DNS updated and verified on ${a.name}` : r.error, r.ok ? "good" : "bad", 6000);
                ctx.refreshInfo();
                renderDns();
              }, { class: "sm", disabled: !d.supported }),
              a.modified ? btn("Restore", async () => { const r = await ctx.api.post("/api/dns/restore", { if_index: a.if_index }); toast(r.ok ? "Original DNS restored" : r.error, r.ok ? "good" : "bad"); ctx.refreshInfo(); renderDns(); }, { class: "sm ghost", icon: "restore" }) : null)));
        }) : [h("tr", {}, h("td", { colspan: 5, class: "empty" }, "No active network adapters found"))]))));
      clear(dnsCard,
        h("div", { class: "card-head" }, h("div", {}, h("div", { class: "card-title" }, icon("settings"), "DNS configuration"), h("div", { class: "card-sub" }, d.supported ? "Changing DNS requires administrator approval (UAC prompt)" : "DNS changes are only available on Windows")),
          btn("Benchmark resolvers", async () => {
            clear(bench, h("div", { class: "skeleton mt", style: { height: "120px" } }));
            const r = await ctx.api.post("/api/net/dns-benchmark");
            const best = Math.min(...r.results.filter((x) => isNum(x.median_ms)).map((x) => x.median_ms));
            clear(bench, h("div", { class: "table-wrap mt" }, h("table", { class: "t" },
              h("thead", {}, h("tr", {}, h("th", {}, "Resolver"), h("th", {}, "Address"), h("th", { class: "num" }, "Lookup (median)"), h("th", { class: "num" }, "Cached"), h("th", { class: "num" }, "Failures"))),
              h("tbody", {}, ...r.results.map((x) => h("tr", {}, h("td", {}, x.label, x.median_ms === best ? h("span", { style: { marginLeft: "8px" } }, pill("Fastest", "good", "check")) : null), h("td", { class: "mono small" }, x.ip),
                h("td", { class: "num" }, isNum(x.median_ms) ? `${x.median_ms} ms` : unavailable("No reply")), h("td", { class: "num muted" }, isNum(x.cached_ms) ? `${x.cached_ms} ms` : "—"), h("td", { class: "num muted" }, `${x.failures}/${x.queries}`)))))),
              h("div", { class: "small muted", style: { marginTop: "6px" } }, `Each resolver was asked for ${5} domains. Results vary by time of day — run it a few times before switching.`));
          }, { class: "sm", icon: "play" })),
        note(d.explanation),
        h("div", { class: "grid g-3 mt", style: { gap: "10px" } }, ...d.presets.map((p) => h("div", { class: "card flat tight" }, h("b", {}, p.name), h("div", { class: "mono small muted" }, p.servers.join(" · ") || "Assigned by router"), h("div", { class: "small muted", style: { marginTop: "4px" } }, p.about)))),
        h("div", { class: "mt" }, adaptersTbl), bench);
    }

    // ---------- Adapters + tips ----------
    const wifi = ov.wifi;
    const adCard = card("Network adapters", { icon: "network" },
      ...ov.adapters.filter((a) => a.up && !a.virtual).map((a) => h("div", { style: { marginBottom: "14px" } },
        h("div", { class: "row", style: { gap: "8px" } }, h("b", {}, a.name), pill(a.kind), a.description ? h("span", { class: "small muted" }, a.description) : null),
        kv([["Link speed", a.link_speed || (a.speed_mbps ? `${a.speed_mbps} Mbps` : null)], ["IPv4", a.ipv4.join(", ") || null], ["DNS", a.dns.join(", ") || null], ["MTU", a.mtu]]))),
      wifi ? h("div", {}, h("div", { class: "section-title" }, "Wi-Fi link"), kv([["Network", wifi.ssid], ["Signal", isNum(wifi.signal_pct) ? `${wifi.signal_pct}%` : null], ["Band / radio", [wifi.band, wifi.radio].filter(Boolean).join(" · ") || null], ["Channel", wifi.channel], ["Rx / Tx rate", wifi.rx_mbps ? `${wifi.rx_mbps} / ${wifi.tx_mbps} Mbps` : null]])) : null,
      btn("Export network report", async () => {
        const r = await ctx.api.get("/api/diagnostics/network");
        const x = await ctx.api.post("/api/diagnostics/export", { sections: ["network"], texts: { network: r.text } });
        downloadText(`NitroPanel-Network-${new Date().toISOString().slice(0, 10)}.txt`, x.text);
        toast(`Report saved to ${x.saved_to}`);
      }, { class: "sm mt", icon: "download" }));
    const tips = [
      ["Use a wired connection", "Ethernet removes Wi-Fi interference, the most common cause of jitter and loss."],
      ["Pick the nearest server region", "Distance sets the minimum possible ping. In Fortnite: Settings › Game › Matchmaking Region (Auto picks the lowest ping)."],
      ["Stop large transfers while playing", "Downloads, cloud backup, updates and 4K streaming on any device in your home raise latency."],
      ["Enable SQM / Smart Queue on your router", "If supported, it keeps latency low when the line is busy (check the bufferbloat grade above)."],
      ["Keep router firmware up to date", "Old firmware and very long uptimes can degrade performance."],
      ["What software can't do", "No app can make packets travel faster than your route allows. NITRO PANEL measures and explains latency — it never promises lower ping."],
    ];
    const tipCard = card("Reducing latency — what actually helps", { icon: "info" }, ...tips.map(([t, d]) => finding({ level: "info", title: t, detail: d })));
    root.append(h("div", { class: "grid g-2 mt" }, adCard, tipCard));
  },
  unmount() { charts.forEach((c) => c.destroy()); charts = []; clearInterval(speedPoll); },
};
