import { h, card, btn, toast, clear, note, pill, confirmDialog, modal, resultsList, dateTime, statusPill } from "../ui.js";

export default {
  async mount(root, ctx) {
    ctx.setSubtitle("Every setting NITRO PANEL has changed, with its original value · one-click restore");
    const body = h("div");
    root.append(body);

    async function render() {
      const d = await ctx.api.get("/api/changes");
      const originals = Object.entries(d.originals);
      ctx.setActions([btn("Restore everything", async () => {
        if (!originals.length) { toast("Nothing to restore — your PC is in its original state.", "info"); return; }
        if (!(await confirmDialog("Restore all original settings?", `${originals.length} backed-up setting(s) will be put back exactly as they were before NITRO PANEL changed them.`, "Restore all"))) return;
        const r = await ctx.api.post("/api/restore-all");
        modal({ title: "Restore results", body: resultsList(r.results), actions: [{ label: "Done", class: "primary" }] });
        ctx.refreshInfo();
        render();
      }, { class: "sm primary refract", icon: "restore", disabled: !originals.length })]);
      clear(body,
        card("Currently changed settings", { icon: "restore", sub: originals.length ? "Original values captured before the first change" : "Nothing has been changed — your PC is in its original state" },
          originals.length ? h("div", {}, ...originals.map(([key, o]) => h("div", { class: "change" },
            h("div", {}, h("div", { class: "nm" }, o.label), h("div", { class: "why mono" }, key)),
            h("div", { class: "delta" }, h("span", {}, "Original:"), h("span", { class: "to" }, o.display ?? "saved"), h("span", { class: "muted small" }, dateTime(o.captured))))))
            : h("div", { class: "empty" }, "No backups needed yet.")),
        h("div", { class: "mt" }, card("Change log", { icon: "history", sub: "Most recent first (stored locally)" },
          d.log.length ? h("div", { class: "table-wrap", style: { maxHeight: "520px" } }, h("table", { class: "t" },
            h("thead", {}, h("tr", {}, h("th", {}, "When"), h("th", {}, "Setting"), h("th", {}, "Change"), h("th", {}, "Result"), h("th", {}, "Detail"))),
            h("tbody", {}, ...d.log.map((e) => h("tr", {},
              h("td", { class: "small muted", style: { whiteSpace: "nowrap" } }, dateTime(e.ts)),
              h("td", {}, e.label),
              h("td", { class: "small" }, e.before != null || e.after != null ? `${e.before ?? "—"} → ${e.after ?? "—"}` : "—"),
              h("td", {}, statusPill(e.action === "backup" ? "backup" : e.status)),
              h("td", { class: "small muted", style: { maxWidth: "380px" } }, e.detail || "")))))) : h("div", { class: "empty" }, "No changes logged yet."))),
        h("div", { class: "mt" }, note("Restoring uses the exact values captured before NITRO PANEL's first change to each setting, so it is safe to apply several profiles in a row and still get back to where you started.")));
    }
    await render();
  },
};
