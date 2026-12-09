# Builds the demucs-android engine (repository root) plus its JNI binding,
# registered on com.androidemucs.stemtest.NativeEngine.
cmake_minimum_required(VERSION 3.22.1)
project(stemtest LANGUAGES CXX)

set(CMAKE_BUILD_TYPE Release)
set(SDENGINE_JNI ON)
set(SDENGINE_JNI_CLASS "com/androidemucs/stemtest/NativeEngine")

# app-test/app/src/main/cpp -> repository root is five levels up.
add_subdirectory("${CMAKE_CURRENT_SOURCE_DIR}/../../../../.." "${CMAKE_BINARY_DIR}/engine")
