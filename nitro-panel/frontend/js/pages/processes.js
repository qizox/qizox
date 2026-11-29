import { h, card, bytes, kv, btn, seg, toggle, toast, confirmDialog, pill, icon, unavailable, dateTime, clear } from "../ui.js";

let timer = null;

export default {
  async mount(root, ctx) {
    const state = { filter: "all", q: "", sort: "cpu", dir: -1, group: false, selected: null, data: null, paused: false };
    ctx.setSubtitle("Running applications and background processes · nothing is ever ended automatically");

    const search = h("input", { class: "input", placeholder: "Search name or PID…", style: { width: "240px" } });
    search.addEventListener("input", () => { state.q = search.value.toLowerCase(); render(); });
    const summary = h("div", { class: "small muted" });
    const pauseBtn = btn("Pause", () => { state.paused = !state.paused; pauseBtn.lastChild.textContent = state.paused ? "Resume" : "Pause"; }, { class: "sm", icon: "stop" });
    ctx.setActions([pauseBtn]);

    const controls = h("div", { class: "row between", style: { marginBottom: "14px" } },
      h("div", { class: "row" },
        seg([{ value: "all", label: "All" }, { value: "app", label: "Apps" }, { value: "background", label: "Background" }], "all", (v) => { state.filter = v; render(); }),
        search,
        h("label", { class: "row small muted", style: { gap: "8px" } }, toggle(false, (v) => { state.group = v; render(); }), "Group by name")),
      summary);

    const tbody = h("tbody");
    const cols = [
      { key: "name", label: "Name" },
      { key: "kind", label: "Type" },
      { key: "pid", label: "PID", num: true },
      { key: "cpu", label: "CPU", num: true },
      { key: "mem", label: "Memory", num: true },
      { key: "threads", label: "Threads", num: true },
      { key: "user", label: "User" },
    ];
    const thead = h("thead", {}, h("tr", {}, ...cols.map((c) => {
      const th = h("th", { class: `sortable ${c.num ? "num" : ""}` }, c.label);
      th.onclick = () => { if (state.sort === c.key) state.dir *= -1; else { state.sort = c.key; state.dir = c.num ? -1 : 1; } render(); };
      th._key = c.key;
      return th;
    })));
    const table = h("table", { class: "t" }, thead, tbody);
    const tableWrap = h("div", { class: "table-wrap", style: { maxHeight: "calc(100vh - 260px)" } }, table);

    const detail = card("Details", { icon: "info" }, h("div", { class: "empty" }, "Select a process to see details."));
    root.append(controls, h("div", { class: "grid g-21" }, h("div", {}, tableWrap), detail));

    async function load() {
      if (state.paused) return;
      try {
        state.data = await ctx.api.get("/api/processes");
        render();
      } catch (e) { summary.textContent = e.message; }
    }

    function rowsFor() {
      let rows = state.data?.processes || [];
      if (state.filter !== "all") rows = rows.filter((r) => r.kind === state.filter);
      if (state.q) rows = rows.filter((r) => r.name.toLowerCase().includes(state.q) || String(r.pid).includes(state.q) || (r.window || "").toLowerCase().includes(state.q));
      if (state.group) {
        const m = new Map();
        for (const r of rows) {
          const g = m.get(r.name) || { ...r, pid: null, cpu: 0, mem: 0, threads: 0, count: 0, pids: [], window: null };
          g.cpu += r.cpu || 0; g.mem += r.mem || 0; g.threads += r.threads || 0; g.count++; g.pids.push(r.pid);
          if (r.kind === "app") g.kind = "app";
          g.window = g.window || r.window;
          m.set(r.name, g);
        }
        rows = [...m.values()];
      }
      const k = state.sort, d = state.dir;
      return [...rows].sort((a, b) => {
        const va = a[k] ?? (typeof b[k] === "string" ? "" : -1), vb = b[k] ?? (typeof a[k] === "string" ? "" : -1);
        return (typeof va === "string" ? va.localeCompare(vb) : va - vb) * d;
      });
    }

    function heat(v, max, color) {
      const a = Math.min(0.55, (v || 0) / max * 0.55);
      return a > 0.02 ? `rgba(${color},${a.toFixed(3)})` : "transparent";
    }

    function render() {
      if (!state.data) return;
      const all = state.data.processes;
      const rows = rowsFor();
      const totalCpu = all.reduce((a, r) => a + (r.cpu || 0), 0);
      summary.textContent = `${all.length} processes · ${all.filter((r) => r.kind === "app").length} apps · CPU ${totalCpu.toFixed(0)}% · showing ${rows.length}`;
      thead.querySelectorAll("th").forEach((th) => { th.classList.toggle("sorted", th._key === state.sort); th.dataset.dir = th._key === state.sort ? (state.dir > 0 ? "▲" : "▼") : ""; th.textContent = th.textContent.replace(/ [▲▼]$/, "") + (th._key === state.sort ? (state.dir > 0 ? " ▲" : " ▼") : ""); });
      const frag = document.createDocumentFragment();
      for (const r of rows.slice(0, 400)) {
        const key = state.group ? r.name : r.pid;
        const tr = h("tr", { class: state.selected === key ? "sel" : "" },
          h("td", {}, h("div", { class: "cell-name" },
            h("div", { style: { minWidth: 0 } }, h("div", { class: "nm", title: r.name }, r.name, r.count > 1 ? h("span", { class: "muted" }, ` (${r.count})`) : null),
              r.window ? h("div", { class: "sub", title: r.window }, r.window) : null),
            r.foreground ? pill("Foreground", "info") : null, r.protected ? h("span", { title: "Protected system process" }, icon("shield", "muted")) : null)),
          h("td", { class: "small muted" }, r.kind === "app" ? "App" : "Background"),
          h("td", { class: "num muted" }, r.pid ?? "—"),
          h("td", { class: "num heat", style: { "--hc": heat(r.cpu, 50, "51,140,237") } }, h("span", {}, r.cpu == null ? "…" : `${r.cpu.toFixed(1)}%`)),
          h("td", { class: "num heat", style: { "--hc": heat(r.mem, 4 * 1024 ** 3, "0,168,136") } }, h("span", {}, r.mem == null ? unavailable("—") : bytes(r.mem))),
          h("td", { class: "num muted" }, r.threads ?? "—"),
          h("td", { class: "small muted ellip", style: { maxWidth: "140px" } }, r.user || "—"));
        tr.style.cursor = "pointer";
        tr.onclick = () => { state.selected = key; select(r); render(); };
        frag.appendChild(tr);
      }
      tbody.replaceChildren(frag);
      if (!rows.length) tbody.appendChild(h("tr", {}, h("td", { colspan: 7, class: "empty" }, "No matching processes")));
    }

    async function select(r) {
      const body = h("div", { class: "stack" });
      clear(detail, h("div", { class: "card-head" }, h("div", { class: "card-title" }, icon("info"), "Details")), body);
      if (r.count > 1) {
        body.append(kv([["Name", r.name], ["Processes", r.count], ["Total CPU", `${r.cpu.toFixed(1)}%`], ["Total memory", bytes(r.mem)], ["PIDs", r.pids.slice(0, 20).join(", ")]]),
          h("p", { class: "small muted" }, "Turn off grouping to inspect or end an individual process."));
        return;
      }
      body.append(h("div", { class: "skeleton", style: { height: "120px" } }));
      const d = await ctx.api.get(`/api/processes/${r.pid}`).catch((e) => ({ error: e.message }));
      clear(body,
        kv([
          ["Name", r.name], ["PID", r.pid], ["Type", r.kind === "app" ? `App${r.window ? ` — “${r.window}”` : ""}` : "Background process"],
          ["CPU", r.cpu == null ? null : `${r.cpu.toFixed(1)}%`], ["Memory (working set)", bytes(r.mem)], ["Private bytes", r.private ? bytes(r.private) : null],
          ["Threads", r.threads], ["User", r.user], ["Started", dateTime(r.started)], ["Priority", d.priority_label],
          ["Executable", d.exe ? h("span", { class: "mono" }, d.exe) : null],
          ["Command line", d.cmdline && d.cmdline.length ? h("span", { class: "mono small" }, d.cmdline.join(" ").slice(0, 400)) : null],
          ["Disk read / write", d.io ? `${bytes(d.io.read_bytes)} / ${bytes(d.io.write_bytes)}` : null],
          ["Network connections", d.connections],
        ]),
        d.error ? h("div", { class: "small muted" }, d.error) : null,
        h("div", { class: "row" },
          btn("Open file location", async () => { const res = await ctx.api.post(`/api/processes/${r.pid}/reveal`); if (!res.ok) toast(res.error, "warn"); }, { class: "sm", icon: "folder", disabled: !d.exe }),
          btn("End process", async () => {
            if (!(await confirmDialog(`End ${r.name}?`, h("div", {}, h("p", {}, `PID ${r.pid}. Unsaved work in this program will be lost.`), h("p", { class: "muted small" }, "NITRO PANEL only ends processes when you confirm, and refuses critical Windows processes.")), "End process", true))) return;
            const res = await ctx.api.post(`/api/processes/${r.pid}/end`);
            toast(res.ok ? res.message : res.error, res.ok ? "good" : "bad");
            state.selected = null;
            load();
          }, { class: "sm danger", icon: "x", disabled: r.protected, title: r.protected ? "Protected system process" : "" })),
        r.protected ? h("div", { class: "small muted" }, "This is a protected Windows process and cannot be ended from NITRO PANEL.") : null,
      );
    }

    await load();
    timer = setInterval(load, 2000);
  },
  unmount() { clearInterval(timer); timer = null; },
};
