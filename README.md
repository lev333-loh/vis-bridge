# VisBridge

Lightweight Android companion bridge for a real-time 60 FPS audio spectrum visualizer widget (`visualizer.owl`) in **omalauncher**.

Instead of streaming raw audio PCM, VisBridge computes 24 log-spaced FFT bands (`[0.0..1.0]`) and streams compact JSON frames over a local WebSocket (`ws://127.0.0.1:18765`).

## Features

- **Two capture modes:**
  1. **Visualizer (session 0)** — uses `android.media.audiofx.Visualizer(0)` (`RECORD_AUDIO`, no screen-capture dialog).
  2. **Playback Capture (Android 10+)** — `AudioPlaybackCapture` + built-in Radix-2 FFT fallback if ROM audio effects (e.g. Dolby) mute `Visualizer(0)`.
- **Theme sync:** automatically syncs colors with the active **Omarchy** launcher theme (with Material You dynamic colors fallback).
- **Quick Settings Tile & adaptive monochrome icon.**
- **Languages:** English (`en`), Russian (`ru`), Ukrainian (`uk`), Chinese (`zh`).

## Install

1. Download `VisBridge.apk` from [Releases](https://github.com/lev333-loh/vis-bridge/releases) and install it on your phone.
2. Place `visualizer.owl` into `~/.config/omalauncher/widgets/`.
3. Open **VisBridge**, pick your capture mode, and tap **Start bridge**.
