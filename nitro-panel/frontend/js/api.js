// Fetch wrapper. State-changing calls carry the per-launch session token (anti-CSRF).
const TOKEN = document.querySelector('meta[name="nitro-token"]')?.content || "";

async function request(method, url, body) {
  const opts = { method, headers: {} };
  if (method !== "GET") opts.headers["X-Nitro-Token"] = TOKEN;
  if (body !== undefined) {
    opts.headers["Content-Type"] = "application/json";
    opts.body = JSON.stringify(body);
  }
  let res;
  try {
    res = await fetch(url, opts);
  } catch (e) {
    throw new Error("NITRO PANEL backend is not reachable. Is the console window still open?");
  }
  const text = await res.text();
  let data = null;
  try { data = text ? JSON.parse(text) : null; } catch { data = text; }
  if (!res.ok) {
    const msg = (data && (data.detail || data.error)) || `HTTP ${res.status}`;
    throw new Error(typeof msg === "string" ? msg : JSON.stringify(msg));
  }
  return data;
}

export const api = {
  get: (url) => request("GET", url),
  post: (url, body = {}) => request("POST", url, body),
  patch: (url, body = {}) => request("PATCH", url, body),
  del: (url) => request("DELETE", url),
};
