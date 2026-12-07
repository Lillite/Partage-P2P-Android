# libtorrent4j calls back into Java from C++ through JNI/SWIG.
-keep class org.libtorrent4j.** { *; }
# jed2k builds packets by reflection (Container.makeInt(Class)).
-keep class org.dkf.jed2k.** { *; }
-dontwarn org.slf4j.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
