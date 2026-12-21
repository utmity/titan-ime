# Vendored Haas speech engine

`crates/haas-core` and `crates/haas-jni` are vendored from
[Haas Voice](https://github.com/yebisu0529-ship-it/Haas-Voice) v0.3.6
(commit 0cf057c75d3d06e5bcad54a238b77d890055bf37), Copyright Studio Yebisu,
licensed under the Apache License 2.0. See `notices/` for the license and
third-party notices.

Local modifications relative to upstream:

- JNI entry points renamed from `com.studioyebisu.haasandroid.HaasNative`
  to `dev.utmity.titanime.HaasNative` (package rename only).
- Workspace trimmed to the two crates above (`haas-cli` dropped);
  `Cargo.lock` is upstream's, so dependency versions stay pinned.
- `build_android_native.py` is upstream's build script; its output path is
  adjusted by CI to `app/src/main/jniLibs/arm64-v8a/`.

The speech model itself is not bundled. Users import a
Haas-ja-v1.5 quantized `.safetensors` file (Apache-2.0, by Studio Yebisu /
Third Intelligence) through the settings screen; size and SHA-256 are
verified against the pinned values in `HaasModelPolicy.kt` before use.
