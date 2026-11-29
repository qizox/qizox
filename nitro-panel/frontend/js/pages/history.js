import { h, card, btn, toast, confirmDialog, modal, seg, toggle, dateTime, duration, isNum, unavailable, clear, note, icon } from "../ui.js";
import { LineChart, COLORS } from "../charts.js";

const SLOT = [COLORS.s1, COLORS.s2, COLORS.s3, COLORS.s4];
const METRICS = [
  { value: "cpu", label: "CPU %", fmt: (v) => `${v.toFixed(0)}%`, max: 100 },
  { value: "gpu", label: "GPU %", fmt: (v) => `${v.toFixed(0)}%`, max: 100 },
  { value: "ram", label: "RAM %", fmt: (v) => `${v.toFixed(0)}%`, max: 100 },
  { value: "vram", label: "VRAM %", fmt: (v) => `${v.toFixed(0)}%`, max: 100 },
  { value: "gpu_temp", label: "GPU °C", fmt: (v) => `${v.toFixed(0)}°C`, max: null },
  { value: "cpu_temp", label: "CPU °C", fmt: (v) => `${v.toFixed(0)}°C`, max: null },
  { value: "ping", label: "Ping", fmt: (v) => `${v.toFixed(0)} ms`, max: null },
];

let chart = null;

export default {
  async mount(root, ctx) {
    ctx.setSubtitle("CPU, GPU and RAM history saved locally on this PC · compare sessions, e.g. before and after tuning");
    const state = { selected: [], metric: "cpu", series: {}, data: null };

    const recToggle = toggle(true, async (v) => { await ctx.api.post("/api/history/recording", { enabled: v }); toast(v ? "History recording on" : "History recording paused"); });
    ctx.setActions([
      h("label", { class: "row small muted", style: { gap: "8px" } }, recToggle, "Record"),
      btn("New session", () => newSession(), { class: "sm", icon: "play" }),
    ]);

    const sessionsWrap = h("div");
    const chartCard = card("Compare sessions", { icon: "history", sub: "Select up to 4 sessions below · x-axis is time since each session started" });
    const metricSeg = seg(METRICS.map((m) => ({ value: m.value, label: m.label })), state.metric, (v) => { state.metric = v; drawChart(); });
    const legendRow = h("div", { class: "legend", style: { margin: "12px 0 4px" } });
    chartCard.append(metricSeg, legendRow);
    chart = new LineChart(chartCard, { series: [], yMax: 100, size: "tall", yFormat: (v) => v.toFixed(0), xFormat: (m) => `${m.toFixed(m < 10 ? 1 : 0)} min`, smooth: true });
    const statsWrap = h("div", { class: "mt" });
    chartCard.appendChild(statsWrap);

    root.append(chartCard, card("Sessions", { icon: "list", class: "mt", sub: "A new session starts each time NITRO PANEL launches, or when you click New session" }, sessionsWrap),
      note("History is stored only in a local SQLite file in your NITRO PANEL data folder. Retention can be changed in Settings."));
    root.lastChild.classList.add("mt");

    async function newSession() {
      const input = h("input", { class: "input", style: { width: "100%" }, placeholder: "e.g. Fortnite after Competitive profile" });
      modal({ title: "Start a new recording session", body: h("div", { class: "field" }, h("label", {}, "Label"), input), actions: [
        { label: "Cancel", class: "ghost" },
        { label: "Start", class: "primary", onClick: async () => { await ctx.api.post("/api/history/session", { label: input.value }); toast("New session started"); await loadSessions(); } },
      ] });
      setTimeout(() => input.focus(), 50);
    }

    async function loadSessions() {
      const d = await ctx.api.get("/api/history/sessions");
      recToggle.querySelector("input").checked = d.recording;
      state.data = d;
      if (!state.selected.length && d.sessions.length) state.selected = [d.sessions[0].id];
      state.selected = state.selected.filter((id) => d.sessions.some((s) => s.id === id));
      renderSessions();
      await loadSeries();
    }

    function renderSessions() {
      const d = state.data;
      clear(sessionsWrap, h("div", { class: "table-wrap", style: { maxHeight: "420px" } }, h("table", { class: "t" },
        h("thead", {}, h("tr", {}, h("th", {}, ""), h("th", {}, "Session"), h("th", {}, "Started"), h("th", { class: "num" }, "Duration"), h("th", { class: "num" }, "Avg CPU"), h("th", { class: "num" }, "Avg GPU"), h("th", { class: "num" }, "Avg RAM"), h("th", { class: "num" }, "Max GPU °C"), h("th", { class: "num" }, "Avg ping"), h("th", {}))),
        h("tbody", {}, ...d.sessions.map((s) => {
          const idx = state.selected.indexOf(s.id);
          const cb = h("input", { type: "checkbox" });
          cb.checked = idx >= 0;
          cb.onchange = () => {
            if (cb.checked) { if (state.selected.length >= 4) { cb.checked = false; toast("Compare up to 4 sessions at a time", "warn"); return; } state.selected.push(s.id); }
            else state.selected = state.selected.filter((x) => x !== s.id);
            renderSessions();
            loadSeries();
          };
          const f = (v, u) => (isNum(v) ? `${v}${u}` : "—");
          return h("tr", { class: idx >= 0 ? "sel" : "" },
            h("td", {}, h("div", { class: "row", style: { gap: "8px", flexWrap: "nowrap" } }, cb, idx >= 0 ? h("i", { class: "dot", style: { background: SLOT[idx], color: SLOT[idx] } }) : null)),
            h("td", {}, h("b", {}, s.label || `Session ${s.id}`), s.current ? h("span", { class: "pill good", style: { marginLeft: "8px" } }, "Recording now") : null, s.notes ? h("div", { class: "small muted" }, s.notes) : null),
            h("td", { class: "small muted" }, dateTime(s.started)),
            h("td", { class: "num" }, duration((s.ended || s.started) - s.started)),
            h("td", { class: "num" }, f(s.cpu_avg, "%")), h("td", { class: "num" }, f(s.gpu_avg, "%")), h("td", { class: "num" }, f(s.ram_avg, "%")),
            h("td", { class: "num" }, f(s.gpu_temp_max, "°")), h("td", { class: "num" }, f(s.ping_avg, " ms")),
            h("td", { class: "num" }, h("div", { class: "row end", style: { flexWrap: "nowrap", gap: "4px" } },
              btn("", () => rename(s), { class: "sm ghost", icon: "sliders", title: "Rename" }),
              s.current ? null : btn("", async () => {
                if (!(await confirmDialog("Delete this history session?", `“${s.label}” and its ${s.samples} samples will be removed from the local history database.`, "Delete", true))) return;
                await ctx.api.del(`/api/history/sessions/${s.id}`);
                toast("Session deleted");
                loadSessions();
              }, { class: "sm ghost", icon: "trash", title: "Delete session" }))));
        })))));
      if (!d.sessions.length) sessionsWrap.appendChild(h("div", { class: "empty" }, "No history yet."));
    }

    function rename(s) {
      const label = h("input", { class: "input", value: s.label || "", style: { width: "100%" } });
      const notes = h("textarea", { class: "input", rows: 3, style: { width: "100%" } }, s.notes || "");
      modal({ title: "Rename session", body: h("div", { class: "stack" }, h("div", { class: "field" }, h("label", {}, "Label"), label), h("div", { class: "field" }, h("label", {}, "Notes"), notes)),
        actions: [{ label: "Cancel", class: "ghost" }, { label: "Save", class: "primary", onClick: async () => { await ctx.api.patch(`/api/history/sessions/${s.id}`, { label: label.value, notes: notes.value }); loadSessions(); } }] });
    }

    async function loadSeries() {
      for (const id of state.selected) {
        const sess = state.data.sessions.find((s) => s.id === id);
        const cached = state.series[id];
        if (!cached || sess?.current) state.series[id] = await ctx.api.get(`/api/history/series/${id}?points=500`);
      }
      drawChart();
    }

    function drawChart() {
      const m = METRICS.find((x) => x.value === state.metric);
      const sel = state.selected.map((id, i) => ({ id, i, data: state.series[id], meta: state.data.sessions.find((s) => s.id === id) })).filter((x) => x.data);
      const maxDur = Math.max(1, ...sel.map((x) => (x.data.ts.length ? x.data.ts[x.data.ts.length - 1] - x.data.ts[0] : 0)));
      const N = 240;
      const xs = Array.from({ length: N }, (_, k) => (k / (N - 1)) * maxDur / 60);
      const data = {};
      const series = sel.map((x) => {
        const key = `s${x.id}`;
        const ts = x.data.ts, vals = x.data[state.metric];
        const t0 = ts[0];
        const out = new Array(N).fill(null);
        let j = 0;
        for (let k = 0; k < N; k++) {
          const t = t0 + xs[k] * 60;
          if (!ts.length || t > ts[ts.length - 1] + 5) break;
          while (j < ts.length - 1 && ts[j + 1] <= t) j++;
          out[k] = vals[j];
        }
        data[key] = out;
        return { key, label: x.meta?.label || `Session ${x.id}`, color: SLOT[x.i], format: m.fmt };
      });
      chart.opts.series = series;
      chart.opts.yMax = m.max;
      chart.opts.yFormat = (v) => m.fmt(v);
      chart.opts.tipTitle = (mins) => `${mins.toFixed(1)} min into session`;
      chart.setData(xs, data);
      legendRow.replaceChildren(...series.map((s) => h("span", {}, h("i", { style: { background: s.color } }), s.label)));
      // stats table
      clear(statsWrap, sel.length ? h("div", { class: "table-wrap" }, h("table", { class: "t" },
        h("thead", {}, h("tr", {}, h("th", {}, "Session"), h("th", { class: "num" }, "Average"), h("th", { class: "num" }, "95th percentile"), h("th", { class: "num" }, "Min"), h("th", { class: "num" }, "Max"), h("th", { class: "num" }, "Duration"))),
        h("tbody", {}, ...sel.map((x) => {
          const st = x.data.stats?.[state.metric];
          return h("tr", {}, h("td", {}, h("span", { class: "row", style: { gap: "8px" } }, h("i", { class: "dot", style: { background: SLOT[x.i], color: SLOT[x.i] } }), x.meta?.label)),
            ...(st ? [st.avg, st.p95, st.min, st.max].map((v) => h("td", { class: "num" }, m.fmt(v))) : [h("td", { class: "num", colspan: 4 }, unavailable("No readings for this metric"))]),
            h("td", { class: "num muted" }, duration(x.data.duration_s)));
        })))) : h("div", { class: "empty" }, "Select a session to plot it."));
    }

    await loadSessions();
  },
  unmount() { if (chart) chart.destroy(); chart = null; },
};
