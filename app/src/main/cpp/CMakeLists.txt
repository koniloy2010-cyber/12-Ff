cmake_minimum_required(VERSION 3.22.1)
project(xkb_dsp_engine LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_library(
    xkb_dsp_engine
    SHARED
    xkb_dsp_engine.cpp
    xkb_runtime_hook_engine.cpp
    xkb_hardware_optimizer.cpp
    xkb_jni_bridge.cpp
)

target_include_directories(
    xkb_dsp_engine
    PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}
)

target_compile_options(
    xkb_dsp_engine
    PRIVATE
    -O3
    -fno-exceptions
    -fno-rtti
    -fvisibility=hidden
    -Wall
    -Wextra
)

# Link only standard Android system libraries — zero network or third-party bloat.
find_library(log-lib log)
find_library(android-lib android)

target_link_libraries(
    xkb_dsp_engine
    ${log-lib}
    ${android-lib}
    dl
    m
)
