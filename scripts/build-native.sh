#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
test "$(git -C networkcore rev-parse HEAD)" = "$(tr -d '\r\n' < networkcore.rev)"
ndk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:?Android SDK required}}/ndk/28.2.13676358"
bin="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$bin/aarch64-linux-android26-clang"
export CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER="$bin/armv7a-linux-androideabi26-clang"
export CARGO_TARGET_I686_LINUX_ANDROID_LINKER="$bin/i686-linux-android26-clang"
export CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER="$bin/x86_64-linux-android26-clang"
cargo +1.91.1 test --manifest-path native/Cargo.toml
# ring's C/assembly build needs the NDK compiler on every Android ABI.
export CC_aarch64_linux_android="$bin/aarch64-linux-android26-clang"
export CC_armv7_linux_androideabi="$bin/armv7a-linux-androideabi26-clang"
export CC_i686_linux_android="$bin/i686-linux-android26-clang"
export CC_x86_64_linux_android="$bin/x86_64-linux-android26-clang"
export AR_aarch64_linux_android="$bin/llvm-ar"
export AR_armv7_linux_androideabi="$bin/llvm-ar"
export AR_i686_linux_android="$bin/llvm-ar"
export AR_x86_64_linux_android="$bin/llvm-ar"
export RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384"
for pair in aarch64-linux-android:arm64-v8a armv7-linux-androideabi:armeabi-v7a i686-linux-android:x86 x86_64-linux-android:x86_64; do
  target="${pair%:*}"; abi="${pair#*:}"
  cargo +1.91.1 build --locked --release --manifest-path native/Cargo.toml --target "$target"
  mkdir -p "app/src/main/jniLibs/$abi"
  cp "native/target/$target/release/libnshield.so" "app/src/main/jniLibs/$abi/"
done
