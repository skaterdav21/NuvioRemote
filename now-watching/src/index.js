import { DurableObject } from "cloudflare:workers";

/*
 * Nuvio tells an addon that offers "player" when something starts, pauses, seeks and stops, with the spot it's at.
 * This is that addon and nothing else: no catalogs, streams or subtitles, so Nuvio never waits for it.
 *
 *   /p/<house>/<profile>/manifest.json                      the addon, one link per profile
 *   /p/<house>/<profile>/player/<type>/<id>/<what>.json     Nuvio's reports
 *   /now   (Authorization: Bearer <key>)                    what Nuvio Remote reads; DELETE forgets everything
 *
 * <house> is a hash of the key, which stays on the phone: the links on the TVs can report but not read.
 */

const CORS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, DELETE, OPTIONS",
  "Access-Control-Allow-Headers": "*, Authorization, X-User-Agent, Cache-Control",
  "Access-Control-Max-Age": "86400",
};
const json = (body, status = 200) =>
  new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json", "Cache-Control": "no-store", ...CORS } });

const MANIFEST = {
  id: "dev.nuvioremote.nowwatching",
  name: "Now Watching",
  version: "1.0.0",
  description: "Shows the owner of this Nuvio account what this profile is playing, in Nuvio Remote. Adds no titles or sources.",
  resources: [{ name: "player", types: ["movie", "series", "anime"] }],
  types: ["movie", "series", "anime"],
  catalogs: [],
};

async function hash(text, length) {
  const d = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(text));
  return [...new Uint8Array(d)].map((b) => b.toString(16).padStart(2, "0")).join("").slice(0, length);
}

/** The Nuvio that reports, by how it introduces itself. */
function client(request) {
  if (request.headers.get("X-User-Agent")) return "Smart TV";      // a browser app can't set its own User-Agent
  const ua = request.headers.get("User-Agent") || "";
  if (/^NuvioTV\//i.test(ua)) return "Nuvio TV";
  if (/^NuvioMobile\//i.test(ua)) return "Nuvio app";
  if (/^NuvioDesktop\//i.test(ua)) return "Nuvio Desktop";
  if (/^Nuvio\//i.test(ua)) return "Nuvio Launcher";
  return "Nuvio";
}

const decode = (s) => { try { return decodeURIComponent(s); } catch { return null; } };

export default {
  async fetch(request, env, ctx) {
    if (request.method === "OPTIONS") return new Response(null, { status: 204, headers: CORS });
    const url = new URL(request.url);
    const parts = url.pathname.split("/").slice(1);

    if (url.pathname === "/now") {
      const key = (request.headers.get("Authorization") || "").replace(/^Bearer\s+/i, "");
      if (!/^[0-9a-f]{64}$/.test(key)) return json({ error: "key" }, 401);
      const house = env.HOUSE.getByName(await hash(key, 40));
      if (request.method === "DELETE") { await house.forget(); return json({ ok: true }); }
      return json(await house.read());
    }

    if (request.method !== "GET") return json({ error: "method" }, 405);
    if (url.pathname === "/") return page(url.origin);

    const [p, id, profile, what] = parts;
    if (p !== "p" || !/^[0-9a-f]{40}$/.test(id || "") || !/^[1-9]\d?$/.test(profile || "")) return json({ error: "not found" }, 404);
    if (what === "manifest.json" && parts.length === 4) return json(MANIFEST);

    if (what === "player" && parts.length === 7) {
      const type = decode(parts[4]);
      const video = decode(parts[5]);
      const extra = new URLSearchParams(parts[6].replace(/\.json$/, ""));
      const action = extra.get("action");
      if (!type || !video || type.length > 20 || video.length > 200 || !["start", "pause", "stop"].includes(action)) return json({ error: "event" }, 400);
      const ms = (n) => Math.min(Math.max(Math.trunc(Number(extra.get(n))) || 0, 0), 7 * 86_400_000);
      const app = client(request);
      // Tells two of a profile's devices apart. The address itself isn't kept.
      const device = await hash(`${id}|${request.headers.get("CF-Connecting-IP") || ""}|${app}`, 8);
      const event = { profile: Number(profile), device, app, type, video, action, position: ms("currentTime"), duration: ms("duration") };
      // Answered straight away, written down afterwards.
      ctx.waitUntil(env.HOUSE.getByName(id).report(event));
      return json({ ok: true });
    }
    return json({ error: "not found" }, 404);
  },
};

const PAUSED_GONE = 30 * 60_000;          // paused this long: not watching any more
const OVERRUN = 5 * 60_000;               // past its end this long without a word: the box was unplugged
const NO_LENGTH = 4 * 3_600_000;          // the same when the length isn't known
const SAME_SITTING = 6 * 3_600_000;       // picked up again within this: one line in the history
const KEEP_MS = 30 * 86_400_000;
const KEEP_ROWS = 200;

export class House extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    this.sql = ctx.storage.sql;
    this.tables();
  }

  tables() {
    this.sql.exec(`
      CREATE TABLE IF NOT EXISTS house (one INTEGER PRIMARY KEY, since INTEGER);
      CREATE TABLE IF NOT EXISTS live (profile INTEGER, device TEXT, app TEXT, type TEXT, video TEXT, state TEXT,
        position INTEGER, duration INTEGER, at INTEGER, PRIMARY KEY (profile, device));
      CREATE TABLE IF NOT EXISTS log (id INTEGER PRIMARY KEY AUTOINCREMENT, profile INTEGER, device TEXT, app TEXT, type TEXT,
        video TEXT, position INTEGER, duration INTEGER, began INTEGER, at INTEGER);`);
  }

  report(e) {
    // Only for a phone that has asked for it: made-up links store nothing.
    if (this.sql.exec("SELECT one FROM house").toArray().length === 0) return;
    const now = Date.now();
    if (e.action === "stop") this.sql.exec("DELETE FROM live WHERE profile=? AND device=? AND video=?", e.profile, e.device, e.video);
    else this.sql.exec(
      "INSERT OR REPLACE INTO live VALUES (?,?,?,?,?,?,?,?,?)",
      e.profile, e.device, e.app, e.type, e.video, e.action === "start" ? "playing" : "paused", e.position, e.duration, now,
    );
    const last = this.sql.exec("SELECT id, video, at, position, duration FROM log WHERE profile=? AND device=? ORDER BY id DESC LIMIT 1", e.profile, e.device).toArray()[0];
    if (last && last.video === e.video && now - last.at < SAME_SITTING) {
      // Some players have already let go of the video when they say stop, and give 0.
      const position = e.action === "stop" && e.position === 0 ? last.position : e.position;
      this.sql.exec("UPDATE log SET position=?, duration=?, at=? WHERE id=?", position, e.duration || last.duration, now, last.id);
    } else {
      this.sql.exec("INSERT INTO log (profile,device,app,type,video,position,duration,began,at) VALUES (?,?,?,?,?,?,?,?,?)",
        e.profile, e.device, e.app, e.type, e.video, e.position, e.duration, now, now);
      this.sql.exec("DELETE FROM log WHERE at < ? OR id <= (SELECT MAX(id) FROM log) - ?", now - KEEP_MS, KEEP_ROWS);
    }
  }

  /** Times are given as how long ago, so the phone's clock doesn't have to agree. */
  read() {
    const now = Date.now();
    this.sql.exec("INSERT OR IGNORE INTO house VALUES (1, ?)", now);
    const all = this.sql.exec("SELECT * FROM live ORDER BY state DESC, at DESC").toArray();
    const live = all.filter((r) => {
      const ago = now - r.at;
      if (r.state === "paused") return ago < PAUSED_GONE;
      return r.duration > 0 ? r.position + ago < r.duration + OVERRUN : ago < NO_LENGTH;
    });
    for (const r of all) if (!live.includes(r)) this.sql.exec("DELETE FROM live WHERE profile=? AND device=?", r.profile, r.device);
    const isLive = new Set(live.map((r) => `${r.profile}|${r.device}|${r.video}`));
    const recent = this.sql.exec("SELECT * FROM log ORDER BY at DESC LIMIT 60").toArray().filter((r) => !isLive.has(`${r.profile}|${r.device}|${r.video}`));
    const row = (r) => ({ profile: r.profile, device: r.device, app: r.app, type: r.type, video: r.video, position: r.position, duration: r.duration, ago: now - r.at });
    return { v: 1, now: live.map((r) => ({ ...row(r), state: r.state })), recent: recent.map((r) => ({ ...row(r), began: now - r.began })) };
  }

  forget() {
    this.sql.exec("DELETE FROM live; DELETE FROM log;");
  }
}

function page(origin) {
  return new Response(`<!doctype html><html lang="en"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Now Watching</title>
<style>body{margin:0;min-height:100vh;display:grid;place-items:center;background:#0b0b0f;color:#fff;font:17px/1.5 system-ui,sans-serif}main{max-width:26rem;padding:2rem}h1{font-size:1.6rem;margin:0 0 .5rem}p{color:#b9b9c3}code{display:block;padding:1rem;border-radius:1rem;background:#1b1b22;word-break:break-all;margin:1.25rem 0}button{width:100%;padding:1rem;border:0;border-radius:2rem;background:#e50914;color:#fff;font:600 1rem system-ui}</style>
<main><h1>Now Watching is running</h1><p>Copy this address and paste it in Nuvio Remote, under More, then Now watching.</p><code>${origin}</code><button onclick="navigator.clipboard.writeText('${origin}').then(()=>this.textContent='Copied')">Copy address</button></main></html>`,
    { headers: { "Content-Type": "text/html; charset=utf-8" } });
}
