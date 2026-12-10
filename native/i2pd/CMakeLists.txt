# libi2pd4j.so: the i2pd I2P router (BSD-3, github.com/PurpleI2P/i2pd) and a small JNI bridge
# (jni.cpp) for fr.lillite.partage.i2p.I2pdNative. Built by native/build-native.sh with the
# same Boost and OpenSSL as libtorrent.
cmake_minimum_required(VERSION 3.16)
project(i2pd4j CXX C)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(CMAKE_CXX_VISIBILITY_PRESET hidden)
set(CMAKE_VISIBILITY_INLINES_HIDDEN ON)

foreach(v I2PD_SRC BOOST_ROOT BOOST_LIBS OPENSSL_ROOT)
  if(NOT DEFINED ${v})
    message(FATAL_ERROR "${v} manquant")
  endif()
endforeach()

file(GLOB LIB_SRC "${I2PD_SRC}/libi2pd/*.cpp")
file(GLOB CLIENT_SRC "${I2PD_SRC}/libi2pd_client/*.cpp")
file(GLOB LANG_SRC "${I2PD_SRC}/i18n/*.cpp")
set(DAEMON_SRC
  "${I2PD_SRC}/daemon/Daemon.cpp"
  "${I2PD_SRC}/daemon/HTTPServer.cpp"
  "${I2PD_SRC}/daemon/I2PControl.cpp"
  "${I2PD_SRC}/daemon/I2PControlHandlers.cpp"
  "${I2PD_SRC}/daemon/UPnP.cpp")
if(NOT ANDROID)
  # Daemon is DaemonUnix there; on Android it is the empty DaemonAndroid of Daemon.h.
  list(APPEND DAEMON_SRC "${I2PD_SRC}/daemon/UnixDaemon.cpp")
endif()

add_library(i2pd4j SHARED jni.cpp ${LIB_SRC} ${CLIENT_SRC} ${LANG_SRC} ${DAEMON_SRC})
target_include_directories(i2pd4j PRIVATE
  "${I2PD_SRC}/libi2pd" "${I2PD_SRC}/libi2pd_client" "${I2PD_SRC}/i18n" "${I2PD_SRC}/daemon"
  "${BOOST_ROOT}" "${OPENSSL_ROOT}/include")
if(NOT ANDROID)
  find_package(JNI REQUIRED)
  target_include_directories(i2pd4j PRIVATE ${JNI_INCLUDE_DIRS})
  target_compile_definitions(i2pd4j PRIVATE _DEFAULT_SOURCE _GNU_SOURCE)
endif()
# No torrent client inside the router (libtorrent does that), no UPnP (libtorrent maps ports).
target_compile_definitions(i2pd4j PRIVATE NO_TORRENTS BOOST_SP_USE_STD_ATOMIC OPENSSL_SUPPRESS_DEPRECATED
  BOOST_ALL_NO_LIB)
target_compile_options(i2pd4j PRIVATE -O2 -fno-strict-aliasing -Wno-deprecated-declarations)
target_link_libraries(i2pd4j PRIVATE
  "${BOOST_LIBS}/libboost_program_options.a" "${BOOST_LIBS}/libboost_filesystem.a" "${BOOST_LIBS}/libboost_atomic.a"
  "${OPENSSL_ROOT}/lib/libssl.a" "${OPENSSL_ROOT}/lib/libcrypto.a" z)
if(ANDROID)
  target_link_libraries(i2pd4j PRIVATE log)
  target_link_options(i2pd4j PRIVATE -Wl,-z,max-page-size=16384 -Wl,--exclude-libs,ALL)
else()
  target_link_libraries(i2pd4j PRIVATE pthread dl)
  target_link_options(i2pd4j PRIVATE -Wl,--exclude-libs,ALL)
endif()
