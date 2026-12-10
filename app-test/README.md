# Stem Test app

A small Android app to try the engine before moving it into another app:
pick a song, download or pick the model, split it into 6 stems, play each stem.

- Package: `com.androidemucs.stemtest` (the JNI class is
  `com.androidemucs.stemtest.NativeEngine`, set in `app/src/main/cpp/CMakeLists.txt`).
- Build: run the **Build test APK** workflow in GitHub Actions, then download
  the `stemtest-apk` artifact.
- Moving the feature into another app: copy `NativeEngine.kt`,
  `AudioDecoder.kt`, the `separate` call from `MainActivity.startSeparation`,
  and the three CMake lines from `app/src/main/cpp/CMakeLists.txt`
  (change the class name to your own package).

## Player, cache and saved quality

- **Player:** all stems play together through one `AudioTrack` (`StemMixer`), so
  they stay in sync. One play/pause and one seek bar; each stem has M (mute),
  S (solo) and a 0-150% volume. Preset chips: Original, no vocals, no drums...
  (guitar and piano presets only show for 6-stem songs).
- **Cache:** every finished song is kept in `files/cache/<id>/` with a
  `meta.json`. Opening the same song with the same quality and model is instant
  (no new separation). The quota (1-20 GB) deletes the least recently used
  songs first. Delete one song or all of them from the cache card.
- **Saved quality:** AAC 96k / 128k / 256k per stem (`.m4a`, Android's built-in
  encoder) or lossless WAV. AAC stems are decoded to a temporary WAV when a song
  is opened, and that temp folder is removed when the player closes.
- Files: `StemMixer.kt`, `StemCache.kt`, `StemCodec.kt`, `WavFile.kt`.
