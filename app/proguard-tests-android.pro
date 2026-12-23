# PF-A4 : règle propre à la variante « optimiseeTests » (tests Android sur la version optimisée).
# Jamais dans l'APK publié : release n'utilise que proguard-rules.pro.
# Les tests Android appellent directement du code de l'appli (fonctions internes, compteurs,
# sources de chaleur remplaçables) que R8 ne voit pas appelé et retirerait : on garde le code du
# projet (fr.lillite.partage.**, moteurs compris) en entier. Ce que ce job vérifie donc : les
# bibliothèques (Compose, OkHttp, Kotlin, AndroidX…) réduites et optimisées comme dans l'APK
# publié, les ressources réduites, l'appli non débogable. Le code du projet réduit par R8, lui,
# est vérifié sur la vraie version publiée par le parcours et le singe (job « parite »).
# Si R8 retire une fonction d'une bibliothèque que seuls les tests appellent (NoSuchMethodError
# dans un outil de test, pas dans l'appli), ajouter ici une règle précise pour cette fonction.
-keep class fr.lillite.partage.** { *; }
