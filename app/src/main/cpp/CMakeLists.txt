cmake_minimum_required(VERSION 3.22.1)

# Project name
project("ring_light")

# Add the shared library
add_library(ring_light SHARED ring_light.cpp)

# Find the Android log library
find_library(log-lib log)

# Link the libraries
target_link_libraries(ring_light ${log-lib})
