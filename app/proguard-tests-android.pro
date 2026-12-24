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
#    restent RENOMMÉES comme dans l'APK publié (la table de renommage est appliquée à l'APK de test) ;
#    leur retrait et leur optimisation sont empêchés, parce que l'APK de test en hérite (2e passage,
#    Android 17 : LinkageError, kotlinx.coroutines.test.TestScopeImpl.toString() redéfinissait une
#    méthode que R8 avait rendue finale dans la classe parente). Le retrait par R8, lui, est vérifié sur la vraie
#    version publiée par le parcours et le singe (job « parite »). Vu au premier passage : sans ces
#    règles, NoClassDefFoundError androidx.tracing.Trace dans AndroidJUnitRunner.onCreate, aucun test lancé.
-keep,allowobfuscation class androidx.tracing.** { *; }
-keep,allowobfuscation class androidx.compose.** { *; }
-keep,allowobfuscation class androidx.activity.** { *; }
-keep,allowobfuscation class androidx.lifecycle.** { *; }
-keep,allowobfuscation class androidx.savedstate.** { *; }
-keep,allowobfuscation class androidx.core.** { *; }
-keep,allowobfuscation class androidx.annotation.** { *; }
-keep,allowobfuscation class kotlin.** { *; }
-keep,allowobfuscation class kotlinx.coroutines.** { *; }
-keep,allowobfuscation class okhttp3.** { *; }
-keep,allowobfuscation class okio.** { *; }
