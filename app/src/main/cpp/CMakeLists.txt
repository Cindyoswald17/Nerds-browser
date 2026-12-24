cmake_minimum_required(VERSION 3.22.1)
project("nerds_core")

add_library(nerds_core SHARED nerds_core.cpp)

find_library(log-lib log)
target_link_libraries(nerds_core ${log-lib})
