#!/usr/bin/env bash
# ============================================================================
# [T-rootfs-assets] 把 Alpine aarch64 minirootfs 放进 APK 资源——移植自基座
# OpenMinis 的 scripts/prepare_android_sandbox.sh（GPL-3.0），改了路径并加了校验。
#
# 议题 #34：基座迁移时没搬这一步，APK 里没有 alpine-minirootfs.tar.gz，
# RootfsManager.installIfNeeded() 两个名字都找不到，报
# "Installation failed: alpine-minirootfs.tar"。
#
# 产物（构建产物，不入库，CI 现下）：app/src/main/assets/alpine-minirootfs.tar.gz
# 版本与基座一致：Alpine 3.21.3（镜像设置页也按 v3.21 拼源地址）。
# ============================================================================
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
ASSETS_DIR="$PROJECT_ROOT/app/src/main/assets"

ALPINE_VERSION="3.21"
ALPINE_RELEASE="3.21.3"
ALPINE_URL="https://dl-cdn.alpinelinux.org/alpine/v${ALPINE_VERSION}/releases/aarch64/alpine-minirootfs-${ALPINE_RELEASE}-aarch64.tar.gz"

# 钉死的 sha256（首次 CI 下载时与 Alpine 官方 .sha256 一致，记录于此）
ALPINE_SHA256="ead8a4b37867bd19e7417dd078748e2312c0aea364403d96758d63ea8ff261ea"

ROOTFS_FILE="$ASSETS_DIR/alpine-minirootfs.tar.gz"
mkdir -p "$ASSETS_DIR"

if [ ! -s "$ROOTFS_FILE" ]; then
    tmp="$(mktemp -d)"
    for i in 1 2 3; do
        if curl -fsSL -o "$tmp/rootfs.tar.gz" "$ALPINE_URL" \
           && curl -fsSL -o "$tmp/rootfs.sha256" "$ALPINE_URL.sha256"; then
            break
        fi
        echo "Alpine rootfs 下载重试 $i"; sleep 10
    done
    [ -s "$tmp/rootfs.tar.gz" ] || { echo "::error::Alpine rootfs 下载失败" >&2; exit 1; }
    want="$(awk '{print $1}' "$tmp/rootfs.sha256")"
    have="$(sha256sum "$tmp/rootfs.tar.gz" | awk '{print $1}')"
    if [ -z "$want" ] || [ "$want" != "$have" ] || [ "$have" != "$ALPINE_SHA256" ]; then
        echo "::error::Alpine rootfs 校验和不符（官方 $want / 钉死 $ALPINE_SHA256 / 实际 $have）" >&2
        exit 1
    fi
    echo "Alpine rootfs sha256: $have"
    mv "$tmp/rootfs.tar.gz" "$ROOTFS_FILE"
    rm -rf "$tmp"
fi

# 内容核对：必须是 gzip tar，且带 busybox（/bin/sh 是它的软链）
# （先把清单读完再查：grep -q 提前退出会让 tar 收到 SIGPIPE，pipefail 下整条判失败）
listing="$(tar tzf "$ROOTFS_FILE")"
grep -qx './bin/busybox\|bin/busybox' <<<"$listing" \
    || { echo "::error::$ROOTFS_FILE 里没有 bin/busybox，不是 minirootfs" >&2; exit 1; }
echo "✓ $ROOTFS_FILE ($(du -h "$ROOTFS_FILE" | cut -f1))"
