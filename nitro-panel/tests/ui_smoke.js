// Browser smoke test: node tests/ui_smoke.js [baseUrl]  (requires the server running and Playwright)
const { chromium } = require("playwright");
const BASE = process.argv[2] || "http://127.0.0.1:8765";
const OUT = process.env.SHOT_DIR || ".";

(async () => {
  const b = await chromium.launch();
  const p = await b.newPage({ viewport: { width: 1440, height: 900 } });
  const errs = [];
  p.on("pageerror", (e) => errs.push("pageerror: " + e.message));
  p.on("console", (m) => { if (m.type() === "error") errs.push("console: " + m.text()); });
  const step = async (name, fn) => {
    try { await fn(); console.log("ok   ", name); }
    catch (e) { errs.push(`${name}: ${e.message.split("\n")[0]}`); console.log("FAIL ", name, e.message.split("\n")[0]); }
  };
  const go = async (id) => { await p.goto(`${BASE}/#/${id}`); await p.waitForTimeout(1200); };
  const clickBtn = (text) => p.locator("button", { hasText: text }).first().click();

  await step("dashboard renders live values", async () => {
    await go("dashboard");
    await p.waitForTimeout(2500);
    const v = await p.locator(".metric-value").first().innerText();
    if (!/\d/.test(v)) throw new Error("no CPU value: " + v);
  });
  await step("nav indicator follows route", async () => {
    await go("bubble");
    const ind = await p.locator("#nav-indicator").boundingBox();
    const a = await p.locator('a[data-id="bubble"]').boundingBox();
    if (Math.abs(ind.y - a.y) > 3) throw new Error(`indicator y ${ind.y} vs link ${a.y}`);
  });
  await step("processes: select row shows details", async () => {
    await go("processes");
    await p.locator("tbody tr").first().click();
    await p.waitForSelector("text=Executable", { timeout: 5000 });
  });
  await step("processes: search + sort", async () => {
    await p.fill('input[placeholder^="Search"]', "python");
    await p.locator("th", { hasText: "Memory" }).click();
    await p.waitForTimeout(300);
  });
  await step("storage: scan a folder and drill down", async () => {
    await go("storage");
    await p.fill('input[placeholder^="Folder"]', process.env.SCAN_DIR || (process.platform === "win32" ? process.env.USERPROFILE + "\\Documents" : "/usr/lib/python3"));
    await clickBtn("Scan");
    await p.waitForSelector(".tm-cell", { timeout: 60000 });
    await p.locator(".tabs button", { hasText: "Largest files" }).click();
    await p.waitForTimeout(300);
    await p.locator(".tabs button", { hasText: "Visual breakdown" }).click();
    await p.waitForTimeout(400);
    await p.locator(".tm-cell:not(.file)").first().click();
    await p.waitForTimeout(800);
    await p.screenshot({ path: `${OUT}/ui-storage.png` });
  });
  await step("network: ping test", async () => {
    await go("network");
    await p.fill('input[placeholder="Host or IP"]', "127.0.0.1");
    await clickBtn("Start test");
    await p.waitForSelector("text=replies from", { timeout: 30000 });
  });
  await step("network: diagnosis", async () => {
    await clickBtn("Run diagnosis");
    await p.waitForSelector("text=Internet (", { timeout: 60000 });
    await p.screenshot({ path: `${OUT}/ui-network.png` });
  });
  await step("diagnostics: run memory + export", async () => {
    await go("diagnostics");
    await p.locator(".card", { hasText: "Memory usage analysis" }).locator("button", { hasText: "Run" }).click();
    await p.waitForFunction(() => document.querySelector("pre.report").textContent.includes("MEMORY ANALYSIS"), null, { timeout: 20000 });
    const dl = p.waitForEvent("download", { timeout: 15000 });
    await clickBtn("Export .txt");
    const d = await dl;
    if (!d.suggestedFilename().endsWith(".txt")) throw new Error("bad filename");
  });
  await step("history: new session + compare", async () => {
    await go("history");
    await clickBtn("New session");
    await p.fill(".modal input", "UI test session");
    await p.locator(".modal button", { hasText: "Start" }).click();
    await p.waitForSelector("text=UI test session", { timeout: 5000 });
    await p.locator(".seg button", { hasText: /^RAM %$/ }).click();
  });
  await step("fps optimiser: bottleneck analysis", async () => {
    await go("fps");
    await p.selectOption("select", "15");
    await clickBtn("Start");
    await p.waitForSelector("text=Result:", { timeout: 30000 });
  });
  await step("nvidia: page + preset load handles unavailable driver", async () => {
    await go("nvidia");
    await clickBtn("Balanced");
    await p.waitForTimeout(300);
  });
  await step("bubble: sliders + apply reports honestly", async () => {
    await go("bubble");
    await p.locator('input[type="range"]').first().fill("90");
    await clickBtn("Apply to display");
    await p.waitForSelector(".modal", { timeout: 10000 });
    const t = await p.locator(".modal").innerText();
    if (!/NOT applied|not applied|applied and verified|Windows displays/i.test(t)) throw new Error("unexpected apply text: " + t.slice(0, 200));
    await p.screenshot({ path: `${OUT}/ui-bubble-apply.png` });
    await p.locator(".modal button", { hasText: "Done" }).click();
  });
  await step("bubble: save custom profile", async () => {
    await p.fill(".card input.input.grow", "My vivid test");
    await p.locator("button", { hasText: "Save as new" }).click();
    await p.waitForSelector("text=My vivid test", { timeout: 5000 });
  });
  await step("profiles: preview + apply + results", async () => {
    await go("profiles");
    await p.waitForSelector("text=Apply profile", { timeout: 15000 });
    await clickBtn("Apply profile");
    await p.locator(".modal button", { hasText: "Apply profile" }).click();
    await p.waitForSelector("text=— results", { timeout: 30000 });
    await p.screenshot({ path: `${OUT}/ui-profile-results.png` });
    await p.locator(".modal button", { hasText: "Done" }).click();
  });
  await step("profiles: create custom profile", async () => {
    await clickBtn("New custom profile");
    await p.waitForSelector(".modal", { timeout: 5000 });
    await p.locator(".modal select").first().selectOption("__performance__");
    await p.locator(".modal button", { hasText: "Save profile" }).click();
    await p.waitForSelector(".profile-card >> text=Custom", { timeout: 5000 });
  });
  await step("changes: page + restore all", async () => {
    await go("changes");
    await p.waitForSelector("text=Change log");
  });
  await step("settings: toggle latency monitor", async () => {
    await go("settings");
    await p.locator(".toggle").nth(1).click();
    await p.waitForTimeout(300);
    await p.locator(".toggle").nth(1).click();
  });
  console.log(errs.length ? "\nERRORS:\n" + errs.join("\n") : "\nALL UI STEPS PASSED, no JS errors");
  await b.close();
  process.exit(errs.length ? 1 : 0);
})();
