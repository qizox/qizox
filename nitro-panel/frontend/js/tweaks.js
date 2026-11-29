// Shared renderer for reversible Windows tweaks (FPS optimiser & profiles).
import { h, btn, toast, pill, toggle, clear, statusPill, unavailable } from "./ui.js";

export function tweakRow(t, ctx, onChange) {
  const wrap = h("div", { class: "change", style: { gridTemplateColumns: "1fr auto", alignItems: "center" } });
  render(t);
  function render(t) {
    let control;
    if (!t.supported) {
      control = pill("Not available", "warn", "alert");
    } else if (t.options.length === 2 && t.options.every((o) => typeof o.value === "boolean")) {
      control = toggle(t.value === true, async (v, input) => {
        input.disabled = true;
        const r = await ctx.api.post(`/api/tuners/windows/${t.id}`, { value: v }).catch((e) => ({ status: "failed", detail: e.message }));
        report(r);
        await refresh();
      });
    } else {
      const sel = h("select", { class: "input", style: { width: "220px" } }, ...t.options.map((o) => h("option", { value: JSON.stringify(o.value) }, o.label)));
      sel.value = JSON.stringify(t.value);
      sel.onchange = async () => {
        sel.disabled = true;
        const r = await ctx.api.post(`/api/tuners/windows/${t.id}`, { value: JSON.parse(sel.value) }).catch((e) => ({ status: "failed", detail: e.message }));
        report(r);
        await refresh();
      };
      control = sel;
    }
    clear(wrap,
      h("div", {},
        h("div", { class: "row", style: { gap: "8px" } }, h("span", { class: "nm" }, t.name), t.modified ? pill(`Changed · was ${t.original_display ?? "?"}`, "info") : null),
        h("div", { class: "why" }, t.description),
        t.tradeoff ? h("div", { class: "why" }, h("b", { style: { color: "var(--text-2)", fontWeight: 500 } }, "Trade-off: "), t.tradeoff) : null,
        h("div", { class: "why" }, t.supported ? `Windows location: ${t.where}` : t.reason)),
      h("div", { class: "row end", style: { flexWrap: "nowrap" } },
        t.modified ? btn("Restore", async () => { const r = await ctx.api.post(`/api/tuners/windows/${t.id}/restore`); report(r); await refresh(); }, { class: "sm ghost", icon: "restore" }) : null,
        control));
  }
  async function refresh() {
    const d = await ctx.api.get("/api/tuners/windows");
    const nt = d.tweaks.find((x) => x.id === t.id);
    if (nt) { t = nt; render(nt); }
    ctx.refreshInfo();
    onChange && onChange();
  }
  return wrap;
}

export function report(r) {
  if (!r) return;
  const msg = {
    applied: `${r.name}: ${r.before} → ${r.after} (verified)`,
    restored: `${r.name}: restored to ${r.after}`,
    unchanged: `${r.name}: ${r.detail || "no change needed"}`,
    unsupported: `${r.name}: not supported — ${r.detail}`,
    failed: `${r.name}: failed — ${r.detail}`,
  }[r.status] || `${r.name}: ${r.status}`;
  toast(msg, r.status === "failed" ? "bad" : r.status === "unsupported" ? "warn" : "good", 6000);
}
