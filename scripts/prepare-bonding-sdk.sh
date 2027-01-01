#!/usr/bin/env bash
# Fetch only the reviewed immutable upstream revision and its pinned submodules.
# This path is intentionally not called from the standard signing lane.
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:?Android SDK required}}"
rev="$(tr -d '\r\n' < "$root/mqvpn.rev")"
[[ "$rev" =~ ^[0-9a-f]{40}$ ]]
dest="$root/third_party/mqvpn"
mkdir -p "$dest"
if [[ ! -d "$dest/.git" ]]; then
  git -C "$dest" init
  git -C "$dest" remote add origin https://github.com/mqvpn/mqvpn.git
fi
[[ "$(git -C "$dest" remote get-url origin)" == "https://github.com/mqvpn/mqvpn.git" ]]
git -C "$dest" fetch --depth=1 origin "$rev"
git -C "$dest" checkout --detach "$rev"
[[ "$(git -C "$dest" rev-parse HEAD)" == "$rev" ]]
git -C "$dest" -c protocol.file.allow=never submodule update --init --recursive --depth=1
manager="$sdk/cmdline-tools/latest/bin/sdkmanager"
yes | "$manager" --licenses >/dev/null || true
"$manager" --channel=3 --install "platforms;android-37" "platforms;android-37.1" "ndk;30.0.16248370" "cmake;3.22.1"
ndk="$sdk/ndk/30.0.16248370"
test -x "$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android26-clang"
bash "$dest/scripts/build_android.sh" --abi arm64-v8a --ndk "$ndk"
for lib in mqvpn xquic ssl crypto lwip_core; do
  test -s "$dest/android/sdk-native/prebuilt/arm64-v8a/lib$lib.a"
done
