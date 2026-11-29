import { h, card, btn, toast, clear, note, pill, confirmDialog, modal, rangeStyle, icon, levelPill } from "../ui.js";

const DEFAULTS = { vibrance: 50, brightness: 50, contrast: 50, gamma: 1.0 };

// Same ramp formula the backend sends to the display (backend/tuners/color.py:make_ramp)
function ramp(b, c, g) {
  const out = new Uint8ClampedArray(256);
  const cf = 1 + (c - 50) / 50, bo = (b - 50) / 100;
  for (let i = 0; i < 256; i++) {
    let v = Math.pow(i / 255, 1 / g);
    v = (v - 0.5) * cf + 0.5 + bo;
    out[i] = Math.round(Math.max(0, Math.min(1, v)) * 255);
  }
  return out;
}

// Original stylised test scene (not game art): sky, terrain, translucent blue build grids, foliage, accents.
function drawScene(ctx, w, hh) {
  const sky = ctx.createLinearGradient(0, 0, 0, hh * 0.65);
  sky.addColorStop(0, "#4f86c6"); sky.addColorStop(1, "#b9d4ea");
  ctx.fillStyle = sky; ctx.fillRect(0, 0, w, hh);
  ctx.fillStyle = "rgba(255,255,255,.75)";
  for (const [x, y, r] of [[0.18, 0.16, 46], [0.24, 0.14, 34], [0.7, 0.1, 40], [0.76, 0.12, 30]]) { ctx.beginPath(); ctx.ellipse(x * w, y * hh, r * 1.8, r * 0.7, 0, 0, 7); ctx.fill(); }
  ctx.fillStyle = "#6c8f4e"; ctx.beginPath(); ctx.moveTo(0, hh * 0.62);
  for (let x = 0; x <= w; x += 20) ctx.lineTo(x, hh * 0.62 + Math.sin(x / 90) * 10);
  ctx.lineTo(w, hh); ctx.lineTo(0, hh); ctx.fill();
  const ground = ctx.createLinearGradient(0, hh * 0.62, 0, hh);
  ground.addColorStop(0, "rgba(60,110,40,.0)"); ground.addColorStop(1, "rgba(40,70,30,.75)");
  ctx.fillStyle = ground; ctx.fillRect(0, hh * 0.62, w, hh);
  // distant hills
  ctx.fillStyle = "#8aa4b8"; ctx.beginPath(); ctx.moveTo(0, hh * 0.6); ctx.quadraticCurveTo(w * 0.2, hh * 0.42, w * 0.42, hh * 0.6); ctx.fill();
  ctx.fillStyle = "#9cb3c4"; ctx.beginPath(); ctx.moveTo(w * 0.55, hh * 0.6); ctx.quadraticCurveTo(w * 0.8, hh * 0.38, w, hh * 0.58); ctx.lineTo(w, hh * 0.6); ctx.fill();
  // trees
  for (const [x, s] of [[0.08, 1], [0.13, 0.8], [0.9, 1.1], [0.95, 0.8]]) {
    ctx.fillStyle = "#5a3d24"; ctx.fillRect(x * w - 5 * s, hh * 0.55, 10 * s, 70 * s);
    ctx.fillStyle = "#3f8a3a"; ctx.beginPath(); ctx.arc(x * w, hh * 0.52, 42 * s, 0, 7); ctx.fill();
    ctx.fillStyle = "#57a84b"; ctx.beginPath(); ctx.arc(x * w - 12 * s, hh * 0.49, 24 * s, 0, 7); ctx.fill();
  }
  // translucent build panels with grid (wall, ramp, floor)
  const panel = (pts, cols, rows) => {
    ctx.save();
    ctx.beginPath(); ctx.moveTo(...pts[0]); pts.slice(1).forEach((p) => ctx.lineTo(...p)); ctx.closePath();
    const g = ctx.createLinearGradient(pts[0][0], pts[0][1], pts[2][0], pts[2][1]);
    g.addColorStop(0, "rgba(90,170,255,.42)"); g.addColorStop(1, "rgba(60,120,230,.30)");
    ctx.fillStyle = g; ctx.fill();
    ctx.clip();
    ctx.strokeStyle = "rgba(170,220,255,.85)"; ctx.lineWidth = 2;
    const lerp = (a, b, t) => [a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t];
    for (let i = 1; i < cols; i++) { const a = lerp(pts[0], pts[1], i / cols), b = lerp(pts[3], pts[2], i / cols); ctx.beginPath(); ctx.moveTo(...a); ctx.lineTo(...b); ctx.stroke(); }
    for (let j = 1; j < rows; j++) { const a = lerp(pts[0], pts[3], j / rows), b = lerp(pts[1], pts[2], j / rows); ctx.beginPath(); ctx.moveTo(...a); ctx.lineTo(...b); ctx.stroke(); }
    ctx.restore();
    ctx.strokeStyle = "rgba(200,235,255,.95)"; ctx.lineWidth = 3;
    ctx.beginPath(); ctx.moveTo(...pts[0]); pts.slice(1).forEach((p) => ctx.lineTo(...p)); ctx.closePath(); ctx.stroke();
  };
  panel([[w * 0.3, hh * 0.28], [w * 0.52, hh * 0.24], [w * 0.52, hh * 0.72], [w * 0.3, hh * 0.76]], 4, 4);
  panel([[w * 0.52, hh * 0.24], [w * 0.72, hh * 0.46], [w * 0.72, hh * 0.86], [w * 0.52, hh * 0.72]], 4, 4);
  panel([[w * 0.22, hh * 0.9], [w * 0.3, hh * 0.76], [w * 0.52, hh * 0.72], [w * 0.5, hh * 0.92]], 4, 2);
  // colourful accents (help judge saturation & skin-like tones)
  ctx.fillStyle = "#e8622c"; ctx.beginPath(); ctx.arc(w * 0.83, hh * 0.78, 22, 0, 7); ctx.fill();
  ctx.fillStyle = "#b04ad6"; ctx.fillRect(w * 0.76, hh * 0.82, 26, 26);
  ctx.fillStyle = "#e0b48f"; ctx.beginPath(); ctx.arc(w * 0.18, hh * 0.78, 16, 0, 7); ctx.fill();
  ctx.fillStyle = "#f4d21f"; ctx.beginPath(); ctx.moveTo(w * 0.62, hh * 0.92); ctx.lineTo(w * 0.66, hh * 0.84); ctx.lineTo(w * 0.7, hh * 0.92); ctx.fill();
  // greyscale step strip (checks crushed blacks / clipped whites)
  for (let i = 0; i < 16; i++) { const v = Math.round((i / 15) * 255); ctx.fillStyle = `rgb(${v},${v},${v})`; ctx.fillRect(w * 0.02 + i * (w * 0.96 / 16), hh * 0.955, w * 0.96 / 16, hh * 0.03); }
}

export default {
  async mount(root, ctx) {
    ctx.setSubtitle("Vivid, high-clarity colour profile for Fortnite builds · applied with NVIDIA's driver interface and the Windows display gamma ramp");
    let d = await ctx.api.get("/api/tuners/color");
    const st = { ...DEFAULTS, ...pickVals(d.profiles[0]), name: d.profiles[0].name, fortnite: d.profiles[0].fortnite || {}, split: 0.5 };

    // ---------- Preview ----------
    const W = 960, HH = 540;
    const canvas = h("canvas", { width: W, height: HH });
    const c2 = canvas.getContext("2d", { willReadFrequently: true });
    const base = document.createElement("canvas"); base.width = W; base.height = HH;
    drawScene(base.getContext("2d"), W, HH);
    const baseData = base.getContext("2d").getImageData(0, 0, W, HH);
    const work = c2.createImageData(W, HH);
    const draw = () => {
      const lut = ramp(st.brightness, st.contrast, st.gamma);
      const k = (st.vibrance - 50) / 50; // 0..1 boost
      const src = baseData.data, dst = work.data;
      for (let i = 0; i < src.length; i += 4) {
        let r = src[i], g = src[i + 1], b = src[i + 2];
        if (k !== 0) {
          // vibrance approximation: boost saturation more for less-saturated pixels
          const mx = Math.max(r, g, b), mn = Math.min(r, g, b);
          const sat = mx ? (mx - mn) / mx : 0;
          const amt = 1 + k * 1.15 * (1 - sat * 0.55);
          const l = 0.299 * r + 0.587 * g + 0.114 * b;
          r = l + (r - l) * amt; g = l + (g - l) * amt; b = l + (b - l) * amt;
        }
        dst[i] = lut[Math.max(0, Math.min(255, r | 0))];
        dst[i + 1] = lut[Math.max(0, Math.min(255, g | 0))];
        dst[i + 2] = lut[Math.max(0, Math.min(255, b | 0))];
        dst[i + 3] = 255;
      }
      c2.putImageData(work, 0, 0);
      // before/after split: left side shows the unmodified scene
      const sx = Math.round(st.split * W);
      c2.putImageData(baseData, 0, 0, 0, 0, sx, HH);
      c2.fillStyle = "rgba(255,255,255,.9)"; c2.fillRect(sx - 1, 0, 2, HH);
      c2.fillStyle = "rgba(10,10,12,.55)"; c2.beginPath(); c2.arc(sx, HH / 2, 16, 0, 7); c2.fill();
      c2.strokeStyle = "rgba(255,255,255,.9)"; c2.lineWidth = 2; c2.stroke();
      c2.fillStyle = "#fff"; c2.font = "600 14px Segoe UI, system-ui"; c2.textAlign = "center"; c2.textBaseline = "middle"; c2.fillText("⇆", sx, HH / 2 + 1);
    };
    let raf = 0;
    const schedule = () => { cancelAnimationFrame(raf); raf = requestAnimationFrame(draw); };
    let dragging = false;
    const setSplit = (e) => { const r = canvas.getBoundingClientRect(); st.split = Math.max(0, Math.min(1, (e.clientX - r.left) / r.width)); schedule(); };
    canvas.addEventListener("pointerdown", (e) => { dragging = true; canvas.setPointerCapture(e.pointerId); setSplit(e); });
    canvas.addEventListener("pointermove", (e) => dragging && setSplit(e));
    canvas.addEventListener("pointerup", () => (dragging = false));
    canvas.style.cursor = "ew-resize";
    const previewCard = card("Live preview", { icon: "eye", sub: "Drag to compare · left: original, right: with your settings", class: "span-2" },
      h("div", { class: "preview-wrap" }, canvas, h("div", { class: "preview-tag" }, pill("Simulation of the display change", "info"))),
      h("div", { class: "small muted", style: { marginTop: "8px" } }, "The preview simulates the effect on a test scene. The real result depends on your monitor and Fortnite's own brightness setting."));

    // ---------- Sliders ----------
    const sliders = {};
    const slider = (key, label, min, max, step, fmt, hint) => {
      const input = rangeStyle(h("input", { type: "range", min, max, step, value: st[key] }));
      const v = h("div", { class: "v" }, fmt(st[key]));
      input.addEventListener("input", () => { st[key] = +input.value; v.textContent = fmt(st[key]); schedule(); dirty(); });
      sliders[key] = { input, v, fmt };
      return h("div", {}, h("div", { class: "slider-row" }, h("label", {}, label), input, v), hint ? h("div", { class: "small muted", style: { margin: "-4px 0 6px 132px" } }, hint) : null);
    };
    const setSliders = (vals) => {
      for (const [k, s] of Object.entries(sliders)) { st[k] = vals[k] ?? DEFAULTS[k]; s.input.value = st[k]; s.input.dispatchEvent(new Event("input")); }
    };
    const nameIn = h("input", { class: "input grow", value: st.name });
    const vib = d.status.vibrance, gam = d.status.gamma;
    const dirtyPill = h("span");
    const dirty = () => dirtyPill.replaceChildren(pill("Not applied yet", "info"));
    const controlsCard = card("Colour settings", { icon: "droplet", right: dirtyPill },
      slider("vibrance", "Digital vibrance", 50, 100, 1, (x) => `${x}%`, vib.supported ? "NVIDIA · 50% is the driver default" : null),
      slider("brightness", "Brightness", 20, 80, 1, (x) => `${x}%`),
      slider("contrast", "Contrast", 20, 80, 1, (x) => `${x}%`),
      slider("gamma", "Gamma", 0.5, 1.8, 0.01, (x) => x.toFixed(2)),
      h("div", { class: "row mt" },
        levelPill(vib.supported ? "ok" : "warn", vib.supported ? "Vibrance: can apply (experimental)" : "Vibrance: manual only"),
        levelPill(gam.supported ? "ok" : "warn", gam.supported ? "Brightness/contrast/gamma: can apply" : "Brightness/contrast/gamma: not available")),
      !vib.supported ? h("div", { class: "small muted", style: { marginTop: "6px" } }, vib.reason) : null,
      h("div", { class: "row mt" },
        btn("Apply to display", async () => {
          const r = await ctx.api.post("/api/tuners/color/apply", { vibrance: st.vibrance, brightness: st.brightness, contrast: st.contrast, gamma: st.gamma });
          showResult("Bubble Builds colour", r);
          dirtyPill.replaceChildren();
          ctx.refreshInfo();
        }, { class: "primary refract", icon: "check" }),
        btn("Reset to default", async () => {
          setSliders(DEFAULTS);
          const r = await ctx.api.post("/api/tuners/color/reset");
          showResult("Reset to neutral colour", r);
          dirtyPill.replaceChildren();
        }, { class: "", icon: "refresh", title: "Neutral gamma ramp and 50% vibrance (driver defaults)" }),
        btn("Restore original", async () => {
          const r = await ctx.api.post("/api/tuners/color/restore");
          toast(`Gamma: ${r.gamma || "nothing to restore"} · Vibrance: ${r.vibrance || "nothing to restore"}`, "good", 6000);
          ctx.refreshInfo();
        }, { class: "ghost", icon: "restore", title: "Return to the colour settings you had before NITRO PANEL changed them" })));

    // ---------- Profiles ----------
    const fnBright = h("input", { class: "input", value: st.fortnite.brightness || "", placeholder: "e.g. 110%" });
    const fnCb = h("input", { class: "input", value: st.fortnite.color_blind_mode || "", placeholder: "e.g. Off / Tritanope 3" });
    const fnRender = h("input", { class: "input", value: st.fortnite.rendering || "", placeholder: "e.g. Performance" });
    const profBody = h("div");
    const profCard = card("Bubble Builds profiles", { icon: "layers", sub: "Save as many variations as you like" },
      h("div", { class: "field" }, h("label", {}, "Profile name"), h("div", { class: "row" }, nameIn, btn("Save", () => save(false), { class: "sm", icon: "save" }), btn("Save as new", () => save(true), { class: "sm ghost" }))),
      h("div", { class: "section-title mt" }, "Fortnite-side settings (notes — set these in-game)"),
      h("div", { class: "grid g-3", style: { gap: "8px" } },
        h("div", { class: "field" }, h("label", {}, "In-game brightness"), fnBright),
        h("div", { class: "field" }, h("label", {}, "Colour-blind mode"), fnCb),
        h("div", { class: "field" }, h("label", {}, "Rendering mode"), fnRender)),
      h("div", { class: "mt" }, profBody));
    let currentId = d.profiles[0].id;
    async function save(asNew) {
      const p = await ctx.api.post("/api/tuners/color/profiles", { id: asNew ? null : currentId, name: nameIn.value, vibrance: st.vibrance, brightness: st.brightness, contrast: st.contrast, gamma: st.gamma,
        fortnite: { brightness: fnBright.value, color_blind_mode: fnCb.value, rendering: fnRender.value } });
      currentId = p.id;
      d = await ctx.api.get("/api/tuners/color");
      renderProfiles();
      toast(`Saved “${p.name}”`);
    }
    function renderProfiles() {
      clear(profBody, ...d.profiles.map((p) => h("div", { class: "change", style: { alignItems: "center" } },
        h("div", {}, h("div", { class: "row", style: { gap: "8px" } }, h("span", { class: "nm" }, p.name), p.builtin ? pill("Built-in") : null, p.id === currentId ? pill("Loaded", "info") : null),
          h("div", { class: "why" }, `Vibrance ${p.vibrance}% · Brightness ${p.brightness}% · Contrast ${p.contrast}% · Gamma ${Number(p.gamma).toFixed(2)}`), p.notes ? h("div", { class: "why" }, p.notes) : null),
        h("div", { class: "row end", style: { flexWrap: "nowrap", gap: "4px" } },
          btn("Load", () => { currentId = p.id; nameIn.value = p.builtin ? `${p.name} (copy)` : p.name; setSliders(pickVals(p)); const f = p.fortnite || {}; fnBright.value = f.brightness || ""; fnCb.value = f.color_blind_mode || ""; fnRender.value = f.rendering || ""; if (p.builtin) currentId = null; renderProfiles(); }, { class: "sm" }),
          p.builtin ? null : btn("", async () => { if (await confirmDialog(`Delete “${p.name}”?`, "Only the saved profile is removed.", "Delete", true)) { await ctx.api.del(`/api/tuners/color/profiles/${p.id}`); d = await ctx.api.get("/api/tuners/color"); renderProfiles(); } }, { class: "sm ghost", icon: "trash", title: "Delete" })))));
    }
    renderProfiles();

    // ---------- Who controls what ----------
    const whoCard = card("What NVIDIA controls vs what Fortnite controls", { icon: "info" },
      h("div", { class: "table-wrap" }, h("table", { class: "t" },
        h("thead", {}, h("tr", {}, h("th", {}, "Setting"), h("th", {}, "Controlled by"), h("th", {}, "NITRO PANEL"))),
        h("tbody", {}, ...[
          ["Digital vibrance", "NVIDIA driver (Control Panel › Adjust desktop color settings)", vib.supported ? levelPill("ok", "Applies & verifies (experimental NVAPI)") : levelPill("warn", "Guidance only on this PC")],
          ["Brightness / contrast / gamma", "Display colour lookup table (NVIDIA Control Panel or Windows)", gam.supported ? levelPill("ok", "Applies & verifies (Windows gamma ramp)") : levelPill("warn", "Not available")],
          ["Hue", "NVIDIA Control Panel only", levelPill("warn", "Manual — no public API")],
          ["In-game brightness", "Fortnite › Settings › Display", levelPill("info", "Set in-game")],
          ["Colour-blind mode & strength", "Fortnite › Settings › Accessibility", levelPill("info", "Set in-game")],
          ["Rendering mode (Performance / DX12)", "Fortnite › Settings › Video", levelPill("info", "Set in-game")],
        ].map(([a, b, c]) => h("tr", {}, h("td", {}, a), h("td", { class: "small muted" }, b), h("td", {}, c)))))),
      h("div", { class: "mt" }, note(h("span", {}, "These are ", h("b", {}, "display colour"), " changes — they affect the whole desktop until you reset or restore them, and can be reset by a driver update, reboot or another colour tool. Some exclusive-fullscreen games reset the gamma ramp; re-apply or use windowed fullscreen. NITRO PANEL does not modify Fortnite files, so the original 'bubble wrap' build visuals that relied on game rendering behaviour cannot be recreated here."))));

    root.append(h("div", { class: "grid g-3" }, previewCard, controlsCard), h("div", { class: "grid g-2 mt" }, profCard, whoCard));
    schedule();

    function showResult(title, r) {
      modal({ title, body: h("div", {},
        ...r.summary.map((s) => h("p", {}, s)),
        ...r.gamma.map((g) => h("div", { class: "change" }, h("div", {}, h("div", { class: "nm" }, `Display ${g.monitor || g.device}`), g.detail ? h("div", { class: "why" }, g.detail) : null), levelPill(g.status === "applied" ? "ok" : g.status === "failed" ? "bad" : "warn", g.status))),
        ...r.vibrance.map((v) => h("div", { class: "change" }, h("div", { class: "nm" }, `NVIDIA display ${v.index + 1} vibrance`), levelPill(v.status === "applied" ? "ok" : "bad", v.status === "applied" ? `${v.reads_back}% (verified)` : `failed (reads ${v.reads_back ?? "?"}%)`)))),
        actions: [{ label: "Done", class: "primary" }] });
    }
  },
};

function pickVals(p) {
  return { vibrance: +p.vibrance, brightness: +p.brightness, contrast: +p.contrast, gamma: +p.gamma };
}
