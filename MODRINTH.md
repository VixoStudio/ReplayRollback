# Replay & Rollback

**Video recording with whole-PC audio, instant replay of the last seconds, clip editing by parts, player state rollback and clean in-game settings.**

Client-side mod for **Fabric 1.21.11 and 1.21.10** (Java 21). Client only — the server and other players do not need it.

> ⚠️ **FPS and performance:** on **weak PCs** the mod may consume a lot of FPS — video recording, replay frame encoding and ffmpeg put noticeable load on the CPU and GPU, especially at high resolution or 60 fps. However, **the mod itself is heavily optimized** (batched texture uploads, background workers, replay encoding paused while a menu or viewer is open, low-priority ffmpeg install) and should use **relatively few resources** on a normal PC. If FPS drops — lower the resolution or frame rate in the settings, turn replay off (F9) or stop recording (R).

## Features

- **Video recording (R):** MP4 (H.264 + AAC, 720p, 30 fps) with whole-PC audio — game, voice chat, music and browser. If ffmpeg is not installed, the mod **downloads a portable build itself** into the config folder and enables MP4 recording; without internet the built-in Motion JPEG `.mov` keeps working with sound.
- **Whole-PC audio by default:** the built-in WASAPI loopback helper (PortAudio) records the selected playback device. The **Sound** tab lets you choose the source (whole PC / microphone / other device), specific speakers or headphones, refresh the device list and run **Test sound** — the mod records one second and shows the level in percent or warns about silence.
- **Instant replay:** F9 toggles last-seconds recording, F10 saves the clip, F7 pauses, F8 places a marker. Audio is read at save time and never drifts.
- **Clip viewer:** built-in player with a smooth antialiased timeline and round thumb, volume, 0.25×–2× speed, frame stepping and looping. View mode has a **Split clip** button, **Open in external player** (opens the file with the system app), **Save PNG frame**, **Export** to MP4/MOV/MKV and **Delete clip** with confirmation.
- **Clip editing by parts ("Edit"):** move the playhead and press **Split here** — the clip is split into 2, 3 or more parts. Quick trims **Trim left** and **Trim right** keep only the part after or before the playhead. Unwanted parts are removed with ×, the remaining parts **automatically close the gaps and join together**, and the preview immediately plays the edited sequence. **Save result** creates a new clip: own `.mov` files losslessly and without ffmpeg, MP4/MKV/MOV of other formats through ffmpeg. The original is untouched.
- **Show file:** after any save, a card appears at the bottom with the saved file name and a button that opens Explorer and selects the file.
- **Player state rollback (K, F6):** snapshots of position, rotation, health and selected hotbar slot; roll back N ticks or to the latest snapshot, smooth animation over 2–10 ticks, ping compensation. World blocks are not rolled back.
- **Flexible key binds:** all 15 actions can be rebound — keyboard and mouse buttons — both in the mod's Keys tab and in **Minecraft's own Controls → Key Binds** (section "Replay & Rollback"), synced both ways. `Esc`, `Backspace` or `Delete` leaves an action unbound. The menu key can be changed right in the settings and also closes the menu. If the menu key is cleared, **Right Shift** opens it.
- **Simple ClickGUI on L:** 8 tabs (Record, Sound, Replay, Rollback, Keys, Clips, Look, About), a clear Record tab with **Video quality** (Economy / Standard / High / Maximum), frame rate, resolution and aspect ratio; search across settings, 6 rows of cards, smooth scrolling.
- **Language:** Russian and English; **Auto** detects the system language (Russian locale → Russian, otherwise English), and the **RU/EN** button in the header switches the language instantly.
- **Performance:** batched frame and texture uploads without per-pixel work, the replay ring buffer pauses frame encoding while a menu or viewer is open, ffmpeg auto-install runs in the background at low priority.

## Installation

1. Install Fabric Loader for Minecraft **1.21.11** or **1.21.10**.
2. Put into `mods`:
   - `replayrollback-1.0.0.jar` (Minecraft 1.21.11) or `replayrollback-1.0.0-mc1.21.10.jar` (Minecraft 1.21.10);
   - **Fabric API** for the matching version (required).
3. Launch the game and press **L**.

ffmpeg does not need to be installed manually: on first launch without ffmpeg the mod downloads a portable build into `config/replayrollback-ffmpeg/ffmpeg.exe` (internet required). You can disable auto-install and set your own ffmpeg path in the recording settings.

## Default hotkeys

| Action | Key |
|---|---|
| Open / close menu | L (Right Shift if cleared) |
| Start / stop recording | R |
| Replay buffer on / off | F9 |
| Save last seconds | F10 |
| Pause replay recording | F7 |
| Marker | F8 |
| State snapshot | K |
| Roll back to the latest snapshot | F6 |
| PNG frame snapshot | F4 |
| Viewer: play / pause | Space |
| Viewer: step back / forward | ← / → |
| Viewer: seek −1 s / +1 s | , / . |
| Viewer: playback speed | V |

## Compatibility and limitations

- **Minecraft:** 1.21.11 and 1.21.10, Fabric Loader 0.17.3+, Fabric API, Java 21.
- **Client only:** not needed on the server; does not modify the world or bypass anti-cheats.
- Loopback audio capture and ffmpeg auto-install are Windows x64 only; on other OSes built-in MJPEG and a manual ffmpeg path are available.
- ffmpeg is required for editing foreign formats (not own `.mov`) and for microphone/custom audio devices (DirectShow).
- Rollback does not revert world blocks, mobs, inventory (except the selected slot) or damage; a server with anti-cheats may move the player back.
- **FPS:** may consume a lot of FPS on weak PCs while recording or replaying, but the mod is heavily optimized and should use relatively few resources on a normal PC — see the warning above.

## Source code and build verification

- **Source code:** https://github.com/VixoStudio/ReplayRollback (release tag `v1.0.1`), MIT license.
- **Bundled native helper:** `rr-audio-capture.exe` (WASAPI loopback, PortAudio MIT) is built from `native/rr-audio-capture.cpp` and PortAudio 19.8 (commit `628552cae0e9fefc3d035cc86ad93fa7574928cf`) with pinned MinGW-w64 16.2.0 and SHA-256-verified archives; see `native/build-audio-helper.ps1` and `native/README.md`.
- **Reproducible builds:** `rr-audio-capture.exe` (SHA-256 `407e36cc0fc61408d2d4cc5400ed7af03c3f7c36f99ba37144e26484aa12b3a7`), `replayrollback-1.0.1.jar` (SHA-256 `da55b1fd0f7c2e0f0de4f5c6b9d086e02376949a48e04aee18000b8c69ba8b9c`) and `replayrollback-1.0.1-mc1.21.10.jar` (SHA-256 `d393f301de822fd178827e191a25f54876cff736d75b1c54008a329d3a9fca3d`) are rebuilt from source by GitHub Actions (`.github/workflows/verify-build.yml`) on every push; CI checks that rebuilt hashes match the committed/uploaded files and attaches the artifacts to the GitHub Release.

## License

MIT. Third-party components: Inter fonts (SIL OFL 1.1), PortAudio (MIT), UI template (MIT). License texts are in `THIRD-PARTY.md`, `LICENSE` and inside the jar (`assets/replayrollback/licenses/`).
