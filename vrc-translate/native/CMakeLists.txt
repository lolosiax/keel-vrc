cmake_minimum_required(VERSION 3.20)

project(ovrtranslate_native LANGUAGES CXX RC)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# 发布为独立 DLL，统一静态链接 CRT，避免用户机器缺 VC++ 运行库
set(CMAKE_MSVC_RUNTIME_LIBRARY "MultiThreaded$<$<CONFIG:Debug>:Debug>")

# ---------------------------------------------------------------------------
# 引擎 DLL：音频采集 + OpenVR 悬浮窗 + ASR/翻译/OSC 管线
# ---------------------------------------------------------------------------
add_library(ovrt_engine SHARED
    src/ovrt_engine.cpp
    src/ovrt_audio.cpp
    src/ovrt_overlay.cpp
    src/ovrt_pipeline.cpp
    src/ovrt_net.cpp
)

target_include_directories(ovrt_engine PRIVATE
    include
    include/openvr
    src
    webview/third_party
)

target_compile_definitions(ovrt_engine PRIVATE
    OVRT_ENGINE_BUILD
    UNICODE
    _UNICODE
    NOMINMAX
    WIN32_LEAN_AND_MEAN
    _WIN32_WINNT=0x0A00
)

if(MSVC)
    target_compile_options(ovrt_engine PRIVATE /utf-8 /W4 /permissive-)
endif()

target_link_libraries(ovrt_engine PRIVATE
    ole32
    oleaut32
    user32
    gdi32
    shell32
    shlwapi
    advapi32
    winhttp
    ws2_32
    d3d11
    dxgi
)

set_target_properties(ovrt_engine PROPERTIES OUTPUT_NAME "ovrt_engine")

# ---------------------------------------------------------------------------
# WebView2 外壳 DLL：控制面板
# ---------------------------------------------------------------------------
set(WEBVIEW2_DIR "${CMAKE_CURRENT_SOURCE_DIR}/webview/third_party/webview2")

add_library(ovrt_webview SHARED
    src/ovrt_webview.cpp
    webview/ovrt_webview.rc
)

target_include_directories(ovrt_webview PRIVATE
    include
    webview
    webview/third_party
    webview/third_party/webview2
)

target_compile_definitions(ovrt_webview PRIVATE
    OVRT_WEBVIEW_BUILD
    UNICODE
    _UNICODE
    NOMINMAX
    WIN32_LEAN_AND_MEAN
    _WIN32_WINNT=0x0A00
)

if(MSVC)
    target_compile_options(ovrt_webview PRIVATE /utf-8 /W4 /permissive-)
endif()

target_link_libraries(ovrt_webview PRIVATE
    ole32
    oleaut32
    user32
    gdi32
    shell32
    shlwapi
    dwmapi
    "${WEBVIEW2_DIR}/WebView2Loader.dll.lib"
)

set_target_properties(ovrt_webview PROPERTIES OUTPUT_NAME "ovrt_webview")

add_custom_command(TARGET ovrt_webview POST_BUILD
    COMMAND ${CMAKE_COMMAND} -E copy_if_different
        "${WEBVIEW2_DIR}/WebView2Loader.dll"
        "$<TARGET_FILE_DIR:ovrt_webview>/WebView2Loader.dll"
)
