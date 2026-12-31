// Tests du relais : node --test relais/test.mjs (sans dépendance).
import { test } from "node:test";
import assert from "node:assert/strict";
import { traiter, nettoyer, valider, couper, bloc } from "./worker.js";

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

test("un rapport reste un simple texte : ni bloc fermé, ni mention, ni mise en forme", async () => {
  const mention = "@quelquun";
  const piege = "début du rapport\n```\n# Titre " + mention + " [lien](https://exemple.invalid)\n`````\nfin sig-ffffffffffff";
  for (const existant of [null, { number: 7, html_url: "https://github.com/x/y/issues/7" }]) {
    const appels = faussesApi(existant);
    await traiter(requete({ ...bon, title: "Titre\n" + mention, version: "1.0\n# gros", device: "`" + mention + "` <b>x</b>", category: "[c](https://exemple.invalid)", body: piege }), env);
    const envoi = JSON.parse(appels.at(-1).init.body);
    // le corps du rapport est dans un bloc que rien de ce qu'il contient ne peut fermer
    const lignes = envoi.body.split("\n");
    const cloture = lignes.find((l) => /^`{3,}$/.test(l));
    const debut = lignes.indexOf(cloture);
    const fin = lignes.findIndex((l, i) => i > debut && /^`{3,}$/.test(l) && l.length >= cloture.length);
    const dedans = lignes.slice(debut + 1, fin).join("\n");
    assert.ok(dedans.includes("# Titre " + mention) && dedans.includes("fin sig"), "tout le rapport est dans le bloc");
    // hors du bloc, les champs reçus sont entre accents graves, sur une ligne
    const dehors = [...lignes.slice(0, debut), ...lignes.slice(fin + 1)].join("\n");
    assert.ok(!dehors.replace(/`[^`\n]*`/g, "").includes(mention), dehors);
    assert.ok(!/^# /m.test(dehors) && !dehors.replace(/`[^`\n]*`/g, "").includes("<b>") && !dehors.replace(/`[^`\n]*`/g, "").includes("]("), dehors);
    if (envoi.title) assert.equal(envoi.title, "Titre " + mention);
  }
});

test("adresses IPv6 masquées, le reste du journal intact", () => {
  assert.equal(nettoyer("pair 2001:db8:85a3::8a2e:370:7334, [fe80::1ff:fe23:4567:890a%wlan0]:80 et 2001:db8:1:2:3:4:5:6."), "pair IP-?, [IP-?]:80 et IP-?.");
  assert.equal(nettoyer("pair ::ffff:198.51.100.7 fini"), "pair IP-? fini");
  for (const intact of ["12-09 13:45:12.345 W [w-3] ok", "écoute sur ::1 et [::]:6881", "Foo::bar std::vector<int>", "pile (App.kt:118)", "10:12:13:14"]) assert.equal(nettoyer(intact), intact);
});

test("une signature citée dans un autre rapport n'attire pas les suivants", async () => {
  const cite = { number: 8, html_url: "https://github.com/x/y/issues/8", body: "Signature : `sig-000000000000`\n\n```\nSignature : `sig-a1b2c3d4e5f6`\n```" };
  let appels = faussesApi(cite);
  assert.equal((await traiter(requete(bon), env)).status, 201);
  appels = faussesApi({ ...cite, body: "Type : plantage\nSignature : `sig-a1b2c3d4e5f6`\n\n```\nx\n```" });
  assert.equal((await traiter(requete(bon), env)).status, 200);
  assert.ok(appels.at(-1).url.endsWith("/issues/8/comments"));
});

test("un très long texte est nettoyé sans attendre, et reste dans la taille d'un ticket", () => {
  const n = 1_000_000;
  for (const motif of ["a", "a@a.", "1.1.", "a.b", "token ", "f:", "%"]) {
    const avant = Date.now();
    nettoyer(motif.repeat(n / motif.length));
    assert.ok(Date.now() - avant < 2000, `${motif} : ${Date.now() - avant} ms`);
  }
  assert.equal(nettoyer(`${"x".repeat(80)}@exemple.fr`), "email-?");
  assert.ok(bloc(couper("`".repeat(n))).length < 65_000);
});
