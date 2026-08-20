cmake_minimum_required(VERSION 3.22.1)
project(winfusion)

find_package(Threads REQUIRED)

set(WINFUSION_PACKAGE "libwinfusion")

set(WINFUSION_DIR ${CMAKE_CURRENT_SOURCE_DIR})
set(WINFUSION_SRC_DIR ${WINFUSION_DIR}/src)
set(WINFUSION_INCLUDE_DIR ${WINFUSION_DIR}/include)

add_compile_options(
        -O2
        -D__WINFUSION__
)

# winfusion_fallback
add_library(
        winfusion_fallback STATIC
        ${WINFUSION_SRC_DIR}/fallback/memfd.c
)

target_include_directories(
        winfusion_fallback PUBLIC
        ${WINFUSION_INCLUDE_DIR}/fallback/memfd
)

add_library(
        Winfusion::Fallback ALIAS
        winfusion_fallback
)

# winfusion_log
add_library(
        winfusion_log SHARED
        ${WINFUSION_SRC_DIR}/common/log.c
)

target_include_directories(
        winfusion_log PUBLIC
        ${WINFUSION_INCLUDE_DIR}
)

target_link_libraries(
        winfusion_log PRIVATE
        log
)

add_library(
        Winfusion::Log ALIAS
        winfusion_log
)

# winfusion_list
add_library(
        winfusion_list SHARED
        ${WINFUSION_SRC_DIR}/common/list.c
)

target_include_directories(
        winfusion_list PUBLIC
        ${WINFUSION_INCLUDE_DIR}
)

add_library(
        Winfusion::List ALIAS
        winfusion_list
)

# winfusion_ringbuffer
add_library(
        winfusion_ringbuffer SHARED
        ${WINFUSION_SRC_DIR}/common/ring_buffer.c
)

target_include_directories(
        winfusion_ringbuffer PUBLIC
        ${WINFUSION_INCLUDE_DIR}
)

add_library(
        Winfusion::RingBuffer ALIAS
        winfusion_ringbuffer
)

add_library(
        winfusion_shm_client STATIC
        ${WINFUSION_SRC_DIR}/shm/shm-client.c
)

target_include_directories(
        winfusion_shm_client PUBLIC
        ${WINFUSION_INCLUDE_DIR}
)

target_compile_features(
        winfusion_shm_client PUBLIC
        c_std_99
)

set_target_properties(
        winfusion_shm_client PROPERTIES
        POSITION_INDEPENDENT_CODE ON
)

add_library(
        Winfusion::SHMClient ALIAS
        winfusion_shm_client
)

add_library(
        winfusion_shm_ring STATIC
        ${WINFUSION_SRC_DIR}/shm/shm-ring.c
)

target_include_directories(
        winfusion_shm_ring PUBLIC
        ${WINFUSION_INCLUDE_DIR}
)

target_compile_features(
        winfusion_shm_ring PUBLIC
        c_std_99
)

set_target_properties(
        winfusion_shm_ring PROPERTIES
        POSITION_INDEPENDENT_CODE ON
)

target_link_libraries(
        winfusion_shm_ring PUBLIC
        Winfusion::SHMClient
)

add_library(
        Winfusion::SHMRing ALIAS
        winfusion_shm_ring
)

add_library(
        winfusion_midi_ipc STATIC
        ${WINFUSION_SRC_DIR}/shm/drivers/midi-ipc.c
)

target_include_directories(
        winfusion_midi_ipc PUBLIC
        ${WINFUSION_INCLUDE_DIR}
)

target_compile_features(
        winfusion_midi_ipc PUBLIC
        c_std_99
)

set_target_properties(
        winfusion_midi_ipc PROPERTIES
        POSITION_INDEPENDENT_CODE ON
)

target_link_libraries(
        winfusion_midi_ipc PUBLIC
        Winfusion::SHMRing
        Threads::Threads
)

add_library(
        Winfusion::MIDIIPC ALIAS
        winfusion_midi_ipc
)

add_library(
        winfusion_game_controller_ipc STATIC
        ${WINFUSION_SRC_DIR}/shm/drivers/game-controller-ipc.c
)

target_include_directories(
        winfusion_game_controller_ipc PUBLIC
        ${WINFUSION_INCLUDE_DIR}
)

target_compile_features(
        winfusion_game_controller_ipc PUBLIC
        c_std_99
)

set_target_properties(
        winfusion_game_controller_ipc PROPERTIES
        POSITION_INDEPENDENT_CODE ON
)

target_link_libraries(
        winfusion_game_controller_ipc PUBLIC
        Winfusion::SHMRing
        Threads::Threads
)

add_library(
        Winfusion::GameControllerIPC ALIAS
        winfusion_game_controller_ipc
)

add_library(
        winfusion_alsa_ipc STATIC
        ${WINFUSION_SRC_DIR}/shm/drivers/alsa-ipc.c
)

target_include_directories(
        winfusion_alsa_ipc PUBLIC
        ${WINFUSION_INCLUDE_DIR}
)

target_compile_features(
        winfusion_alsa_ipc PUBLIC
        c_std_99
)

set_target_properties(
        winfusion_alsa_ipc PROPERTIES
        POSITION_INDEPENDENT_CODE ON
)

target_link_libraries(
        winfusion_alsa_ipc PUBLIC
        Winfusion::SHMRing
        Threads::Threads
)

add_library(
        Winfusion::ALSAIPC ALIAS
        winfusion_alsa_ipc
)

add_library(
        winfusion_task_manager_ipc STATIC
        ${WINFUSION_SRC_DIR}/shm/drivers/task-manager-ipc.c
)

target_include_directories(
        winfusion_task_manager_ipc PUBLIC
        ${WINFUSION_INCLUDE_DIR}
)

target_compile_features(
        winfusion_task_manager_ipc PUBLIC
        c_std_99
)

set_target_properties(
        winfusion_task_manager_ipc PROPERTIES
        POSITION_INDEPENDENT_CODE ON
)

target_link_libraries(
        winfusion_task_manager_ipc PUBLIC
        Winfusion::SHMRing
        Threads::Threads
)

add_library(
        Winfusion::TaskManagerIPC ALIAS
        winfusion_task_manager_ipc
)

# winfusion
add_library(
        winfusion SHARED
        ${WINFUSION_SRC_DIR}/shm/shm-server.c
        ${WINFUSION_SRC_DIR}/shm/shm-ring.c
        ${WINFUSION_SRC_DIR}/shm/drivers/midi-ipc.c
        ${WINFUSION_SRC_DIR}/shm/drivers/midi_driver.c
        ${WINFUSION_SRC_DIR}/shm/drivers/game-controller-ipc.c
        ${WINFUSION_SRC_DIR}/shm/drivers/game_controller_driver.c
        ${WINFUSION_SRC_DIR}/shm/drivers/task-manager-ipc.c
        ${WINFUSION_SRC_DIR}/shm/drivers/task_manager_driver.c
        ${WINFUSION_SRC_DIR}/shm/drivers/alsa-ipc.c
        ${WINFUSION_SRC_DIR}/shm/drivers/alsa_driver.c
        ${WINFUSION_SRC_DIR}/wayland/weston.c
        ${WINFUSION_SRC_DIR}/wayland/weston-config.c
        ${WINFUSION_SRC_DIR}/wayland/weston-input.c
        ${WINFUSION_SRC_DIR}/wayland/weston-text-input.c
)

target_include_directories(
        winfusion PRIVATE
        ${WINFUSION_INCLUDE_DIR}
)

target_link_libraries(
        winfusion PRIVATE
        Winfusion::Log
        Winfusion::RingBuffer
        Winfusion::SHMClient
        Threads::Threads
        ashmem
        aaudio
        android
        dl
        EGL
        GLESv2
        fluidsynth
        weston
        wayland-protocols-text-input-unstable-v3
        pixman
)
