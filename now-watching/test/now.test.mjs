import { test, before, after } from "node:test";
import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { fileURLToPath } from "node:url";
import { unstable_dev } from "wrangler";

const root = fileURLToPath(new URL("..", import.meta.url));
const KEY = "ab".repeat(32);
const HOUSE = createHash("sha256").update(KEY).digest("hex").slice(0, 40);
let w;
before(async () => {
  w = await unstable_dev(root + "src/index.js", { config: root + "wrangler.jsonc", persist: false, logLevel: "error", experimental: { disableExperimentalWarning: true } });
});
after(() => w.stop());

const read = async (key = KEY) => (await w.fetch("/now", { headers: { Authorization: `Bearer ${key}` } })).json();
// As Nuvio's buildAddonEventUrl makes them: everything percent-encoded.
const say = async (profile, type, id, action, at, length, headers = { "User-Agent": "NuvioTV/1.2.0" }, house = HOUSE) => {
  const r = await w.fetch(`/p/${house}/${profile}/player/${type}/${encodeURIComponent(id)}/action=${action}&currentTime=${at}&duration=${length}.json`, { headers });
  await r.text();
  await new Promise((f) => setTimeout(f, 60));
  return r.status;
};

test("the phone and the service agree on the link", () => assert.equal(HOUSE, "271a413bd339c5709fdceaec41f14f11e9fbfb50"));

test("nothing is kept until a phone asks for it", async () => {
  await say(1, "movie", "tt0133093", "start", 1000, 8160000);
  assert.deepEqual((await read()).now, []);
});

test("the addon offers player reports and nothing Nuvio would wait for", async () => {
  const r = await w.fetch(`/p/${HOUSE}/2/manifest.json`);
  const m = await r.json();
  assert.deepEqual(m.resources.map((x) => x.name), ["player"]);
  assert.deepEqual(m.catalogs, []);
  for (const k of ["id", "name", "version", "description"]) assert.equal(typeof m[k], "string");
});

test("start, seek, pause and stop, per profile and device", async () => {
  assert.equal(await say(2, "series", "tt14452776:2:4", "start", 1112000, 2050000), 200);
  assert.equal(await say(3, "movie", "tt0133093", "start", 5000, 8160000, { "User-Agent": "NuvioMobile/1.0" }), 200);
  let n = (await read()).now;
  assert.equal(n.length, 2);
  const s = n.find((x) => x.profile === 2);
  assert.equal(s.video, "tt14452776:2:4"); assert.equal(s.position, 1112000); assert.equal(s.duration, 2050000);
  assert.equal(s.state, "playing"); assert.equal(s.app, "Nuvio TV"); assert.ok(s.ago >= 0 && s.ago < 5000);
  await say(2, "series", "tt14452776:2:4", "start", 1500000, 2050000);
  assert.equal((await read()).now.find((x) => x.profile === 2).position, 1500000);
  await say(2, "series", "tt14452776:2:4", "pause", 1510000, 2050000);
  assert.equal((await read()).now.find((x) => x.profile === 2).state, "paused");
  // The same profile on another device doesn't replace it.
  await say(2, "movie", "tt0133093", "start", 9000, 8160000, { "X-User-Agent": "NuvioTV/1.0" });
  n = (await read()).now;
  assert.equal(n.filter((x) => x.profile === 2).length, 2);
  assert.ok(n.some((x) => x.app === "Smart TV"));
  await say(2, "series", "tt14452776:2:4", "stop", 0, 0);
  const r = await read();
  assert.ok(!r.now.some((x) => x.video === "tt14452776:2:4"));
  const h = r.recent.filter((x) => x.video === "tt14452776:2:4");
  assert.equal(h.length, 1, "one line for one sitting");
  assert.equal(h[0].position, 1510000, "a stop that says 0 keeps the last spot");
  assert.equal(h[0].duration, 2050000);
});

test("a late stop for the last episode leaves the next one alone", async () => {
  await say(4, "series", "tt1:1:1", "start", 1000, 100000);
  await say(4, "series", "tt1:1:2", "start", 1000, 100000);
  await say(4, "series", "tt1:1:1", "stop", 99000, 100000);
  assert.deepEqual((await read()).now.filter((x) => x.profile === 4).map((x) => x.video), ["tt1:1:2"]);
});

test("nobody reads it without the key, and the link doesn't give it", async () => {
  assert.equal((await w.fetch("/now")).status, 401);
  assert.equal((await w.fetch("/now", { headers: { Authorization: `Bearer ${HOUSE}` } })).status, 401);
  assert.deepEqual((await read("cd".repeat(32))).now, []);
});

test("nonsense is turned away", async () => {
  assert.equal(await say(2, "movie", "x".repeat(300), "start", 1, 1), 400);
  assert.equal(await say(2, "movie", "tt1", "explode", 1, 1), 400);
  assert.equal((await w.fetch("/p/zz/1/manifest.json")).status, 404);
  assert.equal((await w.fetch(`/p/${HOUSE}/0/manifest.json`)).status, 404);
});

test("a smart TV's preflight passes", async () => {
  const r = await w.fetch(`/p/${HOUSE}/1/manifest.json`, { method: "OPTIONS" });
  assert.equal(r.status, 204);
  assert.match(r.headers.get("access-control-allow-headers"), /X-User-Agent/);
});

test("forgetting empties it, and it carries on", async () => {
  await w.fetch("/now", { method: "DELETE", headers: { Authorization: `Bearer ${KEY}` } });
  const r = await read();
  assert.deepEqual([r.now, r.recent], [[], []]);
  await say(1, "movie", "tt0133093", "start", 1000, 8160000);
  assert.equal((await read()).now.length, 1);
});
