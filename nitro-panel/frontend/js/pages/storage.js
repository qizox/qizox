import { h, card, bytes, btn, toast, icon, note, tabs, clear, dateTime, skeleton } from "../ui.js";
import { squarify } from "../charts.js";

let poll = null;
const PALETTE = ["#338ced", "#e76624", "#00a888", "#d28e05", "#9887ef", "#e24d8b", "#0aac23", "#eb6263"];

export default {
  async mount(root, ctx) {
    ctx.setSubtitle("Find what's using space · read-only — NITRO PANEL never deletes anything");
    const state = { job: null, node: null, summary: null, view: "map", sort: "size" };

    // ---------- folder chooser ----------
    const pathInput = h("input", { class: "input grow", placeholder: "Folder to scan, e.g. C:\\Users\\you\\Downloads", style: { minWidth: "260px" } });
    const quick = h("div", { class: "row", style: { gap: "6px" } });
    const browser = h("div");
    const chooser = card("Choose a folder", { icon: "folder", sub: "Scans run locally and only read file sizes" },
      h("div", { class: "row" }, pathInput,
        btn("Browse…", async () => {
          const r = await ctx.api.post("/api/fs/pick");
          if (r.ok) { pathInput.value = r.path; start(); } else if (!r.cancelled) toast(r.error || "Picker unavailable", "warn");
        }, { icon: "folder" }),
        btn("Folders", () => openBrowser(pathInput.value || ""), { class: "ghost" }),
        btn("Scan", () => start(), { class: "primary refract", icon: "search" })),
      h("div", { class: "mt" }, quick), browser);

    const progress = h("div");
    const results = h("div");
    root.append(chooser, progress, results);

    const roots = await ctx.api.get("/api/fs/roots").catch(() => ({ roots: [] }));
    quick.replaceChildren(...roots.roots.map((r) => btn(r.quick ? r.label : `${r.path} · ${bytes(r.free)} free`, () => { pathInput.value = r.path; start(); }, { class: "sm", icon: r.quick ? "folder" : "disk" })));

    async function openBrowser(path) {
      const p = path || roots.roots[0]?.path || "C:\\";
      const r = await ctx.api.get(`/api/fs/list?path=${encodeURIComponent(p)}`).catch((e) => ({ error: e.message }));
      if (r.error) { toast(`${r.error}: ${r.path || p}`, "warn"); return; }
      pathInput.value = r.path;
      clear(browser, h("div", { class: "table-wrap mt", style: { maxHeight: "260px" } },
        h("table", { class: "t" }, h("tbody", {},
          r.parent ? row("⬑  Up one level", () => openBrowser(r.parent)) : null,
          ...r.dirs.map((d) => row(d, () => openBrowser(joinPath(r.path, d)))),
          !r.dirs.length ? h("tr", {}, h("td", { class: "muted" }, "No subfolders")) : null))));
      function row(label, fn) { const tr = h("tr", { style: { cursor: "pointer" } }, h("td", {}, h("span", { class: "row", style: { gap: "8px" } }, icon("folder", "muted"), label))); tr.onclick = fn; return tr; }
    }

    async function start() {
      const path = pathInput.value.trim();
      if (!path) { toast("Choose a folder first", "warn"); return; }
      clear(browser);
      try {
        const job = await ctx.api.post("/api/storage/scan", { path });
        state.job = job.id;
        watch();
      } catch (e) { toast(e.message, "bad"); }
    }

    function watch() {
      clearInterval(poll);
      const label = h("div", { class: "small muted mono ellip" });
      const stats = h("div", { class: "row", style: { gap: "22px" } });
      clear(progress, card("Scanning", { icon: "search", class: "mt", right: btn("Cancel", async () => { await ctx.api.post(`/api/storage/scan/${state.job}/cancel`); }, { class: "sm ghost" }) },
        h("div", { class: "bar-track" }, h("div", { class: "bar-fill", style: { width: "100%", background: "linear-gradient(90deg,transparent,rgba(255,255,255,.6),transparent)", backgroundSize: "40% 100%", backgroundRepeat: "no-repeat", animation: "scanbar 1.4s linear infinite" } })),
        h("style", {}, "@keyframes scanbar{from{background-position:-40% 0}to{background-position:140% 0}}"),
        h("div", { class: "mt" }, stats), label));
      clear(results);
      poll = setInterval(async () => {
        const p = await ctx.api.get(`/api/storage/scan/${state.job}`).catch(() => null);
        if (!p) return;
        stats.replaceChildren(...[["Files", p.files.toLocaleString()], ["Folders", p.dirs.toLocaleString()], ["Size", bytes(p.bytes)], ["Skipped (no access)", p.skipped.toLocaleString()], ["Elapsed", `${p.elapsed.toFixed(1)} s`]]
          .map(([k, v]) => h("div", {}, h("div", { class: "small muted" }, k), h("div", { class: "tnum", style: { fontWeight: 600, fontSize: "16px" } }, v))));
        label.textContent = p.current || p.root;
        if (p.done) {
          clearInterval(poll);
          clear(progress);
          if (p.error) toast(p.error, "bad");
          await loadResults();
        }
      }, 400);
    }

    async function loadResults() {
      state.summary = await ctx.api.get(`/api/storage/scan/${state.job}/summary`);
      await openNode(null);
    }

    async function openNode(path) {
      const n = await ctx.api.get(`/api/storage/scan/${state.job}/node${path ? `?path=${encodeURIComponent(path)}` : ""}`).catch((e) => { toast(e.message, "bad"); return null; });
      if (!n) return;
      state.node = n;
      renderResults();
    }

    function renderResults() {
      const s = state.summary, n = state.node;
      const crumbs = h("div", { class: "row", style: { gap: "4px" } }, ...n.breadcrumbs.flatMap((c, i) => [
        i ? h("span", { class: "muted" }, "›") : null,
        btn(i === 0 ? c.name : c.path.split(/[\\/]/).pop(), () => openNode(i === 0 ? null : c.path), { class: "sm ghost" })]));
      const header = card(null, { class: "mt" },
        h("div", { class: "row between" },
          h("div", {}, h("div", { class: "small muted" }, "Current folder"), crumbs),
          h("div", { class: "row", style: { gap: "22px" } },
            ...[["Total size", bytes(n.size)], ["Files (all levels)", n.files_total.toLocaleString()], ["Scan", `${s.files.toLocaleString()} files · ${s.elapsed.toFixed(1)} s`]]
              .map(([k, v]) => h("div", {}, h("div", { class: "small muted" }, k), h("div", { class: "tnum", style: { fontWeight: 600 } }, v))),
            btn("Open in Explorer", () => ctx.api.post("/api/fs/reveal", { path: n.path }).then((r) => !r.ok && toast(r.error, "warn")), { class: "sm", icon: "external" }))),
        s.skipped ? h("div", { class: "small muted", style: { marginTop: "8px" } }, `${s.skipped.toLocaleString()} items could not be read (permission denied) and are not included.`) : null);

      const items = [...n.folders, ...n.files.map((f) => ({ ...f }))];
      const body = h("div");
      const t = tabs([{ id: "map", label: "Visual breakdown" }, { id: "list", label: "Contents" }, { id: "files", label: "Largest files" }, { id: "folders", label: "Largest folders" }, { id: "types", label: "File types" }], state.view, (v) => { state.view = v; draw(); });
      function draw() {
        clear(body);
        if (state.view === "map") body.append(treemap(items, n));
        if (state.view === "list") body.append(listTable(items, n));
        if (state.view === "files") body.append(fileTable(s.top_files, "Largest files in the whole scan"));
        if (state.view === "folders") body.append(folderTables(s));
        if (state.view === "types") body.append(typesTable(s.extensions, s.bytes));
      }
      draw();
      clear(results, header, card(null, { class: "mt" }, t, body));
    }

    function treemap(items, n) {
      const box = h("div", { class: "treemap" });
      const legendRow = h("div", { class: "small muted", style: { marginTop: "8px" } }, "Click a folder tile to drill down. Sizes are proportional to disk usage. Hover a tile for details.");
      const draw = () => {
        box.replaceChildren();
        const w = box.clientWidth, hh = box.clientHeight;
        const top = items.filter((i) => i.size > 0).slice(0, 60);
        const rest = items.slice(60).reduce((a, b) => a + b.size, 0) + (n.size - items.reduce((a, b) => a + b.size, 0) > 0 ? 0 : 0);
        const list = rest > 0 ? [...top, { name: `${items.length - 60} smaller items`, size: rest, type: "other" }] : top;
        const rects = squarify(list, 0, 0, w, hh);
        rects.forEach((r, i) => {
          const it = r.item;
          const color = it.type === "folder" ? PALETTE[i % PALETTE.length] : it.type === "other" ? "#3a3a44" : "#55555f";
          const cell = h("div", { class: `tm-cell ${it.type !== "folder" ? "file" : ""}`, title: `${it.name}\n${bytes(it.size)} (${((it.size / n.size) * 100).toFixed(1)}%)${it.type === "folder" ? "\nClick to open" : ""}`,
            style: { left: `${r.x}px`, top: `${r.y}px`, width: `${r.w}px`, height: `${r.h}px`, background: `linear-gradient(150deg, ${color}ee, ${color}99)`, animationDelay: `${Math.min(i, 20) * 18}ms` } },
            r.w > 60 && r.h > 34 ? h("div", { class: "n" }, it.type === "folder" ? "📁 " : "", it.name) : null,
            r.w > 60 && r.h > 50 ? h("div", { class: "s" }, `${bytes(it.size)} · ${((it.size / n.size) * 100).toFixed(1)}%`) : null);
          if (it.type === "folder") cell.onclick = () => openNode(it.path);
          box.appendChild(cell);
        });
        if (!rects.length) box.appendChild(h("div", { class: "empty" }, "This folder is empty."));
      };
      requestAnimationFrame(draw);
      const ro = new ResizeObserver(() => draw());
      ro.observe(box);
      return h("div", {}, box, legendRow);
    }

    function listTable(items, n) {
      const sorted = [...items].sort((a, b) => state.sort === "name" ? a.name.localeCompare(b.name) : b.size - a.size);
      const sortSel = h("select", { class: "input", style: { width: "180px" } }, h("option", { value: "size" }, "Sort by size"), h("option", { value: "name" }, "Sort by name"));
      sortSel.value = state.sort;
      sortSel.onchange = () => { state.sort = sortSel.value; renderResults(); };
      return h("div", {}, h("div", { class: "row between", style: { marginBottom: "10px" } }, h("span", { class: "small muted" }, `${n.folder_count} folders · ${n.file_count} files directly in this folder`), sortSel),
        h("div", { class: "table-wrap", style: { maxHeight: "520px" } }, h("table", { class: "t" },
          h("thead", {}, h("tr", {}, h("th", {}, "Name"), h("th", { class: "num" }, "Size"), h("th", {}, "Share"), h("th", { class: "num" }, "Files"), h("th", {}))),
          h("tbody", {}, ...sorted.map((it) => {
            const share = n.size ? (it.size / n.size) * 100 : 0;
            const tr = h("tr", { style: { cursor: it.type === "folder" ? "pointer" : "default" } },
              h("td", {}, h("span", { class: "row", style: { gap: "8px", flexWrap: "nowrap" } }, icon(it.type === "folder" ? "folder" : "report", "muted"), h("span", { class: "ellip", style: { maxWidth: "420px" } }, it.name), it.denied ? h("span", { class: "pill warn" }, "partly unreadable") : null)),
              h("td", { class: "num" }, bytes(it.size)),
              h("td", { style: { width: "22%" } }, h("div", { class: "bar-track" }, h("div", { class: "bar-fill", style: { width: `${share}%`, background: it.type === "folder" ? "var(--s1)" : "var(--text-3)" } }))),
              h("td", { class: "num muted" }, it.type === "folder" ? it.files.toLocaleString() : "—"),
              h("td", { class: "num" }, btn("", (e) => { e.stopPropagation(); return ctx.api.post("/api/fs/reveal", { path: it.path }); }, { class: "sm ghost", icon: "external", title: "Show in Explorer" })));
            if (it.type === "folder") tr.onclick = () => openNode(it.path);
            return tr;
          })))));
    }

    function fileTable(files, title) {
      return h("div", {}, h("div", { class: "small muted", style: { marginBottom: "10px" } }, title),
        h("div", { class: "table-wrap", style: { maxHeight: "520px" } }, h("table", { class: "t" },
          h("thead", {}, h("tr", {}, h("th", {}, "File"), h("th", { class: "num" }, "Size"), h("th", { class: "num" }, "Modified"), h("th", {}))),
          h("tbody", {}, ...files.map((f) => h("tr", {},
            h("td", {}, h("div", { class: "cell-name" }, h("div", { style: { minWidth: 0 } }, h("div", { class: "nm" }, f.name), h("div", { class: "sub mono", title: f.path }, f.path)))),
            h("td", { class: "num" }, bytes(f.size)), h("td", { class: "num muted small" }, f.modified ? dateTime(f.modified) : "—"),
            h("td", { class: "num" }, btn("", () => ctx.api.post("/api/fs/reveal", { path: f.path }), { class: "sm ghost", icon: "external", title: "Show in Explorer" }))))))));
    }

    function folderTables(s) {
      const tbl = (rows, title) => h("div", {}, h("div", { class: "section-title" }, title),
        h("div", { class: "table-wrap", style: { maxHeight: "440px" } }, h("table", { class: "t" },
          h("thead", {}, h("tr", {}, h("th", {}, "Folder"), h("th", { class: "num" }, "Size"), h("th", { class: "num" }, "Files"))),
          h("tbody", {}, ...rows.map((f) => { const tr = h("tr", { style: { cursor: "pointer" } }, h("td", { class: "mono small ellip", style: { maxWidth: "460px" }, title: f.path }, f.path), h("td", { class: "num" }, bytes(f.size)), h("td", { class: "num muted" }, f.files.toLocaleString())); tr.onclick = () => openNode(f.path); return tr; })))));
      return h("div", { class: "grid g-2" }, tbl(s.top_folders, "By total size (up to 4 levels deep)"), tbl(s.top_folders_own, "By files directly inside"));
    }

    function typesTable(exts, total) {
      return h("div", { class: "table-wrap" }, h("table", { class: "t" },
        h("thead", {}, h("tr", {}, h("th", {}, "Extension"), h("th", { class: "num" }, "Size"), h("th", {}, "Share"), h("th", { class: "num" }, "Files"))),
        h("tbody", {}, ...exts.map((e, i) => h("tr", {}, h("td", { class: "mono" }, e.ext), h("td", { class: "num" }, bytes(e.size)),
          h("td", { style: { width: "34%" } }, h("div", { class: "bar-track" }, h("div", { class: "bar-fill", style: { width: `${total ? (e.size / total) * 100 : 0}%`, background: PALETTE[i % 4] } }))),
          h("td", { class: "num muted" }, e.count.toLocaleString()))))));
    }

    root.append(note(h("span", {}, "Storage analysis is ", h("b", {}, "read-only"), ". To free space safely, use Windows Settings › System › Storage › Cleanup recommendations, or delete files yourself in Explorer after reviewing them.")));
    root.lastChild.classList.add("mt");
  },
  unmount() { clearInterval(poll); },
};

function joinPath(base, name) {
  const sep = base.includes("\\") ? "\\" : "/";
  return base.endsWith(sep) ? base + name : base + sep + name;
}
