import { h, card, btn, toast, kv, clear, note, pill, confirmDialog, modal, bytes, resultsList, icon, unavailable, isNum } from "../ui.js";

const GUIDE = [
  ["NVIDIA Control Panel › Manage 3D settings", "Driver profile settings: power management, low latency mode, texture filtering, V-Sync, max frame rate, threaded optimisation. NITRO PANEL reads and writes these through NVIDIA's official NVAPI driver-settings interface."],
  ["NVIDIA Control Panel › Display › Adjust desktop color settings", "Digital vibrance, hue, brightness, contrast and gamma. See the Bubble Builds page."],
  ["NVIDIA Control Panel › Display › Set up G-SYNC", "Enable G-SYNC / G-SYNC Compatible for fullscreen (and optionally windowed) mode."],
  ["NVIDIA App › Graphics", "Same driver settings in the newer app, plus per-game optimal settings. Changes there and here affect the same driver profiles."],
  ["NVIDIA App › System › Performance", "Automatic GPU tuning / overclocking. NITRO PANEL does not overclock."],
  ["NVIDIA App overlay (Alt+Z)", "Instant Replay and performance overlay. Instant Replay records continuously — turn it off if unused."],
];

export default {
  async mount(root, ctx) {
    ctx.setSubtitle("NVIDIA GPU information, driver settings and per-game profiles · every change is backed up");
    const d = await ctx.api.get("/api/tuners/nvidia");
    ctx.setActions([
      btn("NVIDIA Control Panel", async () => { const r = await ctx.api.post("/api/tuners/nvidia/open", { target: "control_panel" }); if (!r.ok) toast(r.error, "warn"); }, { class: "sm", icon: "external" }),
      btn("NVIDIA App", async () => { const r = await ctx.api.post("/api/tuners/nvidia/open", { target: "app" }); if (!r.ok) toast(r.error || "NVIDIA App not installed", "warn"); }, { class: "sm ghost", icon: "external" }),
    ]);

    // GPU info
    const gpuBody = h("div");
    const gpuCard = card("NVIDIA GPU", { icon: "gpu" }, gpuBody);
    const renderGpu = (gpus) => {
      if (!gpus.length) { clear(gpuBody, h("div", { class: "empty" }, "No NVIDIA GPU telemetry (NVML) available on this PC.")); return; }
      clear(gpuBody, ...gpus.map((g) => h("div", {},
        h("div", { class: "row", style: { gap: "8px", marginBottom: "10px" } }, h("b", { style: { fontSize: "16px" } }, g.name), pill(g.source || "")),
        kv([
          ["Driver", g.driver_version || d.status.driver], ["Load", isNum(g.util) ? `${g.util}%` : null], ["Temperature", isNum(g.temp_c) ? `${g.temp_c}°C${isNum(g.temp_slowdown_c) ? ` (slowdown at ${g.temp_slowdown_c}°C)` : ""}` : null],
          ["VRAM", isNum(g.vram_total) ? `${bytes(g.vram_used)} used of ${bytes(g.vram_total)}` : null],
          ["Power", isNum(g.power_w) ? `${g.power_w.toFixed(0)} W of ${isNum(g.power_limit_w) ? g.power_limit_w.toFixed(0) : "?"} W limit` : null],
          ["Core / memory clock", isNum(g.clock_core_mhz) ? `${g.clock_core_mhz} / ${g.clock_mem_mhz} MHz (max ${g.clock_core_max_mhz ?? "?"} / ${g.clock_mem_max_mhz ?? "?"})` : null],
          ["Fan", isNum(g.fan_percent) ? `${g.fan_percent}%` : null], ["Performance state", g.pstate],
          ["PCIe link", g.pcie_gen ? `Gen ${g.pcie_gen} x${g.pcie_width}${g.pcie_gen_max ? ` (max Gen ${g.pcie_gen_max} x${g.pcie_width_max})` : ""}` : null],
          ["Clock limits now", g.throttle_reasons ? (g.throttle_reasons.length ? g.throttle_reasons.join(", ") : "None") : null],
        ]),
        g.pcie_gen && g.pcie_gen_max && g.pcie_gen < g.pcie_gen_max && (g.util || 0) > 50 ? h("div", { class: "small muted mt" }, "PCIe link below maximum while busy — check the card is in the top x16 slot.") : null)));
    };
    renderGpu(d.gpus);
    ctx.onLive((s) => renderGpu((s.gpus || []).filter((g) => g.vendor === "NVIDIA")));

    const statusCard = card("Driver settings access", { icon: "shield" },
      d.status.available
        ? h("div", {}, pill("NVAPI available", "good", "check"), h("p", { class: "small muted" }, `Driver ${d.status.driver || ""}. Reading settings works as a normal user. ${d.admin ? "Running as administrator — changes can be saved." : "Saving driver settings may require administrator rights; if a change fails with a permissions error, close NITRO PANEL and use start-admin.bat."}`))
        : h("div", {}, pill("Not available", "warn", "alert"), h("p", { class: "small muted" }, d.status.error)),
      h("div", { class: "mt" }, note("Settings are written to the same driver profiles NVIDIA Control Panel uses, then read back to verify. Originals are saved the first time NITRO PANEL changes each setting.")));
    root.append(h("div", { class: "grid g-21" }, gpuCard, statusCard));

    // ---------- Profile editor ----------
    const state = { scope: "global", current: null, edits: {} };
    const scopeSel = h("select", { class: "input", style: { width: "260px" } },
      h("option", { value: "global" }, "Global (all applications)"),
      ...d.games.map((g) => h("option", { value: g.exe }, `${g.name} profile`)));
    scopeSel.onchange = () => { state.scope = scopeSel.value; loadScope(); };
    const editorBody = h("div");
    const editorCard = card("Driver settings", { icon: "sliders", sub: "Edit values, review, then apply. Applying to a game profile only affects that game.", right: scopeSel }, editorBody);

    async function loadScope() {
      clear(editorBody, h("div", { class: "skeleton", style: { height: "260px" } }));
      const r = await ctx.api.get(`/api/tuners/nvidia/profile?scope=${encodeURIComponent(state.scope)}`);
      state.current = r;
      state.edits = {};
      renderEditor();
    }

    function renderEditor() {
      const r = state.current;
      if (!r.ok) { clear(editorBody, h("div", { class: "empty" }, r.error || "Unavailable"), presetsRow()); return; }
      const game = d.games.find((g) => g.exe === state.scope);
      const rows = d.catalog.map((c) => {
        const cur = r.settings[c.key];
        const value = c.key in state.edits ? state.edits[c.key] : cur.value;
        let control;
        if (c.options) {
          control = h("select", { class: "input", style: { width: "270px" } }, ...c.options.map((o) => h("option", { value: o.value }, o.label)));
          if (!c.options.some((o) => o.value === value)) control.prepend(h("option", { value }, cur.label));
          control.value = String(value);
          control.onchange = () => { const v = Number(control.value); if (v === cur.value) delete state.edits[c.key]; else state.edits[c.key] = v; renderEditor(); };
        } else {
          control = h("input", { class: "input", type: "number", min: 0, max: 1023, value, style: { width: "120px" }, title: "0 = off" });
          control.onchange = () => { const v = Math.max(0, Math.min(1023, Number(control.value) || 0)); if (v === cur.value) delete state.edits[c.key]; else state.edits[c.key] = v; renderEditor(); };
        }
        const changed = c.key in state.edits;
        return h("div", { class: "change", style: { alignItems: "center" } },
          h("div", {}, h("div", { class: "row", style: { gap: "8px" } }, h("span", { class: "nm" }, c.name), changed ? pill("Pending", "info") : null, cur.modified_by_nitro ? pill("Changed by NITRO PANEL", "") : null),
            h("div", { class: "why" }, `Current: ${cur.label} · ${cur.source}`), h("div", { class: "why" }, c.desc), h("div", { class: "why" }, h("b", { style: { color: "var(--text-2)", fontWeight: 500 } }, "Trade-off: "), c.tradeoff)),
          h("div", { class: "row end" }, control, !c.options ? h("span", { class: "small muted" }, "FPS (0 = off)") : null));
      });
      const pending = Object.keys(state.edits).length;
      clear(editorBody,
        h("div", { class: "small muted", style: { marginBottom: "8px" } }, `Profile: ${r.profile}${game?.reflex ? " · this game supports NVIDIA Reflex — prefer Reflex in-game over Low Latency Mode" : ""}`),
        presetsRow(),
        ...rows,
        h("div", { class: "row between mt" },
          h("div", { class: "row" },
            btn("Save as preset…", () => savePreset(), { class: "sm ghost", icon: "save" }),
            btn("Restore originals", async () => {
              if (!(await confirmDialog("Restore original values?", "Every setting NITRO PANEL changed in this profile goes back to the value it had before.", "Restore"))) return;
              const res = await ctx.api.post("/api/tuners/nvidia/restore", { scope: state.scope });
              showResults("Restore results", res.results);
              loadScope();
            }, { class: "sm ghost", icon: "restore" })),
          h("div", { class: "row" },
            pending ? btn("Discard", () => { state.edits = {}; renderEditor(); }, { class: "sm ghost" }) : null,
            btn(pending ? `Apply ${pending} change${pending > 1 ? "s" : ""}` : "No changes", () => applyEdits(), { class: "primary refract", icon: "check", disabled: !pending || !d.status.available }))));
    }

    function presetsRow() {
      return h("div", { class: "row", style: { margin: "6px 0 10px", gap: "6px" } }, h("span", { class: "small muted" }, "Load preset:"),
        ...Object.entries(d.presets).map(([id, p]) => btn(p.name, () => loadPreset(p.values, p.name, p.notes), { class: "sm" })),
        ...d.user_presets.map((p) => h("span", { class: "row", style: { gap: "2px" } }, btn(p.name, () => loadPreset(p.values, p.name), { class: "sm" }),
          btn("", async () => { if (await confirmDialog(`Delete preset “${p.name}”?`, "Only the saved preset is deleted; no settings change.", "Delete", true)) { await ctx.api.del(`/api/tuners/nvidia/presets/${p.id}`); d.user_presets = d.user_presets.filter((x) => x.id !== p.id); renderEditor(); } }, { class: "sm ghost", icon: "x", title: "Delete preset" }))));
    }

    function loadPreset(values, name, notes) {
      if (!state.current?.ok) { toast("Driver settings are not available on this PC", "warn"); return; }
      state.edits = {};
      for (const [k, v] of Object.entries(values)) if (state.current.settings[k] && state.current.settings[k].value !== v) state.edits[k] = v;
      renderEditor();
      toast(`${name} loaded into the editor — review and click Apply.${notes ? " " + notes : ""}`, "info", 6000);
    }

    async function savePreset() {
      const input = h("input", { class: "input", style: { width: "100%" }, placeholder: "Preset name" });
      modal({ title: "Save NVIDIA preset", body: h("div", { class: "field" }, h("label", {}, "Saves the values currently shown in the editor"), input), actions: [
        { label: "Cancel", class: "ghost" },
        { label: "Save", class: "primary", onClick: async () => {
          const values = {};
          for (const [k, v] of Object.entries(state.current.settings || {})) values[k] = k in state.edits ? state.edits[k] : v.value;
          const p = await ctx.api.post("/api/tuners/nvidia/presets", { name: input.value || "My preset", values });
          d.user_presets.push(p);
          renderEditor();
          toast("Preset saved");
        } }] });
    }

    async function applyEdits() {
      const list = Object.entries(state.edits).map(([k, v]) => {
        const c = d.catalog.find((x) => x.key === k);
        const to = c.options ? c.options.find((o) => o.value === v)?.label : v ? `${v} FPS` : "Off";
        return h("div", { class: "change" }, h("div", { class: "nm" }, c.name), h("div", { class: "delta" }, state.current.settings[k].label, h("span", { class: "arrow" }, "→"), h("span", { class: "to" }, to)));
      });
      if (!(await confirmDialog(`Apply to ${state.current.profile}?`, h("div", {}, ...list, h("p", { class: "small muted" }, "Original values are backed up and can be restored at any time.")), "Apply"))) return;
      const res = await ctx.api.post("/api/tuners/nvidia/apply", { scope: state.scope, values: state.edits });
      showResults("Driver settings", res.results);
      ctx.refreshInfo();
      loadScope();
    }

    function showResults(title, results) {
      modal({ title, body: resultsList(results), actions: [{ label: "Done", class: "primary" }] });
    }

    root.append(h("div", { class: "mt" }, editorCard));
    loadScope();

    root.append(h("div", { class: "mt" }, card("NVIDIA Control Panel & NVIDIA App guide", { icon: "info", sub: "Where each setting lives and what NITRO PANEL can change" },
      ...GUIDE.map(([t, x]) => h("div", { class: "change" }, h("div", {}, h("div", { class: "nm" }, t), h("div", { class: "why" }, x)))))));
  },
};
