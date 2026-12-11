#!/usr/bin/env bash
set -euo pipefail

flutter_dir="$(cd "$(dirname "$0")" && pwd)"
android_main="$flutter_dir/android/app/src/main"
ndk_bin="${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to the Android NDK}/toolchains/llvm/prebuilt/linux-x86_64/bin"
output="$android_main/jniLibs/armeabi-v7a"

mkdir -p "$output"
"$ndk_bin/armv7a-linux-androideabi21-clang" -O3 -shared -fPIC -Wall -Wextra -Werror \
    "$android_main/cpp/w2_video_capture.c" -o "$output/librustdesk_w2capture.so"
