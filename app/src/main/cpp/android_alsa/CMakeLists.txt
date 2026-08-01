cmake_minimum_required(VERSION 3.22.1)

project(winfusion_alsa_plugin C)

set(ALSA_SDK_DIR "${CMAKE_CURRENT_LIST_DIR}/sdk")

if(NOT EXISTS "${ALSA_SDK_DIR}/include/alsa/asoundlib.h" OR
        NOT EXISTS "${ALSA_SDK_DIR}/lib/libasound.so")
    message(FATAL_ERROR "ALSA headers or library are missing from ALSA_SDK_DIR")
endif()

get_filename_component(WINFUSION_DIR "${CMAKE_CURRENT_LIST_DIR}/../winfusion" REALPATH)

add_library(winfusion_asound SHARED IMPORTED)
set_target_properties(
        winfusion_asound PROPERTIES
        IMPORTED_LOCATION "${ALSA_SDK_DIR}/lib/libasound.so"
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
        "${ALSA_SDK_DIR}/include"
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
