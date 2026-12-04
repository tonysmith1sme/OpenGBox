cmake_minimum_required(VERSION 3.22.1)
project(opengbox_io C CXX ASM)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# ---- 架构能力判定 ----
# ShadowHook 2.0.1 的 vendored 版本只带 arm/arm64 后端。
# x86/x86_64 上仍然编译本库，但**不装 hook**：JNI 方法全部可用（规则表、属性表照常维护），
# 只是 map_path 不会接到 libc 上。这样模拟器能验证 JNI 绑定与降级路径不崩，
# 真机（arm）拿到完整能力。
if(ANDROID_ABI STREQUAL "arm64-v8a")
    set(SH_ARCH "arm64")
    set(OBX_HAS_HOOK 1)
elseif(ANDROID_ABI STREQUAL "armeabi-v7a")
    set(SH_ARCH "arm")
    set(OBX_HAS_HOOK 1)
else()
    set(OBX_HAS_HOOK 0)
endif()

set(OBX_SRC io_redirect.cpp prop_redirect.cpp)

if(OBX_HAS_HOOK)
    set(SH_DIR ${CMAKE_CURRENT_SOURCE_DIR}/third_party/bhook/shadowhook/src/main/cpp)

    file(GLOB SH_SRC
            ${SH_DIR}/*.c
            ${SH_DIR}/arch/${SH_ARCH}/*.c
            ${SH_DIR}/arch/${SH_ARCH}/*.S
            ${SH_DIR}/common/*.c
            ${SH_DIR}/third_party/*/*.c)

    # ShadowHook 自带的 JNI 层会定义 JNI_OnLoad，与本库冲突；我们不需要它的 Java API
    list(REMOVE_ITEM SH_SRC ${SH_DIR}/sh_jni.c)

    list(APPEND OBX_SRC ${SH_SRC})
endif()

add_library(opengbox-io SHARED ${OBX_SRC})

target_compile_definitions(opengbox-io PRIVATE OBX_HAS_HOOK=${OBX_HAS_HOOK})

if(OBX_HAS_HOOK)
    target_include_directories(opengbox-io PRIVATE
            ${SH_DIR}
            ${SH_DIR}/include
            ${SH_DIR}/arch/${SH_ARCH}
            ${SH_DIR}/common
            ${SH_DIR}/third_party/xdl
            ${SH_DIR}/third_party/bsd
            ${SH_DIR}/third_party/lss)
endif()

target_compile_options(opengbox-io PRIVATE -Os -fvisibility=hidden -fno-exceptions -fno-rtti)
target_link_libraries(opengbox-io log)

# 发布包去掉符号表：ShadowHook 的符号表能占 3 MB/ABI 以上，而这些符号只在调试期有用
if(CMAKE_BUILD_TYPE STREQUAL "Release" OR CMAKE_BUILD_TYPE STREQUAL "RelWithDebInfo")
    target_link_options(opengbox-io PRIVATE -Wl,-s)
endif()
