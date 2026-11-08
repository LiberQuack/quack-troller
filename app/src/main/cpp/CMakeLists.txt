cmake_minimum_required(VERSION 3.22.1)

project("uinput_driver")

add_library(
    uinput_driver
    SHARED
    uinput_driver.cpp
)

find_library(
    log-lib
    log
)

target_link_libraries(
    uinput_driver
    ${log-lib}
)
