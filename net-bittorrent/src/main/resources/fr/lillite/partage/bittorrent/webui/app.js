// LE-28..LE-35 : la page web de Partage P2P. Aucune bibliothèque, aucun script en ligne (CSP
// « script-src 'self' ») ; tout texte venu du téléphone passe par textContent, jamais interprété comme du HTML.
// Elle parle l'API compatible qBittorrent (/api/v2, lot 4a) et quelques routes à elle (/api/ui).
(function () {
  'use strict';

  // ---------- Outils ----------
  const $ = (sel, root) => (root || document).querySelector(sel);
  const store = {
    // un texte enregistré sans guillemets par une ancienne page (thème) est lu tel quel
    get: (k, d) => {
      let v = null;
      try { v = localStorage.getItem('pp.' + k); return v === null ? d : JSON.parse(v); } catch (e) { return v && typeof d === 'string' ? v : d; }
    },
    set: (k, v) => { try { localStorage.setItem('pp.' + k, JSON.stringify(v)); } catch (e) { /* navigation privée */ } },
  };

  /** Un élément : attributs (on* = écouteur, class, text, html interdit), enfants (texte ou nœuds). */
  function el(tag, attrs, ...kids) {
    const e = document.createElement(tag);
    for (const [k, v] of Object.entries(attrs || {})) {
      if (v === undefined || v === null || v === false) continue;
      if (k.startsWith('on') && typeof v === 'function') e.addEventListener(k.slice(2), v);
      else if (k === 'class') e.className = v;
      else if (k === 'text') e.textContent = v;
      // CSSOM, never a style attribute: the CSP has no 'unsafe-inline' for styles
      else if (k === 'style') for (const [n, x] of Object.entries(v)) e.style.setProperty(n, x);
      else if (k in e && typeof v !== 'string') e[k] = v;
      else e.setAttribute(k, v === true ? '' : v);
    }
    for (const kid of kids.flat(Infinity)) if (kid !== null && kid !== undefined && kid !== false) e.append(kid instanceof Node ? kid : String(kid));
    return e;
  }

  let words = {};
  /** Le texte de [key] dans la langue de la page, avec {0}, {1}… remplacés. */
  function t(key, ...args) {
    const w = words[key] !== undefined ? words[key] : key;
    return w.replace(/\{(\d+)\}/g, (m, i) => (args[i] !== undefined ? args[i] : m));
  }

  const S = {
    session: null, lang: 'fr', tab: store.get('tab', 'torrents'),
    rid: 0, torrents: {}, categories: {}, tags: [], trackers: {}, server: {},
    selected: new Set(), sort: store.get('sort', { col: 'added_on', desc: true }),
    filter: store.get('filter', { state: 'all', category: '*', tag: '*', tracker: '*' }), query: '',
    history: new Map(), detail: null, timer: null, failures: 0,
  };

  const nf = () => new Intl.NumberFormat(S.lang === 'fr' ? 'fr-FR' : 'en-GB', { maximumFractionDigits: 1 });
  function size(b) {
    if (b === undefined || b === null || b < 0) return '—';
    const u = S.lang === 'fr' ? ['o', 'Kio', 'Mio', 'Gio', 'Tio', 'Pio'] : ['B', 'KiB', 'MiB', 'GiB', 'TiB', 'PiB'];
    let i = 0; let v = b;
    while (v >= 1024 && i < u.length - 1) { v /= 1024; i++; }
    return nf().format(i ? v : Math.round(v)) + '\u00a0' + u[i];
  }
  const speed = b => size(b) + '/s';
  function eta(s) {
    if (s === undefined || s === null || s < 0 || s >= 8640000) return '∞';
    const d = Math.floor(s / 86400); const h = Math.floor(s % 86400 / 3600); const m = Math.floor(s % 3600 / 60);
    if (d) return t('etaDays', d, h);
    if (h) return t('etaHours', h, m);
    if (m) return t('etaMinutes', m);
    return t('etaSeconds', Math.max(0, Math.floor(s)));
  }
  const date = sec => (sec && sec > 0 ? new Date(sec * 1000).toLocaleString(S.lang === 'fr' ? 'fr-FR' : 'en-GB') : '—');
  const dateMs = ms => (ms ? new Date(ms).toLocaleString(S.lang === 'fr' ? 'fr-FR' : 'en-GB') : '—');
  const pct = p => nf().format(Math.floor((p || 0) * 1000) / 10) + '\u00a0%';
  const bar = p => el('span', { class: 'bar', role: 'img', 'aria-label': pct(p) }, el('span', { style: { width: Math.round((p || 0) * 100) + '%' } }));

  function toast(msg, err) {
    const box = $('#toast');
    const d = el('div', { class: err ? 'err' : '', text: msg });
    box.append(d);
    setTimeout(() => d.remove(), err ? 7000 : 3500);
  }

  /** Un appel : GET avec paramètres, ou POST en formulaire ; 401/403 sans session = retour à la connexion. */
  async function api(path, params, opts) {
    const o = opts || {};
    const method = o.method || (params ? 'POST' : 'GET');
    let url = path; let body;
    if (params instanceof FormData) body = params;
    else if (params && method === 'POST') body = new URLSearchParams(params);
    else if (params) url += '?' + new URLSearchParams(params);
    const r = await fetch(url, { method, body, credentials: 'same-origin', headers: o.headers });
    if ((r.status === 401 || r.status === 403) && !o.keep && !S.session) { location.reload(); throw new Error('session'); }
    const text = await r.text();
    if (!r.ok) throw new Error(text || (r.status + ' ' + r.statusText));
    if (o.text) return text;
    try { return text ? JSON.parse(text) : null; } catch (e) { return text; }
  }
  const act = (path, params, okMsg) => api(path, params).then(r => { if (okMsg) toast(okMsg); refreshSoon(); return r; }).catch(e => { toast(e.message, true); throw e; });

  // ---------- Langue et thème (LE-34) ----------
  async function loadWords() {
    const chosen = store.get('lang', 'auto');
    S.lang = chosen !== 'auto' ? chosen : ((navigator.language || 'fr').toLowerCase().startsWith('fr') ? 'fr' : 'en');
    document.documentElement.lang = S.lang;
    words = await api('/ui/i18n/' + S.lang + '.json', null, { keep: true });
    document.querySelectorAll('[data-i18n]').forEach(e => { e.textContent = t(e.dataset.i18n); });
    document.querySelectorAll('[data-i18n-aria]').forEach(e => e.setAttribute('aria-label', t(e.dataset.i18nAria)));
    $('#lang').value = chosen;
  }
  function applyTheme() {
    const th = store.get('theme', 'system');
    document.documentElement.dataset.theme = th;
    $('#theme').value = th;
  }

  // ---------- Onglets ----------
  const TABS = [
    ['torrents', 'tabTorrents', () => true],
    ['emule', 'tabEmule', () => S.session.emule],
    ['rss', 'tabRss', () => S.session.qbt],
    ['search', 'tabSearch', () => S.session.qbt],
    // the creator's routes are the administrator's, and a link is a key no reader may see
    ['create', 'tabCreate', () => S.session.qbt && S.session.admin],
    ['shares', 'tabShares', () => S.session.shares && S.session.write],
    ['settings', 'tabSettings', () => S.session.admin && S.session.qbt],
  ];
  const PANELS = {};
  function buildTabs() {
    const list = $('#tabs');
    list.replaceChildren();
    const shown = TABS.filter(x => x[2]());
    if (!shown.some(x => x[0] === S.tab)) S.tab = 'torrents';
    for (const [id, key] of shown) {
      list.append(el('button', {
        role: 'tab', id: 'tab-' + id, type: 'button', 'aria-controls': 'panel-' + id,
        'aria-selected': String(S.tab === id), tabindex: S.tab === id ? '0' : '-1', text: t(key),
        onclick: () => openTab(id),
        onkeydown: ev => {
          const tabs = [...list.querySelectorAll('[role=tab]')];
          const i = tabs.indexOf(ev.currentTarget);
          let n = null;
          if (ev.key === 'ArrowRight') n = (i + 1) % tabs.length;
          if (ev.key === 'ArrowLeft') n = (i - 1 + tabs.length) % tabs.length;
          if (ev.key === 'Home') n = 0;
          if (ev.key === 'End') n = tabs.length - 1;
          if (n !== null) { ev.preventDefault(); tabs[n].focus(); tabs[n].click(); }
        },
      }));
    }
    for (const [id] of TABS) $('#panel-' + id).hidden = id !== S.tab;
  }
  function openTab(id) {
    S.tab = id; store.set('tab', id);
    document.querySelectorAll('#tabs [role=tab]').forEach(b => {
      const on = b.id === 'tab-' + id;
      b.setAttribute('aria-selected', String(on)); b.tabIndex = on ? 0 : -1;
    });
    for (const [p] of TABS) $('#panel-' + p).hidden = p !== id;
    (PANELS[id] || (() => {}))();
  }

  // ---------- Liste des torrents (LE-28) ----------
  const COLUMNS = [
    ['name', 'colName'], ['size', 'colSize', 'num'], ['progress', 'colProgress'], ['state', 'colState'],
    ['dlspeed', 'colDown', 'num'], ['upspeed', 'colUp', 'num'], ['eta', 'colEta', 'num'], ['ratio', 'colRatio', 'num'],
    ['num_seeds', 'colSeeds', 'num'], ['num_leechs', 'colPeers', 'num'], ['category', 'colCategory'], ['tags', 'colTags'],
    ['added_on', 'colAdded'], ['completion_on', 'colCompleted'], ['tracker', 'colTracker'], ['downloaded', 'colDownloaded', 'num'],
    ['uploaded', 'colUploaded', 'num'], ['amount_left', 'colLeft', 'num'], ['availability', 'colAvailability', 'num'],
    ['priority', 'colQueue', 'num'], ['save_path', 'colSavePath'],
  ];
  const DEFAULT_COLS = ['name', 'size', 'progress', 'state', 'dlspeed', 'upspeed', 'eta', 'ratio', 'num_seeds', 'num_leechs'];
  let shownCols = store.get('cols', DEFAULT_COLS).filter(c => COLUMNS.some(x => x[0] === c));
  if (!shownCols.includes('name')) shownCols.unshift('name');

  const STATES = {
    downloading: ['downloading', 'metaDL', 'forcedMetaDL', 'forcedDL', 'stalledDL', 'queuedDL', 'checkingDL', 'allocating'],
    seeding: ['uploading', 'forcedUP', 'stalledUP', 'queuedUP', 'checkingUP'],
    completed: ['uploading', 'forcedUP', 'stalledUP', 'queuedUP', 'checkingUP', 'stoppedUP', 'pausedUP'],
    stopped: ['stoppedDL', 'stoppedUP', 'pausedDL', 'pausedUP'],
    active: null, inactive: null,
    stalled: ['stalledDL', 'stalledUP'],
    checking: ['checkingDL', 'checkingUP', 'checkingResumeData', 'moving'],
    errored: ['error', 'missingFiles'],
  };
  function inState(x, f) {
    if (f === 'all') return true;
    if (f === 'active') return (x.dlspeed || 0) + (x.upspeed || 0) > 0;
    if (f === 'inactive') return (x.dlspeed || 0) + (x.upspeed || 0) === 0;
    return (STATES[f] || []).includes(x.state);
  }
  function hostOf(u) { try { return new URL(u).hostname; } catch (e) { return ''; } }

  function visibleTorrents() {
    const q = S.query.trim().toLowerCase();
    const f = S.filter;
    const list = Object.entries(S.torrents).map(([hash, x]) => Object.assign({ hash }, x)).filter(x =>
      inState(x, f.state) &&
      (f.category === '*' || (x.category || '') === f.category) &&
      (f.tag === '*' || (x.tags || '').split(',').map(s => s.trim()).includes(f.tag)) &&
      (f.tracker === '*' || hostOf(x.tracker) === f.tracker) &&
      (!q || (x.name || '').toLowerCase().includes(q) || x.hash.includes(q)));
    const { col, desc } = S.sort;
    list.sort((a, b) => {
      const va = a[col]; const vb = b[col];
      const c = typeof va === 'number' && typeof vb === 'number' ? va - vb : String(va || '').localeCompare(String(vb || ''), S.lang);
      return desc ? -c : c;
    });
    return list;
  }

  function cell(x, c) {
    switch (c) {
      case 'name': return el('td', { class: 'name', text: x.name });
      case 'size': return el('td', { class: 'num', text: size(x.size) });
      case 'progress': return el('td', {}, bar(x.progress), ' ', pct(x.progress));
      case 'state': return el('td', { class: ['error', 'missingFiles'].includes(x.state) ? 'state-error' : '', text: t('state_' + x.state) });
      case 'dlspeed': return el('td', { class: 'num', text: speed(x.dlspeed) });
      case 'upspeed': return el('td', { class: 'num', text: speed(x.upspeed) });
      case 'eta': return el('td', { class: 'num', text: eta(x.eta) });
      case 'ratio': return el('td', { class: 'num', text: (x.ratio || 0).toFixed(2) });
      case 'num_seeds': return el('td', { class: 'num', text: (x.num_seeds || 0) + ' (' + (x.num_complete || 0) + ')' });
      case 'num_leechs': return el('td', { class: 'num', text: (x.num_leechs || 0) + ' (' + (x.num_incomplete || 0) + ')' });
      case 'category': return el('td', { text: x.category || '' });
      case 'tags': return el('td', {}, (x.tags || '').split(',').map(s => s.trim()).filter(Boolean).map(s => el('span', { class: 'chip', text: s })));
      case 'added_on': return el('td', { text: date(x.added_on) });
      case 'completion_on': return el('td', { text: date(x.completion_on) });
      case 'tracker': return el('td', { text: hostOf(x.tracker) });
      case 'downloaded': return el('td', { class: 'num', text: size(x.downloaded) });
      case 'uploaded': return el('td', { class: 'num', text: size(x.uploaded) });
      case 'amount_left': return el('td', { class: 'num', text: size(x.amount_left) });
      case 'availability': return el('td', { class: 'num', text: x.availability >= 0 ? nf().format(x.availability) : '—' });
      case 'priority': return el('td', { class: 'num', text: x.priority > 0 ? x.priority : '*' });
      case 'save_path': return el('td', { text: x.save_path || '' });
      default: return el('td');
    }
  }

  function renderTorrents() {
    const panel = $('#panel-torrents');
    if (!panel.dataset.built) buildTorrentPanel(panel);
    const list = visibleTorrents();
    for (const h of [...S.selected]) if (!S.torrents[h]) S.selected.delete(h);
    const head = el('tr', {},
      el('th', { scope: 'col' }, el('input', {
        type: 'checkbox', 'aria-label': t('selectAll'), checked: list.length > 0 && list.every(x => S.selected.has(x.hash)),
        onchange: ev => { list.forEach(x => (ev.target.checked ? S.selected.add(x.hash) : S.selected.delete(x.hash))); renderTorrents(); },
      })),
      shownCols.map(c => {
        const col = COLUMNS.find(x => x[0] === c);
        const sorted = S.sort.col === c;
        return el('th', { scope: 'col', class: col[2] || '', 'aria-sort': sorted ? (S.sort.desc ? 'descending' : 'ascending') : 'none' },
          el('button', {
            class: 'sort', type: 'button', text: t(col[1]) + (sorted ? (S.sort.desc ? ' ↓' : ' ↑') : ''),
            onclick: () => { S.sort = { col: c, desc: sorted ? !S.sort.desc : c !== 'name' }; store.set('sort', S.sort); renderTorrents(); },
          }));
      }));
    const rows = list.map(x => {
      const tr = el('tr', {
        'aria-selected': String(S.selected.has(x.hash)), tabindex: '0', 'data-hash': x.hash,
        onclick: ev => { if (ev.target.tagName !== 'INPUT') openDetail(x.hash); },
        onkeydown: ev => { if (ev.key === 'Enter') openDetail(x.hash); if (ev.key === ' ' && ev.target === tr) { ev.preventDefault(); toggleSel(x.hash); } },
      },
      el('td', {}, el('input', { type: 'checkbox', 'aria-label': t('selectOne', x.name), checked: S.selected.has(x.hash), onchange: () => toggleSel(x.hash) })),
      shownCols.map(c => { const td = cell(x, c); td.dataset.label = t(COLUMNS.find(y => y[0] === c)[1]); return td; }));
      return tr;
    });
    const table = $('#torrent-table');
    table.replaceChildren(el('caption', { class: 'visually-hidden', text: t('tabTorrents') }), el('thead', {}, head),
      el('tbody', {}, rows.length ? rows : el('tr', {}, el('td', { class: 'empty', colspan: String(shownCols.length + 1), text: t('noTorrent') }))));
    $('#count').textContent = t('countShown', list.length, Object.keys(S.torrents).length);
    renderGroup();
    renderFilters();
  }
  function toggleSel(h) { if (S.selected.has(h)) S.selected.delete(h); else S.selected.add(h); renderTorrents(); }

  function buildTorrentPanel(panel) {
    panel.dataset.built = '1';
    const search = el('input', {
      type: 'search', id: 'tsearch', placeholder: t('searchTorrents'), 'aria-label': t('searchTorrents'),
      oninput: ev => { S.query = ev.target.value; renderTorrents(); },
    });
    panel.append(
      el('h2', { class: 'visually-hidden', text: t('tabTorrents') }),
      el('div', { class: 'toolbar' },
        el('div', { class: 'grow' }, search),
        el('span', { id: 'filters', class: 'toolbar' }),
        el('button', { type: 'button', text: t('columns'), onclick: columnsDialog }),
        S.session.write ? el('button', { type: 'button', class: 'primary', id: 'add', text: t('add'), onclick: () => addDialog() }) : null,
        el('span', { id: 'count', class: 'muted', role: 'status' })),
      el('div', { id: 'group', class: 'group-actions', hidden: true }),
      el('div', { class: 'table-wrap' }, el('table', { id: 'torrent-table', class: 'cards' })));
  }

  function renderFilters() {
    const box = $('#filters');
    if (!box) return;
    const keep = document.activeElement && box.contains(document.activeElement) ? document.activeElement.id : null;
    const sel = (id, label, value, options, on) => el('label', {}, el('span', { class: 'visually-hidden', text: label }),
      el('select', { id, onchange: ev => on(ev.target.value) }, options.map(([v, l]) => el('option', { value: v, selected: v === value, text: l }))));
    const set = (k, v) => { S.filter[k] = v; store.set('filter', S.filter); renderTorrents(); };
    const trackers = [...new Set(Object.values(S.torrents).map(x => hostOf(x.tracker)).filter(Boolean))].sort();
    box.replaceChildren(
      sel('f-state', t('filterState'), S.filter.state, Object.keys(STATES).concat([]).reduce((a, k) => a.concat([[k, t('filter_' + k)]]), [['all', t('filter_all')]]), v => set('state', v)),
      sel('f-cat', t('filterCategory'), S.filter.category, [['*', t('allCategories')], ['', t('noCategory')]].concat(Object.keys(S.categories).sort().map(c => [c, c])), v => set('category', v)),
      sel('f-tag', t('filterTag'), S.filter.tag, [['*', t('allTags')]].concat(S.tags.slice().sort().map(c => [c, c])), v => set('tag', v)),
      sel('f-tracker', t('filterTracker'), S.filter.tracker, [['*', t('allTrackers')]].concat(trackers.map(c => [c, c])), v => set('tracker', v)));
    if (keep) { const k = document.getElementById(keep); if (k) k.focus(); }
  }

  function renderGroup() {
    const box = $('#group');
    if (!box) return;
    const n = S.selected.size;
    box.hidden = n === 0;
    if (!n) return;
    const hashes = () => [...S.selected].join('|');
    const b = (key, fn, cls) => el('button', { type: 'button', class: cls || '', text: t(key), onclick: fn });
    const w = S.session.write;
    // without the qBittorrent API: one action of the phone's own routes per transfer selected
    const each = d => Promise.all([...S.selected].map(id => api('/api/action', { id, do: d }))).then(() => toast(t('saved')), e => toast(e.message, true)).then(sync);
    const legacy = [['pause', 'emule_pause'], ['resume', 'emule_resume'], ['recheck', 'recheck'], ['remove', 'emule_remove']].map(([d, k]) => b(k, () => each(d)))
      // erasing the files is never one tap: asked first, as in the eMule list
      .concat(b('emule_delete', () => confirmDialog(t('emule_delete'), t('deleteText'), 'delete', () => each('delete'), true), 'danger'));
    box.replaceChildren(el('strong', { text: t('selected', n) }),
      w && !S.session.qbt ? legacy : w ? [
        b('start', () => act('/api/v2/torrents/start', { hashes: hashes() })),
        b('stop', () => act('/api/v2/torrents/stop', { hashes: hashes() })),
        b('forceStart', () => act('/api/v2/torrents/setForceStart', { hashes: hashes(), value: 'true' })),
        b('recheck', () => act('/api/v2/torrents/recheck', { hashes: hashes() })),
        b('reannounce', () => act('/api/v2/torrents/reannounce', { hashes: hashes() })),
        b('queueTop', () => act('/api/v2/torrents/topPrio', { hashes: hashes() })),
        b('queueBottom', () => act('/api/v2/torrents/bottomPrio', { hashes: hashes() })),
        b('setCategory', () => categoryDialog(hashes())),
        b('addTags', () => tagsDialog(hashes())),
        b('delete', () => deleteDialog(hashes(), n), 'danger'),
      ] : el('span', { class: 'muted', text: t('readOnly') }),
      b('clearSelection', () => { S.selected.clear(); renderTorrents(); }));
  }

  // ---------- Fenêtres ----------
  function dialog(title, body, actions, onClose) {
    const d = $('#dlg');
    if (d.open) d.close();
    d.replaceChildren(
      el('div', { class: 'dlg-head' }, el('h2', { id: 'dlg-title', text: title }), el('button', { type: 'button', text: t('close'), onclick: () => d.close() })),
      el('div', { class: 'dlg-body' }, body),
      actions && actions.length ? el('div', { class: 'dlg-foot' }, actions) : null);
    d.onclose = () => { if (onClose) onClose(); };
    d.showModal();
    return d;
  }
  function confirmDialog(title, text, okKey, onOk, danger) {
    const d = dialog(title, el('p', { text }), [
      el('button', { type: 'button', text: t('cancel'), onclick: () => d.close() }),
      el('button', { type: 'button', class: danger ? 'danger' : 'primary', text: t(okKey), onclick: () => { d.close(); onOk(); } }),
    ]);
  }
  function deleteDialog(hashes, n) {
    const files = el('input', { type: 'checkbox', id: 'del-files' });
    const d = dialog(t('deleteTitle', n), el('div', {}, el('p', { text: t('deleteText') }), el('label', {}, files, t('deleteFiles'))), [
      el('button', { type: 'button', text: t('cancel'), onclick: () => d.close() }),
      el('button', { type: 'button', class: 'danger', text: t('delete'), onclick: () => { d.close(); act('/api/v2/torrents/delete', { hashes, deleteFiles: String(files.checked) }, t('deleted')); S.selected.clear(); } }),
    ]);
  }
  function categoryDialog(hashes) {
    const input = el('input', { list: 'cat-list', id: 'cat-input', 'aria-label': t('category') });
    const d = dialog(t('setCategory'), el('div', {}, el('label', { for: 'cat-input', text: t('categoryHelp') }), input,
      el('datalist', { id: 'cat-list' }, Object.keys(S.categories).map(c => el('option', { value: c })))), [
      el('button', { type: 'button', text: t('cancel'), onclick: () => d.close() }),
      el('button', {
        type: 'button', class: 'primary', text: t('apply'), onclick: async () => {
          const c = input.value.trim();
          if (c && !S.categories[c]) await api('/api/v2/torrents/createCategory', { category: c }).catch(e => toast(e.message, true));
          d.close(); act('/api/v2/torrents/setCategory', { hashes, category: c });
        },
      }),
    ]);
  }
  function tagsDialog(hashes) {
    const input = el('input', { id: 'tags-input', 'aria-label': t('tags') });
    const d = dialog(t('addTags'), el('div', {}, el('label', { for: 'tags-input', text: t('tagsHelp') }), input,
      el('p', {}, S.tags.map(tag => el('button', { type: 'button', class: 'chip', text: tag, onclick: () => { input.value = (input.value ? input.value + ',' : '') + tag; } })))), [
      el('button', { type: 'button', text: t('cancel'), onclick: () => d.close() }),
      el('button', { type: 'button', class: 'primary', text: t('apply'), onclick: () => { d.close(); act('/api/v2/torrents/addTags', { hashes, tags: input.value }); } }),
    ]);
  }
  function columnsDialog() {
    const boxes = COLUMNS.map(([c, key]) => el('label', {}, el('input', { type: 'checkbox', value: c, checked: shownCols.includes(c), disabled: c === 'name' }), t(key)));
    const d = dialog(t('columns'), el('div', { class: 'cols' }, boxes), [
      el('button', { type: 'button', text: t('reset'), onclick: () => { shownCols = DEFAULT_COLS.slice(); store.set('cols', shownCols); d.close(); renderTorrents(); } }),
      el('button', {
        type: 'button', class: 'primary', text: t('apply'), onclick: () => {
          shownCols = boxes.map(l => l.querySelector('input')).filter(i => i.checked).map(i => i.value);
          store.set('cols', shownCols); d.close(); renderTorrents();
        },
      }),
    ]);
  }

  // ---------- Ajout (LE-30) ----------
  function addDialog(files) {
    const chosen = [];
    const listing = el('ul', { class: 'list', 'aria-live': 'polite' });
    const addFiles = fl => { for (const f of fl) if (/\.torrent$/i.test(f.name)) chosen.push(f); listing.replaceChildren(...chosen.map(f => el('li', { text: f.name + ' — ' + size(f.size) }))); };
    const fileInput = el('input', { type: 'file', id: 'add-file', accept: '.torrent,application/x-bittorrent', multiple: true, onchange: ev => addFiles(ev.target.files) });
    const drop = el('div', {
      class: 'drop', ondragover: ev => { ev.preventDefault(); drop.classList.add('over'); }, ondragleave: () => drop.classList.remove('over'),
      ondrop: ev => { ev.preventDefault(); drop.classList.remove('over'); addFiles(ev.dataTransfer.files); },
    }, t('dropHere'), ' ', el('label', { class: 'button', for: 'add-file', text: t('chooseFiles') }), fileInput);
    fileInput.classList.add('visually-hidden');
    const urls = el('textarea', { id: 'add-urls', placeholder: t('addUrlsHint') });
    const f = (id, label, input) => el('label', { for: id }, label, input);
    const chk = (id, label, on) => el('label', { class: 'check' }, el('input', { type: 'checkbox', id, checked: !!on }), label);
    const opts = el('div', { class: 'form-grid' },
      f('o-path', t('savePath'), el('input', { id: 'o-path', placeholder: S.server.default_save_path || '' })),
      f('o-cat', t('category'), el('input', { id: 'o-cat', list: 'o-cats' })),
      el('datalist', { id: 'o-cats' }, Object.keys(S.categories).map(c => el('option', { value: c }))),
      f('o-tags', t('tags'), el('input', { id: 'o-tags', placeholder: t('tagsHelp') })),
      f('o-rename', t('rename'), el('input', { id: 'o-rename' })),
      f('o-layout', t('contentLayout'), el('select', { id: 'o-layout' }, ['Original', 'Subfolder', 'NoSubfolder'].map(v => el('option', { value: v, text: t('layout_' + v) })))),
      f('o-stopcond', t('stopCondition'), el('select', { id: 'o-stopcond' }, ['None', 'MetadataReceived', 'FilesChecked'].map(v => el('option', { value: v, text: t('stop_' + v) })))),
      f('o-dl', t('dlLimitKib'), el('input', { id: 'o-dl', type: 'number', min: '0' })),
      f('o-up', t('upLimitKib'), el('input', { id: 'o-up', type: 'number', min: '0' })),
      f('o-ratio', t('ratioLimit'), el('input', { id: 'o-ratio', type: 'number', min: '-2', step: '0.01' })),
      f('o-seedtime', t('seedTimeLimit'), el('input', { id: 'o-seedtime', type: 'number', min: '-2' })),
      chk('o-stopped', t('addStopped')), chk('o-skip', t('skipChecking')), chk('o-seq', t('sequential')),
      chk('o-firstlast', t('firstLast')), chk('o-tmm', t('autoTmm')), chk('o-top', t('addTop')));
    const d = dialog(t('addTitle'), el('div', {}, el('label', { for: 'add-urls', text: t('addUrls') }), urls, el('p'), drop, listing, el('h3', { text: t('options') }), opts), [
      el('button', { type: 'button', text: t('cancel'), onclick: () => d.close() }),
      el('button', {
        type: 'button', class: 'primary', id: 'add-go', text: t('add'), onclick: async () => {
          const fd = new FormData();
          const v = id => $('#' + id, d).value.trim();
          const c = id => $('#' + id, d).checked;
          if (urls.value.trim()) fd.append('urls', urls.value.trim());
          chosen.forEach(file => fd.append('torrents', file, file.name));
          if (!urls.value.trim() && !chosen.length) { toast(t('addNothing'), true); return; }
          if (v('o-path')) fd.append('savepath', v('o-path'));
          if (v('o-cat')) fd.append('category', v('o-cat'));
          if (v('o-tags')) fd.append('tags', v('o-tags'));
          if (v('o-rename')) fd.append('rename', v('o-rename'));
          fd.append('contentLayout', v('o-layout'));
          if (v('o-stopcond') !== 'None') fd.append('stopCondition', v('o-stopcond'));
          if (v('o-dl')) fd.append('dlLimit', String(Number(v('o-dl')) * 1024));
          if (v('o-up')) fd.append('upLimit', String(Number(v('o-up')) * 1024));
          if (v('o-ratio')) fd.append('ratioLimit', v('o-ratio'));
          if (v('o-seedtime')) fd.append('seedingTimeLimit', v('o-seedtime'));
          [['o-stopped', 'stopped'], ['o-skip', 'skip_checking'], ['o-seq', 'sequentialDownload'], ['o-firstlast', 'firstLastPiecePrio'], ['o-tmm', 'autoTMM'], ['o-top', 'addToTopOfQueue']]
            .forEach(([id, k]) => fd.append(k, String(c(id))));
          if (c('o-stopped')) fd.append('paused', 'true');
          try {
            const r = await api('/api/v2/torrents/add', fd);
            const ok = r && typeof r === 'object' ? (r.success_count || 0) + (r.pending_count || 0) : 1;
            const bad = r && typeof r === 'object' ? r.failure_count || 0 : 0;
            toast(bad ? t('addPartly', ok, bad) : t('added', ok), bad > 0);
            d.close(); refreshSoon();
          } catch (e) { toast(e.message, true); }
        },
      }),
    ]);
    if (files) addFiles(files);
  }

  // ---------- Détail (LE-29) ----------
  const DETAIL_TABS = ['general', 'trackers', 'peers', 'webseeds', 'files', 'pieces', 'speed'];
  // a page address from a search engine: only http and https, never a « javascript: » or « data: » one
  function webLink(u) {
    try { const p = new URL(u, location.href).protocol; return p === 'http:' || p === 'https:' ? u : null; } catch (e) { return null; }
  }

  // without the qBittorrent API: the actions the phone's own routes give, as for eMule
  function legacyDialog(id) {
    const x = S.torrents[id] || {};
    const run = d => act('/api/action', { id, do: d }).then(() => { $('#dlg').close(); }).catch(() => {});
    const go = d => d === 'delete' ? confirmDialog(t('emule_delete'), t('deleteText'), 'delete', () => run(d), true) : run(d);
    const actions = S.session.write ? [['pause', 'emule_pause'], ['resume', 'emule_resume'], ['recheck', 'recheck'], ['remove', 'emule_remove'], ['delete', 'emule_delete']]
      .map(([d, k]) => el('button', { type: 'button', class: d === 'delete' ? 'danger' : '', text: t(k), onclick: () => go(d) })) : [];
    dialog(x.name || id, el('dl', { class: 'props' },
      el('dt', { text: t('propState') }), el('dd', { text: t('state_' + x.state) }),
      el('dt', { text: t('propProgress') }), el('dd', { text: pct(x.progress) }),
      el('dt', { text: t('propSize') }), el('dd', { text: size(x.size) })), actions);
  }

  function openDetail(hash) {
    if (!S.session.qbt) { legacyDialog(hash); return; }
    S.detail = { hash, tab: store.get('detailTab', 'general'), peersRid: 0, peers: {} };
    const tabs = el('div', { role: 'tablist', class: 'sub', 'aria-label': t('detail') }, DETAIL_TABS.map(k => el('button', {
      role: 'tab', type: 'button', id: 'dt-' + k, 'aria-selected': String(S.detail.tab === k), 'aria-controls': 'detail-body', text: t('detail_' + k),
      onclick: () => { S.detail.tab = k; store.set('detailTab', k); tabs.querySelectorAll('[role=tab]').forEach(b => b.setAttribute('aria-selected', String(b.id === 'dt-' + k))); renderDetail(); },
    })));
    const x = S.torrents[hash] || {};
    const actions = S.session.write ? [
      el('button', { type: 'button', text: t('start'), onclick: () => act('/api/v2/torrents/start', { hashes: hash }) }),
      el('button', { type: 'button', text: t('stop'), onclick: () => act('/api/v2/torrents/stop', { hashes: hash }) }),
      el('button', { type: 'button', text: t('recheck'), onclick: () => act('/api/v2/torrents/recheck', { hashes: hash }) }),
      el('button', { type: 'button', text: t('reannounce'), onclick: () => act('/api/v2/torrents/reannounce', { hashes: hash }) }),
      el('button', { type: 'button', class: 'danger', text: t('delete'), onclick: () => deleteDialog(hash, 1) }),
    ] : [];
    dialog(x.name || hash, el('div', {}, tabs, el('div', { id: 'detail-body', role: 'tabpanel', 'aria-live': 'off' })), actions, () => { S.detail = null; });
    renderDetail();
  }
  /** [auto] : refaite toute seule pour suivre le téléphone, jamais par-dessus une saisie. */
  async function renderDetail(auto) {
    if (!S.detail || (auto === true && typing())) return;
    const { hash, tab } = S.detail;
    const body = $('#detail-body');
    if (!body) return;
    try {
      if (tab === 'general') {
        const p = await api('/api/v2/torrents/properties', { hash }, { method: 'GET' });
        const x = S.torrents[hash] || {};
        const rows = [
          ['propState', t('state_' + x.state)], ['propProgress', pct(x.progress)], ['propSize', size(p.total_size)],
          ['propDownloaded', size(p.total_downloaded)], ['propUploaded', size(p.total_uploaded)], ['propRatio', (p.share_ratio || 0).toFixed(2)],
          ['propDown', speed(p.dl_speed) + ' (' + t('average') + ' ' + speed(p.dl_speed_avg) + ')'], ['propUp', speed(p.up_speed) + ' (' + t('average') + ' ' + speed(p.up_speed_avg) + ')'],
          ['propEta', eta(p.eta)], ['propSeeds', (p.seeds || 0) + ' / ' + (p.seeds_total || 0)], ['propPeers', (p.peers || 0) + ' / ' + (p.peers_total || 0)],
          ['propPieces', (p.pieces_have || 0) + ' / ' + (p.pieces_num || 0) + ' × ' + size(p.piece_size)], ['propWasted', size(p.total_wasted)],
          ['propAdded', date(p.addition_date)], ['propCompleted', date(p.completion_date)], ['propCreated', date(p.creation_date)],
          ['propCreatedBy', p.created_by || '—'], ['propComment', p.comment || '—'], ['propSavePath', p.save_path || '—'],
          ['propHash', p.infohash_v1 || '—'], ['propHashV2', p.infohash_v2 || '—'], ['propPrivate', p.is_private ? t('yes') : t('no')],
          ['propReannounce', eta(p.reannounce)], ['propTimeActive', eta(p.time_elapsed)], ['propSeedingTime', eta(p.seeding_time)],
        ];
        body.replaceChildren(el('dl', { class: 'props' }, rows.map(([k, v]) => [el('dt', { text: t(k) }), el('dd', { text: v })])));
      } else if (tab === 'trackers') {
        const list = await api('/api/v2/torrents/trackers', { hash }, { method: 'GET' });
        // commencée pendant l'attente de la réponse
        if (auto === true && typing()) return;
        body.replaceChildren(table(['trUrl', 'trStatus', 'trTier', 'trPeers', 'trSeeds', 'trLeeches', 'trMessage'],
          list.map(x => [x.url, t('tracker_' + x.status), x.tier, x.num_peers, x.num_seeds, x.num_leeches, x.msg])),
        S.session.write ? addTrackers(hash) : null);
      } else if (tab === 'peers') {
        const r = await api('/api/v2/sync/torrentPeers', { hash, rid: S.detail.peersRid }, { method: 'GET' });
        if (r.full_update) S.detail.peers = {};
        S.detail.peersRid = r.rid || 0;
        for (const [k, v] of Object.entries(r.peers || {})) S.detail.peers[k] = Object.assign(S.detail.peers[k] || {}, v);
        for (const k of r.peers_removed || []) delete S.detail.peers[k];
        const list = Object.entries(S.detail.peers).sort((a, b) => (b[1].dl_speed || 0) - (a[1].dl_speed || 0));
        body.replaceChildren(table(['peAddress', 'peClient', 'peFlags', 'peProgress', 'peDown', 'peUp', 'peConnection', 'peCountry'],
          list.map(([k, x]) => [k, x.client, x.flags, pct(x.progress), speed(x.dl_speed), speed(x.up_speed), x.connection, x.country || x.country_code || ''])));
      } else if (tab === 'webseeds') {
        const list = await api('/api/v2/torrents/webseeds', { hash }, { method: 'GET' });
        body.replaceChildren(list.length ? el('ul', { class: 'list' }, list.map(x => el('li', { text: x.url }))) : el('p', { class: 'empty', text: t('noWebseed') }));
      } else if (tab === 'files') {
        const list = await api('/api/v2/torrents/files', { hash }, { method: 'GET' });
        body.replaceChildren(fileTree(hash, list));
      } else if (tab === 'pieces') {
        const states = await api('/api/v2/torrents/pieceStates', { hash }, { method: 'GET' });
        const c = el('canvas', { class: 'pieces', width: '1000', height: '28', role: 'img', 'aria-label': t('piecesSummary', states.filter(s => s === 2).length, states.length) });
        const g = c.getContext('2d');
        const css = getComputedStyle(document.documentElement);
        const w = 1000 / Math.max(1, states.length);
        states.forEach((s, i) => { g.fillStyle = s === 2 ? css.getPropertyValue('--bar-fill') : s === 1 ? css.getPropertyValue('--warn') : css.getPropertyValue('--bar'); g.fillRect(i * w, 0, Math.max(w, 1), 28); });
        body.replaceChildren(c, el('p', { class: 'muted', text: t('piecesLegend') }), el('p', { text: t('piecesSummary', states.filter(s => s === 2).length, states.length) }));
      } else if (tab === 'speed') {
        body.replaceChildren(chart(S.history.get(hash) || []));
      }
    } catch (e) {
      body.replaceChildren(el('p', { class: 'state-error', text: e.message }));
    }
  }
  function table(keys, rows) {
    return el('div', { class: 'table-wrap' }, el('table', { class: 'cards' },
      el('thead', {}, el('tr', {}, keys.map(k => el('th', { scope: 'col', text: t(k) })))),
      el('tbody', {}, rows.length ? rows.map(r => el('tr', {}, r.map((v, i) => el('td', { 'data-label': t(keys[i]), class: i === 0 ? 'name' : '', text: v === undefined || v === null ? '' : String(v) })))) :
        el('tr', {}, el('td', { colspan: String(keys.length), class: 'empty', text: t('nothing') })))));
  }
  function addTrackers(hash) {
    const ta = el('textarea', { id: 'new-trackers', 'aria-label': t('addTrackers'), placeholder: t('addTrackersHint') });
    return el('div', { class: 'card' }, el('label', { for: 'new-trackers', text: t('addTrackers') }), ta,
      el('button', { type: 'button', text: t('add'), onclick: () => act('/api/v2/torrents/addTrackers', { hash, urls: ta.value }).then(() => { ta.value = ''; renderDetail(); }) }));
  }

  /** Les fichiers en arbre de dossiers, avec priorité, renommage et lien temporaire pour un fichier fini (LE-35). */
  function fileTree(hash, files) {
    const root = { dirs: {}, files: [] };
    files.forEach(f => {
      const parts = f.name.split('/');
      let n = root;
      parts.slice(0, -1).forEach(p => { n = n.dirs[p] = n.dirs[p] || { dirs: {}, files: [] }; });
      n.files.push(f);
    });
    const prio = f => el('select', {
      'aria-label': t('priorityOf', f.name), disabled: !S.session.write,
      onchange: ev => act('/api/v2/torrents/filePrio', { hash, id: String(f.index), priority: ev.target.value }),
    }, [[0, 'prio0'], [1, 'prio1'], [6, 'prio6'], [7, 'prio7']].map(([v, k]) => el('option', { value: String(v), selected: f.priority === v, text: t(k) })));
    const draw = n => el('ul', { class: 'tree' },
      Object.keys(n.dirs).sort().map(d => el('li', {}, el('details', { open: true }, el('summary', { text: d }), draw(n.dirs[d])))),
      n.files.map(f => el('li', {}, el('div', { class: 'file-row' },
        el('span', { class: 'fname', text: f.name.split('/').pop() }), el('span', { class: 'muted', text: size(f.size) }), bar(f.progress), pct(f.progress), prio(f),
        S.session.write ? el('button', { type: 'button', text: t('rename'), onclick: () => renameDialog(hash, f.name) }) : null,
        S.session.shares && S.session.write && f.progress >= 1 ? el('button', { type: 'button', text: t('shareLink'), onclick: () => shareDialog(hash, f) }) : null))));
    return draw(root);
  }
  function renameDialog(hash, oldPath) {
    const input = el('input', { id: 'rename-input', value: oldPath.split('/').pop() });
    const d = dialog(t('rename'), el('label', { for: 'rename-input' }, t('newName'), input), [
      el('button', { type: 'button', text: t('cancel'), onclick: () => d.close() }),
      el('button', {
        type: 'button', class: 'primary', text: t('apply'), onclick: () => {
          const dir = oldPath.includes('/') ? oldPath.slice(0, oldPath.lastIndexOf('/') + 1) : '';
          d.close(); act('/api/v2/torrents/renameFile', { hash, oldPath, newPath: dir + input.value.trim() });
        },
      }),
    ]);
  }

  /** La courbe de vitesse d'un torrent, des relevés faits par la page (deux par minute environ, 10 min). */
  function chart(points) {
    const W = 600; const H = 200; const pad = 34;
    const max = Math.max(1024, ...points.map(p => Math.max(p.dl, p.up)));
    const x = i => pad + i * (W - pad - 6) / Math.max(1, points.length - 1);
    const y = v => H - 18 - v / max * (H - 34);
    const path = k => points.map((p, i) => (i ? 'L' : 'M') + x(i).toFixed(1) + ' ' + y(p[k]).toFixed(1)).join(' ');
    const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
    svg.setAttribute('viewBox', '0 0 ' + W + ' ' + H); svg.setAttribute('class', 'chart'); svg.setAttribute('role', 'img');
    const last = points[points.length - 1] || { dl: 0, up: 0 };
    svg.setAttribute('aria-label', t('chartSummary', speed(last.dl), speed(last.up), speed(max)));
    const add = (tag, attrs, text) => { const e = document.createElementNS('http://www.w3.org/2000/svg', tag); for (const [k, v] of Object.entries(attrs)) e.setAttribute(k, v); if (text) e.textContent = text; svg.append(e); };
    [0, 0.5, 1].forEach(f => { add('line', { class: 'grid', x1: pad, x2: W - 6, y1: y(max * f), y2: y(max * f) }); add('text', { x: 2, y: y(max * f) + 4 }, size(max * f)); });
    if (points.length > 1) { add('path', { class: 'dl', d: path('dl') }); add('path', { class: 'ul', d: path('up') }); }
    return el('div', {}, svg, el('p', { class: 'muted', text: t('chartLegend') }));
  }

  // ---------- Rafraîchissement par sync/maindata (LE-28) ----------
  async function sync() {
    if (!S.session.qbt) return legacySync();
    const r = await api('/api/v2/sync/maindata', { rid: S.rid }, { method: 'GET' });
    if (r.full_update) { S.torrents = {}; S.categories = {}; S.tags = []; S.trackers = {}; }
    S.rid = r.rid || 0;
    for (const [h, v] of Object.entries(r.torrents || {})) S.torrents[h] = Object.assign(S.torrents[h] || {}, v);
    for (const h of r.torrents_removed || []) { delete S.torrents[h]; S.history.delete(h); }
    for (const [c, v] of Object.entries(r.categories || {})) S.categories[c] = Object.assign(S.categories[c] || {}, v);
    for (const c of r.categories_removed || []) delete S.categories[c];
    if (r.tags) S.tags = [...new Set(S.tags.concat(r.tags))];
    if (r.tags_removed) S.tags = S.tags.filter(x => !r.tags_removed.includes(x));
    if (r.server_state) S.server = Object.assign(S.server, r.server_state);
    const now = Date.now();
    for (const [h, x] of Object.entries(S.torrents)) {
      const hist = S.history.get(h) || [];
      hist.push({ at: now, dl: x.dlspeed || 0, up: x.upspeed || 0 });
      if (hist.length > 300) hist.shift();
      S.history.set(h, hist);
    }
    renderHeader();
  }
  async function legacySync() {
    const s = await api('/api/torrents', null, { method: 'GET' });
    S.legacy = s;
    S.torrents = {};
    s.torrents.filter(x => x.net === 'BitTorrent').forEach(x => {
      S.torrents[x.id] = { name: x.name, size: x.size, progress: x.progress, state: 'legacy_' + x.state, dlspeed: x.down, upspeed: x.up, num_seeds: x.seeds, num_leechs: x.peers, eta: x.eta, ratio: x.ratio };
    });
    S.server = { dl_info_speed: s.down, up_info_speed: s.up, use_alt_speed_limits: s.turtle };
    renderHeader();
  }
  function renderHeader() {
    $('#speeds').textContent = '↓ ' + speed(S.server.dl_info_speed || 0) + ' · ↑ ' + speed(S.server.up_info_speed || 0) +
      (S.server.free_space_on_disk >= 0 ? ' · ' + t('freeSpace', size(S.server.free_space_on_disk)) : '');
    const turtle = $('#turtle');
    turtle.hidden = !S.session.write;
    turtle.setAttribute('aria-pressed', String(!!S.server.use_alt_speed_limits));
  }
  async function tick() {
    clearTimeout(S.timer);
    if (document.visibilityState !== 'visible') return;
    try {
      await sync();
      S.failures = 0;
      if (S.tab === 'torrents') renderTorrents();
      if (S.tab === 'emule') renderEmule();
      if (S.detail && ['general', 'peers', 'speed', 'trackers'].includes(S.detail.tab)) renderDetail(true);
    } catch (e) {
      S.failures++;
      if (S.failures === 3) toast(t('connectionLost'), true);
    }
    S.timer = setTimeout(tick, S.failures ? Math.min(30000, 2000 * S.failures) : 2000);
  }
  /** Des trackers en cours de saisie : la fiche n'est pas refaite, elle effacerait le texte. */
  function typing() {
    const ta = $('#new-trackers');
    return !!ta && (ta === document.activeElement || ta.value !== '');
  }
  function refreshSoon() { clearTimeout(S.timer); S.timer = setTimeout(tick, 300); }

  // ---------- eMule (LE-33) ----------
  function renderEmule() {
    const panel = $('#panel-emule');
    if (!panel.dataset.built) {
      panel.dataset.built = '1';
      const link = el('input', { id: 'ed2k-link', class: 'grow', placeholder: t('ed2kHint'), 'aria-label': t('ed2kHint') });
      panel.append(el('h2', { text: t('tabEmule') }),
        S.session.write ? el('div', { class: 'toolbar' }, el('div', { class: 'grow' }, link),
          el('button', { type: 'button', class: 'primary', text: t('add'), onclick: () => act('/api/add', { link: link.value.trim() }, t('added', 1)).then(() => { link.value = ''; }) })) : null,
        el('div', { id: 'emule-list' }));
    }
    const legacy = S.legacy;
    const draw = s => {
      const rows = s.torrents.filter(x => x.net !== 'BitTorrent');
      const actions = x => (S.session.write ? ['pause', 'resume', 'remove', 'delete'].map(d => el('button', {
        type: 'button', class: d === 'delete' ? 'danger' : '', text: t('emule_' + d),
        onclick: () => (d === 'delete' ? confirmDialog(t('emule_delete'), t('deleteText'), 'delete', () => act('/api/action', { id: x.id, do: d }), true) : act('/api/action', { id: x.id, do: d })),
      })) : []);
      $('#emule-list').replaceChildren(el('div', { class: 'table-wrap' }, el('table', { class: 'cards' },
        el('thead', {}, el('tr', {}, ['colName', 'colNetwork', 'colState', 'colProgress', 'colSize', 'colDown', 'colUp', 'colPeers', 'colActions'].map(k => el('th', { scope: 'col', text: t(k) })))),
        el('tbody', {}, rows.length ? rows.map(x => el('tr', {},
          el('td', { class: 'name', text: x.name }), el('td', { 'data-label': t('colNetwork'), text: x.net }), el('td', { 'data-label': t('colState'), text: t('legacy_' + x.state) }),
          el('td', { 'data-label': t('colProgress') }, bar(x.progress), ' ', pct(x.progress)), el('td', { 'data-label': t('colSize'), text: size(x.size) }),
          el('td', { 'data-label': t('colDown'), text: speed(x.down) }), el('td', { 'data-label': t('colUp'), text: speed(x.up) }),
          el('td', { 'data-label': t('colPeers'), text: x.peers + ' (' + x.seeds + ')' }), el('td', { 'data-label': t('colActions') }, actions(x)))) :
          el('tr', {}, el('td', { colspan: '9', class: 'empty', text: t('noEmule') }))))));
    };
    if (legacy) draw(legacy); else api('/api/torrents', null, { method: 'GET' }).then(s => { S.legacy = s; draw(s); }).catch(e => toast(e.message, true));
    if (S.session.qbt) api('/api/torrents', null, { method: 'GET' }).then(s => { S.legacy = s; }).catch(() => {});
  }

  // ---------- RSS (LE-32) ----------
  async function renderRss() {
    const panel = $('#panel-rss');
    const url = el('input', { id: 'rss-url', type: 'url', placeholder: t('rssUrlHint'), 'aria-label': t('rssUrlHint') });
    let items = {}; let rules = {};
    try {
      items = await api('/api/v2/rss/items', { withData: 'true' }, { method: 'GET' });
      rules = await api('/api/v2/rss/rules', null, { method: 'GET' }).catch(() => ({}));
    } catch (e) { panel.replaceChildren(el('h2', { text: t('tabRss') }), el('p', { class: 'state-error', text: e.message })); return; }
    const feeds = [];
    const walk = (o, path) => { for (const [k, v] of Object.entries(o)) { if (v && typeof v === 'object' && 'uid' in v) feeds.push(Object.assign({ path: path + k }, v)); else if (v && typeof v === 'object') walk(v, path + k + '\\'); } };
    walk(items, '');
    const articles = el('div', { id: 'rss-articles' });
    const showFeed = f => {
      const list = (f.articles || []).slice().sort((a, b) => String(b.date).localeCompare(String(a.date)));
      articles.replaceChildren(el('h3', { text: f.title || f.path }),
        S.session.write ? el('div', { class: 'toolbar' },
          el('button', { type: 'button', text: t('refresh'), onclick: () => act('/api/v2/rss/refreshItem', { itemPath: f.path }, t('refreshing')) }),
          el('button', { type: 'button', text: t('markRead'), onclick: () => act('/api/v2/rss/markAsRead', { itemPath: f.path }).then(renderRss) }),
          el('button', { type: 'button', class: 'danger', text: t('remove'), onclick: () => confirmDialog(t('remove'), f.path, 'remove', () => act('/api/v2/rss/removeItem', { path: f.path }).then(renderRss), true) })) : null,
        list.length ? el('ul', { class: 'list' }, list.map(a => el('li', {},
          el('div', { class: 'file-row' }, el('span', { class: 'fname' + (a.isRead ? ' muted' : ''), text: a.title }), el('span', { class: 'muted', text: a.date || '' }),
            S.session.write && (a.torrentURL || a.link) ? el('button', { type: 'button', text: t('download'), onclick: () => act('/api/v2/torrents/add', { urls: a.torrentURL || a.link }, t('added', 1)) }) : null)))) :
          el('p', { class: 'empty', text: t('noArticle') }));
    };
    panel.replaceChildren(el('h2', { text: t('tabRss') }),
      S.session.write ? el('div', { class: 'toolbar' }, el('div', { class: 'grow' }, url),
        el('button', { type: 'button', class: 'primary', text: t('addFeed'), onclick: () => act('/api/v2/rss/addFeed', { url: url.value.trim(), path: '' }, t('feedAdded')).then(renderRss) }),
        el('button', { type: 'button', text: t('refreshAll'), onclick: () => Promise.all(feeds.map(f => api('/api/v2/rss/refreshItem', { itemPath: f.path }))).then(() => toast(t('refreshing'))) })) : null,
      el('div', { class: 'split' },
        el('div', { class: 'card' }, el('h3', { text: t('feeds') }), feeds.length ? el('ul', { class: 'list' }, feeds.map(f => el('li', {},
          el('button', { type: 'button', class: 'link', text: (f.title || f.path) + ' (' + (f.articles || []).filter(a => !a.isRead).length + ')', onclick: () => showFeed(f) }),
          f.hasError ? el('span', { class: 'state-error', text: ' ' + t('feedError') }) : null))) : el('p', { class: 'empty', text: t('noFeed') }),
        el('h3', { text: t('rules') }), Object.keys(rules).length ? el('ul', { class: 'list' }, Object.entries(rules).map(([name, r]) => el('li', {},
          el('label', {}, el('input', {
            type: 'checkbox', checked: !!r.enabled, disabled: !S.session.write,
            onchange: ev => act('/api/v2/rss/setRule', { ruleName: name, ruleDef: JSON.stringify(Object.assign({}, r, { enabled: ev.target.checked })) }),
          }), name), el('span', { class: 'muted', text: ' ' + (r.mustContain || '') })))) : el('p', { class: 'empty', text: t('noRule') })),
        articles));
    if (feeds.length) showFeed(feeds[0]);
  }

  // ---------- Recherche, avec les extensions Python (LE-32) ----------
  let searchJob = null;
  async function renderSearch() {
    const panel = $('#panel-search');
    let plugins = [];
    try { plugins = await api('/api/v2/search/plugins', null, { method: 'GET' }); } catch (e) {
      panel.replaceChildren(el('h2', { text: t('tabSearch') }), el('p', { class: 'state-error', text: t('searchUnavailable') + ' ' + e.message })); return;
    }
    const pattern = el('input', { type: 'search', id: 'search-pattern', placeholder: t('searchHint'), 'aria-label': t('searchHint') });
    const cats = [...new Set(plugins.flatMap(p => (p.supportedCategories || []).map(c => (typeof c === 'string' ? c : c.id))))];
    const cat = el('select', { id: 'search-cat', 'aria-label': t('category') }, el('option', { value: 'all', text: t('allCategories') }), cats.filter(c => c !== 'all').map(c => el('option', { value: c, text: c })));
    const results = el('div', { id: 'search-results', 'aria-live': 'polite' });
    const status = el('p', { class: 'muted', id: 'search-status', role: 'status' });
    const poll = async id => {
      if (searchJob !== id) return;
      try {
        const r = await api('/api/v2/search/results', { id: String(id), limit: '500', offset: '0' });
        const rows = (r.results || []).slice().sort((a, b) => (b.nbSeeders || 0) - (a.nbSeeders || 0));
        status.textContent = t('searchCount', rows.length) + (r.status === 'Running' ? ' — ' + t('searchRunning') : '');
        results.replaceChildren(el('div', { class: 'table-wrap' }, el('table', { class: 'cards' },
          el('thead', {}, el('tr', {}, ['colName', 'colSize', 'colSeeds', 'colPeers', 'colSite', 'colActions'].map(k => el('th', { scope: 'col', text: t(k) })))),
          el('tbody', {}, rows.map(x => el('tr', {}, el('td', { class: 'name', text: x.fileName }), el('td', { 'data-label': t('colSize'), text: size(x.fileSize) }),
            el('td', { 'data-label': t('colSeeds'), text: x.nbSeeders }), el('td', { 'data-label': t('colPeers'), text: x.nbLeechers }), el('td', { 'data-label': t('colSite'), text: x.engineName || hostOf(x.siteUrl) }),
            el('td', { 'data-label': t('colActions') }, S.session.write ? el('button', { type: 'button', text: t('download'), onclick: () => act('/api/v2/torrents/add', { urls: x.fileUrl }, t('added', 1)) }) : null,
              webLink(x.descrLink) ? el('a', { href: webLink(x.descrLink), target: '_blank', rel: 'noopener noreferrer', text: ' ' + t('page') }) : null)))))));
        if (r.status === 'Running') setTimeout(() => poll(id), 1500);
      } catch (e) { status.textContent = e.message; }
    };
    panel.replaceChildren(el('h2', { text: t('tabSearch') }),
      el('form', {
        class: 'toolbar', onsubmit: async ev => {
          ev.preventDefault();
          if (!pattern.value.trim()) return;
          if (searchJob !== null) api('/api/v2/search/stop', { id: String(searchJob) }).catch(() => {});
          try { const r = await api('/api/v2/search/start', { pattern: pattern.value.trim(), plugins: 'enabled', category: cat.value }); searchJob = r.id; status.textContent = t('searchRunning'); poll(r.id); } catch (e) { toast(e.message, true); }
        },
      }, el('div', { class: 'grow' }, pattern), cat, el('button', { class: 'primary', text: t('search') }),
      el('button', { type: 'button', text: t('stop'), onclick: () => { if (searchJob !== null) api('/api/v2/search/stop', { id: String(searchJob) }).catch(() => {}); } })),
      status, results,
      el('details', {}, el('summary', { text: t('plugins', plugins.length) }), el('ul', { class: 'list' }, plugins.map(p => el('li', {},
        el('label', {}, el('input', { type: 'checkbox', checked: !!p.enabled, disabled: !S.session.admin, onchange: ev => act('/api/v2/search/enablePlugin', { names: p.name, enable: String(ev.target.checked) }) }),
          (p.fullName || p.name) + ' ' + (p.version || ''), el('span', { class: 'muted', text: ' ' + (p.url || '') })))))));
  }

  // ---------- Création de torrent (LE-32) ----------
  async function renderCreate() {
    const panel = $('#panel-create');
    const f = (id, label, input) => el('label', { for: id }, label, input);
    const form = el('form', { class: 'form-grid', id: 'create-form' },
      f('c-source', t('createSource'), el('input', { id: 'c-source', required: true, placeholder: t('createSourceHint') })),
      f('c-format', t('createFormat'), el('select', { id: 'c-format' }, [['hybrid', 'formatHybrid'], ['v1', 'formatV1'], ['v2', 'formatV2']].map(([v, k]) => el('option', { value: v, text: t(k) })))),
      f('c-piece', t('createPiece'), el('select', { id: 'c-piece' }, el('option', { value: '0', text: t('auto') }), [16, 32, 64, 128, 256, 512, 1024, 2048, 4096, 8192, 16384, 32768].map(k => el('option', { value: String(k * 1024), text: size(k * 1024) })))),
      f('c-trackers', t('createTrackers'), el('textarea', { id: 'c-trackers', placeholder: t('addTrackersHint') })),
      f('c-seeds', t('createWebSeeds'), el('textarea', { id: 'c-seeds' })),
      f('c-comment', t('createComment'), el('input', { id: 'c-comment' })),
      f('c-sourceTag', t('createSourceTag'), el('input', { id: 'c-sourceTag' })),
      el('label', { class: 'check' }, el('input', { type: 'checkbox', id: 'c-private' }), t('createPrivate')),
      el('label', { class: 'check' }, el('input', { type: 'checkbox', id: 'c-seed', checked: true }), t('createStartSeeding')),
      el('label', { class: 'check' }, el('input', { type: 'checkbox', id: 'c-align', checked: true }), t('createAlign')),
      el('div', {}, el('button', { class: 'primary', text: t('create') })));
    const tasks = el('div', { id: 'create-tasks', 'aria-live': 'polite' });
    form.addEventListener('submit', async ev => {
      ev.preventDefault();
      const v = id => $('#' + id, form).value.trim();
      const p = {
        sourcePath: v('c-source'), format: v('c-format'), pieceSize: v('c-piece'), trackers: v('c-trackers').split(/\n+/).filter(Boolean).join('|'),
        urlSeeds: v('c-seeds').split(/\n+/).filter(Boolean).join('|'), comment: v('c-comment'), source: v('c-sourceTag'),
        private: String($('#c-private', form).checked), startSeeding: String($('#c-seed', form).checked), optimizeAlignment: String($('#c-align', form).checked),
      };
      try { await api('/api/v2/torrentcreator/addTask', p); toast(t('createStarted')); drawTasks(); } catch (e) { toast(e.message, true); }
    });
    const drawTasks = async () => {
      let list = [];
      try { list = await api('/api/v2/torrentcreator/status', null, { method: 'GET' }); } catch (e) { tasks.replaceChildren(el('p', { class: 'state-error', text: e.message })); return; }
      tasks.replaceChildren(el('h3', { text: t('createTasks') }), list.length ? el('ul', { class: 'list' }, list.map(x => el('li', {}, el('div', { class: 'file-row' },
        el('span', { class: 'fname', text: x.sourcePath }), el('span', { text: t('task_' + x.status) }), bar((x.progress || 0) / 100),
        x.status === 'Finished' ? el('a', { class: 'button', href: '/api/v2/torrentcreator/torrentFile?taskID=' + encodeURIComponent(x.taskID), download: 'torrent.torrent', text: t('downloadTorrent') }) : null,
        x.errorMessage ? el('span', { class: 'state-error', text: x.errorMessage }) : null,
        el('button', { type: 'button', text: t('remove'), onclick: () => api('/api/v2/torrentcreator/deleteTask', { taskID: x.taskID }).then(drawTasks) }))))) : el('p', { class: 'empty', text: t('noTask') }));
      if (list.some(x => x.status === 'Running' || x.status === 'Queued') && S.tab === 'create') setTimeout(drawTasks, 1500);
    };
    panel.replaceChildren(el('h2', { text: t('tabCreate') }), el('p', { class: 'muted', text: t('createHelp') }), form, tasks);
    drawTasks();
  }

  // ---------- Liens temporaires (LE-35) ----------
  function shareDialog(hash, file) {
    const dur = el('select', { id: 'sh-dur' }, [['1h', 'dur1h'], ['24h', 'dur24h'], ['7d', 'dur7d'], ['date', 'durDate']].map(([v, k]) => el('option', { value: v, text: t(k), selected: v === '24h' })));
    const when = el('input', { type: 'datetime-local', id: 'sh-date', hidden: true, 'aria-label': t('durDate') });
    dur.addEventListener('change', () => { when.hidden = dur.value !== 'date'; });
    const max = el('input', { type: 'number', id: 'sh-max', min: '0', max: '1000', value: '0' });
    const any = el('input', { type: 'checkbox', id: 'sh-any' });
    const out = el('div', { id: 'sh-out', 'aria-live': 'polite' });
    const d = dialog(t('shareTitle', file.name.split('/').pop()), el('div', {},
      el('p', { class: 'muted', text: t('shareHelp') }),
      el('div', { class: 'form-grid' }, el('label', { for: 'sh-dur' }, t('shareDuration'), dur, when), el('label', { for: 'sh-max' }, t('shareMax'), max),
        // opening the phone to every network is the administrator's choice
        S.session.admin ? el('label', { class: 'check' }, any, t('shareAny')) : null),
      S.session.admin ? el('p', { class: 'muted', text: t('shareAnyHelp') }) : null, out), [
      el('button', { type: 'button', text: t('close'), onclick: () => d.close() }),
      el('button', {
        type: 'button', class: 'primary', id: 'sh-go', text: t('shareCreate'), onclick: async () => {
          const duration = dur.value === 'date' ? String(new Date(when.value).getTime()) : dur.value;
          try {
            const r = await api('/api/ui/shares/create', { hash, file: String(file.index), duration, max: max.value || '0', anyNetwork: String(any.checked) });
            const link = location.origin + r[0].path;
            out.replaceChildren(el('label', { for: 'sh-link', text: t('shareReady') }), el('input', { id: 'sh-link', readonly: true, value: link }),
              el('button', { type: 'button', text: t('copy'), onclick: () => copy(link) }));
          } catch (e) { toast(e.message, true); }
        },
      }),
    ]);
  }
  function copy(text) {
    (navigator.clipboard ? navigator.clipboard.writeText(text) : Promise.reject(new Error('')))
      .then(() => toast(t('copied')))
      .catch(() => { const i = $('#sh-link') || el('input', { value: text }); i.select(); toast(t('copyByHand')); });
  }
  async function renderShares() {
    const panel = $('#panel-shares');
    let list = [];
    try { list = await api('/api/ui/shares', null, { method: 'GET' }); } catch (e) { panel.replaceChildren(el('p', { class: 'state-error', text: e.message })); return; }
    panel.replaceChildren(el('h2', { text: t('tabShares') }), el('p', { class: 'muted', text: t('sharesHelp') }),
      list.length ? list.map(x => {
        const link = location.origin + x.path;
        return el('div', { class: 'card' },
          el('h3', { text: x.name }),
          el('dl', { class: 'props' },
            el('dt', { text: t('colSize') }), el('dd', { text: size(x.size) }),
            el('dt', { text: t('shareExpires') }), el('dd', { text: dateMs(x.expires) }),
            el('dt', { text: t('shareUsed') }), el('dd', { text: x.max ? t('usedOf', x.used, x.max) : t('usedNoLimit', x.used) }),
            el('dt', { text: t('shareWho') }), el('dd', { text: x.anyNetwork ? t('shareEveryNetwork') : t('shareAllowedNetworks') }),
            el('dt', { text: t('shareLink') }), el('dd', {}, el('code', { text: link }))),
          el('div', { class: 'toolbar' }, el('button', { type: 'button', text: t('copy'), onclick: () => copy(link) }),
            S.session.write ? el('button', { type: 'button', class: 'danger', text: t('revoke'), onclick: () => act('/api/ui/shares/revoke', { token: x.token }, t('revoked')).then(renderShares) }) : null),
          x.log.length ? el('details', {}, el('summary', { text: t('shareLog', x.log.length) }), el('ul', { class: 'list' }, x.log.slice().reverse().map(l => el('li', { text: dateMs(l.at) + ' — ' + l.address })))) : null);
      }) : el('p', { class: 'empty', text: t('noShare') }));
  }

  // ---------- Réglages depuis le catalogue (LE-31) ----------
  async function renderSettings(data) {
    const panel = $('#panel-settings');
    let sections = data;
    if (!sections) { try { sections = await api('/api/ui/settings', { lang: S.lang }, { method: 'GET' }); } catch (e) { panel.replaceChildren(el('p', { class: 'state-error', text: e.message })); return; } }
    const q = (panel.querySelector('#set-search') || {}).value || '';
    const search = el('input', { type: 'search', id: 'set-search', value: q, placeholder: t('settingsSearch'), 'aria-label': t('settingsSearch'), oninput: () => filter() });
    const save = (key, value) => api('/api/ui/settings', { key, value, lang: S.lang }).then(r => { toast(t('saved')); renderSettings(r); }).catch(e => toast(e.message, true));
    const control = it => {
      const id = 'set-' + it.key;
      if (it.type === 'bool') return el('input', { type: 'checkbox', id, checked: it.value, onchange: ev => save(it.key, String(ev.target.checked)) });
      if (it.type === 'number') return [el('input', { type: 'number', id, value: String(it.value), min: String(it.min), max: String(it.max), onchange: ev => save(it.key, ev.target.value) }), el('span', { class: 'muted', text: it.unit })];
      if (it.type === 'choice') return el('select', { id, onchange: ev => save(it.key, ev.target.value) }, it.options.map((o, i) => el('option', { value: String(i), selected: i === it.value, text: o })));
      return el('input', { type: it.secret ? 'password' : 'text', id, value: it.value, placeholder: it.secret && it.set ? t('secretSet') : '', autocomplete: 'off', onchange: ev => save(it.key, ev.target.value) });
    };
    const body = el('div', { id: 'set-body' }, sections.map(s => el('fieldset', { 'data-section': s.id }, el('legend', { text: s.title }), el('p', { class: 'muted', text: s.summary }),
      s.items.map(it => el('div', { class: 'setting', 'data-key': it.key, 'data-text': (it.label + ' ' + it.help + ' ' + it.key).toLowerCase() },
        el('label', { for: 'set-' + it.key, text: it.label + (it.default ? '' : ' •') }), el('div', { class: 'control' }, control(it)),
        it.help ? el('div', { class: 'help', text: it.help }) : null)))));
    const filter = () => {
      const v = search.value.trim().toLowerCase();
      body.querySelectorAll('.setting').forEach(e => { e.hidden = !!v && !e.dataset.text.includes(v); });
      body.querySelectorAll('fieldset').forEach(f => { f.hidden = ![...f.querySelectorAll('.setting')].some(e => !e.hidden); });
    };
    const focused = document.activeElement && document.activeElement.id;
    panel.replaceChildren(el('h2', { text: t('tabSettings') }), el('p', { class: 'muted', text: t('settingsHelp') }), el('div', { class: 'toolbar' }, el('div', { class: 'grow' }, search)), body);
    filter();
    if (focused) { const e = document.getElementById(focused); if (e) e.focus(); }
  }

  // ---------- Démarrage ----------
  PANELS.torrents = renderTorrents;
  PANELS.emule = renderEmule;
  PANELS.rss = renderRss;
  PANELS.search = renderSearch;
  PANELS.create = renderCreate;
  PANELS.shares = renderShares;
  PANELS.settings = () => renderSettings();

  async function start() {
    applyTheme();
    try { await loadWords(); } catch (e) { words = {}; }
    S.session = await api('/api/ui/session', null, { method: 'GET' });
    buildTabs();
    $('#theme').addEventListener('change', ev => { store.set('theme', ev.target.value); applyTheme(); });
    $('#lang').addEventListener('change', async ev => { store.set('lang', ev.target.value); await loadWords(); rebuild(); });
    $('#logout').addEventListener('click', () => fetch('/logout', { method: 'POST', credentials: 'same-origin' }).finally(() => location.reload()));
    $('#turtle').addEventListener('click', () => (S.session.qbt ? act('/api/v2/transfer/toggleSpeedLimitsMode', {}) : act('/api/turtle', { on: S.server.use_alt_speed_limits ? '0' : '1' })));
    document.addEventListener('visibilitychange', () => { if (document.visibilityState === 'visible') refreshSoon(); });
    // un .torrent lâché n'importe où sur la page ouvre l'ajout
    document.addEventListener('dragover', ev => { if (S.session.write && ev.dataTransfer && [...ev.dataTransfer.types].includes('Files')) ev.preventDefault(); });
    document.addEventListener('drop', ev => { if (S.session.write && ev.dataTransfer && ev.dataTransfer.files.length && !$('#dlg').open) { ev.preventDefault(); addDialog(ev.dataTransfer.files); } });
    openTab(S.tab);
    tick();
  }
  function rebuild() {
    for (const [id] of TABS) { const p = $('#panel-' + id); p.replaceChildren(); delete p.dataset.built; }
    buildTabs(); openTab(S.tab); renderHeader();
  }
  document.addEventListener('DOMContentLoaded', () => start().catch(e => toast(e.message, true)));
})();
