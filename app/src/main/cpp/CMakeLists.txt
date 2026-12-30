cmake_minimum_required(VERSION 3.22.1)
project(native_input LANGUAGES CXX)

add_library(native_input SHARED
    evdev_engine.cpp
)

target_compile_features(native_input PRIVATE cxx_std_17)

# Mandatory 16 KB ELF page-size alignment for Android 15-16 devices
target_link_options(native_input PRIVATE
    "-Wl,-z,max-page-size=16384"
    "-Wl,-z,common-page-size=16384"
)

find_library(log-lib log)

target_link_libraries(native_input PRIVATE
    ${log-lib}
)
