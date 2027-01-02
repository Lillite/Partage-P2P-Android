# Famille MR de docs/ORIGINES.md

Cahier « Mesures répétées » : une seule règle pour dire si un gain ou une perte mesuré est réel ou dans le bruit (accepté le 2 janv. 2027).

| ID | Fonction | Source citée | eMule | BitTorrent | Outils | Protocoles | Code | Mélange | Licence | Statut |
|---|---|---|---|---|---|---|---|---|---|---|
| MR-1 |Au moins 3 relevés indépendants par valeur, 5 pour un réglage par défaut | Nouveau (conçu pour Partage P2P) | — | — | — | — | mesures_repetees.py | — | Réimplémentation | En cours (brouillon, après la 1.0.0) ; test_mesures_repetees.py |
| MR-2 |Médiane, écart absolu médian, minimum, maximum et relevés bruts toujours donnés ensemble | Nouveau (conçu pour Partage P2P) | — | — | — | — | mesures_repetees.py | — | Réimplémentation | En cours (brouillon, après la 1.0.0) ; test_mesures_repetees.py |
| MR-3 |Avant et après alternés dans le même job, sur la même machine (ABAB) | Nouveau (conçu pour Partage P2P) | — | — | — | — | mesures_repetees.py, robots de mesure | — | Réimplémentation | En cours (brouillon, après la 1.0.0) ; test_mesures_repetees.py |
| MR-4 |Écart réel seulement au-delà de 2 écarts absolus médians ET du seuil de la mesure ; sinon « dans le bruit » | Nouveau (conçu pour Partage P2P) | — | — | — | — | mesures_repetees.py | — | Réimplémentation | En cours (brouillon, après la 1.0.0) ; test_mesures_repetees.py |
| MR-5 |Relevés trop dispersés (écart > 15 % de la médiane) : mesure « instable », 3 relevés de plus | Nouveau (conçu pour Partage P2P) | — | — | — | — | mesures_repetees.py | — | Réimplémentation | En cours (brouillon, après la 1.0.0) ; test_mesures_repetees.py |
| MR-6 |Trace JSON de chaque mesure gardée 90 jours et résumée dans le job | Nouveau (conçu pour Partage P2P) | — | — | — | — | mesures_repetees.py, robots de mesure | — | Réimplémentation | En cours (brouillon, après la 1.0.0) |
| MR-7 |comparer-mesures.py, SpeedFloors et ecarts-vitesse.py passent par cette règle, seuils et passages gardés | Nouveau (conçu pour Partage P2P) | — | — | — | — | robots de mesure | — | Réimplémentation | En cours (brouillon, après la 1.0.0) |
| MR-8 |Référence du lundi (PF-H9) gardée, jugée par la même règle | Nouveau (conçu pour Partage P2P) | — | — | — | — | performances.yml | — | Réimplémentation | En cours (brouillon, après la 1.0.0) |
| MR-9 |Gains des moteurs mesurés avant leur fusion, main contre la PR en ABAB, verdict écrit dans la PR | Nouveau (conçu pour Partage P2P) | — | — | — | — | robots de mesure | — | Réimplémentation | En cours (brouillon, après la 1.0.0) |
