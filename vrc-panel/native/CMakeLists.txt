cmake_minimum_required(VERSION 3.20)

project(vrcpanel_native LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# 发布为独立 DLL，统一静态链接 CRT，避免用户机器缺 VC++ 运行库
set(CMAKE_MSVC_RUNTIME_LIBRARY "MultiThreaded$<$<CONFIG:Debug>:Debug>")

# ---------------------------------------------------------------------------
# 第三方源码（静态库，随 DLL 一起链接，不入插件资源）
#   - FreeType 2.15.0：RmlUi 的字体引擎（只保留字形解析，关掉 PNG/BZip2/HarfBuzz/Brotli）
#   - RmlUi 6.3：RML/RCSS 布局与数据绑定；Win32 + DX11 后端源码在 Backends/ 下直接编进目标
# 来源与许可见 third_party/README.md
# ---------------------------------------------------------------------------
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)

set(FT_DISABLE_ZLIB ON CACHE BOOL "" FORCE)
set(FT_DISABLE_BZIP2 ON CACHE BOOL "" FORCE)
set(FT_DISABLE_PNG ON CACHE BOOL "" FORCE)
set(FT_DISABLE_HARFBUZZ ON CACHE BOOL "" FORCE)
set(FT_DISABLE_BROTLI ON CACHE BOOL "" FORCE)
set(FT_DISABLE_HVF ON CACHE BOOL "" FORCE)
set(FT_REQUIRE_ZLIB OFF CACHE BOOL "" FORCE)
set(FT_REQUIRE_BZIP2 OFF CACHE BOOL "" FORCE)
set(FT_REQUIRE_PNG OFF CACHE BOOL "" FORCE)
set(FT_REQUIRE_HARFBUZZ OFF CACHE BOOL "" FORCE)
set(FT_REQUIRE_BROTLI OFF CACHE BOOL "" FORCE)
add_subdirectory(third_party/freetype EXCLUDE_FROM_ALL)

# RmlUi 通过 find_package(Freetype) 找 Freetype::Freetype；直接指向源码子目录的接口目标
if(NOT TARGET Freetype::Freetype)
    add_library(Freetype::Freetype ALIAS freetype-interface)
endif()

set(RMLUI_SAMPLES OFF CACHE BOOL "" FORCE)
set(RMLUI_TESTS OFF CACHE BOOL "" FORCE)
set(RMLUI_PRECOMPILED_HEADERS OFF CACHE BOOL "" FORCE)
set(RMLUI_COMPILER_OPTIONS OFF CACHE BOOL "" FORCE)
set(RMLUI_WARNINGS_AS_ERRORS OFF CACHE BOOL "" FORCE)
set(RMLUI_LUA_BINDINGS OFF CACHE BOOL "" FORCE)
set(RMLUI_LOTTIE_PLUGIN OFF CACHE BOOL "" FORCE)
set(RMLUI_SVG_PLUGIN OFF CACHE BOOL "" FORCE)
set(RMLUI_THIRDPARTY_CONTAINERS ON CACHE BOOL "" FORCE)
add_subdirectory(third_party/rmlui EXCLUDE_FROM_ALL)

# ---------------------------------------------------------------------------
# 引擎 DLL：桌面预览窗口（临时替代 OpenVR）+ RmlUi 数据绑定 + 后续 OpenVR Overlay
# ---------------------------------------------------------------------------
set(RMLUI_BACKEND_DIR "${CMAKE_CURRENT_SOURCE_DIR}/third_party/rmlui/Backends")

add_library(vrcp_engine SHARED
    src/vrcp_engine.cpp
    src/vrcp_panel.cpp
    src/vrcp_surfaces.cpp
    src/vrcp_openvr.cpp
    "${RMLUI_BACKEND_DIR}/RmlUi_Platform_Win32.cpp"
    "${RMLUI_BACKEND_DIR}/RmlUi_Renderer_DX11.cpp"
    "${RMLUI_BACKEND_DIR}/RmlUi_Backend_Win32_DX11.cpp"
)

target_include_directories(vrcp_engine PRIVATE
    include
    include/openvr
    src
    "${RMLUI_BACKEND_DIR}"
)

target_compile_definitions(vrcp_engine PRIVATE
    VRCP_ENGINE_BUILD
    UNICODE
    _UNICODE
    NOMINMAX
    WIN32_LEAN_AND_MEAN
    _WIN32_WINNT=0x0A00
)

if(MSVC)
    # RmlUi_Include_Windows.h 会无条件重复定义 UNICODE / WIN32_LEAN_AND_MEAN，屏蔽无害的 C4005
    target_compile_options(vrcp_engine PRIVATE /utf-8 /W4 /permissive- /wd4005)
endif()

target_link_libraries(vrcp_engine PRIVATE
    rmlui_core
    rmlui_debugger
    Freetype::Freetype
    ole32
    user32
    gdi32
    shell32
    shlwapi
    advapi32
    imm32
    d3d11
    dxgi
    d3dcompiler
)

set_target_properties(vrcp_engine PROPERTIES OUTPUT_NAME "vrcp_engine")

# ---------------------------------------------------------------------------
# 原生 UI 冒烟程序：只走 vrcp_engine.h 的 C ABI，推送样例数据并打印窗口动作。
# 只用于开发验证，不进入插件包。
# ---------------------------------------------------------------------------
add_executable(vrcp_demo tools/vrcp_demo.cpp)
target_include_directories(vrcp_demo PRIVATE include)
target_compile_definitions(vrcp_demo PRIVATE UNICODE _UNICODE NOMINMAX WIN32_LEAN_AND_MEAN _WIN32_WINNT=0x0A00)
if(MSVC)
    target_compile_options(vrcp_demo PRIVATE /utf-8 /W4 /permissive-)
endif()
target_link_libraries(vrcp_demo PRIVATE vrcp_engine user32)
