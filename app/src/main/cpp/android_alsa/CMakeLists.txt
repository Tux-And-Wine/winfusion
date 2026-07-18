cmake_minimum_required(VERSION 3.22.1)

project(winfusion_alsa_plugin C)

if(NOT DEFINED ROOTFS_DIR)
    if(NOT DEFINED ROOTFS_ARCHIVE OR NOT EXISTS "${ROOTFS_ARCHIVE}")
        message(FATAL_ERROR "ROOTFS_ARCHIVE or ROOTFS_DIR is required")
    endif()

    get_filename_component(ROOTFS_ARCHIVE "${ROOTFS_ARCHIVE}" ABSOLUTE)
    set(ROOTFS_SDK_DIR "${CMAKE_CURRENT_BINARY_DIR}/rootfs-sdk")
    set(ROOTFS_STAMP "${ROOTFS_SDK_DIR}/archive.sha256")
    file(SHA256 "${ROOTFS_ARCHIVE}" ROOTFS_ARCHIVE_HASH)
    set(ROOTFS_STAMP_HASH "")
    if(EXISTS "${ROOTFS_STAMP}")
        file(READ "${ROOTFS_STAMP}" ROOTFS_STAMP_HASH)
        string(STRIP "${ROOTFS_STAMP_HASH}" ROOTFS_STAMP_HASH)
    endif()
    if(NOT ROOTFS_STAMP_HASH STREQUAL ROOTFS_ARCHIVE_HASH)
        file(REMOVE_RECURSE "${ROOTFS_SDK_DIR}")
        file(MAKE_DIRECTORY "${ROOTFS_SDK_DIR}")
        file(ARCHIVE_EXTRACT
                INPUT "${ROOTFS_ARCHIVE}"
                DESTINATION "${ROOTFS_SDK_DIR}"
                PATTERNS
                "rootfs/usr/include/alsa/*"
                "rootfs/usr/lib/libasound.so"
        )
        file(WRITE "${ROOTFS_STAMP}" "${ROOTFS_ARCHIVE_HASH}\n")
    endif()
    set(ROOTFS_DIR "${ROOTFS_SDK_DIR}/rootfs")
    set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS
            "${ROOTFS_ARCHIVE}")
endif()

if(NOT EXISTS "${ROOTFS_DIR}/usr/include/alsa/asoundlib.h" OR
        NOT EXISTS "${ROOTFS_DIR}/usr/lib/libasound.so")
    message(FATAL_ERROR "ALSA headers or library are missing from ROOTFS_DIR")
endif()

get_filename_component(WINFUSION_DIR "${CMAKE_CURRENT_LIST_DIR}/../winfusion" REALPATH)

add_library(winfusion_asound SHARED IMPORTED)
set_target_properties(
        winfusion_asound PROPERTIES
        IMPORTED_LOCATION "${ROOTFS_DIR}/usr/lib/libasound.so"
)

add_library(
        asound_module_pcm_winfusion SHARED
        module_pcm_winfusion.c
        ${WINFUSION_DIR}/src/shm/shm-client.c
        ${WINFUSION_DIR}/src/shm/shm-ring.c
        ${WINFUSION_DIR}/src/shm/drivers/alsa-ipc.c
)

target_include_directories(
        asound_module_pcm_winfusion PRIVATE
        "${ROOTFS_DIR}/usr/include"
        "${WINFUSION_DIR}/include"
)

target_compile_features(
        asound_module_pcm_winfusion PRIVATE
        c_std_99
)

target_compile_definitions(
        asound_module_pcm_winfusion PRIVATE
        PIC
)

target_compile_options(
        asound_module_pcm_winfusion PRIVATE
        -Wall
        -Wextra
        -Werror
        "-ffile-prefix-map=${CMAKE_CURRENT_LIST_DIR}=android_alsa"
        "-ffile-prefix-map=${WINFUSION_DIR}=winfusion"
)

target_link_libraries(
        asound_module_pcm_winfusion PRIVATE
        winfusion_asound
)
