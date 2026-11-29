import { h, card, btn, toast, kv, tabs, clear, note, pill, confirmDialog, dateTime, bytes, seg, finding, icon, modal, levelPill } from "../ui.js";

const NV_FORTNITE = [
  ["Power management mode", "Prefer maximum performance (Fortnite profile only)", "Keeps GPU clocks up during lighter scenes; more power/heat while playing."],
  ["Low Latency Mode", "Off (Fortnite uses NVIDIA Reflex, which overrides it)", "Turn Reflex on in-game instead."],
  ["Texture filtering - Quality", "High performance", "Small FPS gain, slight texture shimmer."],
  ["Vertical sync", "Off — or On only when using G-SYNC with Reflex", "V-Sync without G-SYNC adds latency."],
  ["Max frame rate", "Off (use Fortnite's own limit)", "Avoid stacking frame caps."],
  ["G-SYNC", "Enabled for fullscreen if your monitor supports it", "Set in NVIDIA Control Panel › Display › Set up G-SYNC."],
];

export default {
  async mount(root, ctx) {
    ctx.setSubtitle("Fortnite-specific recommendations, config backup/restore and competitive vs visual presets");
    root.append(h("div", { class: "skeleton", style: { height: "220px" } }));
    let d = await ctx.api.get("/api/tuners/fortnite");
    clear(root);

    const running = d.running.length > 0;
    const statusCard = card("Fortnite on this PC", { icon: "fortnite" },
      kv([
        ["Installation", d.install_dir ? h("span", { class: "mono small" }, d.install_dir) : (d.platform_supported ? "Not found (Epic Games launcher manifest has no Fortnite entry)" : "Windows only")],
        ["Status", running ? pill("Running — close it before changing its config", "warn", "alert") : pill("Not running", "good", "check")],
        ["Settings file", d.config.found ? h("span", { class: "mono small" }, d.config.path) : d.config.reason],
        ["Last modified", d.config.found ? dateTime(d.config.modified) : undefined],
        ["Rendering mode", d.config.found ? d.config.rendering_mode : undefined],
      ]),
      h("div", { class: "row mt" },
        btn("Open config folder", async () => { const r = await ctx.api.post("/api/tuners/fortnite/open-folder"); if (!r.ok) toast(r.error, "warn"); }, { class: "sm", icon: "folder", disabled: !d.config.found }),
        btn("Back up now", async () => { const r = await ctx.api.post("/api/tuners/fortnite/backup", { label: "Manual backup" }); toast(r.ok ? "Backup created" : r.error, r.ok ? "good" : "bad"); refreshBackups(); }, { class: "sm", icon: "save", disabled: !d.config.found })));

    const curCard = card("Current Fortnite settings", { icon: "list", sub: "Read from GameUserSettings.ini" },
      d.config.found && d.config.values.length
        ? h("div", { class: "table-wrap", style: { maxHeight: "330px" } }, h("table", { class: "t" }, h("tbody", {}, ...d.config.values.map((v) => h("tr", {}, h("td", { class: "muted" }, v.label), h("td", {}, v.display), h("td", { class: "mono small muted" }, `${v.key}=${v.raw}`))))))
        : h("div", { class: "empty" }, d.config.reason || "No recognised settings found."));
    root.append(h("div", { class: "grid g-2" }, statusCard, curCard));

    // Recommendations
    const rec = d.recommendations;
    const recBody = h("div");
    const showRec = (id) => {
      const r = rec[id];
      clear(recBody, h("div", { class: "table-wrap" }, h("table", { class: "t rec-table" }, h("tbody", {}, ...Object.entries(r).map(([k, v]) =>
        h("tr", {}, h("td", {}, k.replace(/_/g, " ").replace(/\b\w/g, (c) => c.toUpperCase()).replace("Fps", "FPS").replace("Dlss", "DLSS").replace("Vsync", "V-Sync").replace("3d", "3D")),
          h("td", {}, h("b", { style: { fontWeight: 500 } }, String(v.value)), h("div", { class: "why" }, v.why))))))));
    };
    const recCard = card("Recommended in-game settings", { icon: "sliders", sub: `Tailored to ${d.hardware.gpu_name || "your GPU"} · ${d.hardware.refresh_hz || "?"} Hz display` },
      tabs([{ id: "competitive", label: "Competitive" }, { id: "visual", label: "Visual quality" }], "competitive", showRec), recBody,
      h("div", { class: "mt" }, note(h("span", {}, h("b", {}, "Performance Mode: "), rec.performance_mode_recommended
        ? "recommended for your hardware. It gives the biggest FPS increase Fortnite offers, with simpler models and textures."
        : "optional on your hardware. Use it if you want the absolute maximum FPS; DirectX 12 looks noticeably better."))));
    showRec("competitive");

    const nvCard = card("NVIDIA settings for Fortnite", { icon: "nvidia", right: btn("NVIDIA Graphics", () => ctx.go("nvidia"), { class: "sm", icon: "external" }) },
      h("div", { class: "table-wrap" }, h("table", { class: "t rec-table" }, h("tbody", {}, ...NV_FORTNITE.map(([a, b, c]) => h("tr", {}, h("td", {}, a), h("td", {}, h("b", { style: { fontWeight: 500 } }, b), h("div", { class: "why" }, c))))))),
      h("div", { class: "small muted mt" }, "NVIDIA Reflex: Fortnite › Settings › Video › NVIDIA Reflex Low Latency › On + Boost. Reflex is set in-game; NITRO PANEL cannot change it."));
    root.append(h("div", { class: "grid g-21 mt" }, recCard, nvCard));

    // Apply preset
    const state = { preset: "competitive", cap: String(d.hardware.refresh_hz || "keep") };
    const refresh = d.hardware.refresh_hz || 60;
    const capSel = h("select", { class: "input", style: { width: "230px" } },
      h("option", { value: "keep" }, "Keep current FPS limit"),
      h("option", { value: refresh }, `${refresh} FPS (monitor refresh)`),
      refresh >= 100 ? h("option", { value: refresh - 3 }, `${refresh - 3} FPS (G-SYNC / FreeSync)`) : null,
      ...[60, 120, 144, 165, 240, 360].filter((v) => v !== refresh).map((v) => h("option", { value: v }, `${v} FPS`)),
      h("option", { value: 0 }, "Unlimited"));
    capSel.value = state.cap;
    capSel.onchange = () => { state.cap = capSel.value; preview(); };
    const prevBody = h("div");
    const applyCard = card("Apply a preset to Fortnite's settings file", { icon: "bolt", sub: "Changes only GameUserSettings.ini (the file Fortnite's menu writes) — a backup is made first" },
      h("div", { class: "row" },
        seg([{ value: "competitive", label: "Competitive" }, { value: "balanced", label: "Balanced" }, { value: "visual", label: "Visual quality" }], state.preset, (v) => { state.preset = v; preview(); }),
        capSel,
        btn("Apply preset", async () => {
          if (!(await confirmDialog(`Apply the ${state.preset} preset?`, h("div", {}, h("p", {}, "NITRO PANEL will back up GameUserSettings.ini and then update the listed values. Rendering mode, Reflex and DLSS must still be set in-game."), running ? h("p", { style: { color: "#fdd88a" } }, "Fortnite is running — close it first.") : null), "Apply"))) return;
          const r = await ctx.api.post("/api/tuners/fortnite/apply", { preset: state.preset, fps_cap: state.cap });
          if (!r.ok) { toast(r.error || `Verification failed for ${r.verify_failed}`, "bad", 7000); return; }
          modal({ title: r.changed.length ? `Updated ${r.changed.length} Fortnite settings` : "Nothing to change", body: h("div", {},
            ...r.changed.map((c) => h("div", { class: "change" }, h("div", { class: "nm" }, c.label), h("div", { class: "delta" }, c.from, h("span", { class: "arrow" }, "→"), h("span", { class: "to" }, c.to)))),
            r.skipped?.length ? h("p", { class: "small muted" }, `Not in your config file (set in-game): ${r.skipped.join(", ")}`) : null,
            r.backup ? h("p", { class: "small muted" }, `Backup: ${r.backup}. Restore it any time below or from Changes & Restore.`) : h("p", { class: "small muted" }, r.message || "")),
            actions: [{ label: "Done", class: "primary" }] });
          ctx.refreshInfo();
          d = await ctx.api.get("/api/tuners/fortnite");
          refreshBackups();
          preview();
        }, { class: "primary refract", icon: "bolt", disabled: !d.config.found })),
      prevBody);
    async function preview() {
      if (!d.config.found) { clear(prevBody, h("div", { class: "empty" }, d.config.reason || "Fortnite settings file not found.")); return; }
      const r = await ctx.api.post("/api/tuners/fortnite/preview", { preset: state.preset, fps_cap: state.cap });
      if (!r.ok) { clear(prevBody, h("div", { class: "empty" }, r.error)); return; }
      const changes = r.rows.filter((x) => x.changes).length;
      clear(prevBody, h("div", { class: "small muted", style: { margin: "14px 0 4px" } }, `${changes} of ${r.rows.length} values would change:`),
        ...r.rows.map((x) => h("div", { class: "change" },
          h("div", {}, h("div", { class: "nm" }, x.label), !x.present ? h("div", { class: "why" }, "Not present in your file — set it in-game") : null),
          h("div", { class: "delta" }, x.present ? [h("span", {}, x.current ?? "—"), h("span", { class: "arrow" }, "→"), h("span", { class: "to" }, x.target)] : pill("Skipped"), x.present && !x.changes ? pill("Already set") : null))));
    }
    preview();

    // Backups
    const bkBody = h("div");
    const bkCard = card("Config backups", { icon: "save", sub: "Stored in NITRO PANEL's data folder" }, bkBody);
    async function refreshBackups() {
      const fresh = await ctx.api.get("/api/tuners/fortnite");
      const list = fresh.backups;
      clear(bkBody, list.length ? h("div", { class: "table-wrap", style: { maxHeight: "300px" } }, h("table", { class: "t" }, h("tbody", {}, ...list.map((b) => h("tr", {},
        h("td", {}, h("div", {}, dateTime(b.created)), h("div", { class: "small muted" }, b.label || b.id)),
        h("td", { class: "num muted small" }, bytes(b.size)),
        h("td", { class: "num" }, h("div", { class: "row end", style: { flexWrap: "nowrap", gap: "4px" } },
          btn("Restore", async () => {
            if (!(await confirmDialog("Restore this backup?", "Your current GameUserSettings.ini will be backed up first, then replaced with this copy.", "Restore"))) return;
            const r = await ctx.api.post("/api/tuners/fortnite/restore", { id: b.id });
            toast(r.ok ? `Restored ${r.restored}` : r.error, r.ok ? "good" : "bad");
            refreshBackups();
          }, { class: "sm", icon: "restore" }),
          btn("", async () => {
            if (!(await confirmDialog("Delete this backup copy?", "Only NITRO PANEL's backup copy is deleted — your Fortnite settings are not affected.", "Delete", true))) return;
            await ctx.api.del(`/api/tuners/fortnite/backup/${b.id}`);
            refreshBackups();
          }, { class: "sm ghost", icon: "trash", title: "Delete backup copy" })))))))) : h("div", { class: "empty" }, "No backups yet. One is created automatically before every change."));
    }
    root.append(h("div", { class: "grid g-21 mt" }, applyCard, bkCard));
    refreshBackups();

    // Background apps
    const bgBody = h("div");
    const bgCard = card("Background application analysis", { icon: "list", sub: "Software running now that can affect FPS, latency or bandwidth · nothing is closed automatically", right: btn("Refresh", () => renderBg(true), { class: "sm ghost", icon: "refresh" }) }, bgBody);
    async function renderBg(reload) {
      if (reload) d = await ctx.api.get("/api/tuners/fortnite");
      const items = d.background;
      clear(bgBody, items.length ? h("div", { class: "table-wrap" }, h("table", { class: "t" },
        h("thead", {}, h("tr", {}, h("th", {}, "Application"), h("th", {}, "Impact"), h("th", { class: "num" }, "CPU"), h("th", { class: "num" }, "Memory"), h("th", {}, "Advice"), h("th", {}))),
        h("tbody", {}, ...items.map((it) => h("tr", {},
          h("td", {}, h("b", {}, it.name), h("div", { class: "small muted" }, `${it.exe} · ${it.pids.length} process${it.pids.length > 1 ? "es" : ""}`)),
          h("td", {}, levelPill(it.impact === "high" ? "bad" : it.impact === "medium" ? "warn" : "info", it.impact)),
          h("td", { class: "num" }, `${it.cpu}%`), h("td", { class: "num" }, bytes(it.mem)),
          h("td", { class: "small muted", style: { maxWidth: "420px" } }, it.advice),
          h("td", { class: "num" }, it.protected || ["security", "system", "driver"].includes(it.category) ? h("span", { class: "small muted" }, "Leave running") :
            btn("End…", async () => {
              if (!(await confirmDialog(`Close ${it.name}?`, `This ends ${it.pids.length} process(es). Unsaved work in ${it.name} will be lost. You can reopen it normally afterwards.`, "End", true))) return;
              for (const pid of it.pids) { const r = await ctx.api.post(`/api/processes/${pid}/end`); if (!r.ok) toast(r.error, "warn"); }
              toast(`${it.name} closed`);
              renderBg(true);
            }, { class: "sm ghost" })))))))
        : h("div", { class: "empty" }, "No known gaming-relevant background software is using notable resources right now."));
    }
    renderBg(false);
    root.append(h("div", { class: "mt" }, bgCard),
      h("div", { class: "mt" }, note("NITRO PANEL never modifies Fortnite's game files, never injects into the game and does not interact with anti-cheat. It only edits the user settings file Fortnite's own menu writes, with a backup first.")));
  },
};
