import { h, card, btn, toast, clear, note, pill, confirmDialog, modal, resultsList, icon, dateTime, toggle, skeleton } from "../ui.js";

export default {
  async mount(root, ctx) {
    ctx.setSubtitle("Save and switch between bundles of reversible settings · each profile shows exactly what it changes");
    let d = await ctx.api.get("/api/profiles");
    let selected = d.active?.id || d.profiles[0].id;
    ctx.setActions([btn("New custom profile", () => editor(), { class: "sm primary", icon: "sliders" })]);

    const gridEl = h("div", { class: "grid g-3" });
    const detail = h("div", { class: "mt" });
    if (d.active) root.append(h("div", { style: { marginBottom: "14px" } }, note(h("span", {}, "Last applied: ", h("b", {}, d.active.name), ` on ${dateTime(d.active.applied)}. Use Changes & Restore to undo everything.`))));
    root.append(gridEl, detail);

    function renderGrid() {
      clear(gridEl, ...d.profiles.map((p) => {
        const c = card(null, { class: `profile-card ${p.id === selected ? "active" : ""}` },
          h("div", { class: "row between" }, h("h3", {}, p.name), h("div", { class: "row", style: { gap: "6px" } }, d.active?.id === p.id ? pill("Active", "good", "check") : null, p.builtin ? pill("Built-in") : pill("Custom", "info"))),
          h("p", {}, p.summary),
          h("div", { class: "small muted", style: { marginTop: "10px" } }, `${p.steps.length} setting group${p.steps.length === 1 ? "" : "s"}`));
        c.onclick = () => { selected = p.id; renderGrid(); showDetail(); };
        return c;
      }));
    }

    async function showDetail() {
      const p = d.profiles.find((x) => x.id === selected);
      clear(detail, card(p.name, { icon: "layers" }, skeleton(200)));
      const pv = await ctx.api.get(`/api/profiles/${p.id}/preview`);
      if (selected !== p.id) return;
      const groups = {};
      for (const r of pv.rows) (groups[r.group] = groups[r.group] || []).push(r);
      const willChange = pv.rows.filter((r) => r.supported && r.changes).length;
      const unsupported = pv.rows.filter((r) => !r.supported).length;
      clear(detail, card(p.name, {
        icon: "layers", sub: p.summary,
        right: h("div", { class: "row" },
          p.builtin ? null : btn("Edit", () => editor(p), { class: "sm ghost", icon: "sliders" }),
          p.builtin ? null : btn("", async () => { if (await confirmDialog(`Delete “${p.name}”?`, "Only the saved profile is deleted; applied settings are not changed.", "Delete", true)) { await ctx.api.del(`/api/profiles/${p.id}`); d = await ctx.api.get("/api/profiles"); selected = d.profiles[0].id; renderGrid(); showDetail(); } }, { class: "sm ghost", icon: "trash", title: "Delete" }),
          btn(`Apply profile`, () => apply(p, willChange), { class: "primary refract", icon: "bolt" })),
      },
        h("div", { class: "row", style: { marginBottom: "10px" } }, pill(`${willChange} change${willChange === 1 ? "" : "s"} on this PC`, willChange ? "info" : "good"), unsupported ? pill(`${unsupported} not available here`, "warn", "alert") : null),
        note(h("span", {}, h("b", {}, "Trade-offs: "), p.tradeoffs)),
        ...Object.entries(groups).map(([g, rows]) => h("div", { class: "mt" }, h("div", { class: "section-title" }, g),
          ...rows.map((r) => h("div", { class: "change" },
            h("div", {}, h("div", { class: "nm" }, r.name), r.where ? h("div", { class: "why" }, r.where) : null, r.tradeoff ? h("div", { class: "why" }, `Trade-off: ${r.tradeoff}`) : null, !r.supported && r.reason ? h("div", { class: "why", style: { color: "#fdd88a" } }, r.reason) : null),
            h("div", { class: "delta" },
              r.supported ? [h("span", {}, r.current ?? "—"), h("span", { class: "arrow" }, "→"), h("span", { class: "to" }, r.target ?? "—"), r.changes ? null : pill("Already set", "good")] : pill("Skipped", "warn")))))),
      ));
    }

    async function apply(p, n) {
      if (!(await confirmDialog(`Apply “${p.name}”?`, h("div", {}, h("p", {}, `${n} setting(s) will change. Every original value is backed up first and can be restored with one click from Changes & Restore.`), h("p", { class: "small muted" }, p.tradeoffs)), "Apply profile"))) return;
      const r = await ctx.api.post(`/api/profiles/${p.id}/apply`);
      modal({ title: `${r.profile} — results`, body: h("div", {}, resultsList(r.results), h("p", { class: "small muted" }, "‘Not supported’ items were skipped without changing anything.")), actions: [{ label: "Changes & Restore", class: "ghost", onClick: () => ctx.go("changes") }, { label: "Done", class: "primary" }], wide: true });
      d = await ctx.api.get("/api/profiles");
      ctx.refreshInfo();
      renderGrid();
      showDetail();
    }

    async function editor(existing) {
      const color = await ctx.api.get("/api/tuners/color");
      const has = (type, pred = () => true) => existing?.steps.find((s) => s.type === type && pred(s));
      const sel = (opts, val) => { const s = h("select", { class: "input", style: { width: "100%" } }, ...opts.map(([v, l]) => h("option", { value: v }, l))); s.value = val; return s; };
      const name = h("input", { class: "input", style: { width: "100%" }, value: existing?.name || "Custom Profile" });
      const summary = h("input", { class: "input", style: { width: "100%" }, value: existing?.summary || "" , placeholder: "Short description" });
      const pp = has("tweak", (s) => s.id === "win.power_plan");
      const power = sel([["", "Leave unchanged"], ["__performance__", "High / Ultimate performance"], ["381b4222-f694-41f0-9685-ff5bb260df2e", "Balanced"]], pp ? pp.value : "");
      const bools = [
        ["win.game_mode", "Game Mode on", true], ["win.background_recording", "Background recording off", false],
        ["win.mouse_precision", "Enhance pointer precision off", false], ["win.windowed_optimizations", "Optimizations for windowed games on", true],
        ["win.gpu_pref.fortnite", "Fortnite on high-performance GPU", 2],
      ].map(([id, label, value]) => ({ id, label, value, input: (() => { const t = toggle(!!has("tweak", (s) => s.id === id), () => {}); return t; })() }));
      const nvStep = has("nvidia");
      const nvScope = sel([["global", "Global"], ["FortniteClient-Win64-Shipping.exe", "Fortnite profile"]], nvStep?.scope || "FortniteClient-Win64-Shipping.exe");
      const nvPreset = sel([["", "Don't change NVIDIA settings"], ["competitive", "Competitive / Max FPS"], ["balanced", "Balanced"], ["quality", "Visual Quality"], ["defaults", "NVIDIA defaults"]], nvStep?.preset || (nvStep ? "competitive" : ""));
      const fnStep = has("fortnite_config");
      const fnPreset = sel([["", "Don't change Fortnite config"], ["competitive", "Competitive"], ["balanced", "Balanced"], ["visual", "Visual quality"]], fnStep?.preset || "");
      const colStep = has("color");
      const colSel = sel([["", "Don't change display colour"], ...color.profiles.map((p) => [p.id, p.name])], colStep?.profile || "");
      const nvPresets = (await ctx.api.get("/api/tuners/nvidia")).presets;
      const field = (label, input) => h("div", { class: "field" }, h("label", {}, label), input);
      modal({
        title: existing ? `Edit ${existing.name}` : "New custom profile", wide: true,
        body: h("div", { class: "stack" },
          h("div", { class: "grid g-2", style: { gap: "10px" } }, field("Name", name), field("Description", summary)),
          h("div", { class: "section-title" }, "Windows"),
          field("Power plan", power),
          h("div", { class: "grid g-2", style: { gap: "8px" } }, ...bools.map((b) => h("label", { class: "row", style: { gap: "10px" } }, b.input, b.label))),
          h("div", { class: "section-title" }, "NVIDIA driver"),
          h("div", { class: "grid g-2", style: { gap: "10px" } }, field("Preset", nvPreset), field("Apply to", nvScope)),
          h("div", { class: "section-title" }, "Fortnite & display"),
          h("div", { class: "grid g-2", style: { gap: "10px" } }, field("Fortnite settings file preset (FPS limit = monitor refresh)", fnPreset), field("Bubble Builds colour profile", colSel))),
        actions: [
          { label: "Cancel", class: "ghost" },
          { label: "Save profile", class: "primary", onClick: async () => {
            const steps = [];
            if (power.value) steps.push({ type: "tweak", id: "win.power_plan", value: power.value });
            for (const b of bools) if (b.input.querySelector("input").checked) steps.push({ type: "tweak", id: b.id, value: b.value });
            if (nvPreset.value) steps.push({ type: "nvidia", scope: nvScope.value, preset: nvPreset.value, values: nvPresets[nvPreset.value].values });
            if (fnPreset.value) steps.push({ type: "fortnite_config", preset: fnPreset.value, fps_cap: "auto" });
            if (colSel.value) steps.push({ type: "color", profile: colSel.value });
            if (!steps.length) { toast("Choose at least one setting", "warn"); return false; }
            const p = await ctx.api.post("/api/profiles", { id: existing?.id, name: name.value, summary: summary.value || "User-defined profile.", tradeoffs: "See the trade-off listed for each change below.", steps });
            d = await ctx.api.get("/api/profiles");
            selected = p.id;
            renderGrid();
            showDetail();
            toast(`Saved “${p.name}”`);
          } },
        ],
      });
    }

    renderGrid();
    showDetail();
  },
};
