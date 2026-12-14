#!/bin/bash
# ============================================================================
# [T-rootfs-assets] 编 PRoot（libproot.so）——移植自基座 OpenMinis 的
# deps/build_proot.sh（GPL-3.0），只改了路径（本仓库 app/ 在根目录）。
#
# 为什么需要：议题 #34「rootfs 用不了」。基座迁移时只搬了两个预编译 loader
# （libproot-loader.so / libproot-loader32.so，Termux 构建，sha256 固定），
# 没搬 proot 本体 libproot.so，也没搬 Alpine rootfs，于是 APK 里沙箱缺两样：
# 装 rootfs 报 "Installation failed: alpine-minirootfs.tar"，AI 的命令行全不能用。
#
# 产物（构建产物，不入库，CI 现编）：
#   app/src/main/jniLibs/arm64-v8a/libproot.so
#
# 源码：OpenMinis/proot（termux/proot 的分支），CI 按 PROOT_COMMIT 固定提交检出到
# deps/proot；talloc 2.4.2 单文件静态编进去。
#
# 用法：ANDROID_NDK_HOME=... deps/build_proot.sh
# ============================================================================
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
PROOT_DIR="${PROOT_DIR:-$SCRIPT_DIR/proot}"
TALLOC_DIR="$SCRIPT_DIR/build/talloc-src"
BUILD_DIR="$SCRIPT_DIR/build/proot-android"
JNILIBS_DIR="$PROJECT_ROOT/app/src/main/jniLibs/arm64-v8a"
JNILIBS_BIN="$JNILIBS_DIR/libproot.so"

TALLOC_VERSION="2.4.2"
TALLOC_TARBALL_URL="https://download.samba.org/pub/talloc/talloc-${TALLOC_VERSION}.tar.gz"
TALLOC_SHA256="85ecf9e465e20f98f9950a52e9a411e14320bc555fa257d87697b7e7a9b1d8a6"

# minSdk=26（app/build.gradle.kts）
ANDROID_API=26
NDK_TRIPLE="aarch64-linux-android"

# loader 是 Termux 的 proot 5.1.107-70 构建，基座同样钉死这两个 sha256：
# 拿分支源码自己编的 loader 在部分 ROM 上首条指令就 SIGSEGV（基座踩过两次）。
WANT_LOADER64="44ef39c1e1a18c09f6e4c4b5d6f8bba82d30596598bd155ec162d05c5122ff04"
WANT_LOADER32="25f6bd90bc5a3d3088026289a0d3eaf3e502bd2b00e5cb74fadd9791132efa34"

log()  { echo "[build_proot] $*"; }
die()  { echo "[build_proot] ERROR: $*" >&2; exit 1; }

resolve_ndk() {
    if [ -n "${ANDROID_NDK_HOME:-}" ] && [ -d "$ANDROID_NDK_HOME" ]; then echo "$ANDROID_NDK_HOME"; return; fi
    if [ -n "${ANDROID_NDK_ROOT:-}" ] && [ -d "$ANDROID_NDK_ROOT" ]; then echo "$ANDROID_NDK_ROOT"; return; fi
    die "找不到 Android NDK，请设置 \$ANDROID_NDK_HOME"
}

setup_toolchain() {
    NDK_HOME="$(resolve_ndk)"
    local host_tag
    case "$(uname -s)-$(uname -m)" in
        Darwin-*)     host_tag="darwin-x86_64" ;;
        Linux-x86_64) host_tag="linux-x86_64" ;;
        *)            die "不支持的主机：$(uname -s) $(uname -m)" ;;
    esac
    TOOLCHAIN_BIN="$NDK_HOME/toolchains/llvm/prebuilt/$host_tag/bin"
    CC="$TOOLCHAIN_BIN/${NDK_TRIPLE}${ANDROID_API}-clang"
    AR="$TOOLCHAIN_BIN/llvm-ar"
    STRIP="$TOOLCHAIN_BIN/llvm-strip"
    OBJCOPY="$TOOLCHAIN_BIN/llvm-objcopy"
    OBJDUMP="$TOOLCHAIN_BIN/llvm-objdump"
    RANLIB="$TOOLCHAIN_BIN/llvm-ranlib"
    for tool in "$CC" "$AR" "$STRIP" "$OBJCOPY" "$OBJDUMP" "$RANLIB"; do
        [ -x "$tool" ] || die "缺工具链：$tool"
    done
    log "NDK: $NDK_HOME"
}

fetch_talloc() {
    if [ -f "$TALLOC_DIR/talloc.c" ] && [ -f "$TALLOC_DIR/talloc.h" ]; then return; fi
    mkdir -p "$TALLOC_DIR" "$BUILD_DIR"
    local tarball="$BUILD_DIR/talloc-${TALLOC_VERSION}.tar.gz"
    local i
    for i in 1 2 3; do
        curl -fsSL "$TALLOC_TARBALL_URL" -o "$tarball" && break
        log "talloc 下载重试 $i"; sleep 10
    done
    [ -s "$tarball" ] || die "talloc 下载失败"
    local have; have="$(sha256sum "$tarball" | awk '{print $1}')"
    [ "$have" = "$TALLOC_SHA256" ] || die "talloc 校验和不符（期望 $TALLOC_SHA256，实际 $have）"
    local tmp; tmp=$(mktemp -d)
    tar xzf "$tarball" -C "$tmp"
    cp "$tmp/talloc-${TALLOC_VERSION}/talloc.c" "$tmp/talloc-${TALLOC_VERSION}/talloc.h" "$TALLOC_DIR/"
    rm -rf "$tmp"
    # talloc.c 依赖 Samba 的 replace.h，给一个最小独立版（与基座一致）
    cat > "$TALLOC_DIR/replace.h" <<'REPLACE_EOF'
#ifndef REPLACE_H
#define REPLACE_H
#include <stdio.h>
#include <stdlib.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <stdbool.h>
#include <errno.h>
#include <unistd.h>
#include <sys/types.h>
#include <sys/auxv.h>
#define TALLOC_BUILD_VERSION_MAJOR   2
#define TALLOC_BUILD_VERSION_MINOR   4
#define TALLOC_BUILD_VERSION_RELEASE 2
#define HAVE_SYS_AUXV_H 1
#define HAVE_INTPTR_T 1
#define HAVE_VA_COPY 1
#define VALGRIND_MAKE_MEM_UNDEFINED(p, n) do { (void)(p); (void)(n); } while (0)
#define VALGRIND_MAKE_MEM_DEFINED(p, n)   do { (void)(p); (void)(n); } while (0)
#define VALGRIND_MAKE_MEM_NOACCESS(p, n)  do { (void)(p); (void)(n); } while (0)
#ifndef ZERO_STRUCT
#define ZERO_STRUCT(x) memset((char *)&(x), 0, sizeof(x))
#endif
#ifndef discard_const
#define discard_const(ptr) ((void *)((uintptr_t)(ptr)))
#endif
#ifndef MIN
#define MIN(a, b) ((a) < (b) ? (a) : (b))
#endif
#ifndef MAX
#define MAX(a, b) ((a) > (b) ? (a) : (b))
#endif
#define HAVE_CONSTRUCTOR_ATTRIBUTE 1
#endif
REPLACE_EOF
}

build_talloc() {
    mkdir -p "$BUILD_DIR/talloc-obj"
    "$CC" -c "$TALLOC_DIR/talloc.c" -o "$BUILD_DIR/talloc-obj/talloc.o" \
        -I"$TALLOC_DIR" -fPIC -O2 -Wall -std=gnu99 \
        -DHAVE_STDARG_H=1 -DHAVE_VA_COPY=1 -DHAVE_UNISTD_H=1 -DHAVE_INTPTR_T=1
    "$AR" rcs "$BUILD_DIR/libtalloc.a" "$BUILD_DIR/talloc-obj/talloc.o"
    "$RANLIB" "$BUILD_DIR/libtalloc.a"
}

build_proot() {
    [ -d "$PROOT_DIR/src" ] || die "缺 PRoot 源码：$PROOT_DIR（CI 会检出 OpenMinis/proot）"
    local cppflags="-D_FILE_OFFSET_BITS=64 -D_GNU_SOURCE -I. -DARG_MAX=131072 -I$TALLOC_DIR"
    (
        cd "$PROOT_DIR/src"
        make CC="$CC" STRIP="$STRIP" OBJCOPY="$OBJCOPY" OBJDUMP="$OBJDUMP" \
            CPPFLAGS="$cppflags" CFLAGS="-O2 -Wall -Wextra -fPIE" \
            LDFLAGS="-Wl,-z,noexecstack -pie -L$BUILD_DIR -ltalloc" \
            -j"$(nproc)"
    )
    local built="$PROOT_DIR/src/proot"
    [ -f "$built" ] || die "编译结束但没有 $built"
    "$STRIP" "$built"
    "$OBJDUMP" -a "$built" | grep -q aarch64 || die "产物不是 aarch64 ELF"
    mkdir -p "$JNILIBS_DIR"
    install -m 0755 "$built" "$JNILIBS_BIN"
    log "已安装 $JNILIBS_BIN ($(wc -c < "$JNILIBS_BIN") bytes)"
}

verify() {
    local have64 have32
    have64=$(sha256sum "$JNILIBS_DIR/libproot-loader.so" | awk '{print $1}')
    have32=$(sha256sum "$JNILIBS_DIR/libproot-loader32.so" | awk '{print $1}')
    [ "$have64" = "$WANT_LOADER64" ] || die "libproot-loader.so 不是钉死的 Termux 构建（$have64）"
    [ "$have32" = "$WANT_LOADER32" ] || die "libproot-loader32.so 不是钉死的 Termux 构建（$have32）"
    [ "$(wc -c < "$JNILIBS_BIN")" -ge 100000 ] || die "libproot.so 太小，像是截断了"
    log "沙箱原生件齐全：libproot.so + 两个 loader"
}

setup_toolchain
fetch_talloc
build_talloc
build_proot
verify
