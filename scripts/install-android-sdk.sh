#!/usr/bin/env bash
# Both signed builds and read-only validation use the same pinned toolchain.
set -euo pipefail
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:?Android SDK required}}"
export ANDROID_HOME="$sdk" ANDROID_SDK_ROOT="$sdk"
manager="$sdk/cmdline-tools/latest/bin/sdkmanager"
ndk="$sdk/ndk/28.2.13676358"
packages=("platforms;android-37.2" "build-tools;36.0.0" "ndk;28.2.13676358")
yes | "$manager" --licenses >/dev/null || true
ready() {
  test -s "$sdk/platforms/android-37.2/android.jar" &&
  test -x "$sdk/build-tools/36.0.0/apksigner" &&
  test -f "$ndk/source.properties" &&
  grep -Eq '^[[:space:]]*Pkg.Revision[[:space:]]*=[[:space:]]*28\.2\.13676358[[:space:]]*$' "$ndk/source.properties" &&
  test -x "$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android26-clang"
}
for attempt in 1 2 3; do
  if ready; then echo "Pinned Android toolchain ready"; exit 0; fi
  echo "Install Android toolchain (attempt $attempt/3)"
  if "$manager" --channel=3 --install "${packages[@]}" && ready; then
    echo "Pinned Android toolchain ready"; exit 0
  fi
  echo "::warning::Android SDK/NDK installation incomplete (attempt $attempt/3)"
  # Only remove an incomplete pinned NDK, not a valid SDK or another version.
  if [ -d "$ndk" ] && { [ ! -s "$ndk/source.properties" ] || [ ! -x "$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android26-clang" ]; }; then
    rm -rf -- "$ndk"
  fi
  if [ "$attempt" -lt 3 ]; then sleep $((attempt * 10)); fi
done
echo "::error::Pinned SDK/NDK installation failed after three attempts"
exit 1
