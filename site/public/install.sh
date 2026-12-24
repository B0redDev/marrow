#!/usr/bin/env sh
set -eu

REPO="MarrowMC/marrow"
CHANNEL="${MARROW_CHANNEL:-stable}"
REQ_VERSION="${MARROW_VERSION:-}"
NO_DEFAULT="${MARROW_NO_DEFAULT:-0}"

while [ "$#" -gt 0 ]; do
  case "$1" in
    --channel) CHANNEL="$2"; shift 2 ;;
    --version) REQ_VERSION="$2"; shift 2 ;;
    --no-default) NO_DEFAULT="1"; shift ;;
    -h|--help)
      echo "usage: install.sh [--channel stable|nightly] [--version vX.Y.Z] [--no-default]"
      exit 0
      ;;
    *)
      echo "error: unknown option: $1" >&2
      exit 1
      ;;
  esac
done

MARROW_HOME="${MARROW_HOME:-$HOME/.local/share/marrow}"
BIN_DIR="${MARROW_BIN_DIR:-$HOME/.local/bin}"
SDK_DIR="${MARROW_SDK_DIR:-$MARROW_HOME/sdk}"
LIB_DIR="${MARROW_LIB_DIR:-$MARROW_HOME/lib}"
RUNTIMES_DIR="$MARROW_HOME/runtimes"
DEST="$BIN_DIR/marrow"

if [ -z "$SDK_DIR" ] || [ "$SDK_DIR" = "/" ]; then
  echo "error: refusing to install SDK into unsafe directory: $SDK_DIR" >&2
  exit 1
fi

case "$(uname -s)" in
  Darwin) OS_TAG="macos"; RT_LIB_NAME="libmarrow.dylib" ;;
  Linux) OS_TAG="linux"; RT_LIB_NAME="libmarrow.so" ;;
  *) echo "error: unsupported OS: $(uname -s)" >&2; exit 1 ;;
esac
case "$(uname -m)" in
  arm64|aarch64) ARCH_TAG="arm64" ;;
  x86_64|amd64) ARCH_TAG="x86_64" ;;
  *) echo "error: unsupported architecture: $(uname -m)" >&2; exit 1 ;;
esac
TARGET="${OS_TAG}-${ARCH_TAG}"

TMP_DIR="$(mktemp -d "${TMPDIR:-/tmp}/marrow-install.XXXXXX")"
trap 'rm -rf "$TMP_DIR"' EXIT

verify_sha256() {
  file="$1"
  sums="$2"
  base="$(basename "$file")"
  expected="$(awk -v f="$base" '$2 == f || $2 == "*"f { print tolower($1); exit }' "$sums")"
  if [ -z "$expected" ]; then
    echo "error: $base missing from SHA256SUMS" >&2
    exit 1
  fi
  if command -v sha256sum >/dev/null 2>&1; then
    actual="$(sha256sum "$file" | awk '{ print tolower($1) }')"
  else
    actual="$(shasum -a 256 "$file" | awk '{ print tolower($1) }')"
  fi
  if [ "$actual" != "$expected" ]; then
    echo "error: SHA-256 mismatch for $base (expected $expected, got $actual)" >&2
    exit 1
  fi
}

ensure_path() {
  case ":$PATH:" in
    *":$BIN_DIR:"*) ;;
    *)
      for rc in "$HOME/.zshrc" "$HOME/.bashrc" "$HOME/.profile"; do
        if [ -f "$rc" ]; then
          if ! grep -Fq "$BIN_DIR" "$rc"; then
            printf '\nexport PATH="%s:$PATH"\n' "$BIN_DIR" >> "$rc"
            echo "Added $BIN_DIR to $rc"
          fi
          break
        fi
      done
      export PATH="$BIN_DIR:$PATH"
      ;;
  esac
}

if [ "$CHANNEL" != "nightly" ]; then
  if ! command -v curl >/dev/null 2>&1; then
    echo "error: curl is required to download Marrow releases." >&2
    exit 1
  fi
  if [ -n "$REQ_VERSION" ]; then
    case "$REQ_VERSION" in v*) TAG="$REQ_VERSION" ;; *) TAG="v$REQ_VERSION" ;; esac
  else
    TAG="$(curl -fsSL "https://api.github.com/repos/$REPO/releases/latest" | sed -n 's/.*"tag_name"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' | head -n1)"
    if [ -z "$TAG" ]; then
      echo "error: could not resolve latest stable release from $REPO. Pass --version vX.Y.Z or --channel nightly to build from main." >&2
      exit 1
    fi
  fi
  VER="${TAG#v}"
  BASE_URL="https://github.com/$REPO/releases/download/$TAG"
  BUNDLE="marrow-${TAG}-${TARGET}.tar.gz"
  SDK_ARC="marrow-sdk-${TAG}.tar.gz"

  echo "Downloading Marrow $TAG ($TARGET, channel=$CHANNEL)..."
  curl -fsSL --retry 3 -o "$TMP_DIR/SHA256SUMS" "$BASE_URL/SHA256SUMS"
  if ! curl -fsSL --retry 3 -o "$TMP_DIR/$BUNDLE" "$BASE_URL/$BUNDLE"; then
    echo "error: prebuilt $BUNDLE is not available for $TAG. To build from source instead, re-run with MARROW_CHANNEL=nightly." >&2
    exit 1
  fi
  curl -fsSL --retry 3 -o "$TMP_DIR/marrow-agent-core.jar" "$BASE_URL/marrow-agent-core.jar"
  curl -fsSL --retry 3 -o "$TMP_DIR/marrow-bridge-core.jar" "$BASE_URL/marrow-bridge-core.jar"
  curl -fsSL --retry 3 -o "$TMP_DIR/$SDK_ARC" "$BASE_URL/$SDK_ARC"
  curl -fsSL --retry 3 -o "$TMP_DIR/release.json" "$BASE_URL/release.json"

  for f in "$BUNDLE" marrow-agent-core.jar marrow-bridge-core.jar "$SDK_ARC" release.json; do
    verify_sha256 "$TMP_DIR/$f" "$TMP_DIR/SHA256SUMS"
  done

  RT_DIR="$RUNTIMES_DIR/$VER"
  rm -rf "$RT_DIR"
  mkdir -p "$RT_DIR/bin" "$RT_DIR/lib" "$RT_DIR/sdk"
  tar -xzf "$TMP_DIR/$BUNDLE" -C "$RT_DIR"
  cp "$TMP_DIR/marrow-agent-core.jar" "$RT_DIR/lib/marrow-agent-core.jar"
  cp "$TMP_DIR/marrow-bridge-core.jar" "$RT_DIR/lib/marrow-bridge-core.jar"
  cp "$TMP_DIR/release.json" "$RT_DIR/release.json"
  tar -xzf "$TMP_DIR/$SDK_ARC" -C "$RT_DIR/sdk"
  chmod +x "$RT_DIR/bin/marrow"

  if [ "$NO_DEFAULT" != "1" ]; then
    mkdir -p "$BIN_DIR" "$LIB_DIR"
    cp "$RT_DIR/bin/marrow" "$DEST"
    chmod +x "$DEST"
    cp "$RT_DIR/lib/"* "$LIB_DIR/"
    rm -rf "$SDK_DIR"
    cp -R "$RT_DIR/sdk" "$SDK_DIR"
    ensure_path
  fi

  echo "Installed $("$RT_DIR/bin/marrow" --version) (Minecraft 26.4.1, JDK 25)"
  echo "  Runtime: $RT_DIR"
  [ "$NO_DEFAULT" != "1" ] && echo "  Default: $DEST"
  echo "Run 'marrow doctor' to verify your environment."
  exit 0
fi

# Opt-in nightly channel: build from main HEAD
for dep in git blood; do
  if ! command -v "$dep" >/dev/null 2>&1; then
    echo "error: '$dep' is required for --channel nightly." >&2
    exit 1
  fi
done

REPO_DIR="$TMP_DIR/marrow"
DB_DIR="$TMP_DIR/db"
RT_DIR="$RUNTIMES_DIR/nightly"
rm -rf "$RT_DIR"
mkdir -p "$RT_DIR/bin" "$RT_DIR/lib" "$RT_DIR/sdk" "$BIN_DIR" "$LIB_DIR"

echo "Cloning https://github.com/$REPO.git (nightly)..."
git clone --quiet --depth 1 "https://github.com/$REPO.git" "$REPO_DIR"
(cd "$REPO_DIR" && blood --no-color --db "$DB_DIR" build cli.main --opt=2 -o "$RT_DIR/bin/marrow")
chmod +x "$RT_DIR/bin/marrow"
for f in workspace.blood LICENSE; do [ -f "$REPO_DIR/$f" ] && cp "$REPO_DIR/$f" "$RT_DIR/sdk/$f"; done
for d in packages kits examples cli host; do [ -d "$REPO_DIR/$d" ] && cp -R "$REPO_DIR/$d" "$RT_DIR/sdk/$d"; done
find "$RT_DIR/sdk" -type d -name build -prune -exec rm -rf {} +
"$RT_DIR/bin/marrow" sdk install --from "$REPO_DIR" --dest "$RT_DIR/sdk"
(cd "$REPO_DIR" && blood --no-color --db "$DB_DIR" build runtime --cdylib --opt=2 -o "$RT_DIR/lib/$RT_LIB_NAME") || \
  echo "warning: could not build $RT_LIB_NAME (check C11 toolchain)." >&2
if [ -n "${MARROW_JDK25_HOME:-}" ] || command -v javac >/dev/null 2>&1; then
  (cd "$REPO_DIR" && bash host/src/build-core.sh) && \
    cp "$REPO_DIR/host/build/marrow-agent-core.jar" "$REPO_DIR/host/build/marrow-bridge-core.jar" "$RT_DIR/lib/" || \
    echo "warning: could not build host JARs (set MARROW_JDK25_HOME and MARROW_MC264_CP)." >&2
fi
if [ "$NO_DEFAULT" != "1" ]; then
  cp "$RT_DIR/bin/marrow" "$DEST"
  chmod +x "$DEST"
  cp "$RT_DIR/lib/"* "$LIB_DIR/" 2>/dev/null || true
  rm -rf "$SDK_DIR"
  cp -R "$RT_DIR/sdk" "$SDK_DIR"
  ensure_path
fi
echo "Installed nightly $("$RT_DIR/bin/marrow" --version) -> $RT_DIR"