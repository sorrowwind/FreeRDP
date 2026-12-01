include(ExternalProject)
include(DepVersions)

# Map ANDROID_ABI to OpenSSL architecture names
if(ANDROID_ABI STREQUAL "arm64-v8a")
  set(OSSL_ARCH "android-arm64")
elseif(ANDROID_ABI STREQUAL "armeabi-v7a")
  set(OSSL_ARCH "android-arm")
elseif(ANDROID_ABI STREQUAL "x86_64")
  set(OSSL_ARCH "android-x86_64")
elseif(ANDROID_ABI STREQUAL "x86")
  set(OSSL_ARCH "android-x86")
elseif(ANDROID_ABI STREQUAL "riscv64")
  set(OSSL_ARCH "android-riscv64")
else()
  message(FATAL_ERROR "ExternalOpenSSL: unsupported ABI '${ANDROID_ABI}'")
endif()

set(NDK_TOOLCHAIN_BIN "${NDK_ROOT}/toolchains/llvm/prebuilt/${NDK_HOST_PLATFORM}/bin")

find_program(OPENSSL_BUILD_SHELL NAMES bash sh REQUIRED)

ExternalProject_Add(
  openssl
  DOWNLOAD_EXTRACT_TIMESTAMP OFF
  SOURCE_DIR ${CMAKE_SOURCE_DIR}/external/openssl
  BINARY_DIR ${CMAKE_BINARY_DIR}/external/openssl
  URL https://github.com/openssl/openssl/releases/download/${OPENSSL_VERSION}/${OPENSSL_VERSION}.tar.gz
  URL_HASH ${OPENSSL_HASH}
  LIST_SEPARATOR |
  CONFIGURE_COMMAND
    ${OPENSSL_BUILD_SHELL} ${CMAKE_CURRENT_LIST_DIR}/RunOpenSSL.sh configure
    ${NDK_ROOT} ${NDK_HOST_PLATFORM} <SOURCE_DIR> ${DEPS_INSTALL_DIR} ${CMAKE_INSTALL_LIBDIR}
    ${OSSL_ARCH} ${NDK_API_LEVEL}
  BUILD_COMMAND
    ${OPENSSL_BUILD_SHELL} ${CMAKE_CURRENT_LIST_DIR}/RunOpenSSL.sh build
    ${NDK_ROOT} ${NDK_HOST_PLATFORM} <SOURCE_DIR> ${DEPS_INSTALL_DIR} ${CMAKE_INSTALL_LIBDIR}
    ${OSSL_ARCH} ${NDK_API_LEVEL}
  INSTALL_COMMAND
    ${OPENSSL_BUILD_SHELL} ${CMAKE_CURRENT_LIST_DIR}/RunOpenSSL.sh install
    ${NDK_ROOT} ${NDK_HOST_PLATFORM} <SOURCE_DIR> ${DEPS_INSTALL_DIR} ${CMAKE_INSTALL_LIBDIR}
    ${OSSL_ARCH} ${NDK_API_LEVEL}
  COMMAND ${CMAKE_COMMAND} -E copy_directory
    ${DEPS_INSTALL_DIR}/${CMAKE_INSTALL_LIBDIR}/ossl-modules ${DEPS_INSTALL_DIR}/${CMAKE_INSTALL_LIBDIR}
)
