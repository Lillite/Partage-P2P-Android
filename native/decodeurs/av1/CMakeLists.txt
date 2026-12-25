# libdav1dJNI.so: androidx/media's decoder_av1 JNI wrapper (dav1d_jni.cc, cpu_info.*, Apache-2.0,
# unchanged) linked to the static dav1d built by native/build-decodeurs.sh and to cpu_features.
# Same as the upstream CMakeLists, with the places given by DAV1D_PREFIX and CPU_FEATURES_SRC.
cmake_minimum_required(VERSION 3.21.0 FATAL_ERROR)
set(CMAKE_CXX_STANDARD 14)
project(libdav1dJNI C CXX)

if(${ANDROID_ABI} MATCHES "armeabi-v7a")
    add_compile_options("-mfpu=neon")
    add_compile_options("-marm")
    add_compile_options("-fPIC")
endif()
string(TOLOWER "${CMAKE_BUILD_TYPE}" build_type)
if(build_type MATCHES "^rel")
    add_compile_options("-O2")
endif()

set(DAV1D_PREFIX "" CACHE PATH "dav1d installed for this ABI (include/, lib/)")
set(CPU_FEATURES_SRC "" CACHE PATH "cpu_features sources")
add_subdirectory("${CPU_FEATURES_SRC}" cpu_features EXCLUDE_FROM_ALL)
include_directories("${DAV1D_PREFIX}/include")

add_library(dav1dJNI SHARED dav1d_jni.cc cpu_info.cc cpu_info.h)
set_target_properties(dav1dJNI PROPERTIES CXX_VISIBILITY_PRESET hidden VISIBILITY_INLINES_HIDDEN ON)
find_library(android_log_lib log)
target_link_libraries(dav1dJNI PRIVATE android PRIVATE cpu_features PRIVATE "${DAV1D_PREFIX}/lib/libdav1d.a" PRIVATE ${android_log_lib})
