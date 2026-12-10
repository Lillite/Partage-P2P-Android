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
