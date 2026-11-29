// DOM helpers, formatting, icons, toasts and modals.

export function h(tag, attrs = {}, ...children) {
  const el = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs || {})) {
    if (v === null || v === undefined || v === false) continue;
    if (k === "class") el.className = v;
    else if (k === "style" && typeof v === "object") Object.assign(el.style, v);
    else if (k.startsWith("on") && typeof v === "function") el.addEventListener(k.slice(2).toLowerCase(), v);
    else if (k === "html") el.innerHTML = v;
    else if (v === true) el.setAttribute(k, "");
    else el.setAttribute(k, v);
  }
  append(el, children);
  return el;
}

function append(el, children) {
  for (const c of children.flat(Infinity)) {
    if (c === null || c === undefined || c === false) continue;
    el.appendChild(c instanceof Node ? c : document.createTextNode(String(c)));
  }
}

export function clear(el, ...children) {
  el.replaceChildren();
  append(el, children);
  return el;
}

export function esc(s) {
  return String(s ?? "").replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));
}

// ---------- formatting ----------
export const NA = "Unavailable";
export function isNum(v) { return typeof v === "number" && isFinite(v); }

export function bytes(n, digits = 1) {
  if (!isNum(n)) return NA;
  const u = ["B", "KB", "MB", "GB", "TB", "PB"];
  let i = 0;
  let v = Math.abs(n);
  while (v >= 1024 && i < u.length - 1) { v /= 1024; i++; }
  return `${(n < 0 ? -v : v).toFixed(i === 0 ? 0 : v >= 100 ? 0 : digits)} ${u[i]}`;
}

export function rate(bps) {
  if (!isNum(bps)) return NA;
  const bits = bps * 8;
  if (bits >= 1e9) return `${(bits / 1e9).toFixed(2)} Gbps`;
  if (bits >= 1e6) return `${(bits / 1e6).toFixed(bits >= 1e8 ? 0 : 1)} Mbps`;
  if (bits >= 1e3) return `${(bits / 1e3).toFixed(0)} Kbps`;
  return `${bits.toFixed(0)} bps`;
}

export function pct(v, d = 0) { return isNum(v) ? `${v.toFixed(d)}%` : NA; }
export function num(v, d = 0, unit = "") { return isNum(v) ? `${v.toFixed(d)}${unit}` : NA; }
export function temp(v) { return isNum(v) ? `${v.toFixed(0)}°C` : NA; }

export function duration(s) {
  if (!isNum(s)) return NA;
  s = Math.max(0, Math.floor(s));
  const d = Math.floor(s / 86400), hh = Math.floor((s % 86400) / 3600), m = Math.floor((s % 3600) / 60), sec = s % 60;
  if (d) return `${d}d ${hh}h ${m}m`;
  if (hh) return `${hh}h ${m}m`;
  if (m) return `${m}m ${sec}s`;
  return `${sec}s`;
}

export function dateTime(ts) {
  if (!isNum(ts)) return NA;
  return new Date(ts * 1000).toLocaleString([], { year: "numeric", month: "short", day: "numeric", hour: "2-digit", minute: "2-digit" });
}
export function timeOnly(ts) {
  return new Date(ts * 1000).toLocaleTimeString([], { hour: "2-digit", minute: "2-digit", second: "2-digit" });
}

export function unavailable(text = NA, title) {
  return h("span", { class: "unavail", title: title || "This reading is not exposed on this PC" }, text);
}

// value-or-unavailable node
export function val(v, fmt = (x) => x) {
  return v === null || v === undefined || (typeof v === "number" && !isFinite(v)) ? unavailable() : fmt(v);
}

// ---------- icons (simple 24px stroke icons) ----------
const P = {
  dashboard: "M3 13h8V3H3zM13 21h8V11h-8zM3 21h8v-6H3zM13 3v6h8V3z",
  cpu: "M9 3v2M15 3v2M9 19v2M15 19v2M3 9h2M3 15h2M19 9h2M19 15h2M7 5h10a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2zM9 9h6v6H9z",
  gpu: "M2 7h18a2 2 0 0 1 2 2v7a2 2 0 0 1-2 2H2zM2 18v3M7 18v2M12 18v2M8 12.5a2.5 2.5 0 1 0 5 0 2.5 2.5 0 1 0-5 0M16 11h3M16 14h3",
  ram: "M3 7h18v9H3zM7 16v3M11 16v3M15 16v3M7 10v3M11 10v3M15 10v3M19 10v3",
  disk: "M4 5h16v14H4zM4 15h16M8 18h.01M7 9h10",
  network: "M12 3v18M3 12h18M5.6 5.6c3.5 3.5 9.3 3.5 12.8 0M5.6 18.4c3.5-3.5 9.3-3.5 12.8 0",
  wifi: "M2 9a15 15 0 0 1 20 0M5 12.5a10 10 0 0 1 14 0M8.5 16a5 5 0 0 1 7 0M12 19.5h.01",
  ping: "M3 12h4l3-8 4 16 3-8h4",
  clock: "M12 7v5l3 2M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18z",
  list: "M8 6h13M8 12h13M8 18h13M3 6h.01M3 12h.01M3 18h.01",
  folder: "M3 6a2 2 0 0 1 2-2h4l2 2h8a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z",
  history: "M3 12a9 9 0 1 0 3-6.7L3 8M3 3v5h5M12 7v5l4 2",
  report: "M14 3H6a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V9zM14 3v6h6M8 13h8M8 17h5",
  bolt: "M13 2 4 14h7l-1 8 9-12h-7z",
  target: "M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18zM12 16a4 4 0 1 0 0-8 4 4 0 0 0 0 8zM12 12h.01",
  sliders: "M4 21v-7M4 10V3M12 21v-9M12 8V3M20 21v-5M20 12V3M1 14h6M9 8h6M17 16h6",
  droplet: "M12 3s6 6.5 6 11a6 6 0 0 1-12 0c0-4.5 6-11 6-11z",
  layers: "M12 3 2 8l10 5 10-5zM2 16l10 5 10-5M2 12l10 5 10-5",
  restore: "M3 12a9 9 0 1 0 2.6-6.4L3 8M3 3v5h5",
  settings: "M12 15a3 3 0 1 0 0-6 3 3 0 0 0 0 6zM19.4 15a1.7 1.7 0 0 0 .3 1.8l.1.1a2 2 0 1 1-2.8 2.8l-.1-.1a1.7 1.7 0 0 0-1.8-.3 1.7 1.7 0 0 0-1 1.5V21a2 2 0 0 1-4 0v-.1a1.7 1.7 0 0 0-1.1-1.5 1.7 1.7 0 0 0-1.8.3l-.1.1a2 2 0 1 1-2.8-2.8l.1-.1a1.7 1.7 0 0 0 .3-1.8 1.7 1.7 0 0 0-1.5-1H3a2 2 0 0 1 0-4h.1a1.7 1.7 0 0 0 1.5-1.1 1.7 1.7 0 0 0-.3-1.8l-.1-.1a2 2 0 1 1 2.8-2.8l.1.1a1.7 1.7 0 0 0 1.8.3H9a1.7 1.7 0 0 0 1-1.5V3a2 2 0 0 1 4 0v.1a1.7 1.7 0 0 0 1 1.5 1.7 1.7 0 0 0 1.8-.3l.1-.1a2 2 0 1 1 2.8 2.8l-.1.1a1.7 1.7 0 0 0-.3 1.8V9a1.7 1.7 0 0 0 1.5 1H21a2 2 0 0 1 0 4h-.1a1.7 1.7 0 0 0-1.5 1z",
  check: "M5 12l5 5L20 7",
  alert: "M12 9v4M12 17h.01M10.3 3.9 1.8 18a2 2 0 0 0 1.7 3h17a2 2 0 0 0 1.7-3L13.7 3.9a2 2 0 0 0-3.4 0z",
  x: "M18 6 6 18M6 6l12 12",
  info: "M12 16v-4M12 8h.01M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18z",
  download: "M12 3v12M7 10l5 5 5-5M5 21h14",
  refresh: "M21 12a9 9 0 1 1-2.6-6.4L21 8M21 3v5h-5",
  play: "M6 4l14 8-14 8z",
  stop: "M6 6h12v12H6z",
  external: "M14 3h7v7M10 14 21 3M19 14v5a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2h5",
  trash: "M3 6h18M8 6V4h8v2M6 6l1 15h10l1-15",
  save: "M5 3h11l5 5v13H3V3zM7 3v6h8M7 21v-7h10v7",
  search: "M11 19a8 8 0 1 0 0-16 8 8 0 0 0 0 16zM21 21l-4.3-4.3",
  power: "M12 2v10M18.4 6.6a9 9 0 1 1-12.8 0",
  shield: "M12 3l8 3v6c0 5-3.5 8-8 9-4.5-1-8-4-8-9V6z",
  fortnite: "M7 3h10l-1 4h-5l-.5 3H15l-1 4h-4.5L8 21H4z",
  nvidia: "M9 8.5V6c4.5-.3 8.5 2.5 11 6-2.5 3.5-6.5 6.3-11 6v-2.5c3 .3 5.5-1.3 7-3.5-1.5-2.2-4-3.8-7-3.5zM9 8.5c-2.5.3-4 2-5 3.5 1 1.5 2.5 3 5 3.5M9 11v4",
  battery: "M3 8h15v8H3zM21 11v2",
  temp: "M14 14.8V4a2 2 0 0 0-4 0v10.8a4 4 0 1 0 4 0z",
  eye: "M2 12s3.5-7 10-7 10 7 10 7-3.5 7-10 7S2 12 2 12zM12 15a3 3 0 1 0 0-6 3 3 0 0 0 0 6z",
};

export function icon(name, cls = "") {
  const svg = document.createElementNS("http://www.w3.org/2000/svg", "svg");
  svg.setAttribute("viewBox", "0 0 24 24");
  svg.setAttribute("fill", "none");
  svg.setAttribute("stroke", "currentColor");
  svg.setAttribute("stroke-width", "1.8");
  svg.setAttribute("stroke-linecap", "round");
  svg.setAttribute("stroke-linejoin", "round");
  if (cls) svg.setAttribute("class", cls);
  const path = document.createElementNS("http://www.w3.org/2000/svg", "path");
  path.setAttribute("d", P[name] || P.info);
  svg.appendChild(path);
  return svg;
}

// ---------- components ----------
export function card(title, opts = {}, ...body) {
  const head = title
    ? h("div", { class: "card-head" },
        h("div", {}, h("div", { class: "card-title" }, opts.icon ? icon(opts.icon) : null, title), opts.sub ? h("div", { class: "card-sub" }, opts.sub) : null),
        opts.right || null)
    : null;
  return h("section", { class: `card ${opts.class || ""}`, id: opts.id }, head, ...body);
}

export function btn(label, onClick, opts = {}) {
  const b = h("button", { class: `btn ${opts.class || ""}`, title: opts.title, type: "button", disabled: opts.disabled }, opts.icon ? icon(opts.icon) : null, label);
  if (onClick) {
    b.addEventListener("click", async (e) => {
      if (b.classList.contains("loading")) return;
      const r = onClick(e, b);
      if (r && typeof r.then === "function") {
        b.classList.add("loading");
        try { await r; } catch (err) { toast(err.message || String(err), "bad"); } finally { b.classList.remove("loading"); }
      }
    });
  }
  return b;
}

export function pill(text, level = "", iconName) {
  return h("span", { class: `pill ${level}` }, iconName ? icon(iconName) : null, text);
}

const LEVEL_ICON = { ok: "check", good: "check", info: "info", warn: "alert", bad: "alert", serious: "alert" };
export function levelPill(level, text) {
  const map = { ok: "good", good: "good", info: "info", warn: "warn", bad: "bad", serious: "serious" };
  return pill(text, map[level] || "", LEVEL_ICON[level]);
}

export function finding(f) {
  return h("div", { class: `finding ${f.level}` },
    h("div", { class: "ic" }, icon(LEVEL_ICON[f.level] || "info")),
    h("div", {}, h("h4", {}, f.title), h("p", {}, f.detail), f.fix ? h("div", { class: "fix" }, "→ ", f.fix) : null));
}

export function statusPill(status) {
  const m = { applied: ["Applied", "good"], restored: ["Restored", "good"], unchanged: ["No change needed", ""], unsupported: ["Not supported", "warn"], failed: ["Failed", "bad"], skipped: ["Skipped", "warn"], unverified: ["Unverified", "warn"], backup: ["Backup", "info"] };
  const [t, l] = m[status] || [status, ""];
  return pill(t, l, l === "good" ? "check" : l ? "alert" : null);
}

export function kv(pairs) {
  const dl = h("dl", { class: "kv" });
  for (const [k, v] of pairs) {
    if (v === undefined) continue;
    dl.append(h("dt", {}, k), h("dd", {}, v === null || v === "" ? unavailable() : v));
  }
  return dl;
}

export function seg(options, value, onChange) {
  const wrap = h("div", { class: "seg", role: "tablist" });
  const thumb = h("div", { class: "thumb" });
  const buttons = options.map((o) => {
    const b = h("button", { type: "button", role: "tab" }, o.label);
    b.onclick = () => { select(o.value); onChange(o.value); };
    b._v = o.value;
    return b;
  });
  wrap.append(thumb, ...buttons);
  function select(v) {
    buttons.forEach((b) => b.classList.toggle("on", b._v === v));
    moveThumb(wrap, thumb, buttons.find((b) => b._v === v));
  }
  requestAnimationFrame(() => select(value));
  return wrap;
}

// Positions a sliding glass thumb under the active button (segmented controls & tabs)
function moveThumb(wrap, thumb, target) {
  if (!target) { thumb.style.opacity = "0"; return; }
  const place = () => {
    thumb.style.opacity = "1";
    thumb.style.width = `${target.offsetWidth}px`;
    thumb.style.transform = `translate(${target.offsetLeft}px, ${target.offsetTop - 4}px)`;
  };
  place();
  if (!wrap._ro && "ResizeObserver" in window) {
    wrap._ro = new ResizeObserver(() => { const on = wrap.querySelector("button.on"); if (on) { thumb.style.width = `${on.offsetWidth}px`; thumb.style.transform = `translate(${on.offsetLeft}px, ${on.offsetTop - 4}px)`; } });
    wrap._ro.observe(wrap);
  }
}

export function toggle(checked, onChange, title) {
  const input = h("input", { type: "checkbox" });
  input.checked = !!checked;
  input.addEventListener("change", () => onChange(input.checked, input));
  return h("label", { class: "toggle", title }, input, h("span"));
}

export function tabs(items, active, onChange) {
  const wrap = h("div", { class: "tabs", role: "tablist" });
  const thumb = h("div", { class: "thumb" });
  const buttons = items.map((it) => {
    const b = h("button", { type: "button", role: "tab" }, it.label);
    b._v = it.id;
    b.onclick = () => { select(it.id); onChange(it.id); };
    return b;
  });
  wrap.append(thumb, ...buttons);
  function select(v) {
    buttons.forEach((b) => b.classList.toggle("on", b._v === v));
    moveThumb(wrap, thumb, buttons.find((b) => b._v === v));
  }
  requestAnimationFrame(() => select(active));
  return wrap;
}

export function barFill(p, color) {
  const fill = h("div", { class: "bar-fill", style: { width: `${Math.max(0, Math.min(100, p || 0))}%`, background: color || "var(--text-2)" } });
  return h("div", { class: "bar-track" }, fill);
}

export function skeleton(height = 120) {
  return h("div", { class: "skeleton", style: { height: `${height}px` } });
}

export function note(content, cls = "") {
  return h("div", { class: `note ${cls}` }, icon(cls === "warn" ? "alert" : "info"), h("div", {}, content));
}

export function rangeStyle(input) {
  const upd = () => {
    const min = +input.min || 0, max = +input.max || 100;
    input.style.setProperty("--p", `${((+input.value - min) / (max - min)) * 100}%`);
  };
  input.addEventListener("input", upd);
  upd();
  return input;
}

// ---------- toast / modal ----------
export function toast(msg, level = "good", ms = 4200) {
  const t = h("div", { class: `toast ${level}`, role: "status" }, icon(level === "good" ? "check" : level === "bad" ? "alert" : "info"), h("div", {}, msg));
  document.getElementById("toasts").appendChild(t);
  setTimeout(() => { t.classList.add("out"); setTimeout(() => t.remove(), 420); }, ms);
}

export function modal({ title, body, actions = [], wide = false, onClose }) {
  const bg = h("div", { class: "modal-bg" });
  let closed = false;
  const close = () => {
    if (closed) return;
    closed = true;
    document.removeEventListener("keydown", onKey);
    bg.classList.add("out");
    setTimeout(() => bg.remove(), 260);
    onClose && onClose();
  };
  const onKey = (e) => { if (e.key === "Escape") close(); };
  document.addEventListener("keydown", onKey);
  const foot = h("div", { class: "foot" });
  for (const a of actions) {
    foot.appendChild(btn(a.label, async (e, b) => {
      const r = a.onClick ? await a.onClick(e, b) : undefined;
      if (r !== false) close();
    }, { class: a.class }));
  }
  const m = h("div", { class: `modal ${wide ? "wide" : ""}`, role: "dialog", "aria-modal": "true" }, h("h3", {}, title), h("div", { class: "body" }, body), foot);
  bg.appendChild(m);
  bg.addEventListener("mousedown", (e) => { if (e.target === bg) close(); });
  document.body.appendChild(bg);
  return { close, el: m };
}

export function confirmDialog(title, body, confirmLabel = "Confirm", danger = false) {
  return new Promise((resolve) => {
    let done = false;
    modal({
      title, body,
      actions: [
        { label: "Cancel", class: "ghost", onClick: () => { done = true; resolve(false); } },
        { label: confirmLabel, class: danger ? "danger" : "primary", onClick: () => { done = true; resolve(true); } },
      ],
      onClose: () => { if (!done) resolve(false); },
    });
  });
}

export function downloadText(filename, text) {
  const blob = new Blob([text], { type: "text/plain;charset=utf-8" });
  const a = h("a", { href: URL.createObjectURL(blob), download: filename });
  document.body.appendChild(a);
  a.click();
  setTimeout(() => { URL.revokeObjectURL(a.href); a.remove(); }, 500);
}

export function resultsList(results) {
  return h("div", {}, ...(results || []).map((r) => h("div", { class: "change" },
    h("div", {}, h("div", { class: "nm" }, r.name || r.id), r.detail ? h("div", { class: "why" }, r.detail) : null,
      r.before !== undefined && r.after !== undefined ? h("div", { class: "why" }, `${r.before ?? "—"} → ${r.after ?? "—"}`) : null),
    h("div", {}, statusPill(r.status)))));
}

// ---------- motion helpers ----------
const REDUCED = window.matchMedia && window.matchMedia("(prefers-reduced-motion: reduce)").matches;

/** Smoothly tween a number shown in `el` (keeps the last value on the element). */
export function tweenNumber(el, to, fmt = (v) => v.toFixed(0), ms = 650) {
  if (!isNum(to)) { el.textContent = NA; el._v = undefined; return; }
  const from = isNum(el._v) ? el._v : to;
  el._v = to;
  if (REDUCED || from === to) { el.textContent = fmt(to); return; }
  const start = performance.now();
  cancelAnimationFrame(el._raf);
  const step = (now) => {
    const t = Math.min(1, (now - start) / ms);
    const e = 1 - Math.pow(1 - t, 3);
    el.textContent = fmt(from + (to - from) * e);
    if (t < 1) el._raf = requestAnimationFrame(step);
  };
  el._raf = requestAnimationFrame(step);
}

/** Stagger entrance animations for cards inside a container. */
export function stagger(root) {
  root.querySelectorAll(".card, .reveal").forEach((c, i) => c.style.setProperty("--i", Math.min(i, 14)));
}

// Pointer-tracked specular highlight on glass surfaces + ripple on buttons (event delegation)
const GLASS_SEL = ".card, .glass, .btn";
document.addEventListener("pointermove", (e) => {
  const el = e.target.closest && e.target.closest(GLASS_SEL);
  if (!el) return;
  const r = el.getBoundingClientRect();
  el.style.setProperty("--mx", `${e.clientX - r.left}px`);
  el.style.setProperty("--my", `${e.clientY - r.top}px`);
}, { passive: true });
document.addEventListener("pointerdown", (e) => {
  const b = e.target.closest && e.target.closest(".btn");
  if (!b || b.disabled || REDUCED) return;
  const r = b.getBoundingClientRect();
  const size = Math.max(r.width, r.height);
  const rip = document.createElement("span");
  rip.className = "ripple";
  rip.style.cssText = `width:${size}px;height:${size}px;left:${e.clientX - r.left - size / 2}px;top:${e.clientY - r.top - size / 2}px`;
  b.appendChild(rip);
  setTimeout(() => rip.remove(), 720);
}, { passive: true });
