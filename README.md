# NOVA MUSIC

Offline-first Android music player built with Kotlin and AndroidX Media3.

## Build APK

GitHub Actions builds a debug APK on relevant pushes to `main` and on manual dispatch.

1. Open the repository **Actions** tab.
2. Select **Build NOVA MUSIC APK**.
3. Open the latest successful run.
4. Download the `NOVA-MUSIC-debug-apk` artifact.
5. Extract the ZIP and install `app-debug.apk` on Android.

## Implemented in this source version

- Local audio import through Android Storage Access Framework.
- Media3 ExoPlayer playback hosted by MediaSessionService.
- Background media session and system media controls.
- Play, pause, previous, next, seek, shuffle and repeat.
- Saved local library, favourites and user playlists.
- Non-destructive Play Next insertion into the active player playlist.
- Playback speed control.
- Device-supported Android equalizer, bass boost and virtualizer effects.
- Sleep timer with gradual fade-out.
- In-app volume control with a conservative ceiling.
- Playback queue and position restoration.
- Offline operation; no account or internet permission required.

## Limitations / next engineering milestones

This build is not yet feature-complete against the full product brief. ReplayGain processing, silence trimming, MediaStore-wide incremental indexing, Room migration, multi-queue management, per-device profile automation, waveform caching, synced LRC lyrics, batch tag editing and duplicate fingerprinting still require implementation and device testing.

Android audio effects are hardware/OEM dependent. Unsupported effects must be reported as unavailable; the app does not bypass Android system volume or safety limits.

## Requirements

- JDK 17
- Android SDK 35
- Gradle 8.9
