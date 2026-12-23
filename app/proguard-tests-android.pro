# PF-A4 : règle propre à la variante « optimiseeTests » (tests Android sur la version optimisée).
# Jamais dans l'APK publié : release n'utilise que proguard-rules.pro.
# Les tests Android appellent directement du code de l'appli (fonctions internes, compteurs,
# sources de chaleur remplaçables) que R8 ne voit pas appelé et retirerait : on le garde, lui
# seul. Les bibliothèques (Compose, OkHttp, Kotlin, AndroidX…) restent réduites et optimisées
# exactement comme dans l'APK publié, et les ressources aussi.
-keep class fr.lillite.partage.** { *; }
