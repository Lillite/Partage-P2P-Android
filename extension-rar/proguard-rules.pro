# Le code natif appelle ces méthodes par leur nom (JNI) : ne pas les renommer ni les retirer.
-keep class fr.lillite.partage.rar.UnrarNative { *; }
-keep interface fr.lillite.partage.rar.UnrarNative$Sink { *; }
-keep class * implements fr.lillite.partage.rar.UnrarNative$Sink { *; }
