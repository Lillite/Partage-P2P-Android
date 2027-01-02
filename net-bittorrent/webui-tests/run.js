// LE-28..LE-34 : la page web dans un vrai navigateur (Chromium par Playwright), contre le vrai serveur
// du téléphone lancé par WebUiBrowserTest. Usage : node run.js <adresse> <mot de passe> <dossier des captures>
// Vérifie : connexion, aucun message d'erreur ni violation de la CSP, aucun défaut d'accessibilité
// relevé par axe-core (WCAG 2.2 A et AA), ajout d'un aimant, détail, réglage changé, langue, thème,
// déconnexion ; captures claires et sombres en trois tailles. Sortie : une ligne « OK » ou les fautes.
'use strict';
const fs = require('fs');
const path = require('path');
const { chromium } = require('playwright');

const [base, password, out] = process.argv.slice(2);
if (!base || !password || !out) {
  console.error('usage : node run.js <adresse> <mot de passe> <dossier des captures>');
  process.exit(2);
}
fs.mkdirSync(out, { recursive: true });
const AXE = fs.readFileSync(require.resolve('axe-core/axe.min.js'), 'utf8');
const SIZES = { telephone: { width: 390, height: 844 }, tablette: { width: 820, height: 1180 }, ordinateur: { width: 1440, height: 900 } };
const TABS = ['torrents', 'emule', 'rss', 'search', 'create', 'shares', 'settings'];
const HASH = 'c12fe1c06bba254a9dc9f519b335aa7c1367a88a';
const faults = [];
const fault = (where, what) => faults.push(where + ' : ' + what);

async function axe(page, where) {
  // axe runs in an isolated world, so the page's CSP never sees an inline script
  await page.evaluate(AXE);
  const v = await page.evaluate(async () => (await window.axe.run(document, { runOnly: { type: 'tag', values: ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa'] } }))
    .violations.map(x => x.id + ' (' + x.impact + ') ' + x.nodes.slice(0, 3).map(n => n.target.join(' ')).join(', ')));
  v.forEach(x => fault(where, 'accessibilité ' + x));
}

async function signIn(page) {
  await page.goto(base + '/');
  await page.fill('#password', password);
  await Promise.all([page.waitForURL(base + '/'), page.click('button.primary')]);
  await page.waitForSelector('#panel-torrents table', { timeout: 20000 });
}

(async () => {
  const browser = await chromium.launch();
  try {
    for (const scheme of ['light', 'dark']) {
      const ctx = await browser.newContext({ colorScheme: scheme, locale: 'fr-FR', ignoreHTTPSErrors: true, viewport: SIZES.ordinateur });
      const page = await ctx.newPage();
      // a refused request is the server's answer, checked where it matters; a CSP violation or a script error is a fault
      page.on('console', m => { if ((m.type() === 'error' || m.type() === 'warning') && !m.text().startsWith('Failed to load resource')) fault(scheme, 'console ' + m.text()); });
      page.on('response', r => { if (r.status() >= 500) fault(scheme, r.status() + ' sur ' + r.url()); });
      page.on('pageerror', e => fault(scheme, 'erreur ' + e.message));
      // a wrong password first: the error is said, nothing else opens
      await page.goto(base + '/');
      await axe(page, scheme + ' connexion');
      await page.screenshot({ path: path.join(out, `page-web-connexion-${scheme}.png`) });
      await page.fill('#password', 'pas-le-bon');
      await page.click('button.primary');
      await page.waitForSelector('#error:not([hidden])');
      await signIn(page);
      if (scheme === 'light') {
        // LE-29: a magnet added with its options, then seen in the list and its detail
        await page.click('#add');
        await page.fill('#add-urls', `magnet:?xt=urn:btih:${HASH}&dn=essai-page-web`);
        await page.fill('#o-cat', 'Essais');
        await page.check('#o-stopped');
        await page.click('#add-go');
        await page.waitForSelector(`tr[data-hash="${HASH}"]`, { timeout: 20000 });
        await page.click(`tr[data-hash="${HASH}"] td:nth-child(2)`);
        await page.waitForSelector('#detail-body');
        for (const k of ['general', 'trackers', 'peers', 'files', 'pieces', 'speed']) {
          await page.click('#dt-' + k);
          await page.waitForTimeout(300);
        }
        // a tracker being typed stays there while the page follows the phone (every 2 s)
        await page.click('#dt-trackers');
        await page.fill('#new-trackers', 'udp://tracker.example.org:1337/announce');
        await page.locator('#new-trackers').blur();
        await page.waitForTimeout(3000);
        if (await page.inputValue('#new-trackers') !== 'udp://tracker.example.org:1337/announce') fault('détail', 'tracker saisi effacé');
        // the same with a slow phone: typed while the answer is on its way
        await page.fill('#new-trackers', '');
        await page.locator('#new-trackers').blur();
        let asked;
        const waiting = new Promise(ok => { asked = ok; });
        await page.route('**/api/v2/torrents/trackers*', async r => { asked(); await new Promise(ok => setTimeout(ok, 1000)); await r.continue(); });
        await waiting;
        await page.fill('#new-trackers', 'udp://tracker.example.org:1337/announce');
        await page.locator('#new-trackers').blur();
        await page.waitForTimeout(3000);
        if (await page.inputValue('#new-trackers') !== 'udp://tracker.example.org:1337/announce') fault('détail', 'tracker saisi effacé');
        await page.unroute('**/api/v2/torrents/trackers*');
        await page.click('#dt-general');
        await page.waitForTimeout(300);
        await axe(page, 'détail');
        await page.screenshot({ path: path.join(out, 'page-web-detail-light.png') });
        await page.keyboard.press('Escape');
      }
      for (const [name, size] of Object.entries(SIZES)) {
        await page.setViewportSize(size);
        for (const tab of TABS) {
          await page.click('#tab-' + tab);
          await page.waitForSelector(`#panel-${tab}:not([hidden])`);
          // LE-32: the eMule download of the test's engine is listed in its own tab
          if (tab === 'emule') await page.waitForSelector('#panel-emule :text("essai-emule.iso")', { timeout: 10000 });
          await page.waitForTimeout(400);
          if (name === 'ordinateur') await axe(page, `${scheme} ${tab}`);
          if (name === 'telephone' || tab === 'torrents' || tab === 'settings') {
            await page.screenshot({ path: path.join(out, `page-web-${tab}-${name}-${scheme}.png`), fullPage: name === 'telephone' });
          }
        }
      }
      if (scheme === 'light') {
        // LE-31: one setting changed from the page reaches the phone (read back after a reload)
        // the panel is drawn again when its answer comes: the field is filled once it is the last one
        await page.click('#tab-settings');
        await page.waitForSelector('#set-listenPort');
        await page.waitForTimeout(800);
        const port = page.locator('#set-listenPort');
        await port.fill('51413');
        await Promise.all([page.waitForResponse(r => r.url().includes('/api/ui/settings') && r.request().method() === 'POST'), port.dispatchEvent('change')]);
        await page.reload();
        // the page comes back on the tab it was left on
        await page.waitForSelector('#set-listenPort');
        const v = await page.inputValue('#set-listenPort');
        if (v !== '51413') fault('réglages', 'port relu ' + v + ' au lieu de 51413');
        // LE-33: the language switch changes the texts at once
        await page.selectOption('#lang', 'en');
        await page.waitForFunction(() => document.querySelector('#tab-settings').textContent.trim() === 'Settings');
        await page.selectOption('#lang', 'fr');
        await page.waitForFunction(() => document.querySelector('#tab-settings').textContent.trim() === 'Réglages');
        // the theme and the language chosen are kept by the next visit and by the sign-in page
        await page.selectOption('#theme', 'dark');
        await page.selectOption('#lang', 'en');
        await page.reload();
        await page.waitForFunction(() => document.querySelector('#tab-settings')?.textContent.trim() === 'Settings');
        if (await page.inputValue('#theme') !== 'dark') fault('thème', 'choix perdu à la visite suivante');
        // LE-34: signing out ends the session
        await page.click('#logout');
        await page.waitForSelector('#password');
        const signIn = await page.evaluate(() => [document.documentElement.dataset.theme, document.documentElement.lang].join(' '));
        if (signIn !== 'dark en') fault('connexion', 'thème et langue : ' + signIn);
        const after = await page.evaluate(async () => (await fetch('/api/v2/sync/maindata')).status);
        if (after !== 403) fault('déconnexion', 'sync/maindata répond ' + after + ' au lieu de 403');
      }
      await ctx.close();
    }
  } catch (e) {
    fault('déroulé', e.stack || String(e));
  } finally {
    await browser.close();
  }
  if (faults.length) {
    console.log(faults.join('\n'));
    process.exit(1);
  }
  console.log('OK');
})();
