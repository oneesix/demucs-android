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
