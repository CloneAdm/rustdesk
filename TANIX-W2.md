# RustDesk on Tanix W2

This branch carries the Android TV playback, input, and unattended-access changes tested on a Tanix W2 (`p281`) running Android TV 11 with an ARMv7 userspace. It builds on the Android TV work in `beckman43/rustdesk`.

The standard Android build includes the audio changes. The board-specific capture, playback mapping, and settings PIN require a separate test build with the application ID `com.carriez.flutter_hbb.audiotest`. To include the Amlogic capture library, run `bash flutter/build_w2_video_capture.sh` with `ANDROID_NDK_HOME` pointing to a Linux Android NDK, then build an `android-arm` APK using the usual RustDesk Android build steps. Use your own signing configuration.

The root mouse bridge requires an explicitly configured root launcher. Automatic service startup also depends on screen capture being authorized on the device. Keep startup configuration, server details, keys, and device backups outside this repository.
