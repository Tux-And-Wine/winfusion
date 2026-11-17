cmake_minimum_required(VERSION 3.22.1)
project(weston)

set(WESTON_PACKAGE "weston")
set(WESTON_VERSION "16.0.0")

set(WESTON_DIR ${CMAKE_CURRENT_SOURCE_DIR})
set(WESTON_SRC_DIR ${WESTON_DIR}/repo/libweston)
set(WESTON_SHARED_DIR ${WESTON_DIR}/repo/shared)
set(WESTON_PROTOCOL_DIR ${WESTON_DIR}/repo/protocol)
set(WESTON_INCLUDE_DIR ${WESTON_DIR}/repo/include)
set(AUTOGEN_DIR ${WESTON_DIR}/autogen)
set(PROTOCOL_INSTALL_DIR ${WESTON_DIR}/protocol)

set(CONFIG_H_IN ${WESTON_DIR}/config.h.in)
set(CONFIG_H_DEST ${AUTOGEN_DIR}/config/config.h)

set(GIT_VERSION_H_IN ${WESTON_SRC_DIR}/git-version.h.meson)
set(GIT_VERSION_H_DEST ${AUTOGEN_DIR}/config/git-version.h)

set(VERSION_H_IN ${WESTON_INCLUDE_DIR}/libweston/version.h.in)
set(VERSION_H_DEST ${AUTOGEN_DIR}/include/libweston/version.h)

# import xxd tool
set(PY_XXD_TOOL_PATH ${WESTON_DIR}/repo/tools/xxd.py)
include(${WESTON_DIR}/xxd.cmake)

include(CheckFunctionExists)
include(CheckIncludeFile)

# Check if need to update submodule
check_repo(${WESTON_DIR}/repo)

# Check
set(MAJOR_IN_SYSMACROS 1)
set(MAJOR_IN_MKDEV 1)
set(_GNU_SOURCE 1)
set(_ALL_SOURCE 1)
set(EGL_NO_X11 1)
set(MESA_EGL_NO_X11_HEADERS 1)
set(EGL_NO_PLATFORM_SPECIFIC_TYPES 1)
set(PACKAGE_STRING ON)
set(PACKAGE_VERSION ON)
set(VERSION ON)
set(PACKAGE_URL "https://wayland.freedesktop.org")
set(PACKAGE_BUGREPORT "https://gitlab.freedesktop.org/wayland/weston/issues/")
set(BINDIR " ")
set(DATADIR " ")
set(LIBEXECDIR " ")
set(MODULEDIR " ")
set(LIBWESTON_MODULEDIR " ")
set(WESTON_NATIVE_BACKEND " ")
set(HAVE_PANGO 0)
set(HAVE_JPEG 0)
set(HAVE_WEBP 0)
set(HAVE_XWAYLAND_LISTENFD 0)
set(BUILD_XWAYLAND 0)
set(XSERVER_PATH 0)
set(WESTON_SHELL_CLIENT "winfusion-desktop.so")
check_function_exists(mkostemp HAVE_MKOSTEMP)
check_function_exists(strchrnul HAVE_STRCHRNUL)
check_function_exists(initgroups HAVE_INITGROUPS)
check_function_exists(posix_fallocate HAVE_POSIX_FALLOCATE)
#check_function_exists(memfd_create HAVE_MEMFD_CREATE)
set(HAVE_MEMFD_CREATE 1)
check_function_exists(unreachable HAVE_UNREACHABLE)
check_include_file("linux/sync_file.h" HAVE_LINUX_SYNC_FILE_H)
check_c_source_compiles("
    int main(int argc, char** argv) {return __builtin_clz(1);}
" HAVE_BUILTIN_CLZ)
check_c_source_compiles("
    int main(int argc, char** argv) {return __builtin_bswap32(0);}
" HAVE_BUILTIN_BSWAP32)
check_c_source_compiles("
    int main(int argc, char** argv) {return __builtin_popcount(0);}
" HAVE_BUILTIN_POPCOUNT)

set(VCS_TAG ${WESTON_VERSION})
set(ENABLE_EGL 1)
set(HAVE_XKBCOMMON_COMPOSE 1)

file(MAKE_DIRECTORY ${PROTOCOL_INSTALL_DIR})
file(MAKE_DIRECTORY ${AUTOGEN_DIR})
file(MAKE_DIRECTORY ${AUTOGEN_DIR}/include)
file(MAKE_DIRECTORY ${AUTOGEN_DIR}/include/libweston)
file(MAKE_DIRECTORY ${AUTOGEN_DIR}/config)
file(MAKE_DIRECTORY ${AUTOGEN_DIR}/shaders)

# Generate config.h
configure_file(
        ${CONFIG_H_IN}
        ${CONFIG_H_DEST}
        @ONLY
)

# Generate git-version.h
configure_file(
        ${GIT_VERSION_H_IN}
        ${GIT_VERSION_H_DEST}
        @ONLY
)

# Generate version.h
string(REPLACE "." ";" VERSION_LIST "${WESTON_VERSION}")
list(GET VERSION_LIST 0 WESTON_VERSION_MAJOR)
list(GET VERSION_LIST 1 WESTON_VERSION_MINOR)
list(GET VERSION_LIST 2 WESTON_VERSION_MICRO)
configure_file(
        ${VERSION_H_IN}
        ${VERSION_H_DEST}
        @ONLY
)

# Generate fragment-shader.h
# 1) Configure-time: force regeneration so a clean build always gets the
#    latest shader, even if the build tree was wiped.
execute_process(
        COMMAND ${Python3_EXECUTABLE} ${PY_XXD_TOOL_PATH}
                ${WESTON_SRC_DIR}/renderer-gl/fragment.glsl
                ${AUTOGEN_DIR}/shaders/fragment-shader.h
                -n fragment_shader
        ERROR_VARIABLE error_out
        RESULT_VARIABLE ret
)
if (NOT ret EQUAL 0)
    message(FATAL_ERROR "Exec: xxd fragment.glsl Error: ${error_out}")
endif ()

# 2) Build-time: regenerate whenever the .glsl changes during incremental
#    builds (re-runs configure otherwise).
add_custom_command(
        OUTPUT ${AUTOGEN_DIR}/shaders/fragment-shader.h
        COMMAND ${Python3_EXECUTABLE} ${PY_XXD_TOOL_PATH}
                ${WESTON_SRC_DIR}/renderer-gl/fragment.glsl
                ${AUTOGEN_DIR}/shaders/fragment-shader.h
                -n fragment_shader
        DEPENDS ${WESTON_SRC_DIR}/renderer-gl/fragment.glsl
        COMMENT "Regenerating fragment-shader.h"
        VERBATIM
)
add_custom_target(weston-fragment-header DEPENDS ${AUTOGEN_DIR}/shaders/fragment-shader.h)

# Generate vertex-shader.h
execute_process(
        COMMAND ${Python3_EXECUTABLE} ${PY_XXD_TOOL_PATH}
                ${WESTON_SRC_DIR}/renderer-gl/vertex.glsl
                ${AUTOGEN_DIR}/shaders/vertex-shader.h
                -n vertex_shader
        ERROR_VARIABLE error_out
        RESULT_VARIABLE ret
)
if (NOT ret EQUAL 0)
    message(FATAL_ERROR "Exec: xxd vertex.glsl Error: ${error_out}")
endif ()

add_custom_command(
        OUTPUT ${AUTOGEN_DIR}/shaders/vertex-shader.h
        COMMAND ${Python3_EXECUTABLE} ${PY_XXD_TOOL_PATH}
                ${WESTON_SRC_DIR}/renderer-gl/vertex.glsl
                ${AUTOGEN_DIR}/shaders/vertex-shader.h
                -n vertex_shader
        DEPENDS ${WESTON_SRC_DIR}/renderer-gl/vertex.glsl
        COMMENT "Regenerating vertex-shader.h"
        VERBATIM
)
add_custom_target(weston-vertex-header DEPENDS ${AUTOGEN_DIR}/shaders/vertex-shader.h)

# Install weston protocols
file(GLOB_RECURSE WESTON_INTERNAL_PROTOCOLS "${WESTON_PROTOCOL_DIR}/*.xml")
foreach (PROTOCOL_XML IN LISTS WESTON_INTERNAL_PROTOCOLS)
    get_filename_component(BASE_NAME ${PROTOCOL_XML} NAME_WE)

    # generate protocol files by wayland-scanner
    wayland_scanner("" "client-header" ${PROTOCOL_XML} "${PROTOCOL_INSTALL_DIR}/${BASE_NAME}-client-protocol.h")
    wayland_scanner("" "server-header" ${PROTOCOL_XML} "${PROTOCOL_INSTALL_DIR}/${BASE_NAME}-server-protocol.h")
    wayland_scanner("" "public-code" ${PROTOCOL_XML} "${PROTOCOL_INSTALL_DIR}/${BASE_NAME}-protocol.c")

    set(TARGET_NAME "weston-${BASE_NAME}")

    add_library(${TARGET_NAME} STATIC ${PROTOCOL_INSTALL_DIR}/${BASE_NAME}-protocol.c)
    target_link_libraries(${TARGET_NAME} PRIVATE wayland-util wayland-protocol-core)
    target_include_directories(${TARGET_NAME} PUBLIC ${PROTOCOL_INSTALL_DIR})
endforeach ()

# Install headers
set(WESTON_HEADERS
        ${WESTON_INCLUDE_DIR}/libweston/colorimetry.h
        ${WESTON_INCLUDE_DIR}/libweston/config-parser.h
        ${WESTON_INCLUDE_DIR}/libweston/libweston.h
        ${WESTON_INCLUDE_DIR}/libweston/desktop.h
        ${WESTON_INCLUDE_DIR}/libweston/linalg.h
        ${WESTON_INCLUDE_DIR}/libweston/linalg-3.h
        ${WESTON_INCLUDE_DIR}/libweston/linalg-4.h
        ${WESTON_INCLUDE_DIR}/libweston/linalg-types.h
        ${WESTON_INCLUDE_DIR}/libweston/matrix.h
        ${WESTON_INCLUDE_DIR}/libweston/plugin-registry.h
        ${WESTON_INCLUDE_DIR}/libweston/windowed-output-api.h
        ${WESTON_INCLUDE_DIR}/libweston/weston-log.h
        ${WESTON_INCLUDE_DIR}/libweston/zalloc.h
        ${WESTON_INCLUDE_DIR}/libweston/remoting-plugin.h
        ${WESTON_INCLUDE_DIR}/libweston/pipewire-plugin.h
        ${WESTON_INCLUDE_DIR}/libweston/shell-utils.h
        ${WESTON_INCLUDE_DIR}/libweston/backend-winfusion.h
        ${WESTON_DIR}/repo/libweston/winfusion-ahb.h
)
foreach (HEADER_FILE IN LISTS WESTON_HEADERS)
    configure_file(
            ${HEADER_FILE}
            ${AUTOGEN_DIR}/include/libweston
            COPYONLY
    )
endforeach ()

# C args
add_compile_options(
        -D__WINFUSION__
        -Wmissing-prototypes
        -Wno-unused-parameter
        -Wno-shift-negative-value # required due to Pixman
        -Wno-missing-field-initializers
        -Wno-pedantic
        -Wundef
        -fvisibility=hidden
)

# libmatrix_c
add_library(
        matrix_c STATIC
        ${WESTON_SHARED_DIR}/matrix.c
)

target_link_libraries(
        matrix_c PUBLIC
        wayland-server
)

target_include_directories(
        matrix_c PUBLIC
        ${AUTOGEN_DIR}/config
        ${AUTOGEN_DIR}/include
)

# libweston-shared
add_library(
        weston-shared STATIC
        ${WESTON_SHARED_DIR}/config-parser.c
        ${WESTON_SHARED_DIR}/option-parser.c
        ${WESTON_SHARED_DIR}/file-util.c
        ${WESTON_SHARED_DIR}/os-compatibility.c
        ${WESTON_SHARED_DIR}/process-util.c
        ${WESTON_SHARED_DIR}/hash.c
)

target_link_libraries(
        weston-shared PUBLIC
        wayland-client
        pixman
        xkbcommon
        EGL
        # for memfd_create
        Winfusion::Fallback
)

target_include_directories(
        weston-shared PUBLIC
        ${WESTON_SHARED_DIR}
        ${WESTON_DIR}/repo
        ${AUTOGEN_DIR}/include
)

target_include_directories(
        weston-shared PRIVATE
        ${AUTOGEN_DIR}/config
)

# libweston
add_library(
        weston SHARED
        # libweston
        ${WESTON_SRC_DIR}/alpha-modifier.c
        ${WESTON_SRC_DIR}/animation.c
        ${WESTON_SRC_DIR}/auth.c
        ${WESTON_SRC_DIR}/bindings.c
        ${WESTON_SRC_DIR}/clipboard.c
        ${WESTON_SRC_DIR}/color.c
        ${WESTON_SRC_DIR}/color-properties.c
        ${WESTON_SRC_DIR}/color-management.c
        ${WESTON_SRC_DIR}/color-representation.c
        ${WESTON_SRC_DIR}/color-noop.c
        ${WESTON_SRC_DIR}/color-operations.c
        ${WESTON_SRC_DIR}/color-profile-param-builder.c
        ${WESTON_SRC_DIR}/compositor.c
        ${WESTON_SRC_DIR}/content-protection.c
        ${WESTON_SRC_DIR}/commit-timing.c
        ${WESTON_SRC_DIR}/cursor-shape.c
        ${WESTON_SRC_DIR}/data-device.c
        ${WESTON_SRC_DIR}/drm-formats.c
        ${WESTON_SRC_DIR}/fifo.c
        ${WESTON_SRC_DIR}/id-number-allocator.c
        ${WESTON_SRC_DIR}/input.c
        ${WESTON_SRC_DIR}/linux-dmabuf.c
        ${WESTON_SRC_DIR}/linux-explicit-synchronization.c
        ${WESTON_SRC_DIR}/linux-sync-file.c
        ${WESTON_SRC_DIR}/log.c
        ${WESTON_SRC_DIR}/noop-renderer.c
        ${WESTON_SRC_DIR}/output-capture.c
        ${WESTON_SRC_DIR}/pixel-formats.c
        ${WESTON_SRC_DIR}/pixman-renderer.c
        ${WESTON_SRC_DIR}/plugin-registry.c
        ${WESTON_SRC_DIR}/renderer-borders.c
        ${WESTON_SRC_DIR}/surface-state.c
        ${WESTON_SRC_DIR}/timeline.c
        ${WESTON_SRC_DIR}/touch-calibration.c
        ${WESTON_SRC_DIR}/weston-log-wayland.c
        ${WESTON_SRC_DIR}/weston-log-file.c
        ${WESTON_SRC_DIR}/weston-log-flight-rec.c
        ${WESTON_SRC_DIR}/weston-log.c
        ${WESTON_SRC_DIR}/weston-direct-display.c
        ${WESTON_SRC_DIR}/winfusion-ahb.c
        # libweston/desktop
        ${WESTON_SRC_DIR}/desktop/libweston-desktop.c
        ${WESTON_SRC_DIR}/desktop/client.c
        ${WESTON_SRC_DIR}/desktop/seat.c
        ${WESTON_SRC_DIR}/desktop/surface.c
        ${WESTON_SRC_DIR}/desktop/xwayland.c
        ${WESTON_SRC_DIR}/desktop/xdg-shell.c
        ${WESTON_SRC_DIR}/desktop/xdg-shell-v6.c
        # libweston/shell-utils
        ${WESTON_SRC_DIR}/shell-utils/shell-utils.c
        # 光标主题解析（libwayland-cursor 里的那份，纯文件解析，不需要 wl_shm）
        ${WESTON_DIR}/../wayland/repo/cursor/xcursor.c
)

target_link_libraries(
        weston PUBLIC
        android
        wayland-server
        pixman
        xkbcommon
        EGL
        weston-shared
        matrix_c
        cairo
        cairo-shared
        # libweston
        wayland-protocols-alpha-modifier-v1
        wayland-protocols-color-management-v1
        wayland-protocols-color-representation-v1
        wayland-protocols-commit-timing-v1
        wayland-protocols-cursor-shape-v1
        wayland-protocols-fifo-v1
        wayland-protocols-linux-dmabuf-unstable-v1
        wayland-protocols-linux-explicit-synchronization-unstable-v1
        weston-winfusion-buffer-v1
        wayland-protocols-input-method-unstable-v1
        wayland-protocols-input-timestamps-unstable-v1
        wayland-protocols-presentation-time
        wayland-protocols-pointer-constraints-unstable-v1
        wayland-protocols-relative-pointer-unstable-v1
        wayland-protocols-single-pixel-buffer-v1
        wayland-protocols-tearing-control-v1
        weston-text-cursor-position
        wayland-protocols-text-input-unstable-v1
        weston-weston-touch-calibration
        weston-weston-content-protection
        wayland-protocols-viewporter
        wayland-protocols-xdg-output-unstable-v1
        weston-weston-debug
        weston-weston-direct-display
        weston-weston-output-capture
        wayland-protocols-tablet-unstable-v2
        # libweston/desktop
        wayland-protocols-xdg-shell-unstable-v6
        wayland-protocols-xdg-shell
)

target_include_directories(
        weston PUBLIC
        ${AUTOGEN_DIR}/include
)

target_include_directories(
        weston PRIVATE
        ${AUTOGEN_DIR}/config
        ${WESTON_SRC_DIR}
        ${WESTON_DIR}/repo
        ${WESTON_DIR}/../cairo/autogen/include
        ${WESTON_DIR}/../wayland/repo/cursor
)

# libcairo-shared
add_library(
        cairo-shared STATIC
        ${WESTON_SHARED_DIR}/image-loader.c
        ${WESTON_SHARED_DIR}/cairo-util.c
        ${WESTON_SHARED_DIR}/frame.c
)

target_link_libraries(
        cairo-shared PUBLIC
        weston-shared
        cairo
        png
        pixman
)

target_include_directories(
        cairo-shared PRIVATE
        ${AUTOGEN_DIR}/config
        ${WESTON_DIR}/repo
)

# libwinfusion-backend
add_library(
        winfusion-backend SHARED
        ${WESTON_SRC_DIR}/backend-winfusion/winfusion.c
)

target_link_libraries(
        winfusion-backend PUBLIC
        weston
        GLESv2
)

target_include_directories(
        winfusion-backend PRIVATE
        ${WESTON_SRC_DIR}
        ${WESTON_DIR}/repo
        ${AUTOGEN_DIR}/config
)

set_target_properties(winfusion-backend PROPERTIES PREFIX "")

# libwinfusion-frontend
add_library(
        winfusion-frontend STATIC
        ${WESTON_DIR}/repo/frontend-winfusion/exec.c
        ${WESTON_DIR}/repo/frontend-winfusion/screenshooter.c
        ${WESTON_DIR}/repo/frontend-winfusion/text-backend.c
)

target_link_libraries(
        winfusion-frontend PUBLIC
        weston
        weston-shared
)

target_include_directories(
        winfusion-frontend PRIVATE
        ${WESTON_DIR}/repo/frontend
        ${AUTOGEN_DIR}/config
)

# libdesktop-shell
add_library(
        desktop-shell SHARED
        ${WESTON_DIR}/repo/desktop-shell/shell.c
        ${WESTON_DIR}/repo/desktop-shell/input-panel.c
        ${WESTON_DIR}/repo/desktop-shell/winfusion-desktop.c
)

target_link_libraries(
        desktop-shell PUBLIC
        weston
        winfusion-frontend
        weston-weston-desktop-shell
        weston-winfusion-desktop-v1
        wayland-protocols-input-method-unstable-v1
)

target_include_directories(
        desktop-shell PUBLIC
        ${AUTOGEN_DIR}/include
)

target_include_directories(
        desktop-shell PRIVATE
        ${WESTON_SRC_DIR}
        ${WESTON_INCLUDE_DIR}
        ${WESTON_DIR}/repo
        ${AUTOGEN_DIR}/config
)

set_target_properties(desktop-shell PROPERTIES PREFIX "")

# libgl-renderer
add_library(
        gl-renderer SHARED
        ${WESTON_SRC_DIR}/renderer-gl/egl-glue.c
        ${WESTON_SRC_DIR}/renderer-gl/gl-renderer.c
        ${WESTON_SRC_DIR}/renderer-gl/gl-shader-config-color-transformation.c
        ${WESTON_SRC_DIR}/renderer-gl/gl-shaders.c
        ${WESTON_SRC_DIR}/renderer-gl/gl-utils.c
        ${WESTON_SRC_DIR}/vertex-clipping.c
)

target_link_libraries(
        gl-renderer PUBLIC
        weston
        GLESv3
)

add_dependencies(
        gl-renderer
        weston-fragment-header
        weston-vertex-header
)

target_include_directories(
        gl-renderer PRIVATE
        ${WESTON_SRC_DIR}
        ${WESTON_SRC_DIR}/renderer-gl
        ${WESTON_INCLUDE_DIR}
        ${WESTON_DIR}/repo
        ${AUTOGEN_DIR}/config
        ${AUTOGEN_DIR}/shaders
)

set_target_properties(gl-renderer PROPERTIES PREFIX "")

# libweston-window-kit
add_library(
        weston-window-kit STATIC
        ${WESTON_DIR}/repo/clients/window.c
)

target_link_libraries(
        weston-window-kit PUBLIC
        cairo-shared
        matrix_c
        wayland-cursor
        weston-shared
        wayland-protocols-color-management-v1
        wayland-protocols-single-pixel-buffer-v1
        weston-text-cursor-position
        wayland-protocols-pointer-constraints-unstable-v1
        wayland-protocols-relative-pointer-unstable-v1
        wayland-protocols-tablet-unstable-v2
        wayland-protocols-viewporter
        wayland-protocols-xdg-shell
)

target_include_directories(
        weston-window-kit PUBLIC
        ${WESTON_DIR}/repo/clients
)

target_include_directories(
        weston-window-kit PRIVATE
        ${WESTON_DIR}/repo
        ${AUTOGEN_DIR}/config
)

# client winfusion-desktop
add_executable(
        winfusion-desktop
        ${WESTON_DIR}/repo/frontend-winfusion/client.c
)

target_link_libraries(
        winfusion-desktop PRIVATE
        wayland-client
        weston-weston-desktop-shell
        weston-window-kit
)

target_include_directories(
        winfusion-desktop PRIVATE
        ${WESTON_INCLUDE_DIR}
        ${WESTON_DIR}/repo
        ${AUTOGEN_DIR}/config
)

set_target_properties(winfusion-desktop PROPERTIES OUTPUT_NAME "winfusion-desktop.so")

# client winfusion-desktop-full (debug: full Weston desktop-shell client)
add_executable(
        winfusion-desktop-full
        ${WESTON_DIR}/repo/clients/desktop-shell.c
)

target_link_libraries(
        winfusion-desktop-full PRIVATE
        wayland-client
        cairo-shared
        weston-weston-desktop-shell
        weston-window-kit
        wayland-protocols-tablet-unstable-v2
)

target_include_directories(
        winfusion-desktop-full PRIVATE
        ${WESTON_INCLUDE_DIR}
        ${WESTON_DIR}/repo
        ${AUTOGEN_DIR}/config
        ${WESTON_DIR}/../cairo/autogen/include
)

set_target_properties(winfusion-desktop-full PROPERTIES OUTPUT_NAME "winfusion-desktop-full.so")

# client weston-simple-shm
add_executable(
        weston-simple-shm
        ${WESTON_DIR}/repo/clients/simple-shm.c
)

target_link_libraries(
        weston-simple-shm PRIVATE
        wayland-client
        weston-shared
        wayland-protocols-xdg-shell
        weston-ivi-application
)

target_include_directories(
        weston-simple-shm PRIVATE
        ${WESTON_INCLUDE_DIR}
        ${WESTON_DIR}/repo
        ${AUTOGEN_DIR}/config
)

set_target_properties(weston-simple-shm PROPERTIES OUTPUT_NAME "weston-simple-shm.so")

# client weston-simple-damage
add_executable(
        weston-simple-damage
        ${WESTON_DIR}/repo/clients/simple-damage.c
)

target_link_libraries(
        weston-simple-damage PRIVATE
        wayland-client
        weston-shared
        wayland-protocols-viewporter
        wayland-protocols-xdg-shell
)

target_include_directories(
        weston-simple-damage PRIVATE
        ${WESTON_INCLUDE_DIR}
        ${WESTON_DIR}/repo
        ${AUTOGEN_DIR}/config
)

set_target_properties(weston-simple-damage PROPERTIES OUTPUT_NAME "weston-simple-damage.so")

# client weston-simple-egl
add_executable(
        weston-simple-egl
        ${WESTON_DIR}/repo/clients/simple-egl.c
)

target_link_libraries(
        weston-simple-egl PRIVATE
        matrix_c
        wayland-client
        wayland-egl
        wayland-cursor
        wayland-protocols-fractional-scale-v1
        wayland-protocols-tearing-control-v1
        wayland-protocols-viewporter
        wayland-protocols-xdg-shell
        weston-ivi-application
        EGL
        GLESv2
)

target_include_directories(
        weston-simple-egl PRIVATE
        ${WESTON_INCLUDE_DIR}
        ${WESTON_DIR}/repo
        ${AUTOGEN_DIR}/config
)

set_target_properties(weston-simple-egl PROPERTIES OUTPUT_NAME "weston-simple-egl.so")

# client weston-simple-touch
add_executable(
        weston-simple-touch
        ${WESTON_DIR}/repo/clients/simple-touch.c
)

target_link_libraries(
        weston-simple-touch PRIVATE
        wayland-client
        weston-shared
        wayland-protocols-xdg-shell
)

target_include_directories(
        weston-simple-touch PRIVATE
        ${WESTON_INCLUDE_DIR}
        ${WESTON_DIR}/repo
        ${AUTOGEN_DIR}/config
)

set_target_properties(weston-simple-touch PROPERTIES OUTPUT_NAME "weston-simple-touch.so")

# client weston-terminal
add_executable(
        weston-terminal
        ${WESTON_DIR}/repo/clients/terminal.c
)

target_link_libraries(
        weston-terminal PRIVATE
        wayland-client
        weston-window-kit
)

target_include_directories(
        weston-terminal PRIVATE
        ${WESTON_INCLUDE_DIR}
        ${WESTON_DIR}/repo
        ${AUTOGEN_DIR}/config
)

set_target_properties(weston-terminal PROPERTIES OUTPUT_NAME "weston-terminal.so")
