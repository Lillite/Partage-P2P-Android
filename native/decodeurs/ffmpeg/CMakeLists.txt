# libffmpegJNI.so: androidx/media's decoder_ffmpeg JNI wrapper (ffmpeg_jni.cc, Apache-2.0, unchanged)
# linked to the static FFmpeg built by native/build-decodeurs.sh. Same as the upstream CMakeLists,
# with FFmpeg's place given by FFMPEG_PREFIX instead of a folder next to the sources.
cmake_minimum_required(VERSION 3.21.0 FATAL_ERROR)
set(CMAKE_CXX_STANDARD 11)
project(libffmpegJNI C CXX)

set(FFMPEG_PREFIX "" CACHE PATH "FFmpeg installed for this ABI (include/, lib/)")
foreach(ffmpeg_lib avutil swresample avcodec)
    add_library(${ffmpeg_lib} STATIC IMPORTED)
    set_target_properties(${ffmpeg_lib} PROPERTIES IMPORTED_LOCATION "${FFMPEG_PREFIX}/lib/lib${ffmpeg_lib}.a")
endforeach()
include_directories("${FFMPEG_PREFIX}/include")
find_library(android_log_lib log)

add_library(ffmpegJNI SHARED ffmpeg_jni.cc)
set_target_properties(ffmpegJNI PROPERTIES CXX_VISIBILITY_PRESET hidden VISIBILITY_INLINES_HIDDEN ON)
target_link_libraries(ffmpegJNI PRIVATE android PRIVATE swresample PRIVATE avcodec PRIVATE avutil PRIVATE ${android_log_lib})
if(ANDROID_ABI STREQUAL "arm64-v8a")
    target_link_options(ffmpegJNI PRIVATE "-Wl,-Bsymbolic")
endif()
