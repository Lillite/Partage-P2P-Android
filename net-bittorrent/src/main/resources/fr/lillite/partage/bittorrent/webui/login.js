// LE-34 : page de connexion, dans la langue et le thème choisis sur la page (ou ceux du navigateur et du système).
(function () {
  'use strict';
  const root = document.documentElement;
  const theme = localStorage.getItem('pp.theme') || 'system';
  root.dataset.theme = theme;
  const chosen = localStorage.getItem('pp.lang') || 'auto';
  const lang = chosen !== 'auto' ? chosen : ((navigator.language || 'fr').toLowerCase().startsWith('fr') ? 'fr' : 'en');
  root.lang = lang;
  const code = root.dataset.code === '1';
  document.getElementById('code').hidden = !code;
  document.getElementById('code').required = code;
  document.getElementById('code-label').hidden = !code;
  document.getElementById('error').hidden = root.dataset.error !== '1';
  fetch('/ui/i18n/' + lang + '.json').then(r => r.json()).then(words => {
    document.querySelectorAll('[data-i18n]').forEach(e => { const w = words[e.dataset.i18n]; if (w) e.textContent = w; });
  }).catch(() => {});
})();
