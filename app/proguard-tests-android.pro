# PF-A4 : règles propres à la variante « optimiseeTests » (tests Android sur la version optimisée).
# Jamais dans l'APK publié : release n'utilise que proguard-rules.pro.
#
# R8 ne voit pas les tests. Deux sortes de code leur servent pourtant depuis l'appli :
#
# 1. Le code du projet que les tests appellent directement (fonctions internes, compteurs, sources
#    de chaleur remplaçables) : gardé en entier.
-keep class fr.lillite.partage.** { *; }
#
# 2. Les bibliothèques que l'APK de test partage avec l'appli : Gradle ne les met qu'une fois, dans
#    l'appli, et l'APK de test s'en sert (le lanceur de tests appelle androidx.tracing.Trace dès son
#    démarrage, l'outil de test de Compose appelle Compose, MockWebServer appelle OkHttp…). Elles
#    restent RENOMMÉES et OPTIMISÉES comme dans l'APK publié (la table de renommage est appliquée à
#    l'APK de test) ; seul leur retrait est empêché. Le retrait par R8, lui, est vérifié sur la vraie
#    version publiée par le parcours et le singe (job « parite »). Vu au premier passage : sans ces
#    règles, NoClassDefFoundError androidx.tracing.Trace dans AndroidJUnitRunner.onCreate, aucun test lancé.
-keep,allowobfuscation,allowoptimization class androidx.tracing.** { *; }
-keep,allowobfuscation,allowoptimization class androidx.compose.** { *; }
-keep,allowobfuscation,allowoptimization class androidx.activity.** { *; }
-keep,allowobfuscation,allowoptimization class androidx.lifecycle.** { *; }
-keep,allowobfuscation,allowoptimization class androidx.savedstate.** { *; }
-keep,allowobfuscation,allowoptimization class androidx.core.** { *; }
-keep,allowobfuscation,allowoptimization class androidx.annotation.** { *; }
-keep,allowobfuscation,allowoptimization class kotlin.** { *; }
-keep,allowobfuscation,allowoptimization class kotlinx.coroutines.** { *; }
-keep,allowobfuscation,allowoptimization class okhttp3.** { *; }
-keep,allowobfuscation,allowoptimization class okio.** { *; }
