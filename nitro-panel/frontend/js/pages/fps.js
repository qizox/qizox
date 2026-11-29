import { h, card, btn, toast, finding, kv, tabs, clear, note, pill, barFill, icon, unavailable } from "../ui.js";
import { tweakRow } from "../tweaks.js";

let poll = null;
const TIER = { entry: "Entry level", low: "Low", mid: "Mid-range", high: "High end", enthusiast: "Enthusiast", unknown: "Unknown" };

export default {
  async mount(root, ctx) {
    ctx.setSubtitle("Analyse your hardware, find bottlenecks and apply reversible Windows settings · no FPS gains are guaranteed");
    root.append(h("div", { class: "skeleton", style: { height: "200px" } }));
    const d = await ctx.api.get("/api/tuners/advisor");
    const hw = d.hardware;
    clear(root);

    // Hardware profile
    const hwCard = card("Your hardware", { icon: "cpu", sub: hw.tier_note },
      kv([
        ["Processor", h("span", {}, hw.cpu_model, " ", pill(TIER[hw.cpu_tier] || hw.cpu_tier))],
        ["Cores / threads", `${hw.cpu_cores ?? "?"} / ${hw.cpu_threads ?? "?"}`],
        ["Graphics", hw.gpu_name ? h("span", {}, hw.gpu_name, " ", pill(TIER[hw.gpu_tier] || hw.gpu_tier)) : null],
        ["Video memory", hw.vram_gb ? `${hw.vram_gb} GB` : null],
        ["System memory", `${hw.ram_gb} GB${hw.ram_modules ? ` · ${hw.ram_modules} module(s)` : ""}${hw.ram_type ? ` · ${hw.ram_type}` : ""}${hw.ram_speed_mhz ? ` @ ${hw.ram_speed_mhz} MT/s` : ""}`],
        ["Display", hw.resolution ? `${hw.resolution} @ ${hw.refresh_hz} Hz (max ${hw.max_refresh_hz} Hz)` : null],
        ["Device type", hw.laptop === true ? "Laptop" : hw.laptop === false ? "Desktop" : null],
      ]));

    const checksCard = card("System checks", { icon: "shield", sub: "Things that commonly limit gaming performance" }, ...d.checks.map(finding));

    // Live bottleneck analysis
    const bnOut = h("div", { class: "small muted" }, "Start the analysis, switch to your game within a few seconds and play normally. NITRO PANEL samples CPU per-thread load, GPU load, VRAM and RAM, then tells you what is limiting your FPS.");
    const durSel = h("select", { class: "input", style: { width: "130px" } }, ...[15, 30, 60].map((s) => h("option", { value: s }, `${s} seconds`)));
    durSel.value = "30";
    const bnCard = card("Live bottleneck analysis", { icon: "target", right: h("div", { class: "row" }, durSel, btn("Start", async () => { await ctx.api.post("/api/tuners/bottleneck", { seconds: +durSel.value }); watch(); }, { class: "sm primary", icon: "play" })) }, bnOut);
    function watch() {
      clearInterval(poll);
      poll = setInterval(async () => {
        const s = await ctx.api.get("/api/tuners/bottleneck");
        if (s.running) {
          clear(bnOut, h("div", { class: "row between small" }, h("span", {}, "Sampling… switch to your game now."), h("span", { class: "tnum" }, `${Math.round((s.progress || 0) * 100)}%`)), h("div", { style: { marginTop: "8px" } }, barFill((s.progress || 0) * 100, "linear-gradient(90deg,#9a9aa6,#fff)")));
          return;
        }
        clearInterval(poll);
        if (!s.result) return;
        const r = s.result;
        const verdict = { gpu: ["GPU-bound", "info"], cpu: ["CPU-bound", "warn"], capped: ["Frame-capped / idle", "good"], balanced: ["Balanced", "good"], inconclusive: ["Inconclusive", ""] }[r.verdict];
        clear(bnOut,
          h("div", { class: "row", style: { gap: "10px", marginBottom: "10px" } }, h("b", {}, "Result:"), pill(verdict[0], verdict[1]), r.foreground_app ? h("span", { class: "small muted" }, `Foreground app during test: ${r.foreground_app}`) : null),
          kv([["Average CPU (all threads)", r.avg_cpu != null ? `${r.avg_cpu}%` : null], ["Busiest CPU thread", r.avg_busiest_core != null ? `${r.avg_busiest_core}%` : null], ["GPU load", r.avg_gpu != null ? `${r.avg_gpu}%` : null], ["VRAM used", r.avg_vram != null ? `${r.avg_vram}%` : null], ["RAM used", r.avg_ram != null ? `${r.avg_ram}%` : null], ["Samples", r.samples]]),
          h("div", { class: "mt" }, ...r.findings.map(finding)));
      }, 700);
    }

    root.append(h("div", { class: "grid g-2" }, hwCard, bnCard), h("div", { class: "mt" }, checksCard));

    // Graphics profiles
    const gBody = h("div");
    const showProfile = (id) => {
      const p = d.graphics[id];
      clear(gBody, h("p", { class: "muted", style: { marginTop: 0 } }, p.summary),
        h("div", { class: "table-wrap" }, h("table", { class: "t rec-table" }, h("tbody", {}, ...p.items.map(([k, v]) => h("tr", {}, h("td", {}, k), h("td", {}, h("b", { style: { fontWeight: 500 } }, v))))))),
        h("div", { class: "mt" }, note(h("span", {}, h("b", {}, "Trade-off: "), p.tradeoff))));
    };
    const gCard = card("Recommended graphics settings", { icon: "sliders", sub: `Based on your ${TIER[hw.gpu_tier] || "unknown"} GPU, ${TIER[hw.cpu_tier] || "?"} CPU and ${hw.ram_gb} GB RAM. Apply these in each game's settings menu.` },
      tabs([{ id: "max_fps", label: "Maximum FPS" }, { id: "balanced", label: "Balanced" }, { id: "visual", label: "Visual Quality" }], "balanced", showProfile), gBody);
    showProfile("balanced");

    // Fortnite quick recs
    const fn = d.fortnite;
    const fnCard = card("Fortnite at a glance", { icon: "fortnite", right: btn("Fortnite Optimiser", () => ctx.go("fortnite"), { class: "sm", icon: "external" }) },
      kv([["Rendering mode", fn.competitive.rendering_mode.value], ["Frame-rate limit", fn.competitive.fps_cap.value], ["NVIDIA Reflex", fn.competitive.reflex.value], ["Shadows / GI / Reflections", "Off"], ["Textures", fn.competitive.textures.value], ["View distance", fn.competitive.view_distance.value]]),
      h("p", { class: "small muted" }, fn.performance_mode_recommended ? "Performance mode is recommended for your hardware for the highest frame rates." : "Your hardware can run DirectX 12; Performance mode still gives the highest FPS."));
    root.append(h("div", { class: "grid g-21 mt" }, gCard, fnCard));

    // Windows tweaks
    const tw = await ctx.api.get("/api/tuners/windows");
    const twCard = card("Windows gaming settings", { icon: "settings", sub: "Each change is backed up, verified by reading it back, and can be restored individually or all at once from Changes & Restore" },
      ...tw.tweaks.map((t) => tweakRow(t, ctx)),
      h("div", { class: "change" }, h("div", {}, h("div", { class: "nm" }, "Hardware-accelerated GPU scheduling"), h("div", { class: "why" }, "Read-only here: changing it needs administrator rights and a restart. Settings › System › Display › Graphics › Change default graphics settings.")), h("div", {}, pill(tw.hags.label || "Unknown"))));
    root.append(h("div", { class: "mt" }, twCard),
      h("div", { class: "mt" }, note(h("span", {}, "NITRO PANEL ", h("b", {}, "never"), " disables Windows security features or services, never applies undocumented registry tweaks, and never modifies game files. Results vary by game and system — no FPS improvement is guaranteed."))));

    // Resume watching if an analysis is running
    const s = await ctx.api.get("/api/tuners/bottleneck");
    if (s.running || s.result) watch();
  },
  unmount() { clearInterval(poll); },
};
