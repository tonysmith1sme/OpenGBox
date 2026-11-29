cmake_minimum_required(VERSION 3.22.1)
project(opengbox_io C CXX ASM)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# ---- ShadowHook（bytedance/android-inline-hook，MIT）----
set(SH_DIR ${CMAKE_CURRENT_SOURCE_DIR}/third_party/bhook/shadowhook/src/main/cpp)

if(${ANDROID_ABI} STREQUAL "arm64-v8a")
    set(SH_ARCH "arm64")
else()
    set(SH_ARCH "arm")
endif()

file(GLOB SH_SRC
        ${SH_DIR}/*.c
        ${SH_DIR}/arch/${SH_ARCH}/*.c
        ${SH_DIR}/arch/${SH_ARCH}/*.S
        ${SH_DIR}/common/*.c
        ${SH_DIR}/third_party/*/*.c)

# ShadowHook 自带的 JNI 层会定义 JNI_OnLoad，与本库冲突；我们不需要它的 Java API
list(REMOVE_ITEM SH_SRC ${SH_DIR}/sh_jni.c)

add_library(opengbox-io SHARED
        io_redirect.cpp
        prop_redirect.cpp
        ${SH_SRC})

target_include_directories(opengbox-io PRIVATE
        ${SH_DIR}
        ${SH_DIR}/include
        ${SH_DIR}/arch/${SH_ARCH}
        ${SH_DIR}/common
        ${SH_DIR}/third_party/xdl
        ${SH_DIR}/third_party/bsd
        ${SH_DIR}/third_party/lss)

target_compile_options(opengbox-io PRIVATE -Os -fvisibility=hidden -fno-exceptions -fno-rtti)
target_link_libraries(opengbox-io log)

# 发布包去掉符号表：ShadowHook 的符号表能占 3 MB/ABI 以上，而这些符号只在调试期有用
if(CMAKE_BUILD_TYPE STREQUAL "Release" OR CMAKE_BUILD_TYPE STREQUAL "RelWithDebInfo")
    target_link_options(opengbox-io PRIVATE -Wl,-s)
endif()
