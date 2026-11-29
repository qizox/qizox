import { h, card, btn, toast, clear, downloadText, icon, note, pill } from "../ui.js";

const SECTIONS = [
  { id: "memory", label: "Memory usage analysis", icon: "ram", desc: "RAM, commit charge, top memory users and observations." },
  { id: "disk", label: "Disk-space analysis", icon: "disk", desc: "Free space per drive, SSD/HDD, health, cache folder sizes." },
  { id: "network", label: "Network diagnostics", icon: "network", desc: "Adapters, DNS, router & internet latency, findings (~10 s)." },
  { id: "hardware", label: "Hardware information report", icon: "cpu", desc: "CPU, memory modules, GPU, displays, storage, motherboard." },
  { id: "windows", label: "Windows system information", icon: "settings", desc: "Version, uptime, power plan, gaming settings, security status." },
];

export default {
  async mount(root, ctx) {
    ctx.setSubtitle("Readable reports built from real measurements · export as a text file");
    const texts = {};
    const report = h("pre", { class: "report" }, "Choose a report above, or run all of them.");
    const status = h("div", { class: "row", style: { gap: "6px" } });

    const render = () => {
      const parts = SECTIONS.filter((s) => texts[s.id]).map((s) => texts[s.id]);
      report.textContent = parts.length ? parts.join("\n") : "Choose a report above, or run all of them.";
      status.replaceChildren(...SECTIONS.map((s) => pill(s.label.split(" ")[0], texts[s.id] ? "good" : "", texts[s.id] ? "check" : null)));
    };

    async function run(id, b) {
      const r = await ctx.api.get(`/api/diagnostics/${id}`);
      texts[id] = r.text;
      render();
    }

    const tiles = SECTIONS.map((s) => card(s.label, { icon: s.icon, class: "tight" },
      h("p", { class: "small muted", style: { margin: "0 0 12px" } }, s.desc),
      btn("Run", (e, b) => run(s.id, b), { class: "sm", icon: "play" })));

    ctx.setActions([
      btn("Run all", async () => { for (const s of SECTIONS) await run(s.id); toast("All diagnostics complete"); }, { class: "sm", icon: "play" }),
      btn("Export .txt", async () => {
        const ids = SECTIONS.filter((s) => texts[s.id]).map((s) => s.id);
        if (!ids.length) { toast("Run at least one report first", "warn"); return; }
        const r = await ctx.api.post("/api/diagnostics/export", { sections: ids, texts });
        downloadText(`NitroPanel-Report-${new Date().toISOString().replace(/[:T]/g, "-").slice(0, 19)}.txt`, r.text);
        toast(`Saved a copy to ${r.saved_to}`, "good", 7000);
      }, { class: "sm primary", icon: "download" }),
    ]);

    root.append(
      h("div", { class: "grid g-3" }, ...tiles.slice(0, 3)),
      h("div", { class: "grid g-2 mt" }, ...tiles.slice(3)),
      card("Report", { icon: "report", class: "mt", right: h("div", { class: "row" }, status, btn("Copy", async () => { await navigator.clipboard.writeText(report.textContent); toast("Copied to clipboard"); }, { class: "sm ghost" }),
        btn("Open reports folder", async () => { const r = await ctx.api.get("/api/reports/open-folder"); if (!r.ok) toast(`Reports are saved in ${r.path}`, "info"); }, { class: "sm ghost", icon: "folder" })) }, report),
      h("div", { class: "mt" }, note("Reports contain hardware and network details of this PC (e.g. local IP addresses). They never leave your computer unless you share the file yourself.")),
    );
    render();
  },
};
