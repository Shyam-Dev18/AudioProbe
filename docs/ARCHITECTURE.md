# Architecture

- UI: Jetpack Compose screens in `MainActivity`.
- Capture: `AudioCapture` and `AudioRecord`.
- Playback: `AudioPlayback` and `AudioTrack`.
- DSP: `Dsp` for metrics, FFT, correlation, GCC-PHAT, and delay checks.
- Inspection: `DeviceDiagnostics` and `EffectDiagnostics`.
- Persistence: app-private diagnostics and WAV files.
- Reporting: `ReportExporter`.
- Desktop collection: `tools/android_audio_diagnostics.py`.
