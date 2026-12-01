# libmoonnative：FBX（ufbx + moon_fbx.c，与 iOS 版相同的转换）、Draco 解码、meshopt 解码。
# 同一份 CMake 既给 Android NDK（app/build.gradle.kts 的 externalNativeBuild）用，
# 也能在宿主机上构建（-DMOON_HOST_JNI=ON），供 core 模块的 JVM 单元测试加载。
cmake_minimum_required(VERSION 3.18)
project(moonnative C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
if(NOT CMAKE_BUILD_TYPE)
  set(CMAKE_BUILD_TYPE Release)
endif()

file(GLOB_RECURSE DRACO_SOURCES CONFIGURE_DEPENDS
  ${CMAKE_CURRENT_SOURCE_DIR}/third_party/draco/src/draco/*.cc)
list(FILTER DRACO_SOURCES EXCLUDE REGEX ".*encode.*\\.cc$")
list(FILTER DRACO_SOURCES EXCLUDE REGEX ".*_test\\.cc$")

add_library(moon_draco STATIC ${DRACO_SOURCES})
target_include_directories(moon_draco PUBLIC ${CMAKE_CURRENT_SOURCE_DIR}/third_party/draco/src)
target_compile_options(moon_draco PRIVATE -w)

add_library(moon_meshopt STATIC
  third_party/meshoptimizer/vertexcodec.cpp
  third_party/meshoptimizer/indexcodec.cpp
  third_party/meshoptimizer/vertexfilter.cpp
  third_party/meshoptimizer/allocator.cpp)
target_include_directories(moon_meshopt PUBLIC third_party/meshoptimizer)

add_library(moon_fbx STATIC third_party/ufbx/ufbx.c moonfbx/moon_fbx.c)
target_include_directories(moon_fbx PUBLIC third_party/ufbx moonfbx)
target_compile_options(moon_fbx PRIVATE -w)

add_library(moonnative SHARED jni/moon_jni.cpp)
target_link_libraries(moonnative PRIVATE moon_draco moon_meshopt moon_fbx)

if(ANDROID)
  target_link_libraries(moonnative PRIVATE log m)
  # 16 KB 页对齐（Android 15+ 要求）
  target_link_options(moonnative PRIVATE "-Wl,-z,max-page-size=16384")
else()
  find_package(JNI REQUIRED)
  target_include_directories(moonnative PRIVATE ${JNI_INCLUDE_DIRS})
  target_link_libraries(moonnative PRIVATE m)
endif()

option(MOON_HOST_JNI "Host build for JVM tests" OFF)
