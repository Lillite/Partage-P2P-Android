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
