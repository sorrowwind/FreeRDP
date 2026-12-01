# SPDX-License-Identifier: Apache-2.0
# ExternalProject may revisit the pinned checkout. Accept only a clean application
# or an exact already-applied patch set; never discard local source changes.
set(patches
    "${CMAKE_CURRENT_LIST_DIR}/0001-riscv64-support.patch"
    "${CMAKE_CURRENT_LIST_DIR}/0002-openh264-pkgconfig-patch.patch")
execute_process(COMMAND git apply --check ${patches} RESULT_VARIABLE can_apply
                OUTPUT_QUIET ERROR_QUIET)
if(can_apply EQUAL 0)
    execute_process(COMMAND git apply ${patches} RESULT_VARIABLE applied)
    if(NOT applied EQUAL 0)
        message(FATAL_ERROR "Could not apply the pinned OpenH264 patches")
    endif()
else()
    execute_process(COMMAND git apply --reverse --check ${patches}
                    RESULT_VARIABLE already_applied OUTPUT_QUIET ERROR_QUIET)
    if(NOT already_applied EQUAL 0)
        message(FATAL_ERROR "OpenH264 checkout does not match the expected patch set")
    endif()
endif()
