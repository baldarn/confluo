#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
PREFIX="${CONFLUO_LOCAL_PREFIX:-$HOME/.local}"
BIN_DIR="$PREFIX/bin"
SHARE_DIR="$PREFIX/share"

cd "$SCRIPT_DIR"
cargo build --release --bin confluo

install -Dm755 "$SCRIPT_DIR/target/release/confluo" "$BIN_DIR/confluo"
install -Dm644 "$SCRIPT_DIR/assets/confluo_logo.png" "$SHARE_DIR/icons/hicolor/512x512/apps/it.farnararo.confluo.png"
install -Dm644 "$SCRIPT_DIR/packaging/it.farnararo.confluo.metainfo.xml" "$SHARE_DIR/metainfo/it.farnararo.confluo.metainfo.xml"

mkdir -p "$SHARE_DIR/applications"
sed "s|^Exec=confluo$|Exec=$BIN_DIR/confluo|" \
  "$SCRIPT_DIR/assets/it.farnararo.confluo.desktop" \
  > "$SHARE_DIR/applications/it.farnararo.confluo.desktop"

if command -v update-desktop-database >/dev/null 2>&1; then
  update-desktop-database "$SHARE_DIR/applications" || true
fi
if command -v gtk-update-icon-cache >/dev/null 2>&1; then
  gtk-update-icon-cache -f -t "$SHARE_DIR/icons/hicolor" || true
fi

echo "Installed Confluo to $BIN_DIR/confluo"
