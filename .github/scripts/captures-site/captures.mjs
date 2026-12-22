// Captures clair et sombre des pages du site produit (cahier SI-50), pour la PR.
//   node captures-site.mjs DOSSIER_SITE DOSSIER_CAPTURES page1.html page2.html …
// Sert le site sur 127.0.0.1 (sous /Partage-P2P-Android/, comme GitHub Pages), refuse toute requête
// vers l'extérieur (un site sans traceur n'en a pas besoin) et échoue sur une erreur de console.
import { chromium } from "playwright";
import http from "node:http";
import fs from "node:fs";
import path from "node:path";

const [racine, sortie, ...pages] = process.argv.slice(2);
const BASE = "/Partage-P2P-Android/";
const TYPES = { ".html": "text/html; charset=utf-8", ".css": "text/css", ".js": "text/javascript", ".svg": "image/svg+xml",
  ".png": "image/png", ".json": "application/json", ".xml": "application/xml" };
fs.mkdirSync(sortie, { recursive: true });
const serveur = http.createServer((q, r) => {
  let u = decodeURIComponent(q.url.split("?")[0]);
  if (!u.startsWith(BASE)) { r.writeHead(404); return r.end(); }
  u = u.slice(BASE.length);
  if (u === "" || u.endsWith("/")) u += "index.html";
  const f = path.resolve(racine, u);
  if (!f.startsWith(path.resolve(racine)) || !fs.existsSync(f) || fs.statSync(f).isDirectory()) { r.writeHead(404); return r.end(); }
  r.writeHead(200, { "Content-Type": TYPES[path.extname(f)] || "application/octet-stream" });
  fs.createReadStream(f).pipe(r);
});
await new Promise((ok) => serveur.listen(0, "127.0.0.1", ok));
const adresse = `http://127.0.0.1:${serveur.address().port}${BASE}`;
const navigateur = await chromium.launch();
const erreurs = [];
const externes = [];
for (const theme of ["light", "dark"]) {
  const ctx = await navigateur.newContext({ colorScheme: theme, viewport: { width: 1280, height: 900 }, deviceScaleFactor: 1 });
  await ctx.route("**/*", (route) => {
    const u = route.request().url();
    if (u.startsWith(adresse)) return route.continue();
    externes.push(u);
    return route.abort();
  });
  const page = await ctx.newPage();
  page.on("console", (m) => { if (m.type() === "error") erreurs.push(`${page.url()} : ${m.text()}`); });
  page.on("pageerror", (e) => erreurs.push(`${page.url()} : ${e}`));
  for (const p of pages) {
    await page.goto(adresse + p, { waitUntil: "load" });
    const nom = p.replace(/\.html$/, "").replace(/[\/]/g, "_");
    await page.screenshot({ path: path.join(sortie, `${nom}-${theme === "light" ? "clair" : "sombre"}.png`), fullPage: true });
  }
  await ctx.close();
}
// Téléphone : l'accueil en largeur de mobile.
const mobile = await navigateur.newContext({ viewport: { width: 390, height: 844 }, deviceScaleFactor: 1 });
const pm = await mobile.newPage();
await pm.goto(adresse + "index.html");
await pm.screenshot({ path: path.join(sortie, "index-mobile.png"), fullPage: true });
await navigateur.close();
serveur.close();
if (externes.length) erreurs.push("requêtes externes sans clic : " + [...new Set(externes)].join(", "));
if (erreurs.length) { console.error(erreurs.join("\n")); process.exit(1); }
console.log(`${pages.length * 2 + 1} captures dans ${sortie}`);
