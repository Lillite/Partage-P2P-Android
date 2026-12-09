# Extension RAR de Partage P2P : bibliothèque native.
#
#  - unrar          : UnRAR de RARLAB, compilé tel quel depuis la source officielle (licence UnRAR,
#                     voir src/main/assets/licence-unrar.txt). Jamais modifié ici.
#  - partage_unrar  : notre code (Apache-2.0) qui pilote UnRAR par son interface « DLL » documentée,
#                     plus le pont JNI vers le service Android de l'extension.
#
# Sur un PC Linux, -DPARTAGE_HOST_TESTS=ON compile aussi les tests natifs (CI : extension-rar.yml).
cmake_minimum_required(VERSION 3.22.1)
project(partage_unrar CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
include(${CMAKE_CURRENT_LIST_DIR}/unrar-source.cmake)

# ---------------------------------------------------------------------------------------------
# Source d'UnRAR : téléchargée une fois, vérifiée par empreinte, extraite pour chaque ABI.
# ---------------------------------------------------------------------------------------------
if(NOT UNRAR_CACHE_DIR)
    set(UNRAR_CACHE_DIR "${CMAKE_BINARY_DIR}")
endif()
file(MAKE_DIRECTORY "${UNRAR_CACHE_DIR}")
set(UNRAR_TGZ "${UNRAR_CACHE_DIR}/unrarsrc-${UNRAR_VERSION}.tar.gz")

function(unrar_hash_ok path result)
    file(SHA256 "${path}" got)
    list(FIND UNRAR_SHA256 "${got}" i)
    if(i LESS 0)
        set(${result} "${got}" PARENT_SCOPE)
    else()
        set(${result} "OK" PARENT_SCOPE)
    endif()
endfunction()

if(EXISTS "${UNRAR_TGZ}")
    unrar_hash_ok("${UNRAR_TGZ}" ok)
    if(NOT ok STREQUAL "OK")
        file(REMOVE "${UNRAR_TGZ}")
    endif()
endif()
if(NOT EXISTS "${UNRAR_TGZ}")
    string(RANDOM LENGTH 8 tag)
    set(part "${UNRAR_TGZ}.${tag}.part")
    message(STATUS "Téléchargement d'UnRAR ${UNRAR_VERSION} depuis ${UNRAR_URL}")
    file(DOWNLOAD "${UNRAR_URL}" "${part}" STATUS st TLS_VERIFY ON INACTIVITY_TIMEOUT 60 TIMEOUT 600)
    list(GET st 0 code)
    if(NOT code EQUAL 0)
        file(REMOVE "${part}")
        message(FATAL_ERROR "UnRAR : téléchargement impossible (${st})")
    endif()
    unrar_hash_ok("${part}" ok)
    if(NOT ok STREQUAL "OK")
        file(REMOVE "${part}")
        message(FATAL_ERROR "UnRAR ${UNRAR_VERSION} : empreinte SHA-256 inconnue ${ok}. "
            "Ne l'ajouter à unrar-source.cmake qu'après l'avoir recoupée avec une autre source.")
    endif()
    file(RENAME "${part}" "${UNRAR_TGZ}")
endif()

set(UNRAR_EXTRACT "${CMAKE_BINARY_DIR}/unrar-src-${UNRAR_VERSION}")
if(NOT EXISTS "${UNRAR_EXTRACT}/unrar/dll.hpp")
    file(REMOVE_RECURSE "${UNRAR_EXTRACT}")
    file(ARCHIVE_EXTRACT INPUT "${UNRAR_TGZ}" DESTINATION "${UNRAR_EXTRACT}")
endif()
set(UNRAR_DIR "${UNRAR_EXTRACT}/unrar")

# La licence livrée dans l'APK doit être exactement celle de la source compilée.
file(READ "${UNRAR_DIR}/license.txt" upstream_licence)
file(READ "${CMAKE_CURRENT_LIST_DIR}/../assets/licence-unrar.txt" shipped_licence)
string(REPLACE "\r\n" "\n" upstream_licence "${upstream_licence}")
string(REPLACE "\r\n" "\n" shipped_licence "${shipped_licence}")
if(NOT upstream_licence STREQUAL shipped_licence)
    message(FATAL_ERROR "La licence d'UnRAR ${UNRAR_VERSION} a changé : la relire, puis mettre à jour "
        "src/main/assets/licence-unrar.txt avec ${UNRAR_DIR}/license.txt")
endif()

# ---------------------------------------------------------------------------------------------
# UnRAR en bibliothèque (cible « lib » de son makefile : OBJECTS + LIB_OBJ, RARDLL).
# ---------------------------------------------------------------------------------------------
set(UNRAR_FILES
    rar strlist strfn pathfn smallfn global file filefn filcreat archive arcread unicode system
    crypt crc rawread encname resource match timefn rdwrfn consio options errhnd rarvm secpassword
    rijndael getbits sha1 sha256 blake2s hash extinfo extract volume list find unpack headers
    threadpool rs16 cmddata ui largepage
    filestr scantree dll qopen)
list(TRANSFORM UNRAR_FILES PREPEND "${UNRAR_DIR}/")
list(TRANSFORM UNRAR_FILES APPEND ".cpp")
add_library(unrar STATIC ${UNRAR_FILES})
target_compile_definitions(unrar PUBLIC RARDLL _FILE_OFFSET_BITS=64 _LARGEFILE_SOURCE PRIVATE RAR_SMP)
target_compile_options(unrar PRIVATE -O2 -fexceptions -fvisibility=hidden
    -Wno-logical-op-parentheses -Wno-switch -Wno-dangling-else -Wno-unused-parameter)
target_include_directories(unrar PUBLIC "${UNRAR_DIR}")
set_target_properties(unrar PROPERTIES CXX_STANDARD 11 POSITION_INDEPENDENT_CODE ON)
find_package(Threads REQUIRED)
target_link_libraries(unrar PUBLIC Threads::Threads)

# ---------------------------------------------------------------------------------------------
# Notre code.
# ---------------------------------------------------------------------------------------------
add_library(partage_unrar_core STATIC partage_unrar.cpp)
target_link_libraries(partage_unrar_core PUBLIC unrar)
target_compile_options(partage_unrar_core PRIVATE -O2 -fexceptions -Wall -Wextra)
set_target_properties(partage_unrar_core PROPERTIES POSITION_INDEPENDENT_CODE ON)
target_compile_definitions(partage_unrar_core PRIVATE UNRAR_VERSION_TEXT="${UNRAR_VERSION}")

if(ANDROID)
    add_library(partage_unrar SHARED jni_unrar.cpp)
    target_link_libraries(partage_unrar PRIVATE partage_unrar_core log)
    target_compile_options(partage_unrar PRIVATE -O2 -fexceptions -Wall -Wextra -fvisibility=hidden)
    # Pages de 16 Ko (Android 15 et plus), sections inutiles retirées.
    target_link_options(partage_unrar PRIVATE -Wl,-z,max-page-size=16384 -Wl,--gc-sections -Wl,--exclude-libs,ALL)
endif()

if(PARTAGE_HOST_TESTS)
    enable_testing()
    add_executable(test_unrar tests/test_unrar.cpp)
    target_link_libraries(test_unrar PRIVATE partage_unrar_core)
    target_compile_options(test_unrar PRIVATE -O1 -g -fexceptions -Wall)
    add_test(NAME unrar COMMAND test_unrar "${CMAKE_CURRENT_LIST_DIR}/tests/archives")
endif()
