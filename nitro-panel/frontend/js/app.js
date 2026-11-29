// App shell: navigation with liquid indicator, router, live data loop.
import { api } from "./api.js";
import { h, clear, icon, toast, confirmDialog, stagger } from "./ui.js";

const ROUTES = [
  { group: "Monitor", items: [
    { id: "dashboard", label: "Dashboard", icon: "dashboard", mod: "dashboard" },
    { id: "processes", label: "Processes", icon: "list", mod: "processes" },
    { id: "storage", label: "Storage Analyser", icon: "folder", mod: "storage" },
    { id: "network", label: "Ping & Network", icon: "ping", mod: "network" },
    { id: "history", label: "Performance History", icon: "history", mod: "history" },
    { id: "diagnostics", label: "PC Diagnostics", icon: "report", mod: "diagnostics" },
  ]},
  { group: "Gaming Tuners", items: [
    { id: "fps", label: "FPS Optimiser", icon: "bolt", mod: "fps" },
    { id: "fortnite", label: "Fortnite Optimiser", icon: "fortnite", mod: "fortnite" },
    { id: "nvidia", label: "NVIDIA Graphics", icon: "nvidia", mod: "nvidia" },
    { id: "bubble", label: "Bubble Builds", icon: "droplet", mod: "bubble" },
    { id: "profiles", label: "Gaming Profiles", icon: "layers", mod: "profiles" },
  ]},
  { group: "System", items: [
    { id: "changes", label: "Changes & Restore", icon: "restore", mod: "changes" },
    { id: "settings", label: "Settings & Privacy", icon: "settings", mod: "settings" },
  ]},
];

const state = {
  live: null,
  timeline: [],
  info: null,
  page: null,
  pageId: null,
  listeners: new Set(),
};

export const ctx = {
  api,
  get live() { return state.live; },
  get timeline() { return state.timeline; },
  get info() { return state.info; },
  onLive(fn) { state.listeners.add(fn); return () => state.listeners.delete(fn); },
  setActions(nodes) { clear(document.getElementById("page-actions"), ...(nodes || [])); },
  setSubtitle(text) { document.getElementById("page-sub").textContent = text || ""; },
  go(id) { location.hash = `#/${id}`; },
  refreshInfo,
};

function buildNav() {
  const nav = document.getElementById("nav");
  const indicator = document.getElementById("nav-indicator");
  nav.replaceChildren(indicator);
  for (const g of ROUTES) {
    const grp = h("div", { class: "nav-group" }, h("div", { class: "nav-label" }, g.group));
    for (const it of g.items) {
      const a = h("a", { href: `#/${it.id}`, "data-id": it.id }, icon(it.icon), h("span", {}, it.label));
      if (it.id === "changes") a.appendChild(h("span", { class: "badge", id: "changes-badge", style: { display: "none" } }));
      grp.appendChild(a);
    }
    nav.appendChild(grp);
  }
}

function moveIndicator(id) {
  const nav = document.getElementById("nav");
  const ind = document.getElementById("nav-indicator");
  const a = nav.querySelector(`a[data-id="${id}"]`);
  nav.querySelectorAll("a").forEach((x) => x.classList.toggle("active", x === a));
  if (!a) { ind.style.opacity = "0"; return; }
  const top = a.getBoundingClientRect().top - nav.getBoundingClientRect().top + nav.scrollTop;
  const wasVisible = ind.style.opacity === "1";
  ind.style.height = `${a.offsetHeight}px`;
  ind.style.transform = `translateY(${top}px)`;
  ind.style.opacity = "1";
  if (wasVisible) {
    ind.classList.remove("stretch");
    void ind.offsetWidth; // restart the goo animation
    ind.classList.add("stretch");
  }
}

function findRoute(id) {
  for (const g of ROUTES) for (const it of g.items) if (it.id === id) return it;
  return null;
}

async function navigate() {
  const id = (location.hash.replace(/^#\/?/, "") || "dashboard").split("?")[0];
  const route = findRoute(id) || findRoute("dashboard");
  if (state.pageId === route.id && state.page) return;
  document.body.classList.remove("nav-open");
  moveIndicator(route.id);
  // tear down the previous page
  if (state.page && state.page.unmount) {
    try { state.page.unmount(); } catch (e) { console.error(e); }
  }
  state.listeners.clear();
  state.pageId = route.id;
  document.getElementById("page-title").textContent = route.label;
  ctx.setSubtitle("");
  ctx.setActions([]);
  const content = document.getElementById("content");
  const root = h("div", { class: "page" });
  clear(content, root);
  content.scrollTop = 0;
  try {
    const mod = await import(`./pages/${route.mod}.js`);
    if (state.pageId !== route.id) return; // user navigated away while loading
    state.page = mod.default;
    await state.page.mount(root, ctx);
    stagger(root);
    if (state.live) for (const fn of state.listeners) fn(state.live);
  } catch (e) {
    console.error(e);
    clear(root, h("div", { class: "card" }, h("div", { class: "card-title" }, "Could not load this page"), h("p", { class: "muted" }, e.message || String(e))));
  }
}

async function liveLoop() {
  try {
    const snap = await api.get("/api/live");
    state.live = snap;
    if (snap && snap.ts) {
      const last = state.timeline[state.timeline.length - 1];
      if (!last || last.ts !== snap.ts) {
        const g = primaryGpu(snap.gpus);
        state.timeline.push({
          ts: snap.ts,
          cpu: snap.cpu?.usage ?? null,
          ram: snap.memory?.percent ?? null,
          gpu: g?.util ?? null,
          vram: g && g.vram_used != null && g.vram_total ? (100 * g.vram_used) / g.vram_total : null,
          gpu_temp: g?.temp_c ?? null,
          cpu_temp: snap.cpu?.temp_c ?? null,
          net_up: snap.network?.up_bps ?? null,
          net_down: snap.network?.down_bps ?? null,
          ping: snap.latency?.last_ms ?? null,
          disk_read: snap.disk?.read_bps ?? null,
          disk_write: snap.disk?.write_bps ?? null,
        });
        if (state.timeline.length > 300) state.timeline.splice(0, state.timeline.length - 300);
      }
    }
    for (const fn of state.listeners) {
      try { fn(snap); } catch (e) { console.error(e); }
    }
    document.body.classList.remove("offline");
  } catch (e) {
    if (!document.body.classList.contains("offline")) {
      document.body.classList.add("offline");
      toast("Lost connection to the NITRO PANEL backend. Is the console window still open?", "bad", 6000);
    }
  }
  setTimeout(liveLoop, document.hidden ? 4000 : 1000);
}

export function primaryGpu(gpus) {
  if (!gpus || !gpus.length) return null;
  return [...gpus].sort((a, b) => {
    const k = (g) => [g.vendor === "NVIDIA" ? 1 : 0, g.util != null ? 1 : 0, g.vram_total || 0];
    const ka = k(a), kb = k(b);
    for (let i = 0; i < 3; i++) if (ka[i] !== kb[i]) return kb[i] - ka[i];
    return 0;
  })[0];
}

async function refreshInfo() {
  try {
    state.info = await api.get("/api/info");
    document.getElementById("foot-ver").textContent = `v${state.info.version}`;
    document.getElementById("foot-priv").textContent = state.info.admin ? "Administrator" : "Standard user";
    const badge = document.getElementById("changes-badge");
    if (badge) {
      badge.textContent = state.info.modified_count;
      badge.style.display = state.info.modified_count ? "" : "none";
    }
  } catch (e) { /* offline handled by live loop */ }
}

async function init() {
  buildNav();
  document.getElementById("menu-btn").onclick = () => document.body.classList.toggle("nav-open");
  document.getElementById("quit-btn").onclick = async () => {
    if (await confirmDialog("Quit NITRO PANEL?", "Monitoring and history recording will stop. Any settings you applied stay applied until you restore them.", "Quit")) {
      await api.post("/api/shutdown").catch(() => {});
      document.body.innerHTML = '<div style="display:grid;place-items:center;height:100vh;color:#a1a1aa;font:15px Segoe UI,system-ui">NITRO PANEL has stopped. You can close this window.</div>';
    }
  };
  window.addEventListener("hashchange", navigate);
  window.addEventListener("resize", () => moveIndicator(state.pageId));
  try {
    const tl = await api.get("/api/timeline?seconds=300");
    state.timeline = tl.points || [];
  } catch (e) { /* ignore */ }
  await refreshInfo();
  setInterval(refreshInfo, 15000);
  liveLoop();
  navigate();
}

init();
