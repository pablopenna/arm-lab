cmake_minimum_required(VERSION 3.22.1)
project(armlab)

# Native bridge: process exec + ptrace debugger.
add_library(armlab SHARED
        native-bridge.cpp
        ptrace_debugger.cpp)

find_library(log-lib log)
target_link_libraries(armlab ${log-lib})
