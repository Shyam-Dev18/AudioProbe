# AudioProbe

AudioProbe is an offline Android audio diagnostics and testing toolkit for microphone inspection, PCM recording, speaker playback, waveform/spectrum analysis, hardware route diagnostics, and experimental TDOA research.

## Features

- Dashboard with Android device and audio status.
- Built-in input/output route discovery through `AudioManager`.
- Active `MicrophoneInfo` inspection during capture.
- Exact 48 kHz, 44.1 kHz, and 96 kHz recording tests.
- Mono/stereo WAV export and per-channel samples.
- RMS, peak, clipping, DC offset, noise-floor, correlation, and FFT spectrum.
- Tone, chirp, and configurable low-amplitude playback through `AudioTrack`.
- Discoverable audio-effect availability and observed states.
- Experimental GCC-PHAT with sub-sample interpolation.
- Local WAV library with sharing and deletion.
- JSON/TXT report preview and export.
- Non-root multi-device Python ADB diagnostics.

## Requirements

- Android 9 (API 28) or newer.
- Android SDK platform 36 and Build Tools 36.
- Java 17-compatible JDK.
- ADB for desktop diagnostics.

## Build and install

```bash
./gradlew assembleDebug
./gradlew testDebugUnitTest
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Release signing uses untracked `local.properties` entries and `debug-release.jks`. Never commit signing credentials.

## Privacy and limitations

Audio is processed locally. The app has no Internet permission, cloud upload, analytics, advertising, or account. Microphone permission is used only for recording and diagnostics.

Android-reported microphone count is not a physical capsule count. Stereo support does not prove independent microphones. Speaker playback success does not establish loudness, response, distortion, or SPL. GCC-PHAT output is experimental and requires measured geometry and controlled acoustic testing.
