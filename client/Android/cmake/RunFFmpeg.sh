#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
# Keep configure's paths consistent with the POSIX shell on Windows/MSYS2.
set -eu
script=$1
shift
args=()
if command -v cygpath >/dev/null 2>&1; then
    script=$(cygpath -u "$script")
    if [ -n "${PKG_CONFIG_PATH:-}" ]; then
        export PKG_CONFIG_PATH=$(cygpath -u "$PKG_CONFIG_PATH")
    fi
    for arg in "$@"; do
        case "$arg" in
            --cross-prefix=*|--cc=*|--cxx=*|--pkg-config=*|--sysroot=*|--prefix=*|--libdir=*)
                key=${arg%%=*}
                value=${arg#*=}
                args+=("$key=$(cygpath -u "$value")")
                ;;
            *) args+=("$arg") ;;
        esac
    done
else
    args=("$@")
fi
exec bash "$script" "${args[@]}"
