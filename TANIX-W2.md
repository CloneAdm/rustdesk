# RustDesk on Tanix W2

This branch carries the Android TV playback, input, and unattended-access changes tested on a Tanix W2 (`p281`) running Android TV 11 with an ARMv7 userspace. It builds on the Android TV work in `beckman43/rustdesk`.

## What changed and why

| Area | What changed | Why |
| --- | --- | --- |
| Audio playback | Capture PCM16 on Android 11 TV, convert to the existing float format, and queue pending audio blocks in Rust. | The box could crash while setting up PCM float capture. After switching formats, the single-slot handoff still lost unread audio blocks. |
| Mouse and remote | Add TV pointer fallbacks and an optional root mouse bridge for click, wheel, and drag. Map Space and Escape to playback actions in supported apps. | The stock launcher and some players handle native mouse and remote events differently from accessibility gestures. |
| Screen capture | Use the Amlogic capture path for supported W2 video surfaces. Select apps and tune resolution and frame rate in RustDesk settings. | Some fullscreen video surfaces appeared frozen over MediaProjection. A separate video mode keeps the menus readable without spending the same bandwidth in playback. |
| Unattended access | Wait for screen capture to be ready before starting the listener on boot. Use a silent service notification and allow a PIN to protect settings and server imports. The PIN dialog has its own number pad for TV remotes. | An early reconnect could arrive before capture was ready. A PIN helps prevent accidental changes when the box is shared, and the number pad works on TVs whose keyboard omits secure numeric fields. |

## Build and device setup

The standard Android build includes the audio changes. The board-specific capture, playback mapping, and settings PIN require a separate test build with the application ID `com.carriez.flutter_hbb.audiotest`. To include the Amlogic capture library, run `bash flutter/build_w2_video_capture.sh` with `ANDROID_NDK_HOME` pointing to a Linux Android NDK, then build an `android-arm` APK using the usual RustDesk Android build steps. Use your own signing configuration.

The root mouse bridge requires an explicitly configured root launcher. Automatic service startup also depends on screen capture being authorized on the device. Keep startup configuration, server details, keys, and device backups outside this repository.

## Verification on a W2

1. Connect from a desktop over the LAN and check clicks, wheel scrolling, and dragging in the TV launcher.
2. Play media in an app that allows playback capture. Check audio continuity, enter and leave fullscreen video, then verify that the menu view returns to its normal resolution.
3. Enable a settings PIN with the on-screen digits or USB keyboard. On a TV remote, focus the confirmation field and press OK to select it before entering the PIN again. Leave and re-enter Settings, then unlock with the on-screen digits.
4. Reboot the box and confirm the direct-access listener and screen capture return automatically with the configured launcher.

The full TV branch and the narrow upstream audio patch have different scopes. [PR #17559](https://github.com/rustdesk/rustdesk/pull/17559) was closed because it changed audio buffering for all Android devices. The [compatibility branch](https://github.com/CloneAdm/rustdesk/tree/fix/android11-tv-playback-capture) isolates PCM16 conversion to Android 11 TV playback and keeps the standard Rust audio path. It still needs its own device test.
