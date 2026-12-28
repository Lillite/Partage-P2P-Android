# libtorrent4j calls back into Java from C++ through JNI/SWIG.
-keep class org.libtorrent4j.** { *; }
# The built-in I2P router: JNI functions are bound by class and method name.
-keep class fr.lillite.partage.i2p.I2pdNative { *; }
# jed2k builds packets by reflection (Container.makeInt(Class)).
-keep class org.dkf.jed2k.** { *; }
-dontwarn org.slf4j.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
# commons-compress : Zstandard passe par la bibliothèque native zstd-jni, que l'appli n'embarque pas
# (l'extraction propose zip, 7z, tar, gz, bz2, xz). Les classes qui y renvoient ne servent jamais.
-dontwarn com.github.luben.zstd.**

# ---- Version optimisée (cahier PF-A2) : rien ne doit changer de comportement après R8 ----
# Noms des classes de l'appli et des moteurs gardés : le Journal, le diagnostic, les rapports de
# plantage et quelques libellés affichent des noms de classes (exceptions, événements, liens).
# Seulement les noms des classes, pas leurs membres : R8 garde toute liberté d'optimiser
# (inlining, fusion, arguments inutiles ; voir l'exception de ThermalWatch en bas de ce fichier) ; les piles
# restent lisibles par les numéros de ligne
# et la correspondance R8.
-keepnames class fr.lillite.partage.**
# Piles d'appels des rapports de plantage : fichier et numéro de ligne gardés.
-keepattributes SourceFile,LineNumberTable
# Gestionnaire global des erreurs de coroutines (JR-29), trouvé par ServiceLoader dans
# META-INF/services/kotlinx.coroutines.CoroutineExceptionHandler : jamais retiré ni renommé.
-keep class fr.lillite.partage.diag.CoroutineErrors { <init>(); *; }
# Annotations, signatures génériques et classes internes lues par kotlinx.serialization et par
# les bibliothèques (Json, snakeyaml en mode sûr).
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*
# SnakeYAML lit les définitions des sites de recherche (Cardigann). Optimisé par R8, son
# initialisation statique échoue (vu le 24 déc. par AuditLatenceTest sur la version optimisée :
# NoClassDefFoundError après ExceptionInInitializerError dans CardigannDefinition.loader), et plus
# aucune définition intégrée ne se lit. Gardé tel quel : il se sert de noms de classes et d'énumérations.
-keep class org.yaml.snakeyaml.** { *; }
# Gardé en entier, il garde aussi son introspection de JavaBeans, qui cite java.beans : absent
# d'Android, et jamais appelé ici (le mode sûr ne construit aucun objet Java ; SnakeYAML détecte
# Android et n'y touche pas).
-dontwarn java.beans.**
# Contrat de l'extension RAR : ses constantes passent entre deux APK, elles ne doivent pas bouger.
-keep class fr.lillite.partage.rar.contrat.** { *; }

# LG-3, LG-8: the player reads chapters by the names of Media3's chapter entries
# (fr.lillite.partage.player.MediaInspect): keep those names and their fields.
-keep class androidx.media3.extractor.metadata.Chapter { *; }
-keep class * implements androidx.media3.extractor.metadata.Chapter { *; }
-keep class androidx.media3.extractor.mkv.MatroskaExtractor$ChapterEntry { *; }
-dontwarn androidx.media3.extractor.metadata.Chapter

# #331 : l'écouteur de température (API 29) vit dans ThermalWatch, chargée seulement à partir
# d'Android 10. install n'est pas intégrée dans son appelant (PartageApp, AppWatch) : sinon
# Android 9 refuse, à chaque démarrage, la classe de l'écouteur en vérifiant PartageApp. Seule
# exception à la liberté d'optimiser donnée plus haut pour ce code ; écrite ici plutôt que confiée à la seule
# règle d'androidx.annotation pour @Keep.
-keep class fr.lillite.partage.diag.ThermalWatch { public static void install(...); }

# #332 : R8 9.5.29 ne choisit pas toujours le même type pour le dernier argument (la continuation)
# d'emitAbort, dans kotlinx.coroutines.flow (appelée par Flow.take). Selon la compilation, il le
# resserre sur l'une ou l'autre de deux classes sœurs, et le dex change alors dans 3 classes, même
# avec des règles et des entrées identiques (vu dans chaque comparaison en échec du 25 déc.). La
# cause dans R8 reste inconnue : cette règle contourne ce cas précis. R8 n'optimise plus cette
# fonction (types, arguments, intégration, déplacement) ; elle peut toujours être renommée ou retirée
# si elle ne sert pas. Son accesseur « access$emitAbort » subissait le même resserrement (28 déc., #366) :
# il est gardé de la même façon. À revérifier à chaque mise à jour de kotlinx.coroutines : l'étape « Signature
# d'emitAbort » de reproductibilite.yml avertit si la règle ne s'applique plus.
-keepclassmembers,allowobfuscation,allowshrinking class kotlinx.coroutines.flow.FlowKt__LimitKt {
    *** emitAbort$FlowKt__LimitKt(kotlinx.coroutines.flow.FlowCollector, java.lang.Object, java.lang.Object, kotlin.coroutines.Continuation);
    *** access$emitAbort$FlowKt__LimitKt(kotlinx.coroutines.flow.FlowCollector, java.lang.Object, java.lang.Object, kotlin.coroutines.Continuation);
}
