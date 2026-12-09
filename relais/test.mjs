// Tests du relais : node --test relais/test.mjs (sans dépendance).
import { test } from "node:test";
import assert from "node:assert/strict";
import { traiter, nettoyer, valider, couper } from "./worker.js";

const bon = { v: 1, signature: "a1b2c3d4e5f6", title: "[rapport-auto] Plantage", kind: "plantage", category: "plantage", version: "1.0.0", device: "OnePlus X", android: "17", body: "pile de plantage assez longue" };

function requete(obj, ip = "203.0.113.9") {
  return new Request("https://relais.example/rapport", { method: "POST", body: JSON.stringify(obj), headers: { "cf-connecting-ip": ip, "content-type": "application/json" } });
}

function faussesApi(existant) {
  const appels = [];
  globalThis.fetch = async (url, init) => {
    appels.push({ url: String(url), init });
    if (String(url).includes("/search/issues")) return new Response(JSON.stringify({ items: existant ? [existant] : [] }));
    if (String(url).endsWith("/comments")) return new Response("{}", { status: 201 });
    return new Response(JSON.stringify({ number: 42, html_url: "https://github.com/x/y/issues/42" }), { status: 201 });
  };
  return appels;
}

const env = { GITHUB_TOKEN: "t", DEPOT: "Lillite/Partage-P2P-Android", BLOCAGE: "", PAR_ADRESSE: { limit: async () => ({ success: true }) }, GLOBAL: { limit: async () => ({ success: true }) } };

test("nouveau ticket étiqueté, sans IP ni empreinte", async () => {
  const appels = faussesApi(null);
  const r = await traiter(requete({ ...bon, body: "pair 198.51.100.7 et 0123456789abcdef0123456789abcdef01234567 passkey=zzz" }), env);
  assert.equal(r.status, 201);
  assert.deepEqual(await r.json(), { url: "https://github.com/x/y/issues/42", number: 42, duplicate: false });
  const creation = JSON.parse(appels.at(-1).init.body);
  assert.deepEqual(creation.labels, ["rapport-auto", "plantage"]);
  assert.ok(creation.body.includes("sig-a1b2c3d4e5f6"));
  for (const fuite of ["198.51.100.7", "0123456789abcdef0123456789abcdef01234567", "zzz", "203.0.113.9"]) assert.ok(!creation.body.includes(fuite), fuite);
});

test("même signature : commentaire, pas de nouveau ticket", async () => {
  const appels = faussesApi({ number: 7, html_url: "https://github.com/x/y/issues/7" });
  const r = await traiter(requete(bon), env);
  assert.deepEqual(await r.json(), { url: "https://github.com/x/y/issues/7", number: 7, duplicate: true });
  assert.ok(appels.at(-1).url.endsWith("/issues/7/comments"));
  assert.equal(appels.filter((a) => a.url.endsWith("/issues")).length, 0);
});

test("limites, blocage, schéma, taille", async () => {
  faussesApi(null);
  const limite = { ...env, PAR_ADRESSE: { limit: async () => ({ success: false }) } };
  assert.equal((await traiter(requete(bon), limite)).status, 429);
  const { createHash } = await import("node:crypto");
  const bloque = { ...env, BLOCAGE: createHash("sha256").update("203.0.113.9").digest("hex") };
  assert.equal((await traiter(requete(bon), bloque)).status, 403);
  assert.equal((await traiter(requete({ ...bon, signature: "../x" }), env)).status, 400);
  assert.equal((await traiter(requete({ ...bon, kind: "autre" }), env)).status, 400);
  assert.equal((await traiter(requete({ ...bon, body: "x".repeat(1_100_000) }), env)).status, 413);
  assert.equal((await traiter(new Request("https://relais.example/autre"), env)).status, 404);
  assert.equal((await traiter(requete(bon), { ...env, GITHUB_TOKEN: "" })).status, 503);
});

test("aides", () => {
  assert.equal(valider(bon), null);
  assert.equal(nettoyer("mail a.b@c.fr ip 10.0.0.1 local 127.0.0.1"), "mail email-? ip IP-? local 127.0.0.1");
  const long = "d".repeat(50_000) + "f".repeat(50_000);
  const c = couper(long, 60_000);
  assert.ok(c.length <= 60_000 && c.startsWith("d") && c.endsWith("f"));
});
