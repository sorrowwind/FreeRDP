#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
# OpenSSL Android Configure compares the NDK root with paths returned by Perl.
# Use one POSIX path representation throughout MSYS2 configure and make.
set -eu
stage=$1
ndk=$2
host=$3
src=$4
prefix=$5
libdir=$6
arch=$7
api=$8
if command -v cygpath >/dev/null 2>&1; then
    ndk=$(cygpath -u "$ndk")
    src=$(cygpath -u "$src")
    prefix=$(cygpath -u "$prefix")
fi
export ANDROID_NDK="$ndk" ANDROID_NDK_ROOT="$ndk" ANDROID_NDK_HOME="$ndk"
export PATH="$ndk/toolchains/llvm/prebuilt/$host/bin:$PATH"
case "$stage" in
    configure)
        exec perl "$src/Configure" "$arch" shared no-tests no-apps no-docs \
            -U__ANDROID_API__ "-D__ANDROID_API__=$api" "--prefix=$prefix" "--libdir=$libdir"
        ;;
    build) exec make -j"${FREERDP_ANDROID_JOBS:-2}" SHLIB_EXT=.so build_libs ;;
    install) exec make -j"${FREERDP_ANDROID_JOBS:-2}" SHLIB_EXT=.so install_sw ;;
    *) echo "Unknown OpenSSL build stage: $stage" >&2; exit 2 ;;
esac
