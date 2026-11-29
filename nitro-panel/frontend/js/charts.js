// Lightweight canvas charts: line/area with crosshair tooltip, sparkline, ring gauge, squarified treemap.
import { h, esc } from "./ui.js";

const css = (name) => getComputedStyle(document.documentElement).getPropertyValue(name).trim();
export const COLORS = { s1: "#338ced", s2: "#e76624", s3: "#00a888", s4: "#d28e05" };

function hexA(hex, a) {
  const m = hex.replace("#", "");
  const n = parseInt(m.length === 3 ? m.split("").map((c) => c + c).join("") : m, 16);
  return `rgba(${(n >> 16) & 255},${(n >> 8) & 255},${n & 255},${a})`;
}

function niceMax(v) {
  if (!(v > 0)) return 1;
  const p = Math.pow(10, Math.floor(Math.log10(v)));
  const f = v / p;
  return (f <= 1 ? 1 : f <= 2 ? 2 : f <= 2.5 ? 2.5 : f <= 5 ? 5 : 10) * p;
}

export class LineChart {
  /**
   * opts: { series: [{key, label, color, fill?, dash?}], yMax?: number|null, yMin?: number,
   *         yFormat?: fn, xFormat?: fn, tipTitle?: fn, smooth?: bool }
   */
  constructor(container, opts) {
    this.opts = { yMin: 0, smooth: true, yFormat: (v) => v.toFixed(0), xFormat: (x) => x, ...opts };
    this.el = h("div", { class: `chart ${opts.size || ""}` });
    this.canvas = h("canvas");
    this.tip = h("div", { class: "chart-tip" });
    this.el.append(this.canvas, this.tip);
    container.appendChild(this.el);
    this.xs = [];
    this.data = {};
    this.hover = null;
    this.ctx = this.canvas.getContext("2d");
    this.ro = new ResizeObserver(() => this.draw());
    this.ro.observe(this.el);
    this.el.addEventListener("pointermove", (e) => this._move(e));
    this.el.addEventListener("pointerleave", () => { this.hover = null; this.tip.style.opacity = "0"; this.draw(); });
  }

  setData(xs, data) {
    this.xs = xs;
    this.data = data;
    this.draw();
  }

  destroy() { this.ro.disconnect(); }

  _geom() {
    const w = this.el.clientWidth, hgt = this.el.clientHeight;
    return { w, h: hgt, l: 44, r: 10, t: 10, b: 24 };
  }

  _range() {
    let max = -Infinity, min = Infinity;
    for (const s of this.opts.series) {
      for (const v of this.data[s.key] || []) {
        if (v === null || v === undefined || !isFinite(v)) continue;
        if (v > max) max = v;
        if (v < min) min = v;
      }
    }
    const yMin = this.opts.yMin ?? Math.min(0, min);
    const yMax = this.opts.yMax ?? niceMax(max === -Infinity ? 1 : max * 1.1);
    return { yMin, yMax };
  }

  draw() {
    const { w, h: H, l, r, t, b } = this._geom();
    if (!w || !H) return;
    const dpr = window.devicePixelRatio || 1;
    if (this.canvas.width !== Math.round(w * dpr) || this.canvas.height !== Math.round(H * dpr)) {
      this.canvas.width = Math.round(w * dpr);
      this.canvas.height = Math.round(H * dpr);
    }
    const ctx = this.ctx;
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, w, H);
    const pw = w - l - r, ph = H - t - b;
    const { yMin, yMax } = this._range();
    this._scale = { l, t, pw, ph, yMin, yMax };
    const n = this.xs.length;
    const X = (i) => l + (n <= 1 ? pw : (i / (n - 1)) * pw);
    const Y = (v) => t + ph - ((v - yMin) / (yMax - yMin || 1)) * ph;

    // grid + y labels (recessive)
    ctx.font = "11px 'Segoe UI', system-ui, sans-serif";
    ctx.textBaseline = "middle";
    ctx.textAlign = "right";
    const ticks = 4;
    for (let i = 0; i <= ticks; i++) {
      const v = yMin + ((yMax - yMin) * i) / ticks;
      const y = Math.round(Y(v)) + 0.5;
      ctx.strokeStyle = i === 0 ? "rgba(255,255,255,0.12)" : "rgba(255,255,255,0.055)";
      ctx.lineWidth = 1;
      ctx.beginPath(); ctx.moveTo(l, y); ctx.lineTo(w - r, y); ctx.stroke();
      ctx.fillStyle = "#767682";
      ctx.fillText(this.opts.yFormat(v), l - 8, y);
    }
    // x labels (first / middle / last)
    if (n > 1) {
      ctx.textBaseline = "top";
      const idx = [0, Math.floor((n - 1) / 2), n - 1];
      idx.forEach((i, k) => {
        ctx.textAlign = k === 0 ? "left" : k === 2 ? "right" : "center";
        ctx.fillStyle = "#767682";
        ctx.fillText(this.opts.xFormat(this.xs[i]), X(i), H - b + 7);
      });
    }

    // series
    for (const s of this.opts.series) {
      const vals = this.data[s.key] || [];
      const segs = [];
      let cur = [];
      vals.forEach((v, i) => {
        if (v === null || v === undefined || !isFinite(v)) { if (cur.length) segs.push(cur); cur = []; }
        else cur.push([X(i), Y(Math.min(Math.max(v, yMin), yMax))]);
      });
      if (cur.length) segs.push(cur);
      for (const pts of segs) {
        const path = new Path2D();
        path.moveTo(pts[0][0], pts[0][1]);
        for (let i = 1; i < pts.length; i++) {
          if (this.opts.smooth) {
            const [x0, y0] = pts[i - 1], [x1, y1] = pts[i];
            const cx = (x0 + x1) / 2;
            path.bezierCurveTo(cx, y0, cx, y1, x1, y1);
          } else path.lineTo(pts[i][0], pts[i][1]);
        }
        if (s.fill && pts.length > 1) {
          const area = new Path2D(path);
          area.lineTo(pts[pts.length - 1][0], t + ph);
          area.lineTo(pts[0][0], t + ph);
          area.closePath();
          const g = ctx.createLinearGradient(0, t, 0, t + ph);
          g.addColorStop(0, hexA(s.color, 0.26));
          g.addColorStop(1, hexA(s.color, 0));
          ctx.fillStyle = g;
          ctx.fill(area);
        }
        ctx.save();
        ctx.strokeStyle = s.color;
        ctx.lineWidth = 2;
        ctx.lineJoin = "round";
        ctx.lineCap = "round";
        ctx.shadowColor = hexA(s.color, 0.55);
        ctx.shadowBlur = 8;
        if (s.dash) ctx.setLineDash(s.dash);
        ctx.stroke(path);
        ctx.restore();
        if (pts.length === 1) { ctx.fillStyle = s.color; ctx.beginPath(); ctx.arc(pts[0][0], pts[0][1], 3, 0, 7); ctx.fill(); }
      }
    }

    // crosshair
    if (this.hover !== null && n) {
      const i = this.hover;
      const x = Math.round(X(i)) + 0.5;
      ctx.strokeStyle = "rgba(255,255,255,0.25)";
      ctx.lineWidth = 1;
      ctx.beginPath(); ctx.moveTo(x, t); ctx.lineTo(x, t + ph); ctx.stroke();
      for (const s of this.opts.series) {
        const v = (this.data[s.key] || [])[i];
        if (v === null || v === undefined || !isFinite(v)) continue;
        const y = Y(Math.min(Math.max(v, yMin), yMax));
        ctx.fillStyle = "#0b0b0e"; ctx.beginPath(); ctx.arc(x, y, 6, 0, 7); ctx.fill();
        ctx.fillStyle = s.color; ctx.beginPath(); ctx.arc(x, y, 4, 0, 7); ctx.fill();
      }
    }
  }

  _move(e) {
    const n = this.xs.length;
    if (!n || !this._scale) return;
    const rect = this.el.getBoundingClientRect();
    const px = e.clientX - rect.left;
    const { l, pw } = this._scale;
    const i = Math.max(0, Math.min(n - 1, Math.round(((px - l) / pw) * (n - 1))));
    this.hover = i;
    this.draw();
    const title = this.opts.tipTitle ? this.opts.tipTitle(this.xs[i]) : this.opts.xFormat(this.xs[i]);
    const rows = this.opts.series.map((s) => {
      const v = (this.data[s.key] || [])[i];
      const txt = v === null || v === undefined || !isFinite(v) ? "Unavailable" : (s.format || this.opts.yFormat)(v);
      return `<div class="r"><span><i class="dot" style="background:${s.color};color:${s.color}"></i>${esc(s.label)}</span><b>${esc(txt)}</b></div>`;
    }).join("");
    this.tip.innerHTML = `<div class="t">${esc(title)}</div>${rows}`;
    const tw = this.tip.offsetWidth;
    let left = px + 14;
    if (left + tw > rect.width) left = px - tw - 14;
    this.tip.style.left = `${Math.max(0, left)}px`;
    this.tip.style.top = `8px`;
    this.tip.style.opacity = "1";
  }
}

export class Sparkline {
  constructor(container, color, max = null) {
    this.color = color;
    this.max = max;
    this.el = h("div", { class: "spark" });
    this.canvas = h("canvas");
    this.el.appendChild(this.canvas);
    container.appendChild(this.el);
    this.vals = [];
    this.ro = new ResizeObserver(() => this.draw());
    this.ro.observe(this.el);
  }
  set(vals) { this.vals = vals; this.draw(); }
  draw() {
    const w = this.el.clientWidth, H = this.el.clientHeight;
    if (!w || !H) return;
    const dpr = window.devicePixelRatio || 1;
    this.canvas.width = Math.round(w * dpr);
    this.canvas.height = Math.round(H * dpr);
    const ctx = this.canvas.getContext("2d");
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    const vals = this.vals;
    const finite = vals.filter((v) => v !== null && isFinite(v));
    if (finite.length < 2) return;
    const max = this.max ?? niceMax(Math.max(...finite) * 1.15);
    const n = vals.length;
    const X = (i) => (i / (n - 1)) * w;
    const Y = (v) => H - 2 - (Math.min(v, max) / (max || 1)) * (H - 4);
    const path = new Path2D();
    let started = false, firstX = 0, lastX = 0;
    vals.forEach((v, i) => {
      if (v === null || !isFinite(v)) return;
      if (!started) { path.moveTo(X(i), Y(v)); started = true; firstX = X(i); }
      else path.lineTo(X(i), Y(v));
      lastX = X(i);
    });
    const area = new Path2D(path);
    area.lineTo(lastX, H); area.lineTo(firstX, H); area.closePath();
    const g = ctx.createLinearGradient(0, 0, 0, H);
    g.addColorStop(0, hexA(this.color, 0.3));
    g.addColorStop(1, hexA(this.color, 0));
    ctx.fillStyle = g;
    ctx.fill(area);
    ctx.strokeStyle = this.color;
    ctx.lineWidth = 2;
    ctx.lineJoin = "round";
    ctx.shadowColor = hexA(this.color, 0.6);
    ctx.shadowBlur = 6;
    ctx.stroke(path);
  }
}

export function ring(color, size = 78) {
  const R = 32, C = 2 * Math.PI * R;
  const wrap = h("div", { class: "ring", style: { width: `${size}px`, height: `${size}px` } });
  wrap.innerHTML = `<svg viewBox="0 0 76 76"><circle class="track" cx="38" cy="38" r="${R}" fill="none" stroke-width="6"/>
    <circle class="bar" cx="38" cy="38" r="${R}" fill="none" stroke="${color}" stroke-width="6" stroke-dasharray="${C}" stroke-dashoffset="${C}" style="--glow:${hexA(color, 0.7)}"/></svg>
    <div class="label">—</div>`;
  const bar = wrap.querySelector(".bar");
  const label = wrap.querySelector(".label");
  wrap.set = (p, text) => {
    const v = p === null || p === undefined || !isFinite(p) ? 0 : Math.max(0, Math.min(100, p));
    bar.style.strokeDashoffset = `${C * (1 - v / 100)}`;
    label.textContent = text ?? (p === null || p === undefined ? "N/A" : `${Math.round(v)}%`);
  };
  return wrap;
}

/** Squarified treemap layout. items: [{size, ...}] -> [{x,y,w,h,item}] */
export function squarify(items, x, y, w, hgt) {
  const total = items.reduce((a, b) => a + b.size, 0);
  if (!total || !w || !hgt) return [];
  const scaled = items.filter((i) => i.size > 0).map((i) => ({ item: i, area: (i.size / total) * w * hgt }));
  const out = [];
  let rect = { x, y, w, h: hgt };
  let row = [];
  const worst = (r, side) => {
    const s = r.reduce((a, b) => a + b.area, 0);
    const mx = Math.max(...r.map((e) => e.area)), mn = Math.min(...r.map((e) => e.area));
    return Math.max((side * side * mx) / (s * s), (s * s) / (side * side * mn));
  };
  const layoutRow = (r) => {
    const s = r.reduce((a, b) => a + b.area, 0);
    const horizontal = rect.w >= rect.h;
    if (horizontal) {
      const cw = s / rect.h;
      let cy = rect.y;
      for (const e of r) { const ch = e.area / cw; out.push({ x: rect.x, y: cy, w: cw, h: ch, item: e.item }); cy += ch; }
      rect = { x: rect.x + cw, y: rect.y, w: rect.w - cw, h: rect.h };
    } else {
      const ch = s / rect.w;
      let cx = rect.x;
      for (const e of r) { const cw = e.area / ch; out.push({ x: cx, y: rect.y, w: cw, h: ch, item: e.item }); cx += cw; }
      rect = { x: rect.x, y: rect.y + ch, w: rect.w, h: rect.h - ch };
    }
  };
  for (const e of scaled) {
    const side = Math.min(rect.w, rect.h);
    if (!row.length || worst([...row, e], side) <= worst(row, side)) row.push(e);
    else { layoutRow(row); row = [e]; }
  }
  if (row.length) layoutRow(row);
  return out;
}

export function legend(series) {
  return h("div", { class: "legend" }, ...series.map((s) => h("span", {}, h("i", { style: { background: s.color, boxShadow: `0 0 8px ${s.color}` } }), s.label)));
}
