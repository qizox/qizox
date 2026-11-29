import { h, card, btn, toast, kv, toggle, note, pill } from "../ui.js";

export default {
  async mount(root, ctx) {
    ctx.setSubtitle("Preferences, data location and privacy");
    const info = await ctx.api.get("/api/info");
    const s = info.settings;

    const retention = h("select", { class: "input", style: { width: "200px" } }, ...[[30, "30 days"], [90, "90 days"], [365, "1 year"], [0, "Keep forever"]].map(([v, l]) => h("option", { value: v }, l)));
    retention.value = String(s.history_retention_days);
    retention.onchange = async () => { await ctx.api.post("/api/settings", { history_retention_days: +retention.value }); toast("Saved — applied the next time NITRO PANEL starts"); };
    const target = h("input", { class: "input", value: s.latency_target, style: { width: "200px" } });
    const prefs = card("Preferences", { icon: "settings" },
      h("div", { class: "change" }, h("div", {}, h("div", { class: "nm" }, "Record performance history"), h("div", { class: "why" }, "Saves CPU/GPU/RAM/temperature/ping every 2 seconds to a local database.")),
        toggle(s.record_history, async (v) => { await ctx.api.post("/api/settings", { record_history: v }); toast(v ? "Recording on" : "Recording paused"); })),
      h("div", { class: "change" }, h("div", {}, h("div", { class: "nm" }, "Keep history for"), h("div", { class: "why" }, "Older sessions are removed from NITRO PANEL's own history database at start-up.")), retention),
      h("div", { class: "change" }, h("div", {}, h("div", { class: "nm" }, "Continuous latency monitor"), h("div", { class: "why" }, "Sends one small ping every 2 seconds for the dashboard.")),
        toggle(s.latency_enabled, async (v) => { await ctx.api.post("/api/settings", { latency_enabled: v }); toast(v ? "Latency monitor on" : "Latency monitor paused"); })),
      h("div", { class: "change" }, h("div", {}, h("div", { class: "nm" }, "Latency target"), h("div", { class: "why" }, "Host or IP used by the latency monitor.")),
        h("div", { class: "row" }, target, btn("Save", async () => { await ctx.api.post("/api/settings", { latency_target: target.value.trim() }); toast("Latency target saved"); }, { class: "sm" }))));

    const privacy = card("Privacy", { icon: "shield" },
      kv([
        ["Accounts", "None"], ["Telemetry / analytics", "None"], ["Server", "Runs only on 127.0.0.1 (this PC); not reachable from the network"],
        ["Internet use", "Only what you can see: the latency monitor (toggle above) and tests you start yourself — pings, DNS benchmark, route trace and the optional Cloudflare throughput test"],
        ["Data folder", h("span", { class: "mono small" }, info.data_dir)],
      ]),
      h("div", { class: "mt" }, note("Everything NITRO PANEL stores — history, backups, profiles and reports — lives in the data folder above. Deleting that folder removes all of it.")));

    const about = card("About", { icon: "info" },
      kv([["Version", info.version], ["Running as", info.admin ? pill("Administrator", "warn") : pill("Standard user", "good")], ["Python", info.summary.python], ["OS", info.summary.os]]),
      h("p", { class: "small muted" }, "Standard user rights are enough for all monitoring. Some tuners (NVIDIA driver settings, DNS) need administrator approval; NITRO PANEL asks Windows for it only when you apply those changes, or you can start it with start-admin.bat."));

    root.append(h("div", { class: "grid g-2" }, prefs, h("div", { class: "stack" }, privacy, about)));
  },
};
