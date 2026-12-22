// Site de Partage P2P (cahier SI). Tout marche sans ce script ; il ajoute seulement :
// la bascule clair/sombre (SI-4), le filtre des grands tableaux (SI-26), la recherche locale (SI-34),
// et le chargement, après un clic, des commentaires Giscus (SI-38) et du widget Discord (SI-40).
// Aucun cookie, aucune mesure d'audience, aucune requête externe sans clic.
(function () {
  "use strict";
  var racine = document.documentElement;
  var CLE_THEME = "partage-theme";

  function themeActuel() {
    var choix = null;
    try { choix = localStorage.getItem(CLE_THEME); } catch (e) { /* stockage bloqué : thème du système */ }
    if (choix === "light" || choix === "dark") return choix;
    return window.matchMedia && window.matchMedia("(prefers-color-scheme: dark)").matches ? "dark" : "light";
  }

  function appliquerTheme(theme) {
    racine.setAttribute("data-theme", theme);
  }

  try {
    var garde = localStorage.getItem(CLE_THEME);
    if (garde === "light" || garde === "dark") appliquerTheme(garde);
  } catch (e) { /* rien */ }

  function sansAccents(s) {
    return (s || "").normalize("NFD").replace(/[̀-ͯ]/g, "").toLowerCase();
  }

  function pret() {
    // Bascule clair/sombre
    var bouton = document.querySelector(".theme");
    if (bouton) {
      bouton.hidden = false;
      bouton.addEventListener("click", function () {
        var suivant = themeActuel() === "dark" ? "light" : "dark";
        appliquerTheme(suivant);
        try { localStorage.setItem(CLE_THEME, suivant); } catch (e) { /* rien */ }
        var cadre = document.querySelector("iframe.giscus-frame");
        if (cadre && cadre.contentWindow) {
          cadre.contentWindow.postMessage({ giscus: { setConfig: { theme: suivant } } }, "https://giscus.app");
        }
      });
    }

    // Filtre des grands tableaux
    var filtre = document.querySelector("input[data-filtre]");
    if (filtre) {
      filtre.closest(".filtre").hidden = false;
      var rangs = Array.prototype.slice.call(document.querySelectorAll("main table tbody tr"));
      var textes = rangs.map(function (r) { return sansAccents(r.textContent); });
      var compte = document.getElementById("filtre-compte");
      filtre.addEventListener("input", function () {
        var mots = sansAccents(filtre.value).split(/\s+/).filter(Boolean);
        var vus = 0;
        rangs.forEach(function (r, i) {
          var ok = mots.every(function (m) { return textes[i].indexOf(m) >= 0; });
          r.hidden = !ok;
          if (ok) vus++;
        });
        if (compte) compte.textContent = mots.length ? vus + " / " + rangs.length : "";
      });
    }

    // Recherche dans la documentation (index local, aucun service externe)
    var form = document.querySelector("form.recherche");
    if (form) {
      form.hidden = false;
      var champ = form.querySelector("input");
      var liste = document.getElementById("resultats");
      var compteR = document.getElementById("recherche-compte");
      var index = null;
      var base = form.getAttribute("data-racine") || "./";
      form.addEventListener("submit", function (e) { e.preventDefault(); });
      function charger() {
        if (index) return Promise.resolve(index);
        return fetch(form.getAttribute("data-index")).then(function (r) { return r.json(); }).then(function (d) {
          index = d.map(function (e) { return { e: e, n: sansAccents(e.t + " " + e.x) }; });
          return index;
        });
      }
      champ.addEventListener("focus", charger, { once: true });
      champ.addEventListener("input", function () {
        var mots = sansAccents(champ.value).split(/\s+/).filter(function (m) { return m.length > 1; });
        charger().then(function (idx) {
          liste.textContent = "";
          if (!mots.length) { compteR.textContent = ""; return; }
          var trouves = idx.filter(function (x) { return mots.every(function (m) { return x.n.indexOf(m) >= 0; }); });
          compteR.textContent = " " + trouves.length;
          trouves.slice(0, 40).forEach(function (x) {
            var li = document.createElement("li");
            var a = document.createElement("a");
            a.href = base + x.e.u;
            a.textContent = x.e.t;
            var p = document.createElement("p");
            p.textContent = x.e.x.slice(0, 160);
            li.appendChild(a);
            li.appendChild(p);
            liste.appendChild(li);
          });
        });
      });
    }

    // Commentaires Giscus, seulement après un clic
    var meta = document.querySelector("meta[name='partage:giscus']");
    var boutonCom = document.querySelector(".charger-commentaires");
    if (meta && boutonCom) {
      boutonCom.addEventListener("click", function () {
        var conf = JSON.parse(meta.getAttribute("content"));
        var s = document.createElement("script");
        s.src = "https://giscus.app/client.js";
        s.setAttribute("data-repo", conf.repo);
        s.setAttribute("data-repo-id", conf.repoId);
        s.setAttribute("data-category", conf.categorie);
        s.setAttribute("data-category-id", conf.categorieId);
        s.setAttribute("data-mapping", "specific");
        s.setAttribute("data-term", boutonCom.getAttribute("data-terme"));
        s.setAttribute("data-strict", "1");
        s.setAttribute("data-reactions-enabled", "1");
        s.setAttribute("data-emit-metadata", "0");
        s.setAttribute("data-input-position", "top");
        s.setAttribute("data-theme", themeActuel());
        s.setAttribute("data-lang", boutonCom.getAttribute("data-langue") === "en" ? "en" : "fr");
        s.setAttribute("data-loading", "lazy");
        s.crossOrigin = "anonymous";
        s.async = true;
        boutonCom.parentNode.insertBefore(s, boutonCom.nextSibling);
        boutonCom.remove();
      }, { once: true });
    }

    // Widget Discord, seulement après un clic
    var boutonDiscord = document.querySelector(".charger-discord");
    if (boutonDiscord) {
      boutonDiscord.addEventListener("click", function () {
        var cadre = document.createElement("iframe");
        cadre.src = "https://discord.com/widget?id=" + encodeURIComponent(boutonDiscord.getAttribute("data-id")) + "&theme=" + themeActuel();
        cadre.title = "Discord";
        cadre.setAttribute("sandbox", "allow-popups allow-popups-to-escape-sandbox allow-same-origin allow-scripts");
        cadre.setAttribute("loading", "lazy");
        document.querySelector(".discord-widget").appendChild(cadre);
        boutonDiscord.remove();
      }, { once: true });
    }
  }

  if (document.readyState === "loading") document.addEventListener("DOMContentLoaded", pret);
  else pret();
})();
