#!/bin/bash
# Builds the core for the TV box: app/src/main/jniLibs/<abi>/libfamilycore.so, stripped.
# The same libraries with symbols (for reading native crashes) and famcli for the box go to rust/target/android/.
# Needs the NDK 29 and:  rustup target add armv7-linux-androideabi aarch64-linux-android
set -euo pipefail
cd "$(dirname "$0")"

API=28
NDK_VERSION=29.0.14206865
SDK=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
# not ANDROID_NDK_HOME: on GitHub's machines it points to an older NDK
NDK=${NDK:-$SDK/ndk/$NDK_VERSION}
[ -d "$NDK" ] || { echo "no NDK in $NDK: set ANDROID_HOME or NDK, or run sdkmanager \"ndk;$NDK_VERSION\"" >&2; exit 1; }
BIN=$(echo "$NDK"/toolchains/llvm/prebuilt/*/bin)
LIBS=../app/src/main/jniLibs
OUT=${CARGO_TARGET_DIR:-target}/android

# build <abi> <rust target> <clang prefix> <flags of rustc>
build() {
  local abi=$1 target=$2 clang=$BIN/$3$API-clang flags=$4
  local env_name=${target//-/_}
  local upper; upper=$(echo "$env_name" | tr '[:lower:]' '[:upper:]')
  echo "== $abi"
  # CC and AR are for crates that bring C code
  env "CARGO_TARGET_${upper}_LINKER=$clang" \
      "CARGO_TARGET_${upper}_RUSTFLAGS=$flags -C link-arg=-Wl,--build-id=sha1" \
      "CC_$env_name=$clang" "CXX_$env_name=$clang++" "AR_$env_name=$BIN/llvm-ar" \
    cargo build --release --locked --target "$target" --lib --bin famcli \
      --config 'profile.release.strip=false' --config 'profile.release.debug="line-tables-only"'
  local built=${CARGO_TARGET_DIR:-target}/$target/release
  mkdir -p "$LIBS/$abi" "$OUT/symbols/$abi" "$OUT/famcli/$abi"
  cp "$built/libfamilycore.so" "$OUT/symbols/$abi/"
  "$BIN/llvm-strip" --strip-unneeded -o "$LIBS/$abi/libfamilycore.so" "$built/libfamilycore.so"
  "$BIN/llvm-strip" -o "$OUT/famcli/$abi/famcli" "$built/famcli"
  chmod +x "$OUT/famcli/$abi/famcli"
  ls -l "$LIBS/$abi/libfamilycore.so" "$OUT/famcli/$abi/famcli"
}

# Rust leaves NEON off for 32-bit ARM although every Android TV box has it
build armeabi-v7a armv7-linux-androideabi armv7a-linux-androideabi "-C target-feature=+neon"
# devices with 16 KB memory pages
build arm64-v8a aarch64-linux-android aarch64-linux-android "-C link-arg=-Wl,-z,max-page-size=16384"
